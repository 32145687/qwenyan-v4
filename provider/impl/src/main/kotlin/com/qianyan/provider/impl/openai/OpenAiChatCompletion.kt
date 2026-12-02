package com.qianyan.provider.impl.openai

import com.qianyan.provider.ChatMessage
import com.qianyan.provider.ChatRole
import com.qianyan.provider.FinishReason
import com.qianyan.provider.ProviderException
import com.qianyan.provider.ProviderRequest
import com.qianyan.provider.ProviderResponse
import com.qianyan.provider.ReasoningEffort
import com.qianyan.provider.Usage
import com.qianyan.provider.impl.transport.HttpResponse
import com.qianyan.provider.impl.transport.LlmHttpClient
import com.qianyan.provider.impl.transport.SseParser
import java.io.IOException
import java.net.http.HttpTimeoutException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * DeepSeek / MiMo 共用的 OpenAI 兼容 Chat Completions 客户端（P9，仅 provider:impl 内部）。
 *
 * 职责：
 *  - 把 [ProviderRequest] 构造为 OpenAI 格式 JSON 请求（model/messages/temperature/max_tokens/stream）；
 *  - 调用 [LlmHttpClient] 传输，IO/超时/中断统一映射为 [ProviderException]；
 *  - 非 2xx 按 HTTP 状态码 + 结构化 error.code 映射（429→RateLimit、5xx/4xx→ProviderUnavailable、
 *    context_length_exceeded→TokenLimit）；
 *  - 2xx 解析为标准 chat.completion JSON → [ProviderResponse]（缺必要字段 → InvalidResponse）。
 *
 * 错误分类只使用结构化字段（状态码 / error.code），禁止对自由文本 message 做子串匹配。
 */
internal object OpenAiChatCompletion {

    private val Json = Json { ignoreUnknownKeys = true }

    /**
     * 执行一次补全。wireModel 为 provider 侧实际模型 ID；maxTokensParam 为各 API 的 max tokens 字段名；
     * thinkingEncoding 为思考强度在 wire 上的编码形态（DeepSeek `reasoning_effort` / MiMo `thinking.type`）。
     */
    fun chat(
        client: LlmHttpClient,
        url: String,
        authHeaderName: String,
        apiKey: String,
        request: ProviderRequest,
        wireModel: String,
        maxTokensParam: String,
        thinkingEncoding: ThinkingEncoding,
    ): ProviderResponse {
        val body = buildBody(request, wireModel, maxTokensParam, thinkingEncoding, stream = false)

        val response = try {
            client.postJson(url, mapOf(authHeaderName to apiKey), body.toString())
        } catch (e: HttpTimeoutException) {
            throw ProviderException.Timeout("${request.model.label} 请求超时", e)
        } catch (e: IOException) {
            throw ProviderException.ProviderUnavailable("${request.model.label} 传输错误: ${e.message}", e)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw ProviderException.ProviderUnavailable("${request.model.label} 请求被中断", e)
        }

        if (response.statusCode !in 200..299) throw mapHttpError(request, response)
        return parseResponse(request, response.body)
    }

    /**
     * DSH-07R · 真流式补全：`stream:true` + SSE 逐行解析，逐增量返回
     * `choices[0].delta.content`（空值跳过）；末块若含 `usage` 则回调 [onUsage] 一次。
     *
     * 请求体与非流式共享 [buildBody]（唯一差异：stream 开关 + `stream_options.include_usage`）。
     * 传输/状态码错误映射与 [chat] 一致；已产出的增量不回滚（调用方保留已收内容）。
     */
    fun stream(
        client: LlmHttpClient,
        url: String,
        authHeaderName: String,
        apiKey: String,
        request: ProviderRequest,
        wireModel: String,
        maxTokensParam: String,
        thinkingEncoding: ThinkingEncoding,
        onUsage: (Usage) -> Unit,
    ): Sequence<String> {
        val body = buildBody(request, wireModel, maxTokensParam, thinkingEncoding, stream = true)
        return sequence {
            val response = try {
                client.postJsonStream(url, mapOf(authHeaderName to apiKey), body.toString())
            } catch (e: HttpTimeoutException) {
                throw ProviderException.Timeout("${request.model.label} 请求超时", e)
            } catch (e: IOException) {
                throw ProviderException.ProviderUnavailable("${request.model.label} 传输错误: ${e.message}", e)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                throw ProviderException.ProviderUnavailable("${request.model.label} 请求被中断", e)
            }
            if (response.statusCode !in 200..299) {
                throw mapHttpError(request, HttpResponse(response.statusCode, response.errorBody ?: ""))
            }

            val parser = SseParser()
            val payloads = sequence {
                for (line in response.lines) {
                    yieldAll(parser.feed(line + "\n"))
                }
                yieldAll(parser.finish())
            }
            for (payload in payloads) {
                val chunk = parseStreamChunk(request, payload)
                chunk.usage?.let(onUsage)
                chunk.content?.let { yield(it) }
            }
        }
    }

