package com.qianyan.mcpserver

import com.qianyan.model.CharacterId
import com.qianyan.model.character.Character
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.datetime.Clock
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * MCP-SRV 全量：四件工具真实数据、边界矩阵、并发隔离、确定性。
 * 全部只经 ReadOnlyToolReader.execute(activityId=null)；三表（AgentSession / Activity / ToolCallLog）始终 0 行。
 */
class McpFullCoverageTest {

    private val initLine =
        """{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-06-18"}}"""

    private fun initialized(): Pair<McpFixture, McpProtocol> {
        val f = mcpFixture()
        val protocol = f.protocol()
        assertNotNull(protocol.handleLine(initLine))
        return f to protocol
    }

    private fun call(protocol: McpProtocol, id: Int, name: String, args: String) =
        parseResponse(
            assertNotNull(
                protocol.handleLine(
                    """{"jsonrpc":"2.0","id":$id,"method":"tools/call","params":{"name":"$name","arguments":$args}}""",
                ),
            ),
        )

    private fun addChapter(f: McpFixture, title: String, content: String) {
        val chapter = f.container.chapters.createNextChapter(title = title, novelId = f.novelId)
        // 只读测试造数：直接插 ChapterDraft（saveFirstDraft 会触发 WorldModelUpdate → LLM，禁止）
        f.handle.driver.execute(
            null,
            "INSERT INTO ChapterDraft(draft_id, novel_id, variant_id, scope, chapter_id, chapter_plan_id, " +
                "previous_draft_id, content, format, status, source_model, created_at, updated_at) " +
                "VALUES (?, ?, NULLIF(?, ''), ?, ?, NULL, NULL, ?, NULL, ?, '', 1, 1)",
            7,
        ) {
            bindString(0, "d-${chapter.chapterId.value}")
            bindString(1, chapter.novelId.value)
            bindString(2, chapter.variantId?.value ?: "")
            bindString(3, chapter.scope.name)
            bindString(4, chapter.chapterId.value)
            bindString(5, content)
            bindString(6, "WRITTEN")
        }
    }

    private fun assertNoWrites(f: McpFixture) {
        assertEquals(0L, rowCount(f.handle, "AgentSession"))
        assertEquals(0L, rowCount(f.handle, "Activity"))
        assertEquals(0L, rowCount(f.handle, "ToolCallLog"))
    }

    @Test
    fun `search prose returns real hit from chapter draft`() {
        val (f, protocol) = initialized()
        try {
            addChapter(f, "第一章 雨夜", "雨夜，沈青梧推门而入，账本落在桌上。")
            val response = call(
                protocol, 2, "search_prose",
                """{"novelId":"${f.novelId.value}","query":"雨夜"}""",
            )
            assertFalse(response.isError(), response.toString())
            assertTrue(response.text().contains("第一章 雨夜"), response.text())
            assertTrue(response.text().contains("雨夜"), response.text())
            assertNoWrites(f)
        } finally {
            f.close()
        }
    }

    @Test
    fun `query foundation kind returns chapter outline entries`() {
        val (f, protocol) = initialized()
        try {
            addChapter(f, "序章 风起", "序章正文")
            val response = call(
                protocol, 2, "query_foundation",
                """{"novelId":"${f.novelId.value}","kind":"大纲"}""",
            )
            assertFalse(response.isError(), response.toString())
            assertTrue(response.text().contains("序章 风起"), response.text())
            assertNoWrites(f)
        } finally {
            f.close()
        }
    }

    @Test
    fun `assemble fields combines character and outline`() {
        val (f, protocol) = initialized()
        try {
            addChapter(f, "第一章 雨夜", "雨夜正文")
            val response = call(
                protocol, 2, "assemble_fields",
                """{"novelId":"${f.novelId.value}","fields":"人物,大纲"}""",
            )
            assertFalse(response.isError(), response.toString())
            assertTrue(response.text().contains("沈青梧"), response.text())
            assertTrue(response.text().contains("第一章 雨夜"), response.text())
            assertNoWrites(f)
        } finally {
            f.close()
        }
    }

    @Test
    fun `search prose respects default limit five and explicit limit twenty`() {
        val (f, protocol) = initialized()
        try {
            repeat(6) { index -> addChapter(f, "第${index + 1}章", "雨夜第${index + 1}次命中") }
            val defaultLimit = call(
                protocol, 2, "search_prose",
                """{"novelId":"${f.novelId.value}","query":"雨夜"}""",
            )
            assertFalse(defaultLimit.isError())
            assertTrue(defaultLimit.text().contains("命中 5 段"), defaultLimit.text())

            val upperLimit = call(
                protocol, 3, "search_prose",
                """{"novelId":"${f.novelId.value}","query":"雨夜","limit":"20"}""",
            )
            assertFalse(upperLimit.isError())
            assertTrue(upperLimit.text().contains("命中 6 段"), upperLimit.text())
            assertNoWrites(f)
        } finally {
            f.close()
        }
    }

