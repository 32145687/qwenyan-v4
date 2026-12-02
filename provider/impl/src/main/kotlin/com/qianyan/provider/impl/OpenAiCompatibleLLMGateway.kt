package com.qianyan.provider.impl

import com.qianyan.provider.LLMGateway
import com.qianyan.provider.ProviderException
import com.qianyan.provider.ProviderRequest
import com.qianyan.provider.ProviderResponse
import com.qianyan.provider.Usage
import com.qianyan.provider.impl.openai.OpenAiChatCompletion
import com.qianyan.provider.impl.openai.ThinkingEncoding
import com.qianyan.provider.impl.transport.JdkLlmHttpClient
import com.qianyan.provider.impl.transport.LlmHttpClient

/**
 * 用户添加的 OpenAI 兼容供应商（自定义 Base URL / Key / 模型）。
 *
 * 只发送最小 OpenAI Chat Completions 字段：不携带任何厂商私有的思考参数
 * （[ThinkingEncoding.NONE]），避免未知字段被服务端拒绝。鉴权 `Authorization: Bearer`。
 */
class OpenAiCompatibleLLMGateway(
    private val apiKey: String,
    private val client: LlmHttpClient = JdkLlmHttpClient(),
    private val baseUrl: String,
    private val wireModel: String,
) : LLMGateway {

    override fun chat(request: ProviderRequest): ProviderResponse {
        requireConfigured()
        return OpenAiChatCompletion.chat(
            client = client,
            url = endpoint(),
            authHeaderName = "Authorization",
            apiKey = "Bearer $apiKey",
            request = request,
            wireModel = wireModel,
            maxTokensParam = "max_tokens",
            thinkingEncoding = ThinkingEncoding.NONE,
        )
    }

    override fun stream(request: ProviderRequest): Sequence<String> = streamWithUsage(request) { }

    override fun streamWithUsage(request: ProviderRequest, onUsage: (Usage) -> Unit): Sequence<String> {
        requireConfigured()
        return OpenAiChatCompletion.stream(
            client = client,
            url = endpoint(),
            authHeaderName = "Authorization",
            apiKey = "Bearer $apiKey",
            request = request,
            wireModel = wireModel,
            maxTokensParam = "max_tokens",
            thinkingEncoding = ThinkingEncoding.NONE,
            onUsage = onUsage,
        )
    }

    private fun endpoint(): String = baseUrl.trimEnd('/') + "/chat/completions"

    private fun requireConfigured() {
        if (apiKey.isBlank()) throw ProviderException.CredentialMissing("自定义供应商 API Key 未配置")
        if (baseUrl.isBlank()) throw ProviderException.CredentialMissing("自定义供应商 Base URL 未配置")
        if (wireModel.isBlank()) throw ProviderException.CredentialMissing("自定义供应商未选择模型")
    }
}
