package com.qianyan.app.desktop.di

import com.qianyan.application.di.ApplicationContainer
import com.qianyan.app.desktop.adapter.DesktopProviderAssembler
import com.qianyan.app.desktop.adapter.FileProviderCredentialStore
import com.qianyan.app.desktop.adapter.ModelPolicyAssembler
import com.qianyan.app.desktop.adapter.ModelRequestPolicy
import com.qianyan.app.desktop.adapter.reasoningMappingFor
import com.qianyan.provider.ProviderAssembler
import com.qianyan.provider.BalanceQuery
import com.qianyan.provider.ChatMessage
import com.qianyan.provider.ChatRole
import com.qianyan.provider.ProviderConfiguration
import com.qianyan.provider.ProviderRequest
import com.qianyan.provider.ProviderType
import com.qianyan.provider.ReasoningEffort
import com.qianyan.provider.RetryConfig
import com.qianyan.provider.UsageSink
import com.qianyan.provider.impl.DefaultProviderAssembler
import com.qianyan.provider.impl.RetryingAssembler
import com.qianyan.provider.impl.UsageRecordingAssembler
import com.qianyan.provider.impl.transport.JdkLlmHttpClient
import com.qianyan.provider.impl.transport.LlmHttpClient
import com.qianyan.storage.db.QianyanDbFactory
import com.qianyan.storage.db.QianyanDbHandle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.util.Properties

/**
 * PC 桌面装配根（Desktop Adapter；P12.5 Android 装配链的桌面镜像）。
 *
 * 装配链（P20-PC1 收口）：
 * ```
 * DesktopGraph
 *   → QianyanDbFactory.open("jdbc:sqlite:%APPDATA%/Qianyan/qianyan.db")   // SQLite JDBC
 *   → DatabaseInitializer（schema v1 → v17，含 ReadingProgress）
 *   → FileProviderCredentialStore（PC 凭证，明文落盘）
 *   → DesktopProviderAssembler(DefaultProviderAssembler)
 *   → ApplicationContainer.fromDriver(driver, assembler, configuration)   // 与 Android 同一契约
 * ```
 *
 * 约束：只通过 [ApplicationContainer] 暴露的 UseCase 访问能力；不实现业务逻辑，不改共享核心。
 * Provider 切换会整体重建容器（数据在同一个 SQLite 文件中，不丢）。
 */
