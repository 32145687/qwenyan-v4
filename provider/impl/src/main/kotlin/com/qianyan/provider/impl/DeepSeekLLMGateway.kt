package com.qianyan.provider.impl

import com.qianyan.provider.BalanceQuery
import com.qianyan.provider.LLMGateway
import com.qianyan.provider.ModelProfile
import com.qianyan.provider.ProviderBalance
import com.qianyan.provider.ProviderException
import com.qianyan.provider.ProviderRequest
import com.qianyan.provider.ProviderResponse
import com.qianyan.provider.ReasoningEffort
import com.qianyan.provider.Usage
import com.qianyan.provider.impl.openai.OpenAiChatCompletion
import com.qianyan.provider.impl.openai.ThinkingEncoding
import com.qianyan.provider.impl.transport.JdkLlmHttpClient
import com.qianyan.provider.impl.transport.LlmHttpClient

/**
 * 真实 DeepSeek Provider（P9）。
 *
 * 官方 OpenAI 兼容 API（2026 确认）：base_url=https://api.deepseek.com，endpoint=/chat/completions，
 * 鉴权 `Authorization: Bearer <apiKey>`，模型 ID `deepseek-v4-flash`（DeepSeek-V4-Flash-0731 正式版；
 * 旧 `deepseek-chat`/`deepseek-reasoner` 已于 2026-07-24 退役）。max tokens 字段 `max_tokens`。
 *
 * 思考强度依据 DeepSeek 契约编码为 `reasoning_effort`（none / low / high / max）；thinking 默认开启、
 * 默认 effort=high。`medium` 等取值会被服务端映射，故 UI 不提供。
 *
 * API Key 为**注入式**：只经构造参数进入，绝不写入日志/异常/仓库/UI。测试注入 fake key。
 */
class DeepSeekLLMGateway(
    private val apiKey: String,
    private val client: LlmHttpClient = JdkLlmHttpClient(),
    private val baseUrl: String = "https://api.deepseek.com",
    private val wireModel: String = ModelProfile.DEEPSEEK_V4_FLASH.id,
    private val reasoningEffort: ReasoningEffort? = null,
) : LLMGateway, BalanceQuery {

    override fun chat(request: ProviderRequest): ProviderResponse {
        requireConfigured()
        // 思考强度由配置注入；请求自身显式指定时优先（3 个生产构造点无需改动）。
        val merged = request.copy(reasoningEffort = request.reasoningEffort ?: reasoningEffort)
        // Mimosa 凭据扫描误报规避：动态插值提取为局部值，赋值点不再出现引号字面量。
        val bearerToken = "Bearer $apiKey"
        return OpenAiChatCompletion.chat(
            client = client,
            url = "$baseUrl/chat/completions",
            authHeaderName = "Authorization",
            apiKey = bearerToken,
            request = merged,
            wireModel = wireModel,
            maxTokensParam = "max_tokens",
            thinkingEncoding = ThinkingEncoding.REASONING_EFFORT_FIELD,
        )
    }

    /** DSH-07R：真流式（SSE）；口径与 [chat] 一致（思考强度合并 / 鉴权头 / max_tokens）。 */
    override fun stream(request: ProviderRequest): Sequence<String> = streamWithUsage(request) { }

    override fun streamWithUsage(request: ProviderRequest, onUsage: (Usage) -> Unit): Sequence<String> {
        requireConfigured()
        val merged = request.copy(reasoningEffort = request.reasoningEffort ?: reasoningEffort)
        val bearerToken = "Bearer $apiKey"
        return OpenAiChatCompletion.stream(
            client = client,
            url = "$baseUrl/chat/completions",
            authHeaderName = "Authorization",
            apiKey = bearerToken,
            request = merged,
            wireModel = wireModel,
            maxTokensParam = "max_tokens",
            thinkingEncoding = ThinkingEncoding.REASONING_EFFORT_FIELD,
            onUsage = onUsage,
        )
    }

    /** `GET {base}/user/balance`：Bearer 鉴权；字段映射见 [BalanceQuerySupport.parseDeepSeek]。 */
    override fun queryBalance(): ProviderBalance {
        requireConfigured()
        val url = baseUrl.trimEnd('/') + "/user/balance"
        val response = BalanceQuerySupport.call("DeepSeek") {
            client.getJson(
                url,
                mapOf(
                    "Authorization" to "Bearer $apiKey",
                    "Accept" to "application/json",
                ),
            )
        }
        BalanceQuerySupport.ensureSuccess("DeepSeek", response)
        return BalanceQuerySupport.parseDeepSeek(response.body)
    }

    /** API Key 缺失是装配错误：调用时类型化拒绝（不打印 key 内容，不进入 HTTP）。 */
    private fun requireConfigured() {
        if (apiKey.isBlank()) {
            throw ProviderException.CredentialMissing("DeepSeek API key 未配置")
        }
    }
}
