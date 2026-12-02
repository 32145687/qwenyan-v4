package com.qianyan.app.desktop.adapter

import com.qianyan.provider.LLMGateway
import com.qianyan.provider.ProviderAssembler
import com.qianyan.provider.ProviderConfiguration
import com.qianyan.provider.ProviderRequest
import com.qianyan.provider.Usage
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/**
 * 模型级请求策略：最大输出 Token + 推理参数映射。
 *
 * 与 Provider 无关，作用于所有真实调用；只补默认值，不覆盖调用方显式设置的 maxTokens。
 */
data class ModelRequestPolicy(
    val maxTokens: Int? = null,
    val extraBody: Map<String, JsonElement> = emptyMap(),
) {
    fun apply(request: ProviderRequest): ProviderRequest {
        val withMax = if (request.maxTokens == null && maxTokens != null && maxTokens > 0) {
            request.copy(maxTokens = maxTokens)
        } else {
            request
        }
        return if (extraBody.isEmpty()) withMax else withMax.copy(extraBody = withMax.extraBody + extraBody)
    }
}

/** 在装配后的网关外层应用 [ModelRequestPolicy]（策略实时读取，配置改动下一次请求即生效）。 */
class ModelPolicyGateway(
    private val delegate: LLMGateway,
    private val policy: () -> ModelRequestPolicy,
) : LLMGateway {

    override fun chat(request: ProviderRequest) = delegate.chat(policy().apply(request))

    override fun stream(request: ProviderRequest) = delegate.stream(policy().apply(request))

    override fun streamWithUsage(request: ProviderRequest, onUsage: (Usage) -> Unit) =
        delegate.streamWithUsage(policy().apply(request), onUsage)
}

/** 包装装配器：每个被组装的网关都带上模型级策略。 */
class ModelPolicyAssembler(
    private val delegate: ProviderAssembler,
    private val policy: () -> ModelRequestPolicy,
) : ProviderAssembler {

    override fun assemble(config: ProviderConfiguration): LLMGateway =
        ModelPolicyGateway(delegate.assemble(config), policy)

    override fun validate(config: ProviderConfiguration): List<String> = delegate.validate(config)
}

/**
 * 解析推理参数映射：`{"high":{"reasoning_effort":"max"}, ...}`。
 *
 * 规则：
 *  - 智能配置开启 ⇒ 使用供应商默认编码，忽略手写映射；
 *  - 当前等级必须在模型声明的等级集合里；
 *  - 只用当前等级对应的对象，非法 JSON / 非对象条目一律不生效（不抛异常）。
 */
internal fun reasoningMappingFor(
    raw: String?,
    level: String,
    allowedLevels: List<String>,
    smartConfig: Boolean,
): Map<String, JsonElement> {
    if (smartConfig) return emptyMap()
    if (raw.isNullOrBlank()) return emptyMap()
    if (allowedLevels.isNotEmpty() && level !in allowedLevels) return emptyMap()
    val root = runCatching { Json.parseToJsonElement(raw) as? JsonObject }.getOrNull() ?: return emptyMap()
    val entry = root[level] as? JsonObject ?: return emptyMap()
    return entry.mapValues { it.value }
}
