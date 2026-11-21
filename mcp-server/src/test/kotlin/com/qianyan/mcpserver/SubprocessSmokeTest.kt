package com.qianyan.mcpserver

import com.qianyan.application.di.ApplicationContainer
import com.qianyan.model.CharacterId
import com.qianyan.model.character.Character
import com.qianyan.storage.db.QianyanDbFactory
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlinx.datetime.Clock
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 真实子进程 smoke：临时文件库 → 独立 JVM（优先 installDist 脚本）stdio 三请求；
 * DB 文件 hash / mtime 前后不变。
 */
class SubprocessSmokeTest {

    private val initialize =
        """{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-06-18"}}"""
    private val listTools = """{"jsonrpc":"2.0","id":2,"method":"tools/list"}"""

    private fun sha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { stream ->
            val buffer = ByteArray(8192)
            while (true) {
                val read = stream.read(buffer)
                if (read < 0) break
                md.update(buffer, 0, read)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun seedDb(dbFile: File): com.qianyan.model.NovelId {
        dbFile.parentFile.mkdirs()
        listOf("", "-wal", "-shm").forEach { File(dbFile.path + it).delete() }
        val url = "jdbc:sqlite:${dbFile.absolutePath.replace('\\', '/')}"
        val handle = QianyanDbFactory.open(url)
        try {
            val app = ApplicationContainer.fromDriver(handle.driver, NoLlmGateway())
            val novelId = app.novels.createOriginal("MCP smoke 作品")
            app.storyState.saveCharacter(
                Character(
                    characterId = CharacterId("c-smoke"),
                    novelId = novelId,
                    name = "沈青梧",
                    createdAt = Clock.System.now(),
                    updatedAt = Clock.System.now(),
                ),
            )
            val chapter = app.chapters.createNextChapter(title = "第一章 雨夜", novelId = novelId)
            // 只读 smoke 造数：直接插 ChapterDraft（saveFirstDraft 会触发 WorldModelUpdate → LLM，禁止）
            handle.driver.execute(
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
                bindString(5, "雨夜，沈青梧推门而入，账本落在桌上。")
                bindString(6, "WRITTEN")
            }
            return novelId
        } finally {
            handle.driver.close()
        }
    }

    @Test
    fun `subprocess serves initialize tools list and query while db stays byte identical`() {
        val dbFile = File("build/mcp-smoke/qianyan-mcp-smoke.db").absoluteFile
        val novelId = seedDb(dbFile)
        val hashBefore = sha256(dbFile)
        val mtimeBefore = dbFile.lastModified()

        val call = """{"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"query_worldview","arguments":{"novelId":"${novelId.value}","query":"沈青梧"}}}"""
        val searchCall = """{"jsonrpc":"2.0","id":4,"method":"tools/call","params":{"name":"search_prose","arguments":{"novelId":"${novelId.value}","query":"雨夜"}}}"""
        val requests = listOf(initialize, listTools, call, searchCall)

        val script = File("build/install/mcp-server/bin/mcp-server.bat").absoluteFile
        val java = File(System.getProperty("java.home"), "bin/java.exe").absolutePath
        val command = if (script.isFile) {
            listOf("cmd.exe", "/c", script.path, "--db", dbFile.path)
        } else {
            listOf(java, "-cp", System.getProperty("java.class.path"), "com.qianyan.mcpserver.MainKt", "--db", dbFile.path)
        }

        val stderrFile = File("build/mcp-smoke/stderr.log")
        stderrFile.parentFile.mkdirs()
        val process = ProcessBuilder(command)
            .redirectError(stderrFile)
            .start()
        process.outputStream.bufferedWriter(Charsets.UTF_8).use { writer ->
            requests.forEach { writer.write(it); writer.newLine() }
        }
        val stdout = process.inputStream.bufferedReader(Charsets.UTF_8).readLines()
        assertTrue(process.waitFor(120, TimeUnit.SECONDS), "子进程超时")
        val stderr = stderrFile.takeIf { it.isFile }?.readText().orEmpty()

        println("MCP_SMOKE_MODE=" + if (script.isFile) "installDist" else "java-cp")
        println("MCP_SMOKE_COMMAND=" + command.joinToString(" "))
        println("MCP_SMOKE_STDERR=" + stderr.replace("\n", " | "))
        assertEquals(0, process.exitValue(), "子进程异常退出：$stderr")
        assertEquals(4, stdout.size, "应恰好 4 行 JSON 响应；stdout=$stdout stderr=$stderr")
        stdout.forEach { assertTrue(it.startsWith("{"), "stdout 出现非 JSON 行：$it") }

        val init = parseResponse(stdout[0])
        assertEquals("2025-06-18", init.result().getValue("protocolVersion").jsonPrimitive.content)
        val tools = parseResponse(stdout[1]).result().getValue("tools").jsonArray
        assertEquals(4, tools.size)
        val query = parseResponse(stdout[2])
        assertFalse(query.isError(), query.toString())
        assertTrue(query.text().contains("沈青梧"), query.text())
        val search = parseResponse(stdout[3])
        assertFalse(search.isError(), search.toString())
        assertTrue(search.text().contains("第一章 雨夜"), search.text())
        println("MCP_SMOKE_NOVEL_ID=" + novelId.value)
        println("MCP_SMOKE_QUERY_TEXT=" + query.text())
        println("MCP_SMOKE_SEARCH_TEXT=" + search.text())
        println("MCP_SMOKE_DB_SHA256=" + hashBefore)

        assertEquals(hashBefore, sha256(dbFile), "只读调用后 DB 文件 hash 必须不变")
        assertEquals(mtimeBefore, dbFile.lastModified(), "只读调用后 DB 文件 mtime 必须不变")
    }
}