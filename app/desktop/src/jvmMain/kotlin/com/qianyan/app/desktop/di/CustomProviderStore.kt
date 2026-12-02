package com.qianyan.app.desktop.di

import java.nio.file.Files
import java.nio.file.Path
import java.util.Properties
import java.util.UUID

/** 自定义供应商下的一个模型（模型 ID + 显示名 + 启用状态 + 能力元数据）。 */
data class CustomProviderModel(
    val modelId: String,
    val label: String,
    val enabled: Boolean = true,
    val smartConfig: Boolean = true,
    val contextWindow: String = "",
    val maxOutputTokens: String = "",
    val inputTypes: List<String> = listOf("文本"),
    val capabilities: List<String> = emptyList(),
    val reasoningLevels: List<String> = listOf("disabled", "low", "high", "max"),
    val reasoningMapping: String = "",
)

/**
 * 用户添加的 OpenAI 兼容供应商（不含 API Key；Key 在 credentials.properties 里按 `custom:<id>` 存）。
 */
data class CustomProvider(
    val id: String,
    val name: String,
    val baseUrl: String,
    val models: List<CustomProviderModel> = emptyList(),
)

/**
 * 自定义供应商清单（`<appDir>/custom-providers.properties`，与 provider-selection 同族配置）。
 *
 * Properties 结构：
 * ```
 * ids=id1|id2
 * p.id1.name=Kimi
 * p.id1.baseUrl=https://...
 * p.id1.count=2
 * p.id1.0.id=kimi-k2
 * p.id1.0.label=Kimi K2
 * p.id1.0.enabled=true
 * ```
 */
class CustomProviderStore(private val file: Path) {

    private val lock = Any()

    fun read(): List<CustomProvider> = synchronized(lock) { load() }

    fun find(id: String?): CustomProvider? =
        id?.takeIf { it.isNotBlank() }?.let { target -> read().firstOrNull { it.id == target } }

    fun add(name: String, baseUrl: String): CustomProvider? {
        val cleanName = name.trim().ifBlank { return null }
        val provider = CustomProvider(
            id = UUID.randomUUID().toString(),
            name = cleanName,
            baseUrl = baseUrl.trim(),
        )
        synchronized(lock) {
            store(load() + provider)
        }
        return provider
    }

    fun update(updated: CustomProvider): Boolean = synchronized(lock) {
        val list = load()
        val index = list.indexOfFirst { it.id == updated.id }
        if (index < 0) return false
        if (updated.name.isBlank()) return false
        val next = list.toMutableList().apply { this[index] = updated.copy(name = updated.name.trim(), baseUrl = updated.baseUrl.trim()) }
        store(next)
        true
    }

    fun remove(id: String): Boolean = synchronized(lock) {
        val list = load()
        if (list.none { it.id == id }) return false
        store(list.filterNot { it.id == id })
        true
    }

    fun addModel(providerId: String, model: CustomProviderModel): Boolean = mutateModels(providerId) { models ->
        if (models.any { it.modelId == model.modelId }) null else models + model
    }

    fun updateModel(providerId: String, originalId: String, model: CustomProviderModel): Boolean = mutateModels(providerId) { models ->
        val index = models.indexOfFirst { it.modelId == originalId }
        if (index < 0) null else models.toMutableList().apply { this[index] = model }
    }

    fun removeModel(providerId: String, modelId: String): Boolean = mutateModels(providerId) { models ->
        models.filterNot { it.modelId == modelId }
    }

    fun setModelEnabled(providerId: String, modelId: String, enabled: Boolean): Boolean = mutateModels(providerId) { models ->
        val index = models.indexOfFirst { it.modelId == modelId }
        if (index < 0) null else models.toMutableList().apply { this[index] = this[index].copy(enabled = enabled) }
    }

    private fun mutateModels(
        providerId: String,
        transform: (List<CustomProviderModel>) -> List<CustomProviderModel>?,
    ): Boolean = synchronized(lock) {
        val list = load()
        val index = list.indexOfFirst { it.id == providerId }
        if (index < 0) return false
        val updatedModels = transform(list[index].models) ?: return false
        val next = list.toMutableList().apply { this[index] = this[index].copy(models = updatedModels) }
        store(next)
        true
    }

    private fun load(): List<CustomProvider> = runCatching {
        val p = Properties()
        if (Files.exists(file)) file.toFile().inputStream().use { p.load(it) }
        val ids = (p.getProperty("ids") ?: "").split("|").filter { it.isNotBlank() }
        ids.mapNotNull { id ->
            val name = p.getProperty("p.$id.name")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val count = p.getProperty("p.$id.count")?.toIntOrNull() ?: 0
            val models = (0 until count).mapNotNull { index ->
                val modelId = p.getProperty("p.$id.$index.id")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                CustomProviderModel(
                    modelId = modelId,
                    label = p.getProperty("p.$id.$index.label")?.takeIf { it.isNotBlank() } ?: modelId,
                    enabled = p.getProperty("p.$id.$index.enabled")?.toBooleanStrictOrNull() ?: true,
                    smartConfig = p.getProperty("p.$id.$index.smart")?.toBooleanStrictOrNull() ?: true,
                    contextWindow = p.getProperty("p.$id.$index.context").orEmpty(),
                    maxOutputTokens = p.getProperty("p.$id.$index.maxOut").orEmpty(),
                    inputTypes = splitList(p.getProperty("p.$id.$index.inputs")).ifEmpty { listOf("文本") },
                    capabilities = splitList(p.getProperty("p.$id.$index.caps")),
                    reasoningLevels = splitList(p.getProperty("p.$id.$index.levels"))
                        .ifEmpty { listOf("disabled", "low", "high", "max") },
                    reasoningMapping = p.getProperty("p.$id.$index.mapping").orEmpty(),
                )
            }
            CustomProvider(
                id = id,
                name = name,
                baseUrl = p.getProperty("p.$id.baseUrl") ?: "",
                models = models,
            )
        }
    }.getOrDefault(emptyList())

    private fun store(providers: List<CustomProvider>) {        val p = Properties().apply {
            setProperty("ids", providers.joinToString("|") { it.id })
            providers.forEach { provider ->
                setProperty("p.${provider.id}.name", provider.name)
                setProperty("p.${provider.id}.baseUrl", provider.baseUrl)
                setProperty("p.${provider.id}.count", provider.models.size.toString())
                provider.models.forEachIndexed { index, model ->
                    setProperty("p.${provider.id}.$index.id", model.modelId)
                    setProperty("p.${provider.id}.$index.label", model.label)
                    setProperty("p.${provider.id}.$index.enabled", model.enabled.toString())
                    setProperty("p.${provider.id}.$index.smart", model.smartConfig.toString())
                    setProperty("p.${provider.id}.$index.context", model.contextWindow)
                    setProperty("p.${provider.id}.$index.maxOut", model.maxOutputTokens)
                    setProperty("p.${provider.id}.$index.inputs", model.inputTypes.joinToString(","))
                    setProperty("p.${provider.id}.$index.caps", model.capabilities.joinToString(","))
                    setProperty("p.${provider.id}.$index.levels", model.reasoningLevels.joinToString(","))
                    setProperty("p.${provider.id}.$index.mapping", model.reasoningMapping)
                }
            }
        }
        file.toFile().outputStream().use { p.store(it, "Qianyan Desktop custom providers (no API keys)") }
    }
}

private fun splitList(raw: String?): List<String> =
    raw.orEmpty().split(",").map { it.trim() }.filter { it.isNotEmpty() }.distinct()
