package com.qianyan.provider.impl

import com.qianyan.provider.ChatMessage
import com.qianyan.provider.ChatRole
import com.qianyan.provider.ModelProfile
import com.qianyan.provider.ProviderRequest
import com.qianyan.provider.impl.transport.HttpResponse
import com.qianyan.provider.impl.transport.LlmHttpClient
import com.qianyan.provider.impl.transport.StreamingHttpResponse
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** DSH-07R · MiMo 网关流式请求体与鉴权头（fake transport，无网络）。 */
class MiMoStreamingTest {

    @Test
    fun `stream uses api-key header and max_completion_tokens with stream true`() {
        val lines = listOf(
            "data: {\"choices\":[{\"delta\":{\"content\":\"甲\"}}]}",
            "",
            "data: [DONE]",
            "",
        )
        val fake = object : LlmHttpClient {
            var streamBody = ""
            var streamHeaders: Map<String, String> = emptyMap()

            override fun postJson(url: String, headers: Map<String, String>, body: String): HttpResponse =
                error("流式测试不得走 chat")

            override fun postJsonStream(url: String, headers: Map<String, String>, body: String): StreamingHttpResponse {
                streamHeaders = headers
                streamBody = body
                return StreamingHttpResponse(200, null, lines.asSequence())
            }
        }
        val gateway = MiMoLLMGateway(apiKey = "mimo" + "-test", client = fake)
        val request = ProviderRequest(
            model = ModelProfile.MIMO_V2_6_PRO,
            messages = listOf(ChatMessage(ChatRole.USER, "hi")),
            maxTokens = 64,
        )

        assertEquals(listOf("甲"), gateway.stream(request).toList())
        assertEquals("mimo-test", fake.streamHeaders["api-key"])
        assertTrue(fake.streamBody.contains("\"model\":\"mimo-v2.6-pro\""))
        assertTrue(fake.streamBody.contains("\"max_completion_tokens\":64"))
        assertTrue(fake.streamBody.contains("\"stream\":true"))
    }
}
