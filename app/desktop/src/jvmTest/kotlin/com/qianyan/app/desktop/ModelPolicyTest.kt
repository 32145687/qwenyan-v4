package com.qianyan.app.desktop

import com.qianyan.app.desktop.adapter.ModelPolicyGateway
import com.qianyan.app.desktop.adapter.ModelRequestPolicy
import com.qianyan.app.desktop.adapter.reasoningMappingFor
import com.qianyan.provider.ChatMessage
import com.qianyan.provider.ChatRole
import com.qianyan.provider.FinishReason
import com.qianyan.provider.LLMGateway
import com.qianyan.provider.ModelProfile
import com.qianyan.provider.ProviderRequest
import com.qianyan.provider.ProviderResponse
import com.qianyan.provider.Usage
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** 模型级请求策略：最大输出 Token 与推理参数映射进入真实请求。 */
class ModelPolicyTest {

    private fun request(maxTokens: Int? = null) = ProviderRequest(
        model = ModelProfile("deepseek-v4-flash", "Flash"),
        messages = listOf(ChatMessage(ChatRole.USER, "你好")),
        maxTokens = maxTokens,
    )

    @Test
    fun `policy fills max tokens only when request has none`() {
        val policy = ModelRequestPolicy(maxTokens = 64000)
        assertEquals(64000, policy.apply(request()).maxTokens)
        assertEquals(999, policy.apply(request(maxTokens = 999)).maxTokens, "显式值优先")
    }

    @Test
    fun `mapping applies for current level only when manual config is on`() {
        val raw = """{"low":{"reasoning_effort":"low"},"high":{"reasoning_effort":"max"}}"""
        assertEquals(
            "max",
            reasoningMappingFor(raw, "high", listOf("low", "high"), smartConfig = false)["reasoning_effort"]
                ?.jsonPrimitive?.content,
        )
        assertTrue(reasoningMappingFor(raw, "high", listOf("low"), smartConfig = false).isEmpty(), "等级不在声明集合内不生效")
        assertTrue(reasoningMappingFor(raw, "high", listOf("high"), smartConfig = true).isEmpty(), "智能配置忽略手写映射")
        assertTrue(reasoningMappingFor("not-json", "high", listOf("high"), smartConfig = false).isEmpty(), "非法 JSON 不抛异常")
        assertTrue(reasoningMappingFor(raw, "max", listOf("low", "high"), smartConfig = false).isEmpty(), "未配置该等级不生效")
    }

    @Test
    fun `gateway applies policy before calling delegate`() {
        var captured: ProviderRequest? = null
        val delegate = object : LLMGateway {
            override fun chat(request: ProviderRequest): ProviderResponse {
                captured = request
                return ProviderResponse(
                    message = ChatMessage(ChatRole.ASSISTANT, "ok"),
                    usage = Usage(0, 0, 0),
                    finishReason = FinishReason.STOP,
                )
            }
        }
        val gateway = ModelPolicyGateway(delegate) {
            ModelRequestPolicy(
                maxTokens = 384000,
                extraBody = mapOf("reasoning_effort" to JsonPrimitive("high")),
            )
        }

        gateway.chat(request())

        val sent = assertNotNull(captured)
        assertEquals(384000, sent.maxTokens)
        assertEquals("high", sent.extraBody["reasoning_effort"]?.jsonPrimitive?.content)
    }
}
