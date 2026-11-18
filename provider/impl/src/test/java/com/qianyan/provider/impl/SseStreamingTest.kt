package com.qianyan.provider.impl

import com.qianyan.provider.impl.transport.SseParser
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * DSH-07R · SSE 行解析单元测试（纯解析，无网络）。
 *
 * 覆盖：跨 chunk 半行拼接、多行 data、空行派发、注释/心跳忽略、`[DONE]` 终止、
 * 末尾无空行的残余 data 由 finish() 派发。
 */
class SseStreamingTest {

    @Test
    fun `joins half lines across chunk boundaries`() {
        val parser = SseParser()
        val out = mutableListOf<String>()

        out += parser.feed("data: {\"a\":1}\n\ndata: {\"b\"")
        assertEquals(listOf("{\"a\":1}"), out, "只有完整事件可派发；半行必须留在缓冲区")

        out += parser.feed(":2}\n\n")
        assertEquals(listOf("{\"a\":1}", "{\"b\":2}"), out, "跨 chunk 的半行必须拼接后再派发")
    }

    @Test
    fun `multi line data joined and blank lines ignored`() {
        val parser = SseParser()
        assertTrue(parser.feed(": heartbeat\n\n").isEmpty(), "注释/心跳与空行都不得产出事件")
        val out = parser.feed("data: 第一行\ndata: 第二行\n\n")
        assertEquals(listOf("第一行\n第二行"), out, "同一事件的多行 data 以换行连接")
    }

    @Test
    fun `done terminates the stream`() {
        val parser = SseParser()
        assertEquals(listOf("前一块"), parser.feed("data: 前一块\n\ndata: [DONE]\n\n"))
        assertTrue(parser.feed("data: 末尾\n\n").isEmpty(), "[DONE] 之后不得再派发")
    }

    @Test
    fun `finish flushes trailing data without blank line`() {
        val parser = SseParser()
        assertTrue(parser.feed("data: 尾巴").isEmpty())
        assertEquals(listOf("尾巴"), parser.finish(), "流结束时残留在缓冲区的 data 必须派发")
    }

    @Test
    fun `crlf and optional single space are handled`() {
        val parser = SseParser()
        assertEquals(listOf("值"), parser.feed("data: 值\r\n\r\n"), "兼容 CRLF 与 data: 后的单个空格")
    }
}
