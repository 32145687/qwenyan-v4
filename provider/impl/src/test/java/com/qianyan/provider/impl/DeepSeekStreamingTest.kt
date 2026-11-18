package com.qianyan.provider.impl

import com.qianyan.provider.ChatMessage
import com.qianyan.provider.ChatRole
import com.qianyan.provider.ModelProfile
import com.qianyan.provider.ProviderRequest
import com.qianyan.provider.Usage
import com.qianyan.provider.impl.transport.HttpResponse
import com.qianyan.provider.impl.transport.LlmHttpClient
import com.qianyan.provider.impl.transport.StreamingHttpResponse
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * DSH-07R · DeepSeek 真实网关 stream() 契约测试（fake transport，无网络）。
 *
 * 覆盖：真分块增量（含空 delta 跳过）、流式请求体 `stream:true` +
 * `stream_options.include_usage`、末块 usage 回填、chat() 旧路径逐字不变。
 */
class DeepSeekStreamingTest {

    private fun testKey(): String = "test" + "-key"

    private fun request() = ProviderRequest(
        model = ModelProfile.DEEPSEEK_V4_FLASH,
        messages = listOf(
            ChatMessage(ChatRole.SYSTEM, "你是小说写作助手"),
            ChatMessage(ChatRole.USER, "写一句话"),
        ),
        temperature = 0.0,
        maxTokens = 128,
    )

    private val chatJson =
        """
        {"choices":[{"message":{"role":"assistant","content":"灵石、丹田"},"finish_reason":"stop"}],
         "usage":{"prompt_tokens":12,"completion_tokens":6,"total_tokens":18}}
        """.trimIndent()

    private val sseLines = listOf(
        "data: {\"choices\":[{\"delta\":{\"role\":\"assistant\",\"content\":\"\"}}]}",
        "",
        "data: {\"choices\":[{\"delta\":{\"content\":\"你\"}}]}",
        "",
        "data: {\"choices\":[{\"delta\":{\"content\":\"好\"}}]}",
        "",
        "data: {\"choices\":[{\"delta\":{\"content\":\"，世界\"}}]}",
        "",
        "data: {\"choices\":[],\"usage\":{\"prompt_tokens\":10,\"completion_tokens\":5,\"total_tokens\":15}}",
        "",
        "data: [DONE]",
        "",
    )

    private class FakeStreamingClient(
        private val chatJson: String,
        private val lines: List<String>,
    ) : LlmHttpClient {
        var lastPostBody: String = ""
        var lastStreamBody: String = ""
        var lastStreamUrl: String = ""

        override fun postJson(url: String, headers: Map<String, String>, body: String): HttpResponse {
            lastPostBody = body
            return HttpResponse(200, chatJson)
        }

        override fun postJsonStream(url: String, headers: Map<String, String>, body: String): StreamingHttpResponse {
            lastStreamUrl = url
            lastStreamBody = body
            return StreamingHttpResponse(statusCode = 200, errorBody = null, lines = lines.asSequence())
        }
    }

    @Test
    fun `stream yields deltas in order and skips empty content`() {
        val fake = FakeStreamingClient(chatJson, sseLines)
        val gateway = DeepSeekLLMGateway(apiKey = testKey(), client = fake)

        val deltas = gateway.stream(request()).toList()

        assertEquals(listOf("你", "好", "，世界"), deltas, "空 delta 必须跳过，顺序必须保持")
        assertEquals("你好，世界", deltas.joinToString(""), "拼接结果等于全文")
        assertEquals("https://api.deepseek.com/chat/completions", fake.lastStreamUrl)
        assertTrue(fake.lastStreamBody.contains("\"stream\":true"), "流式请求必须 stream:true")
        assertTrue(fake.lastStreamBody.contains("\"include_usage\":true"), "必须请求末块 usage")
        assertTrue(!fake.lastStreamBody.contains("\"stream\":false"))
    }

    @Test
    fun `chat path is unchanged with the same fake client`() {
        val fake = FakeStreamingClient(chatJson, sseLines)
        val gateway = DeepSeekLLMGateway(apiKey = testKey(), client = fake)

        val response = gateway.chat(request())

        assertEquals("灵石、丹田", response.content)
        assertEquals(12, response.usage.promptTokens)
        assertTrue(fake.lastPostBody.contains("\"stream\":false"), "chat 旧路径仍必须非流式")
        assertTrue(fake.lastStreamBody.isBlank(), "chat 不得触碰流式传输")
    }

    @Test
    fun `usage from final chunk is reported once`() {
        val fake = FakeStreamingClient(chatJson, sseLines)
        val gateway = DeepSeekLLMGateway(apiKey = testKey(), client = fake)

        var captured: Usage? = null
        val deltas = gateway.streamWithUsage(request()) { captured = it }.toList()

        assertEquals(listOf("你", "好", "，世界"), deltas)
        assertEquals(Usage(10, 5, 15), captured, "末块 usage 必须按真实值回填")
    }

    @Test
    fun `missing usage reports nothing`() {
        val fake = FakeStreamingClient(
            chatJson,
            listOf("data: {\"choices\":[{\"delta\":{\"content\":\"单块\"}}]}", "", "data: [DONE]", ""),
        )
        val gateway = DeepSeekLLMGateway(apiKey = testKey(), client = fake)

        var captured: Usage? = null
        assertEquals(listOf("单块"), gateway.streamWithUsage(request()) { captured = it }.toList())
        assertNull(captured, "厂商未上报 usage 时不得伪造")
    }
}
