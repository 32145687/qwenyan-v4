package com.qianyan.mcpserver

import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** 四件只读工具适配：schema、真实数据、零写入、非法入参拒绝。 */
class QianyanReadOnlyToolsTest {

    private val initLine =
        """{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2024-11-05"}}"""

    private fun callLine(id: Int, name: String, argsJson: String): String =
        """{"jsonrpc":"2.0","id":$id,"method":"tools/call","params":{"name":"$name","arguments":$argsJson}}"""

    @Test
    fun `tools list exposes exactly four read only tools with novelId and no projectId`() {
        val f = mcpFixture()
        try {
            val protocol = f.protocol()
            assertNotNull(protocol.handleLine(initLine))
            val response = parseResponse(
                assertNotNull(protocol.handleLine("""{"jsonrpc":"2.0","id":2,"method":"tools/list"}""")),
            )
            val tools = response.result().getValue("tools").jsonArray.map { it.jsonObject }
            val names = tools.map { it.getValue("name").jsonPrimitive.content }.sorted()
            assertEquals(
                listOf("assemble_fields", "query_foundation", "query_worldview", "search_prose"),
                names,
            )
            assertEquals(4, tools.size)
            tools.forEach { tool ->
                val schema = tool.getValue("inputSchema").jsonObject
                assertEquals("object", schema.getValue("type").jsonPrimitive.content)
                val properties = schema.getValue("properties").jsonObject
                assertTrue(properties.containsKey("novelId"), "${tool["name"]} 必须含 novelId")
                assertFalse(properties.containsKey("projectId"), "${tool["name"]} 不得含 projectId")
                properties.forEach { (_, spec) ->
                    assertEquals("string", spec.jsonObject.getValue("type").jsonPrimitive.content)
                }
                val required = schema.getValue("required").jsonArray.map { it.jsonPrimitive.content }
                assertTrue("novelId" in required, "${tool["name"]} 的 novelId 必须 required")
                assertEquals(false, schema.getValue("additionalProperties").jsonPrimitive.boolean)
            }
            assertTrue(names.none { it.startsWith("save") || it.startsWith("update") || it.startsWith("write") })
        } finally {
            f.close()
        }
    }

    @Test
    fun `query worldview returns real data and creates no session activity or tool call rows`() {
        val f = mcpFixture()
        try {
            val sessionsBefore = rowCount(f.handle, "AgentSession")
            val activitiesBefore = rowCount(f.handle, "Activity")
            val logsBefore = rowCount(f.handle, "ToolCallLog")
            val protocol = f.protocol()
            assertNotNull(protocol.handleLine(initLine))

            val response = parseResponse(
                assertNotNull(
                    protocol.handleLine(
                        callLine(2, "query_worldview", """{"novelId":"${f.novelId.value}","query":"沈青梧"}"""),
                    ),
                ),
            )
            assertEquals(false, response.isError())
            assertTrue(response.text().contains("沈青梧"), "返回内容应命中真实人物：${response.text()}")
            assertEquals(sessionsBefore, rowCount(f.handle, "AgentSession"))
            assertEquals(activitiesBefore, rowCount(f.handle, "Activity"))
            assertEquals(logsBefore, rowCount(f.handle, "ToolCallLog"))
            assertEquals(0L, rowCount(f.handle, "AgentSession"))
            assertEquals(0L, rowCount(f.handle, "Activity"))
            assertEquals(0L, rowCount(f.handle, "ToolCallLog"))
        } finally {
            f.close()
        }
    }

    @Test
    fun `unknown and write tools are rejected without touching the database`() {
        val f = mcpFixture()
        try {
            val protocol = f.protocol()
            assertNotNull(protocol.handleLine(initLine))
            var id = 10
            listOf("save_chapter", "update_world", "delete_novel", "apply_patch").forEach { name ->
                val response = parseResponse(
                    assertNotNull(protocol.handleLine(callLine(id++, name, """{"novelId":"${f.novelId.value}"}"""))),
                )
                assertEquals(-32602, response.errorCode(), "$name 必须被拒绝")
            }
            assertEquals(0L, rowCount(f.handle, "AgentSession"))
            assertEquals(0L, rowCount(f.handle, "Activity"))
            assertEquals(0L, rowCount(f.handle, "ToolCallLog"))
        } finally {
            f.close()
        }
    }

    @Test
    fun `missing or unknown novelId is invalid params without touching the database`() {
        val f = mcpFixture()
        try {
            val protocol = f.protocol()
            assertNotNull(protocol.handleLine(initLine))

            val missing = parseResponse(
                assertNotNull(protocol.handleLine(callLine(20, "query_worldview", """{"query":"沈青梧"}"""))),
            )
            assertEquals(-32602, missing.errorCode())

            val unknownNovel = parseResponse(
                assertNotNull(
                    protocol.handleLine(callLine(21, "query_worldview", """{"novelId":"n-ghost","query":"沈青梧"}""")),
                ),
            )
            assertEquals(-32602, unknownNovel.errorCode())

            assertEquals(0L, rowCount(f.handle, "AgentSession"))
            assertEquals(0L, rowCount(f.handle, "Activity"))
            assertEquals(0L, rowCount(f.handle, "ToolCallLog"))
        } finally {
            f.close()
        }
    }

    @Test
    fun `remaining read only tools are callable through the protocol`() {
        val f = mcpFixture()
        try {
            val protocol = f.protocol()
            assertNotNull(protocol.handleLine(initLine))
            val requests = listOf(
                callLine(30, "query_foundation", """{"novelId":"${f.novelId.value}"}"""),
                callLine(31, "search_prose", """{"novelId":"${f.novelId.value}","query":"沈青梧"}"""),
                callLine(32, "assemble_fields", """{"novelId":"${f.novelId.value}","fields":"人物"}"""),
            )
            requests.forEach { line ->
                val response = parseResponse(assertNotNull(protocol.handleLine(line)))
                assertEquals(false, response.isError(), response.toString())
            }
            assertEquals(0L, rowCount(f.handle, "AgentSession"))
            assertEquals(0L, rowCount(f.handle, "Activity"))
            assertEquals(0L, rowCount(f.handle, "ToolCallLog"))
        } finally {
            f.close()
        }
    }
}