class DesktopGraph @JvmOverloads private constructor(
    val appDir: Path,
    val credentialStore: FileProviderCredentialStore,
    private val httpClient: LlmHttpClient = JdkLlmHttpClient(),
) {
    /** 当前生效容器（Provider 切换时整体重建；数据在同一个 SQLite 文件中，不丢）。 */
    @Volatile
    var container: ApplicationContainer
        private set

    private var currentHandle: QianyanDbHandle? = null

    private val selectionFile: Path = appDir.resolve("provider-selection.properties")
    private val uiPreferences = DesktopUiPreferences(appDir.resolve("ui-preferences.properties"))

    /** 自定义模型清单（与 provider-selection 同族配置，不进 SQLite）。 */
    val modelCatalog = CustomModelCatalog(appDir.resolve("models.properties"))

    /** 用户添加的供应商（名称 / Base URL / 模型；API Key 仍在 credentials.properties）。 */
    val customProviderStore = CustomProviderStore(appDir.resolve("custom-providers.properties"))

    private val _customProvidersRevision = MutableStateFlow(0)

    /** 自定义供应商清单变更版本：UI 收集它以在增删改后刷新。 */
    val customProvidersRevision = _customProvidersRevision.asStateFlow()

    private val _customProviderId = MutableStateFlow<String?>(null)

    /** 当前生效的自定义供应商 id（仅 provider == CUSTOM 时有意义）。 */
    val customProviderId = _customProviderId.asStateFlow()

    private val _providerDisplayName = MutableStateFlow("")

    /** 用户可见的当前 Provider 名称：自定义供应商显示用户填写的名称。 */
    val providerDisplayName = _providerDisplayName.asStateFlow()

    /** 本地用量账本（旁路统计；`<appDir>/usage.json`，不进 SQLite）。 */
    val usageLedger = UsageLedger(appDir.resolve("usage.json"))

    private val _customModelsRevision = MutableStateFlow(0)

    /** 清单变更版本：UI 收集它以在增删改后刷新。 */
    val customModelsRevision = _customModelsRevision.asStateFlow()

    private val _provider = MutableStateFlow(readSelection())
    val provider = _provider.asStateFlow()

    /** 当前模型配置（可被用户覆盖；null = 用 Provider 默认模型）。 */
    private val _modelId = MutableStateFlow<String?>(null)
    private val _baseUrl = MutableStateFlow<String?>(null)

    /** 当前思考强度（读取失败回落 HIGH；null 仅表示请求不带参数，桌面配置始终有值）。 */
    private val _reasoningEffort = MutableStateFlow(readEffort())
    val effectiveReasoningEffort = _reasoningEffort.asStateFlow()

    fun reasoningEffort(): ReasoningEffort = _reasoningEffort.value

    /** 当前生效的模型 id（用户设置优先，否则该 Provider 的默认模型）。 */
    fun modelId(): String = _modelId.value ?: defaultModelId(_provider.value)

    /** Compose 可观察的当前生效模型 id；Provider / 模型配置变化时更新。 */
    private val _effectiveModel = MutableStateFlow("")
    val effectiveModel = _effectiveModel.asStateFlow()

    private fun refreshEffectiveModel() {
        _effectiveModel.value = modelId()
    }

    /** 当前选中/正在切换的自定义供应商（按 [_customProviderId] 查找；切换装配期间也有效）。 */
    fun activeCustomProvider(): CustomProvider? = customProviderStore.find(_customProviderId.value)

    /** 自定义供应商凭证在 credentials.properties 中的键（与内置 Provider 的枚举名隔离）。 */
    private fun customCredentialKey(id: String): String = com.qianyan.provider.customProviderCredentialKey(id)

    private fun refreshProviderName() {
        _providerDisplayName.value = when (_provider.value) {
            ProviderType.MOCK -> "离线示意"
            ProviderType.DEEPSEEK -> "DeepSeek"
            ProviderType.MIMO -> "MiMo"
            ProviderType.CUSTOM -> customProviderStore.find(_customProviderId.value)?.name ?: "自定义供应商"
        }
    }

    /** 当前生效的端点（空 = 用 Provider 官方默认 endpoint）。 */
    fun baseUrl(): String =
        if (_provider.value == ProviderType.CUSTOM) activeCustomProvider()?.baseUrl ?: ""
        else _baseUrl.value ?: ""

    /** Provider 切换失败等信息（UI 顶部提示条消费）。 */
    val providerMessage = MutableStateFlow<String?>(null)

    private lateinit var assembler: ProviderAssembler
    private lateinit var configuration: ProviderConfiguration

    /** O-97：最近一次实际用于装配容器的配置（只读测试接缝，不参与业务判断）。 */
    internal var lastBuiltConfiguration: ProviderConfiguration? = null
        private set

    init {
        assembler = DesktopProviderAssembler(DefaultProviderAssembler(credentialStore, httpClient))
        val stored = readStored()
        _customProviderId.value = stored["custom"]?.takeIf { customProviderStore.find(it) != null }
        if (_provider.value == ProviderType.CUSTOM && _customProviderId.value == null) {
            _provider.value = ProviderType.MOCK
        }
        // 空串 = 未设置（null 语义 = 用该 Provider 的默认模型 / 官方默认 endpoint），不能赋成 ""。
        _modelId.value = stored["model"]?.takeIf { it.isNotBlank() }
        _baseUrl.value = stored["baseUrl"]?.takeIf { it.isNotBlank() }
        _reasoningEffort.value = parseEffort(stored["effort"])
        configuration = buildConfiguration(_provider.value)
        container = build(_provider.value)
        refreshEffectiveModel()
        refreshProviderName()
    }

    /** 按 Provider + 用户模型/端点设置构造配置（Key 不经此对象）。 */
    private fun buildConfiguration(type: ProviderType): ProviderConfiguration {        val custom = if (type == ProviderType.CUSTOM) activeCustomProvider() else null
        val defaultModel = custom?.models?.firstOrNull { it.enabled }?.modelId ?: defaultModelId(type)
        val model = (_modelId.value ?: defaultModel).takeIf { it.isNotBlank() }
        val url = if (custom != null) {
            custom.baseUrl.trim().takeIf { it.isNotBlank() }
        } else {
            _baseUrl.value?.trim()?.takeIf { it.isNotBlank() }
        }
        return ProviderConfiguration(
            provider = type,
            model = model?.let { com.qianyan.provider.ModelProfile(id = it, label = it) },
            baseUrl = url,
            // 离线示意 / 自定义供应商不携带思考参数；内置真实 Provider 用用户选择（默认 high）。
            reasoningEffort = if (type == ProviderType.MOCK || type == ProviderType.CUSTOM) null else _reasoningEffort.value,
            customProviderId = if (type == ProviderType.CUSTOM) _customProviderId.value else null,
        )
    }

    /** 当前模型的能力元数据（最大输出 / 推理等级 / 映射 / 智能配置）。 */
    private data class ModelMeta(
        val smart: Boolean,
        val maxOutput: String,
        val levels: List<String>,
        val mapping: String,
    )

    private fun modelMeta(type: ProviderType, modelId: String): ModelMeta? =
        if (type == ProviderType.CUSTOM) {
            customProviderStore.find(_customProviderId.value)
                ?.models?.firstOrNull { it.modelId == modelId }
                ?.let { ModelMeta(it.smartConfig, it.maxOutputTokens, it.reasoningLevels, it.reasoningMapping) }
        } else {
            modelCatalog.read().firstOrNull { it.provider == type && it.modelId == modelId }
                ?.let { ModelMeta(it.smartConfig, it.maxOutputTokens, it.reasoningLevels, it.reasoningMapping) }
        }

    /** 模型级请求策略：最大输出 Token + 当前推理等级对应的额外字段。 */
    private fun requestPolicy(): ModelRequestPolicy {
        val type = _provider.value
        val activeModel = _modelId.value ?: defaultModelId(type)
        val meta = modelMeta(type, activeModel)
        val level = when (_reasoningEffort.value) {
            ReasoningEffort.NONE -> "disabled"
            ReasoningEffort.LOW -> "low"
            ReasoningEffort.HIGH -> "high"
            ReasoningEffort.MAX -> "max"
        }
        return ModelRequestPolicy(
            maxTokens = meta?.maxOutput?.trim()?.toIntOrNull(),
            extraBody = reasoningMappingFor(
                raw = meta?.mapping,
                level = level,
                allowedLevels = meta?.levels.orEmpty(),
                smartConfig = meta?.smart ?: true,
            ),
        )
    }

    private fun build(type: ProviderType): ApplicationContainer {
        // O-97：装配使用字段 configuration；saveProviderConfig 必须先更新该字段再调用 build，
        // 否则新容器仍按旧 Provider/模型装配（真机表现为请求继续走旧 Provider）。
        lastBuiltConfiguration = configuration
        val dbPath = appDir.resolve("qianyan.db")
        val url = "jdbc:sqlite:${dbPath.toAbsolutePath().normalize()}"
        val handle = QianyanDbFactory.open(url)
        currentHandle?.driver?.close()
        currentHandle = handle
        // 记账装饰器包在装配口内侧：所有 chat 成功路径同一处记录，失败路径不记（A-14）。
        // L-2：重试在最外层、记账在内层 —— 失败尝试不记账，最终成功只记一次（chat 无持久化副作用）。
        val recording = UsageRecordingAssembler(
            delegate = assembler,
            sink = UsageSink { provider, modelId, usage -> usageLedger.record(provider, modelId, usage) },
            modelId = configuration.model?.id ?: modelId(),
        )
        val retrying = RetryingAssembler(delegate = recording, retry = RetryConfig())
        // 模型级策略：最大输出 Token + 推理参数映射（实时读取，保存表单后下一次请求即生效）。
        val policyAssembler = ModelPolicyAssembler(delegate = retrying, policy = { requestPolicy() })
        val container = ApplicationContainer.fromDriver(handle.driver, policyAssembler, configuration)
        // BASE-MCP-CLI：读取 mcp-servers.properties（缺省文件不存在 = 空配置 = 零行为变化），
        // 构造后注入（守卫测试钉死单一装配口字面量）；容器侧懒启动子进程（首次访问 mcpTools 才连）。
        container.mcpServers = com.qianyan.app.desktop.mcp.McpServersConfigLoader.load(appDir)
        // BASE-CMP-1：长会话压缩开关（默认关 = 压缩层停用，既有行为逐字不变）；设置页即时切换。
        container.conversationCompactor.enabled = readConversationCompaction()
        return container
    }

    /** BASE-CMP-1 · 读取长会话压缩开关（缺键 = false）。 */
    fun readConversationCompaction(): Boolean = uiPreferences.readConversationCompaction()

    /** BASE-CMP-1 · 写入长会话压缩开关（唯一写入口；落盘失败不影响即时生效）。 */
    fun writeConversationCompaction(value: Boolean): Boolean = uiPreferences.writeConversationCompaction(value)

    /**
     * 余额查询接缝：MOCK 与未配置 Key 的 Provider 返回 null（不构造请求、不触网）。
     *
     * 返回的是按当前配置新装配的网关；调用方负责把网络阻塞放到后台线程。
     */
    fun balanceQuery(type: ProviderType): BalanceQuery? {
        if (type == ProviderType.MOCK || type == ProviderType.CUSTOM || !isConfigured(type)) return null
        return runCatching { assembler.assemble(buildConfiguration(type)) as? BalanceQuery }.getOrNull()
    }

    private fun readStored(): Map<String, String> = runCatching {
        val p = Properties()
        if (selectionFile.toFile().exists()) selectionFile.toFile().inputStream().use { p.load(it) }
        mapOf(
            "selected" to (p.getProperty("selected") ?: ProviderType.MOCK.name),
            "model" to (p.getProperty("model") ?: ""),
            "baseUrl" to (p.getProperty("baseUrl") ?: ""),
            "effort" to (p.getProperty("effort") ?: ""),
            "custom" to (p.getProperty("custom") ?: ""),
        )
    }.getOrDefault(mapOf("selected" to ProviderType.MOCK.name, "model" to "", "baseUrl" to "", "effort" to "", "custom" to ""))

    private fun parseEffort(raw: String?): ReasoningEffort =
        raw?.takeIf { it.isNotBlank() }
            ?.let { name -> ReasoningEffort.entries.firstOrNull { it.name == name } }
            ?: ReasoningEffort.HIGH

    private fun readEffort(): ReasoningEffort = parseEffort(readStored()["effort"])

    private fun readSelection(): ProviderType =
        runCatching { ProviderType.valueOf(readStored()["selected"] ?: ProviderType.MOCK.name) }
            .getOrDefault(ProviderType.MOCK)

    private fun persist(type: ProviderType) {
        val p = Properties().apply {
            setProperty("selected", type.name)
            _modelId.value?.takeIf { it.isNotBlank() }?.let { setProperty("model", it) }
            _baseUrl.value?.takeIf { it.isNotBlank() }?.let { setProperty("baseUrl", it) }
            _customProviderId.value?.takeIf { it.isNotBlank() }?.let { setProperty("custom", it) }
            setProperty("effort", _reasoningEffort.value.name)
        }
        selectionFile.toFile().outputStream().use { p.store(it, "Qianyan Desktop provider selection") }
    }

    /** 各 Provider 的官方默认模型 id（仅作预填，用户可改成任意模型）。 */
    fun defaultModelId(type: ProviderType): String = when (type) {
        ProviderType.MOCK -> "mock-v1"
        ProviderType.DEEPSEEK -> "deepseek-v4-flash"
        ProviderType.MIMO -> "mimo-v2.6-pro"
        ProviderType.CUSTOM -> activeCustomProvider()?.models?.firstOrNull { it.enabled }?.modelId ?: ""
    }

    /** 各 Provider 的官方默认 endpoint（仅作说明；留空即用此默认）。 */
    fun defaultBaseUrl(type: ProviderType): String = when (type) {
        ProviderType.MOCK -> ""
        ProviderType.DEEPSEEK -> "https://api.deepseek.com"
        ProviderType.MIMO -> "https://api.xiaomimimo.com/v1"
        ProviderType.CUSTOM -> activeCustomProvider()?.baseUrl ?: ""
    }

    /**
     * 切换 Provider / 自定义供应商（可选覆盖模型 id 与端点）。
     * 真实 Provider 缺 API Key → 装配失败 → 拒绝切换并给出提示（与 Android P12.5-M04 行为一致）。
     */
    fun saveProviderConfig(
        type: ProviderType,
        apiKey: String = "",
        modelId: String? = null,
        baseUrl: String? = null,
        reasoningEffort: ReasoningEffort? = null,
        customProviderId: String? = null,
    ): Boolean {
        val previousModel = _modelId.value
        val previousBaseUrl = _baseUrl.value
        val previousEffort = _reasoningEffort.value
        val previousProvider = _provider.value
        val previousCustomId = _customProviderId.value
        val previousConfiguration = configuration
        val targetCustom = if (type == ProviderType.CUSTOM) {
            val target = customProviderStore.find(customProviderId ?: _customProviderId.value)
            if (target == null) {
                providerMessage.value = "自定义供应商不存在或已被删除"
                return false
            }
            target
        } else {
            null
        }
        // O-87：写凭据也是未保护的 IO；失败同样走失败通道（提示与日志都不含 Key 内容）。
        if (apiKey.isNotBlank()) {
            val credentialKey = if (targetCustom != null) customCredentialKey(targetCustom.id) else type.name
            val saved = runCatching { credentialStore.setApiKey(credentialKey, apiKey.trim()) }
            val keyFailure = saved.exceptionOrNull()
            if (keyFailure != null) {
                com.qianyan.app.desktop.DesktopCrashLog.record(keyFailure, "saveProviderConfig(${type.name}) 写凭据失败")
                providerMessage.value =
                    "保存失败：无法写入本地凭据文件（${type.name}）：${keyFailure.message?.take(200) ?: keyFailure::class.simpleName}"
                return false
            }
        }
        if (targetCustom != null) {
            _customProviderId.value = targetCustom.id
            // 自定义供应商的模型只能来自它自己的清单；未指定时取第一个启用模型。
            _modelId.value = (modelId ?: targetCustom.models.firstOrNull { it.enabled }?.modelId)
                ?.trim()?.ifBlank { null }
            if (_modelId.value.isNullOrBlank()) {
                providerMessage.value = "该供应商还没有可用模型，请先在设置中添加"
                return false
            }
        } else {
            _modelId.value = modelId?.trim()?.ifBlank { null }
                ?: if (type != previousProvider) null else previousModel
            _baseUrl.value = baseUrl?.trim()?.ifBlank { null } ?: if (type == previousProvider) previousBaseUrl else null
        }
        if (reasoningEffort != null) _reasoningEffort.value = reasoningEffort

        val cfg = buildConfiguration(type)
        val result = runCatching { assembler.assemble(cfg) }
        return result.fold(
            onSuccess = {
                // O-87：persist / build 过去在 runCatching 之外，IO / 数据库异常会从按钮 onClick 冒泡到 EDT。
                // 现在纳入失败通道：失败返回 false + providerMessage + 日志，状态与成功路径保持一致语义。
                val applied = runCatching {
                    persist(type)
                    // O-97：先更新 configuration 再 build，保证新容器按本次 cfg 装配（修掉旧顺序依赖）。
                    configuration = cfg
                    val nextContainer = build(type)
                    container = nextContainer
                    _provider.value = type
                    refreshEffectiveModel()
                    refreshProviderName()
                }
                val failure = applied.exceptionOrNull()
                if (failure != null) {
                    com.qianyan.app.desktop.DesktopCrashLog.record(
                        failure,
                        "saveProviderConfig(${type.name}) 落盘或重建容器失败",
                    )
                    // 与装配失败一致：不得留下半改的模型/端点/强度/Provider/配置。
                    _provider.value = previousProvider
                    _modelId.value = previousModel
                    _baseUrl.value = previousBaseUrl
                    _reasoningEffort.value = previousEffort
                    _customProviderId.value = previousCustomId
                    configuration = previousConfiguration
                    // build 可能已关闭旧 DB 驱动：用旧配置重建一次容器，避免切换失败把应用留在不可用状态。
                    val restored = runCatching { build(previousProvider) }
                    val restoreFailure = restored.exceptionOrNull()
                    if (restoreFailure != null) {
                        com.qianyan.app.desktop.DesktopCrashLog.record(
                            restoreFailure,
                            "saveProviderConfig(${type.name}) 回滚旧容器失败",
                        )
                    } else {
                        container = restored.getOrThrow()
                    }
                    refreshEffectiveModel()
                    refreshProviderName()
                    val suffix = if (restoreFailure != null) "；旧容器恢复失败，请重启应用" else ""
                    providerMessage.value =
                        "保存失败：${failure.message?.take(200) ?: failure::class.simpleName}（当前仍使用 ${_provider.value.name}）$suffix"
                    false
                } else {
                    providerMessage.value = null
                    true
                }
            },
            onFailure = {
                // 切换失败不得留下半改的模型/端点/强度，否则 UI 会显示一个并未生效的配置。
                _provider.value = previousProvider
                _modelId.value = previousModel
                _baseUrl.value = previousBaseUrl
                _reasoningEffort.value = previousEffort
                _customProviderId.value = previousCustomId
                refreshEffectiveModel()
                refreshProviderName()
                providerMessage.value = "无法切换到 ${type.name}：${it.message ?: "凭证缺失"}（当前仍使用 ${_provider.value.name}）"
                false
            },
        )
    }

    fun selectProvider(type: ProviderType) {
        saveProviderConfig(type)
    }

    // ---- Provider 设置（PC 设置页消费；API Key 只经 ProviderCredentialStore，不进领域模型）----

    /** 读取/保存主题偏好（纯显示偏好；文件落在应用数据目录）。 */
    fun readThemeMode(): String? = uiPreferences.readThemeMode()

    fun saveThemeMode(mode: String): Boolean = uiPreferences.writeThemeMode(mode)

    /** DSH-08B：创作页执行过程面板开关（默认开；落 ui-preferences.properties）。 */
    fun readShowExecutionTrace(): Boolean = uiPreferences.readShowExecutionTrace()

    fun writeShowExecutionTrace(value: Boolean) {
        uiPreferences.writeShowExecutionTrace(value)
    }

    /**
     * 读取已保存的 API Key（用于设置页回显是否已配置；不显示明文）。
     *
     * O-87：该方法在组合期被调用，凭据文件不可读时必须回落「未配置」而不是把异常抛进 Compose 重组。
     */
    fun isConfigured(type: ProviderType): Boolean =
        if (type == ProviderType.CUSTOM) {
            isCustomConfigured(_customProviderId.value)
        } else {
            runCatching { !credentialStore.getApiKey(type).isNullOrBlank() }
                .onFailure { com.qianyan.app.desktop.DesktopCrashLog.record(it, "isConfigured(${type.name}) 读取凭据失败") }
                .getOrDefault(false)
        }

    /** 某个自定义供应商是否已配置 Key（设置页列表用）。 */
    fun isCustomConfigured(id: String?): Boolean =
        id?.takeIf { it.isNotBlank() }?.let {
            runCatching { !credentialStore.getApiKey(customCredentialKey(it)).isNullOrBlank() }
                .getOrDefault(false)
        } ?: false

    /** 保存 API Key 并尝试切换到该 Provider（装配失败则保留原 Provider 并给出提示）。 */
    fun saveApiKeyAndSelect(type: ProviderType, apiKey: String): Boolean {
        if (apiKey.isNotBlank()) credentialStore.setApiKey(type, apiKey.trim())
        val before = _provider.value
        selectProvider(type)
        return _provider.value == type || (type == before)
    }

    /**
     * 清除某 Provider 的 API Key。
     *
     * O-87：写凭据文件失败时返回 false 并给出提示（不向 EDT 抛异常）。
     */
    fun clearApiKey(type: ProviderType): Boolean {
        val credentialKey = if (type == ProviderType.CUSTOM) {
            _customProviderId.value?.let { customCredentialKey(it) }
                ?: return false
        } else {
            type.name
        }
        val cleared = runCatching { credentialStore.clearApiKey(credentialKey) }
        val failure = cleared.exceptionOrNull()
        if (failure != null) {
            com.qianyan.app.desktop.DesktopCrashLog.record(failure, "clearApiKey(${type.name}) 写凭据失败")
            providerMessage.value =
                "无法写入本地凭据文件（${type.name}）：${failure.message?.take(200) ?: failure::class.simpleName}"
            return false
        }
        if (type != ProviderType.MOCK) providerMessage.value = "${type.name} 的 API Key 已清除"
        return true
    }

    /** 清除某个自定义供应商的 Key（按 id；设置页删除/清除用）。 */
    fun clearCustomProviderKey(id: String): Boolean =
        runCatching { credentialStore.clearApiKey(customCredentialKey(id)) }.isSuccess

    /** 设置页「显示 Key」用：读取已保存的 Key（只用于显式查看，不写日志/不进领域模型）。 */
    fun savedApiKey(type: ProviderType): String? =
        if (type == ProviderType.CUSTOM) {
            _customProviderId.value?.let { id ->
                runCatching { credentialStore.getApiKey(customCredentialKey(id)) }.getOrNull()
            }
        } else {
            runCatching { credentialStore.getApiKey(type) }.getOrNull()
        }

    /** 读取某个自定义供应商已保存的 Key（设置页显式显示用）。 */
    fun savedCustomProviderKey(id: String): String? =
        runCatching { credentialStore.getApiKey(customCredentialKey(id)) }.getOrNull()

    /**
     * 模型「测试连接」：用该模型做一次最小 chat（只发一句 ping），不进入容器/记账。
     *
     * 未配置 Key、端点无效、鉴权失败等都以失败返回；调用方负责放到 IO 线程并提示。
     */
    suspend fun testModelConnection(
        provider: ProviderType,
        modelId: String? = null,
        customProviderId: String? = null,
    ): Result<String> = runCatching {
        if (provider == ProviderType.MOCK) return@runCatching "离线示意无需联网测试"
        val custom = if (provider == ProviderType.CUSTOM) {
            customProviderStore.find(customProviderId ?: _customProviderId.value)
                ?: throw IllegalArgumentException("自定义供应商不存在")
        } else {
            null
        }
        val fromModel = modelId?.takeIf { it.isNotBlank() }
        val fromCustom = custom?.models?.firstOrNull { it.enabled }?.modelId
        val fromCurrent = if (provider == _provider.value) _modelId.value else null
        val targetModel = fromModel ?: fromCustom ?: fromCurrent ?: defaultModelId(provider)
        if (targetModel.isBlank()) throw IllegalArgumentException("未选择模型")

        val config = ProviderConfiguration(
            provider = provider,
            model = com.qianyan.provider.ModelProfile(targetModel, targetModel),
            baseUrl = when {
                custom != null -> custom.baseUrl.takeIf { it.isNotBlank() }
                provider == _provider.value -> _baseUrl.value
                else -> null
            },
            reasoningEffort = null,
            customProviderId = custom?.id,
        )
        val gateway = assembler.assemble(config)
        gateway.chat(
            ProviderRequest(
                model = com.qianyan.provider.ModelProfile(targetModel, targetModel),
                messages = listOf(ChatMessage(ChatRole.USER, "只回复 ok")),
                maxTokens = 16,
            ),
        ).message.content
    }

    /** 配置校验（确定性、不发网络请求）：返回问题列表，空 = 合法。 */
    fun validate(type: ProviderType): List<String> = assembler.validate(buildConfiguration(type))

    /** 设置页需展示的 Provider 说明。 */
    fun describe(type: ProviderType): String = when (type) {
        ProviderType.MOCK -> "离线示意稿 · 不需要 API Key。用于无网络 / 无凭证时走通完整创作流程（Task / Workflow / 持久化仍为真实实现）。"
        ProviderType.DEEPSEEK -> "DeepSeek 真实网关 · 需要 API Key。模型 ID 可自由填写（默认 deepseek-v4-flash）。"
        ProviderType.MIMO -> "MiMo 真实网关 · 需要 API Key。模型 ID 可自由填写（默认 mimo-v2.6-pro）。"
        ProviderType.CUSTOM -> "自定义供应商 · OpenAI 兼容（/chat/completions），需要 Base URL、API Key 与模型列表。"
    }

    // ---- 自定义模型清单（UI 只经这些方法读写，避免两份表）----

    fun customModels(): List<CustomModel> = modelCatalog.read()

    fun customModels(type: ProviderType): List<CustomModel> =
        if (type == ProviderType.CUSTOM) {
            activeCustomProvider()?.models
                ?.filter { it.enabled }
                ?.map { CustomModel(provider = ProviderType.CUSTOM, modelId = it.modelId, label = it.label, enabled = true) }
                ?: emptyList()
        } else {
            modelCatalog.candidates(type)
        }

    fun addCustomModel(model: CustomModel): Boolean = modelCatalog.add(model).also { if (it) bumpCustomModels() }

    fun updateCustomModel(original: CustomModel, updated: CustomModel): Boolean =
        modelCatalog.update(original, updated).also { if (it) bumpCustomModels() }

    fun removeCustomModel(provider: ProviderType, modelId: String): Boolean =
        modelCatalog.remove(provider, modelId).also { if (it) bumpCustomModels() }

    fun setCustomModelEnabled(provider: ProviderType, modelId: String, enabled: Boolean): Boolean =
        modelCatalog.setEnabled(provider, modelId, enabled).also { if (it) bumpCustomModels() }

    private fun bumpCustomModels() {
        _customModelsRevision.value += 1
    }

    // ---- 自定义供应商（用户添加的 OpenAI 兼容供应商）----

    fun customProviders(): List<CustomProvider> = customProviderStore.read()

    fun customProvider(id: String?): CustomProvider? = customProviderStore.find(id)

    fun addCustomProvider(name: String, baseUrl: String): CustomProvider? =
        customProviderStore.add(name, baseUrl)?.also { bumpCustomProviders() }

    fun updateCustomProvider(updated: CustomProvider): Boolean {
        val ok = customProviderStore.update(updated)
        if (ok) {
            bumpCustomProviders()
            refreshProviderName()
        }
        return ok
    }

    /** 仅保存某个自定义供应商的 Key（不切换容器；创建表单用）。 */
    fun saveCustomProviderKey(id: String, apiKey: String): Boolean =
        runCatching { credentialStore.setApiKey(customCredentialKey(id), apiKey.trim()) }.isSuccess

    fun removeCustomProvider(id: String): Boolean {
        val wasActive = _provider.value == ProviderType.CUSTOM && _customProviderId.value == id
        if (wasActive) {
            _customProviderId.value = null
            _modelId.value = null
            if (!saveProviderConfig(ProviderType.MOCK)) return false
        }
        val removed = customProviderStore.remove(id)
        if (!removed) return false
        runCatching { credentialStore.clearApiKey(customCredentialKey(id)) }
        bumpCustomProviders()
        return true
    }

    fun addCustomProviderModel(providerId: String, model: CustomProviderModel): Boolean =
        customProviderStore.addModel(providerId, model).also { if (it) bumpCustomProviders() }

    fun addCustomProviderModel(providerId: String, modelId: String, label: String): Boolean =
        addCustomProviderModel(providerId, CustomProviderModel(modelId, label.ifBlank { modelId }))

    fun updateCustomProviderModel(
        providerId: String,
        originalId: String,
        model: CustomProviderModel,
    ): Boolean =
        customProviderStore.updateModel(providerId, originalId, model).also { if (it) bumpCustomProviders() }

    fun updateCustomProviderModel(
        providerId: String,
        originalId: String,
        modelId: String,
        label: String,
        enabled: Boolean,
    ): Boolean =
        updateCustomProviderModel(
            providerId,
            originalId,
            CustomProviderModel(modelId, label.ifBlank { modelId }, enabled),
        )

    fun removeCustomProviderModel(providerId: String, modelId: String): Boolean =
        customProviderStore.removeModel(providerId, modelId).also { if (it) bumpCustomProviders() }

    fun setCustomProviderModelEnabled(providerId: String, modelId: String, enabled: Boolean): Boolean =
        customProviderStore.setModelEnabled(providerId, modelId, enabled).also { if (it) bumpCustomProviders() }

    private fun bumpCustomProviders() {
        _customProvidersRevision.value += 1
        refreshProviderName()
        refreshEffectiveModel()
    }

    /** 当前生效的 Provider 配置（测试与设置页只读投影）。 */
    internal fun currentConfiguration(): ProviderConfiguration = configuration

    companion object {
        /** 应用数据目录：%APPDATA%/Qianyan（回退 ~/.qianyan）。 */
        fun appDataDir(): Path {
            val base = System.getenv("APPDATA") ?: System.getProperty("user.home")
            return Paths.get(base, if (System.getenv("APPDATA") != null) "Qianyan" else ".qianyan").apply {
                Files.createDirectories(this)
            }
        }

        fun create(): DesktopGraph = DesktopGraph(appDataDir(), FileProviderCredentialStore(appDataDir()))
    }
}