    @Test
    fun `search prose rejects invalid limits`() {
        val (f, protocol) = initialized()
        try {
            addChapter(f, "第一章 雨夜", "雨夜正文")
            listOf("0", "21", "abc").forEachIndexed { index, limit ->
                val response = call(
                    protocol, 10 + index, "search_prose",
                    """{"novelId":"${f.novelId.value}","query":"雨夜","limit":"$limit"}""",
                )
                assertTrue(response.isError(), "limit=$limit 应被拒绝：${response}")
            }
            assertNoWrites(f)
        } finally {
            f.close()
        }
    }

    @Test
    fun `invalid business parameters are tool errors not protocol errors`() {
        val (f, protocol) = initialized()
        try {
            val unknownKind = call(
                protocol, 20, "query_foundation",
                """{"novelId":"${f.novelId.value}","kind":"未知"}""",
            )
            assertTrue(unknownKind.isError())

            val emptyFields = call(
                protocol, 21, "assemble_fields",
                """{"novelId":"${f.novelId.value}","fields":""}""",
            )
            assertTrue(emptyFields.isError())

            val blankQuery = call(
                protocol, 22, "query_worldview",
                """{"novelId":"${f.novelId.value}","query":""}""",
            )
            assertTrue(blankQuery.isError())
            assertNoWrites(f)
        } finally {
            f.close()
        }
    }

    @Test
    fun `concurrent calls across two novels stay isolated`() {
        val f = mcpFixture()
        try {
            val novelA = f.container.novels.createOriginal("并发甲")
            val novelB = f.container.novels.createOriginal("并发乙")
            listOf("甲角色" to novelA, "乙角色" to novelB).forEach { (name, novelId) ->
                f.container.storyState.saveCharacter(
                    Character(
                        characterId = CharacterId("c-$name"),
                        novelId = novelId,
                        name = name,
                        createdAt = Clock.System.now(),
                        updatedAt = Clock.System.now(),
                    ),
                )
            }

            val start = CountDownLatch(1)
            val pool = Executors.newFixedThreadPool(2)
            try {
                val futures = listOf(
                    pool.submit<List<McpToolCallResult>> {
                        start.await()
                        List(5) { f.tools.call("query_worldview", mapOf("novelId" to novelA.value, "query" to "甲角色")) }
                    },
                    pool.submit<List<McpToolCallResult>> {
                        start.await()
                        List(5) { f.tools.call("query_worldview", mapOf("novelId" to novelB.value, "query" to "乙角色")) }
                    },
                )
                start.countDown()
                val resultsA = futures[0].get(30, TimeUnit.SECONDS)
                val resultsB = futures[1].get(30, TimeUnit.SECONDS)
                assertTrue(resultsA.all { it is McpToolCallResult.Success }, resultsA.toString())
                assertTrue(resultsB.all { it is McpToolCallResult.Success }, resultsB.toString())
                assertTrue(resultsA.all { (it as McpToolCallResult.Success).text.contains("甲角色") })
                assertTrue(resultsA.none { (it as McpToolCallResult.Success).text.contains("乙角色") })
                assertTrue(resultsB.all { (it as McpToolCallResult.Success).text.contains("乙角色") })
                assertTrue(resultsB.none { (it as McpToolCallResult.Success).text.contains("甲角色") })
            } finally {
                pool.shutdownNow()
            }
            assertNoWrites(f)
        } finally {
            f.close()
        }
    }

    @Test
    fun `initialize tools list and repeated calls are deterministic`() {
        val (f, protocol) = initialized()
        try {
            val initFirst = assertNotNull(protocol.handleLine(initLine))
            val initSecond = assertNotNull(protocol.handleLine(initLine))
            assertEquals(initFirst, initSecond, "initialize 幂等")

            val listLine = """{"jsonrpc":"2.0","id":2,"method":"tools/list"}"""
            val listFirst = assertNotNull(protocol.handleLine(listLine))
            val listSecond = assertNotNull(protocol.handleLine(listLine))
            assertEquals(listFirst, listSecond, "tools/list 必须确定性")
            assertFalse(listFirst.contains("\n"))
            val names = parseResponse(listFirst).result().getValue("tools").jsonArray
                .map { it.jsonObject.getValue("name").jsonPrimitive.content }
            assertEquals(
                listOf("assemble_fields", "query_foundation", "query_worldview", "search_prose"),
                names,
                "tools/list 必须按名排序",
            )

            val callLine =
                """{"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"query_worldview","arguments":{"novelId":"${f.novelId.value}","query":"沈青梧"}}}"""
            val first = assertNotNull(protocol.handleLine(callLine))
            val second = assertNotNull(protocol.handleLine(callLine))
            assertEquals(first, second, "同一读请求重复调用结果一致")
            assertNoWrites(f)
        } finally {
            f.close()
        }
    }
}