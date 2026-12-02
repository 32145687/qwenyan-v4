package com.qianyan.provider.impl.transport

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.Executors
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * BASE-M-5 · 流式请求总时长看门狗回归。
 *
 * 真机实锤（M-1 二次执行）：SSE body 逐行读取无总时长界 → 章节级长生成（MiMo 一章 4+ 分钟）
 * 无限占用。修复：超过 streamTotalMillis 即关流，阻塞中的读取抛带标注的 IOException
 * → 调用方（网关）映射为可重试失败。正常完成路径不受影响。
 */
class JdkLlmHttpClientStreamDeadlineTest {

    private fun startServer(handler: (com.sun.net.httpserver.HttpExchange) -> Unit): HttpServer {
        val server = HttpServer.create(InetSocketAddress(0), 0)
        server.createContext("/") { exchange -> handler(exchange) }
        server.executor = Executors.newFixedThreadPool(2)
        server.start()
        return server
    }

    private fun sseBody(lines: List<String>): String =
        lines.joinToString("") { "data: $it\n\n" }

    @Test
    fun `streaming body exceeding total deadline is truncated with marked error`() {
        // 慢滴服务器：每 200ms 滴一行，永不结束 → 总时长看门狗（500ms）必须关流收敛
        val server = startServer { exchange ->
            exchange.responseHeaders.add("Content-Type", "text/event-stream")
            exchange.sendResponseHeaders(200, 0)
            val out = exchange.responseBody
            try {
                var i = 0
                while (i < 100) {
                    out.write("data: chunk-$i\n\n".toByteArray())
                    out.flush()
                    Thread.sleep(200)
                    i += 1
                }
            } catch (_: Exception) {
                // 客户端关流（看门狗触发）→ 服务器写入失败，正常退出
            } finally {
                out.close()
            }
        }
        try {
            val port = server.address.port
            val client = JdkLlmHttpClient(streamTotalMillis = 500)
            val response = client.postJsonStream(
                "http://127.0.0.1:$port/stream",
                emptyMap(),
                "{}",
            )
            assertEquals(200, response.statusCode)
            val lines = mutableListOf<String>()
            try {
                response.lines.forEach { lines += it }
                fail("超限流必须以异常收敛（实际正常读完 ${lines.size} 行）")
            } catch (e: java.io.IOException) {
                assertTrue(
                    e.message.orEmpty().contains("总时长超限"),
                    "关流异常必须携带总时长超限标注：${e.message}",
                )
            }
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `streaming body completing before deadline yields all lines normally`() {
        val server = startServer { exchange ->
            exchange.responseHeaders.add("Content-Type", "text/event-stream")
            exchange.sendResponseHeaders(200, 0)
            val out = exchange.responseBody
            try {
                out.write(sseBody(listOf("chunk-1", "chunk-2")).toByteArray())
                out.flush()
            } finally {
                out.close()
            }
        }
        try {
            val port = server.address.port
            val client = JdkLlmHttpClient(streamTotalMillis = 5_000)
            val response = client.postJsonStream("http://127.0.0.1:$port/stream", emptyMap(), "{}")
            assertEquals(200, response.statusCode)
            val lines = response.lines.filter { it.startsWith("data:") }.toList()
            assertEquals(2, lines.size, "正常完成路径：全部 data 行可达（不受看门狗影响）")
            assertTrue(lines[0].contains("chunk-1"))
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `non streaming post path keeps existing read timeout semantics`() {
        // 回归守卫：非流式 POST 的读超时语义不变（本用例走正常 200 响应）。
        val server = startServer { exchange ->
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(200, 0)
            exchange.responseBody.use { it.write("{\"ok\":true}".toByteArray()) }
        }
        try {
            val port = server.address.port
            val client = JdkLlmHttpClient()
            val response = client.postJson("http://127.0.0.1:$port/post", emptyMap(), "{}")
            assertEquals(200, response.statusCode)
            assertTrue(response.body.contains("ok"))
        } finally {
            server.stop(0)
        }
    }
}