    /** 流式请求体：与非流式共享字段；差异仅 stream 开关与末块 usage 请求。 */
    private fun buildBody(
        request: ProviderRequest,
        wireModel: String,
        maxTokensParam: String,
        thinkingEncoding: ThinkingEncoding,
        stream: Boolean,
    ): JsonObject = buildJsonObject {
        put("model", wireModel)
        putJsonArray("messages") {
            request.messages.forEach { m ->
                addJsonObject {
                    put("role", m.role.wireValue())
                    put("content", m.content)
                }
            }
        }
        request.temperature?.let { put("temperature", it) }
        request.maxTokens?.let { put(maxTokensParam, it) }
        request.reasoningEffort?.let { effort ->
            when (thinkingEncoding) {
                ThinkingEncoding.NONE -> Unit

                ThinkingEncoding.REASONING_EFFORT_FIELD ->
                    put("reasoning_effort", effort.name.lowercase())

                ThinkingEncoding.THINKING_TYPE_FIELD ->
                    putJsonObject("thinking") {
                        put("type", if (effort == ReasoningEffort.NONE) "disabled" else "enabled")
                    }
            }
        }
        request.extraBody.forEach { (key, value) ->
            put(key, value)
        }
        put("stream", stream)
        if (stream) {
            // OpenAI 兼容：末块（choices 为空）携带 usage；厂商不支持时忽略该字段。
            putJsonObject("stream_options") { put("include_usage", true) }
        }
    }

    /** 一条 SSE data 负载 → 增量内容 / usage（两者均可缺省）。 */
    private data class StreamChunk(val content: String?, val usage: Usage?)

    private fun parseStreamChunk(request: ProviderRequest, payload: String): StreamChunk {
        val root = try {
            Json.parseToJsonElement(payload) as? JsonObject
        } catch (e: Exception) {
            throw ProviderException.InvalidResponse("${request.model.label} 流式返回非法 JSON", e)
        } ?: throw ProviderException.InvalidResponse("${request.model.label} 流式负载不是 JSON 对象")

        val usage = (root["usage"] as? JsonObject)?.let { u ->
            Usage(
                promptTokens = u["prompt_tokens"]?.jsonPrimitive?.intOrNull ?: 0,
                completionTokens = u["completion_tokens"]?.jsonPrimitive?.intOrNull ?: 0,
                totalTokens = u["total_tokens"]?.jsonPrimitive?.intOrNull ?: 0,
                promptCacheHitTokens = u["prompt_cache_hit_tokens"]?.jsonPrimitive?.intOrNull ?: 0,
            )
        }
        val choice = (root["choices"] as? JsonArray)?.firstOrNull() as? JsonObject
        val delta = choice?.get("delta") as? JsonObject
        val content = (delta?.get("content") as? JsonPrimitive)?.contentOrNull
        return StreamChunk(content = content?.takeIf { it.isNotEmpty() }, usage = usage)
    }

