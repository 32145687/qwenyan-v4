package com.qianyan.mcpserver

import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.PipedInputStream
import java.io.PipedOutputStream
import kotlin.concurrent.thread
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** stdio 分帧：逐行请求 → 逐行 JSON 响应，stdout 无杂质，畸形行不终止循环。 */
class StdioLoopTest {

    private class Wiring {
        val clientToServer = PipedOutputStream()
        val serverIn = PipedInputStream(clientToServer)
        val serverToClient = PipedOutputStream()
        val clientIn = PipedInputStream(serverToClient)
        val reader = BufferedReader(InputStreamReader(clientIn, Charsets.UTF_8))
        lateinit var worker: Thread
    }

    private fun start(protocol: McpProtocol): Wiring {
        val w = Wiring()
        w.worker = thread(name = "stdio-loop") {
            StdioLoop(protocol, w.serverIn, w.serverToClient).run()
        }
        return w
    }

    @Test
    fun `two requests produce two json lines and eof ends the loop`() {
        val f = mcpFixture()
        try {
            val wiring = start(f.protocol())
            val initialize = """{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-06-18"}}"""
            val listTools = """{"jsonrpc":"2.0","id":2,"method":"tools/list"}"""
            wiring.clientToServer.write("$initialize\n$listTools\n".toByteArray(Charsets.UTF_8))
            wiring.clientToServer.flush()

            val first = assertNotNull(wiring.reader.readLine())
            val second = assertNotNull(wiring.reader.readLine())
            assertTrue(first.startsWith("{") && second.startsWith("{"))
            assertEquals("2025-06-18", parseResponse(first).result().getValue("protocolVersion").jsonPrimitive.content)
            assertEquals(4, parseResponse(second).result().getValue("tools").jsonArray.size)

            wiring.clientToServer.close()
            wiring.worker.join(5_000)
            assertFalse(wiring.worker.isAlive)
            // 管道写端线程结束后读取可能抛 Pipe broken；两种情形都等价于「无第三行输出」
            assertNull(runCatching { wiring.reader.readLine() }.getOrNull(), "EOF 后不得再输出")
        } finally {
            f.close()
        }
    }

    @Test
    fun `malformed line returns error and subsequent request is still served`() {
        val f = mcpFixture()
        try {
            val wiring = start(f.protocol())
            wiring.clientToServer.write("{\"jsonrpc\":\n".toByteArray(Charsets.UTF_8))
            wiring.clientToServer.write("""{"jsonrpc":"2.0","id":9,"method":"ping"}""".toByteArray(Charsets.UTF_8))
            wiring.clientToServer.write("\n".toByteArray(Charsets.UTF_8))
            wiring.clientToServer.flush()

            val first = assertNotNull(wiring.reader.readLine())
            val second = assertNotNull(wiring.reader.readLine())
            assertEquals(-32700, parseResponse(first).errorCode())
            assertTrue(parseResponse(second).result().isEmpty())

            wiring.clientToServer.close()
            wiring.worker.join(5_000)
        } finally {
            f.close()
        }
    }

    @Test
    fun `notifications and empty lines produce no output`() {
        val f = mcpFixture()
        try {
            val wiring = start(f.protocol())
            val initialize = """{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-06-18"}}"""
            val notification = """{"jsonrpc":"2.0","method":"notifications/initialized"}"""
            val ping = """{"jsonrpc":"2.0","id":2,"method":"ping"}"""
            wiring.clientToServer.write("$initialize\n$notification\n\n$ping\n".toByteArray(Charsets.UTF_8))
            wiring.clientToServer.flush()

            val first = assertNotNull(wiring.reader.readLine())
            val second = assertNotNull(wiring.reader.readLine())
            assertTrue(parseResponse(first).result().containsKey("protocolVersion"))
            assertTrue(parseResponse(second).result().isEmpty())

            wiring.clientToServer.close()
            wiring.worker.join(5_000)
            assertFalse(wiring.worker.isAlive)
            assertNull(runCatching { wiring.reader.readLine() }.getOrNull(), "通知/空行不得产生输出")
        } finally {
            f.close()
        }
    }
}