    /** HTTP 错误映射：结构化状态码 + error.code，不用 message 子串。 */
    private fun mapHttpError(request: ProviderRequest, response: HttpResponse): ProviderException {
        val errCode = errorCode(response.body)
        if (errCode == "context_length_exceeded" || errCode == "max_tokens_exceeded") {
            return ProviderException.TokenLimit("${request.model.label} token 超限: code=$errCode")
        }
        val detail = "${request.model.label} HTTP ${response.statusCode}: ${truncate(response.body)}"
        return when (response.statusCode) {
            429 -> ProviderException.RateLimit(detail)
            401, 403 -> ProviderException.AuthenticationFailed(detail)
            in 500..599 -> ProviderException.ProviderUnavailable(detail)
            else -> ProviderException.ProviderUnavailable(detail)
        }
    }

    /** 2xx 响应解析：缺必要字段（choices/message）→ InvalidResponse；usage 缺失时以 0 兜底。 */
    private fun parseResponse(request: ProviderRequest, body: String): ProviderResponse {
        val root = try {
            Json.parseToJsonElement(body) as? JsonObject
        } catch (e: Exception) {
            throw ProviderException.InvalidResponse("${request.model.label} 返回非法 JSON", e)
        } ?: throw ProviderException.InvalidResponse("${request.model.label} 响应不是 JSON 对象")

        val choices = root["choices"] as? JsonArray
            ?: throw ProviderException.InvalidResponse("${request.model.label} 响应缺少 choices 字段")
        if (choices.isEmpty()) throw ProviderException.InvalidResponse("${request.model.label} 响应 choices 为空")
        val choice = choices[0] as? JsonObject
            ?: throw ProviderException.InvalidResponse("${request.model.label} choice 条目非法")
        val messageObj = choice["message"] as? JsonObject
            ?: throw ProviderException.InvalidResponse("${request.model.label} choice 缺少 message 字段")

        val content = (messageObj["content"] as? JsonPrimitive)?.contentOrNull ?: ""
        val finish = (choice["finish_reason"] as? JsonPrimitive)?.contentOrNull
        val usage = (root["usage"] as? JsonObject).let { u ->
            Usage(
                promptTokens = u?.get("prompt_tokens")?.jsonPrimitive?.intOrNull ?: 0,
                completionTokens = u?.get("completion_tokens")?.jsonPrimitive?.intOrNull ?: 0,
                totalTokens = u?.get("total_tokens")?.jsonPrimitive?.intOrNull ?: 0,
                promptCacheHitTokens = u?.get("prompt_cache_hit_tokens")?.jsonPrimitive?.intOrNull ?: 0,
            )
        }
        return ProviderResponse(
            message = ChatMessage(ChatRole.ASSISTANT, content),
            usage = usage,
            finishReason = when (finish) {
                "length" -> FinishReason.LENGTH
                "content_filter" -> FinishReason.CONTENT_FILTER
                else -> FinishReason.STOP
            },
        )
    }

    /** 从错误响应体提取结构化 error.code（OpenAI 兼容），失败返回 null。 */
    private fun errorCode(body: String): String? = try {
        val root = Json.parseToJsonElement(body) as? JsonObject
        val error = root?.get("error") as? JsonObject
        val code = error?.get("code") as? JsonPrimitive
        code?.contentOrNull
    } catch (e: Exception) {
        null
    }

    private fun truncate(body: String): String =
        if (body.length <= 200) body else body.take(200) + "..."
}

/** 思考强度在 wire 上的编码形态（各厂商契约不同，只能由网关选择）。 */
internal enum class ThinkingEncoding {
    /** 通用 OpenAI 兼容供应商：不发送任何思考字段（未知字段可能被服务端拒绝）。 */
    NONE,

    /** DeepSeek：`"reasoning_effort": "none" | "low" | "high" | "max"`。 */
    REASONING_EFFORT_FIELD,

    /** MiMo：`"thinking": {"type": "enabled" | "disabled"}`（开关，不是档位）。 */
    THINKING_TYPE_FIELD,
}

private fun ChatRole.wireValue(): String = when (this) {
    ChatRole.SYSTEM -> "system"
    ChatRole.USER -> "user"
    ChatRole.ASSISTANT -> "assistant"
}
