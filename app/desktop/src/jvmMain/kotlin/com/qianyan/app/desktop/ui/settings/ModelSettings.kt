package com.qianyan.app.desktop.ui.settings

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.qianyan.app.desktop.di.CustomModel
import com.qianyan.app.desktop.di.CustomProvider
import com.qianyan.app.desktop.di.CustomProviderModel
import com.qianyan.app.desktop.ui.ActionButton
import com.qianyan.app.desktop.ui.ActionLevel
import com.qianyan.app.desktop.ui.DesktopAppState
import com.qianyan.app.desktop.ui.HLine
import com.qianyan.app.desktop.ui.ProviderBrandIcon
import com.qianyan.app.desktop.ui.ProviderGlyph
import com.qianyan.app.desktop.ui.ProviderInitialBadge
import com.qianyan.app.desktop.ui.QuietField
import com.qianyan.app.desktop.ui.Tag
import com.qianyan.app.desktop.ui.consumeClicks
import com.qianyan.app.desktop.ui.hoverBackground
import com.qianyan.app.desktop.ui.providerLabel
import com.qianyan.app.desktop.ui.theme.QianyanCodeStyle
import com.qianyan.app.desktop.ui.theme.QianyanShapes
import com.qianyan.app.desktop.ui.theme.QianyanTheme
import com.qianyan.app.desktop.ui.userFacingErrorText
import com.qianyan.provider.ModelProfile
import com.qianyan.provider.ProviderType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/**
 * 「当前模型」小节的纯投影（无 Compose，便于单测）。
 *
 * [options] = 该 Provider 的已启用自定义模型（[com.qianyan.app.desktop.di.DesktopGraph.customModels]
 * 已按 enabled 过滤）+ 当前值 + 厂商默认模型，去重；[currentModelId] 即已选值。
 */
internal data class CurrentModelProjection(
    val providerLabel: String,
    val currentModelId: String,
    val currentLabel: String,
    val options: List<String>,
) {
    /** 多于一个候选才可切换；MOCK 等无候选时只读展示。 */
    val switchable: Boolean get() = options.size > 1
}

internal fun currentModelSection(
    provider: ProviderType,
    currentModelId: String,
    candidates: List<CustomModel>,
    defaultModelId: String,
): CurrentModelProjection {
    val labels = candidates.associate { it.modelId to it.label }
    val options = buildList {
        candidates.forEach { add(it.modelId) }
        if (currentModelId.isNotBlank()) add(currentModelId)
        if (defaultModelId.isNotBlank()) add(defaultModelId)
    }.distinct()
    return CurrentModelProjection(
        providerLabel = providerLabel(provider),
        currentModelId = currentModelId,
        currentLabel = labels[currentModelId] ?: currentModelId.ifBlank { "—" },
        options = options,
    )
}

/**
 * 设置 · 模型设置：左列供应商，右侧供应商详情（端点 / API 格式 / Key / 模型列表）。
 *
 * 内置供应商固定为离线示意 / DeepSeek / Xiaomi MiMo；另外可添加任意 OpenAI 兼容供应商
 * （Base URL + Key + 模型列表，凭证按 `custom:<id>` 单独保存）。Anthropic 格式暂不支持，不提供假选项。
 * 所有生效动作仍经 [DesktopAppState.chooseProviderModel] 与 [saveProviderFromSettings]。
 */
private sealed interface ProviderSelection {
    data class Builtin(val type: ProviderType) : ProviderSelection
    data class Custom(val id: String) : ProviderSelection
}

private data class ProviderPreset(
    val name: String,
    val subtitle: String,
    val baseUrl: String = "",
    val icon: String = "",
)

private val PROVIDER_PRESETS = listOf(
    ProviderPreset("智谱 BigModel", "OpenAI 兼容", "https://open.bigmodel.cn/api/paas/v4", "bigmodel.png"),
    ProviderPreset("Kimi（Moonshot）", "OpenAI 兼容", "https://api.moonshot.cn/v1", "kimi.png"),
    ProviderPreset("MiniMax", "OpenAI 兼容", "", "minimax.png"),
    ProviderPreset("阿里云百炼", "OpenAI 兼容", "https://dashscope.aliyuncs.com/compatible-mode/v1", "bailian.png"),
)

private fun initialSelection(
    state: DesktopAppState,
    current: ProviderType,
    customProviders: List<CustomProvider>,
): ProviderSelection {
    state.settingsCustomProviderId
        ?.takeIf { id -> customProviders.any { it.id == id } }
        ?.let { return ProviderSelection.Custom(it) }
    val requested = if (state.settingsSection == SETTINGS_PROVIDER_SECTION) state.settingsProvider else null
    if (requested == ProviderType.CUSTOM) {
        state.graph.customProviderId.value
            ?.takeIf { id -> customProviders.any { it.id == id } }
            ?.let { return ProviderSelection.Custom(it) }
        customProviders.firstOrNull()?.let { return ProviderSelection.Custom(it.id) }
    }
    if (requested != null && requested != ProviderType.CUSTOM) return ProviderSelection.Builtin(requested)
    if (current == ProviderType.CUSTOM) {
        state.graph.customProviderId.value
            ?.takeIf { id -> customProviders.any { it.id == id } }
            ?.let { return ProviderSelection.Custom(it) }
        customProviders.firstOrNull()?.let { return ProviderSelection.Custom(it.id) }
    }
    return ProviderSelection.Builtin(current.takeIf { it != ProviderType.CUSTOM } ?: ProviderType.MOCK)
}

private val DEFAULT_REASONING_LEVELS = listOf("disabled", "low", "high", "max")

/** 编辑器的统一草稿（内置模型与自定义供应商模型共用）。 */
private data class ModelDraft(
    val modelId: String,
    val label: String,
    val enabled: Boolean,
    val smartConfig: Boolean,
    val contextWindow: String,
    val maxOutputTokens: String,
    val inputTypes: List<String>,
    val capabilities: List<String>,
    val reasoningLevels: List<String>,
    val reasoningMapping: String,
)

private fun CustomModel.toDraft() = ModelDraft(
    modelId = modelId,
    label = label,
    enabled = enabled,
    smartConfig = smartConfig,
    contextWindow = contextWindow,
    maxOutputTokens = maxOutputTokens,
    inputTypes = inputTypes,
    capabilities = capabilities,
    reasoningLevels = reasoningLevels,
    reasoningMapping = reasoningMapping,
)

private fun CustomProviderModel.toDraft() = ModelDraft(
    modelId = modelId,
    label = label,
    enabled = enabled,
    smartConfig = smartConfig,
    contextWindow = contextWindow,
    maxOutputTokens = maxOutputTokens,
    inputTypes = inputTypes,
    capabilities = capabilities,
    reasoningLevels = reasoningLevels,
    reasoningMapping = reasoningMapping,
)

private fun ModelDraft.toCustomModel(provider: ProviderType) = CustomModel(
    provider = provider,
    modelId = modelId,
    label = label.ifBlank { modelId },
    enabled = enabled,
    smartConfig = smartConfig,
    contextWindow = contextWindow,
    maxOutputTokens = maxOutputTokens,
    inputTypes = inputTypes,
    capabilities = capabilities,
    reasoningLevels = reasoningLevels,
    reasoningMapping = reasoningMapping,
)

private fun ModelDraft.toCustomProviderModel() = CustomProviderModel(
    modelId = modelId,
    label = label.ifBlank { modelId },
    enabled = enabled,
    smartConfig = smartConfig,
    contextWindow = contextWindow,
    maxOutputTokens = maxOutputTokens,
    inputTypes = inputTypes,
    capabilities = capabilities,
    reasoningLevels = reasoningLevels,
    reasoningMapping = reasoningMapping,
)

/** 上下文窗口的短标签（1,000,000 → 1M；128000 → 128K）。 */
private fun contextWindowTag(raw: String): String? {
    val text = raw.trim()
    if (text.isEmpty()) return null
    val n = text.toLongOrNull() ?: return text
    return when {
        n >= 1_000_000 -> {
            val m = n / 1_000_000.0
            if (m % 1.0 == 0.0) "${m.toLong()}M"
            else String.format(java.util.Locale.US, "%.1fM", m)
        }

        n >= 1_000 -> {
            val k = n / 1_000.0
            if (k % 1.0 == 0.0) "${k.toLong()}K"
            else String.format(java.util.Locale.US, "%.1fK", k)
        }

        else -> n.toString()
    }
}

/** 输入类型 → 列表标签（文本不显示；图片显示为「视觉」）。 */
private fun inputTypeTags(types: List<String>): List<String> = buildList {
    if ("图片" in types) add("视觉")
    if ("视频" in types) add("视频")
    if ("PDF" in types) add("PDF")
}

@Composable
fun ModelSettings(state: DesktopAppState, modifier: Modifier = Modifier) {
    val palette = QianyanTheme.palette
    val current by state.graph.provider.collectAsState()
    val revision by state.graph.customModelsRevision.collectAsState()
    val customRevision by state.graph.customProvidersRevision.collectAsState()
    val customProviders = remember(customRevision) { state.graph.customProviders() }
    var statusRevision by remember { mutableIntStateOf(0) }
    var selection by remember {
        mutableStateOf(initialSelection(state, current, customProviders))
    }
    var catalogOpen by remember { mutableStateOf(false) }
    var createPreset by remember { mutableStateOf<ProviderPreset?>(null) }
    val builtinStatuses = remember(statusRevision, current) {
        listOf(ProviderType.MOCK, ProviderType.DEEPSEEK, ProviderType.MIMO)
            .associateWith { it == ProviderType.MOCK || state.graph.isConfigured(it) }
    }
    val customStatuses = remember(customRevision, statusRevision) {
        customProviders.associate { it.id to state.graph.isCustomConfigured(it.id) }
    }

    Column(modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "管理供应商、API Key 与模型列表，配置后可在对话中选择使用。",
                style = MaterialTheme.typography.bodyMedium,
                color = palette.text2,
                modifier = Modifier.weight(1f),
            )
            ActionButton("＋ 添加供应商", ActionLevel.PRIMARY, !state.busy) {
                catalogOpen = true
                createPreset = null
            }
        }
        val shape = RoundedCornerShape(QianyanShapes.r3)
        Row(
            Modifier.weight(1f).fillMaxWidth()
                .clip(shape)
                .background(palette.raised)
                .border(1.dp, palette.line, shape),
        ) {
            Column(
                Modifier.width(190.dp).fillMaxHeight()
                    .background(palette.surface)
                    .verticalScroll(rememberScrollState())
                    .padding(vertical = 10.dp),
            ) {
                Text(
                    "内置供应商",
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.text2,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                )
                listOf(ProviderType.MOCK, ProviderType.DEEPSEEK, ProviderType.MIMO).forEach { type ->
                    ProviderListRow(
                        type = type,
                        selected = selection == ProviderSelection.Builtin(type),
                        configured = builtinStatuses[type] == true,
                        current = type == current,
                    ) {
                        selection = ProviderSelection.Builtin(type)
                        catalogOpen = false
                        createPreset = null
                    }
                }
                Spacer(Modifier.height(10.dp))
                Text(
                    "自定义供应商",
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.text2,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                )
                customProviders.forEach { provider ->
                    CustomProviderListRow(
                        name = provider.name,
                        selected = selection == ProviderSelection.Custom(provider.id),
                        configured = customStatuses[provider.id] == true,
                        current = current == ProviderType.CUSTOM &&
                            state.graph.customProviderId.value == provider.id,
                    ) {
                        selection = ProviderSelection.Custom(provider.id)
                        catalogOpen = false
                        createPreset = null
                    }
                }
                if (customProviders.isEmpty()) {
                    Text(
                        "还没有自定义供应商",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.text2,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                    )
                }
            }
            Box(Modifier.width(1.dp).fillMaxHeight().background(palette.line))
            Box(Modifier.weight(1f).fillMaxHeight()) {
                when {
                    catalogOpen -> AddProviderCatalog(
                        onBack = {
                            catalogOpen = false
                            createPreset = null
                        },
                        onPickPreset = {
                            catalogOpen = false
                            createPreset = it
                        },
                        onPickCustom = {
                            catalogOpen = false
                            createPreset = ProviderPreset("", "自定义")
                        },
                    )

                    createPreset != null -> CreateCustomProviderForm(
                        preset = createPreset!!,
                        enabled = !state.busy,
                        onCancel = { createPreset = null },
                        onCreate = onCreate@ { name, baseUrl, apiKey, modelId, label ->
                            val created = state.graph.addCustomProvider(name, baseUrl) ?: return@onCreate false
                            val cleanModel = modelId.trim()
                            if (cleanModel.isNotBlank()) {
                                state.graph.addCustomProviderModel(
                                    created.id,
                                    cleanModel,
                                    label.trim().ifBlank { cleanModel },
                                )
                            }
                            if (apiKey.isNotBlank()) {
                                state.graph.saveCustomProviderKey(created.id, apiKey)
                            }
                            if (apiKey.isNotBlank() && cleanModel.isNotBlank()) {
                                saveProviderFromSettings(
                                    state,
                                    ProviderType.CUSTOM,
                                    apiKey,
                                    baseUrl,
                                    created.id,
                                )
                            }
                            selection = ProviderSelection.Custom(created.id)
                            catalogOpen = false
                            createPreset = null
                            statusRevision++
                            true
                        },
                    )

                    selection is ProviderSelection.Custom -> {
                        val id = (selection as ProviderSelection.Custom).id
                        val selectedCustom = customProviders.firstOrNull { it.id == id }
                        if (selectedCustom == null) {
                            Text(
                                "该供应商已被删除",
                                style = MaterialTheme.typography.bodyMedium,
                                color = palette.text2,
                                modifier = Modifier.padding(20.dp),
                            )
                        } else {
                            CustomProviderDetail(
                                state = state,
                                provider = selectedCustom,
                                statusRevision = statusRevision,
                                onChanged = { statusRevision++ },
                                onDeleted = {
                                    selection = ProviderSelection.Builtin(ProviderType.MOCK)
                                    statusRevision++
                                },
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                    }

                    else -> ProviderDetail(
                        state = state,
                        provider = (selection as ProviderSelection.Builtin).type,
                        revision = revision,
                        statusRevision = statusRevision,
                        onStatusChanged = { statusRevision++ },
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
    }
}

@Composable
private fun ProviderListRow(
    type: ProviderType,
    selected: Boolean,
    configured: Boolean,
    current: Boolean,
    onClick: () -> Unit,
) {
    val palette = QianyanTheme.palette
    val shape = RoundedCornerShape(QianyanShapes.r)
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 1.dp)
            .clip(shape)
            .background(if (selected) palette.selection else Color.Transparent)
            .hoverBackground(shape, enabled = !selected)
            .clickable { onClick() }
            .padding(horizontal = 8.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ProviderGlyph(type, size = 18.dp)
        Spacer(Modifier.width(8.dp))
        Text(
            providerLabel(type),
            style = MaterialTheme.typography.bodyMedium,
            color = if (selected) palette.accent else palette.text2,
            fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
            maxLines = 1,
            modifier = Modifier.weight(1f),
        )
        if (current) {
            Text("当前", style = MaterialTheme.typography.labelSmall, color = palette.text2)
            Spacer(Modifier.width(6.dp))
        }
        Box(
            Modifier.size(6.dp).clip(CircleShape)
                .background(if (configured) palette.add else Color(0xFFFF9F0A)),
        )
    }
}

@Composable
private fun CustomProviderListRow(
    name: String,
    selected: Boolean,
    configured: Boolean,
    current: Boolean,
    onClick: () -> Unit,
) {
    val palette = QianyanTheme.palette
    val shape = RoundedCornerShape(QianyanShapes.r)
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 1.dp)
            .clip(shape)
            .background(if (selected) palette.selection else Color.Transparent)
            .hoverBackground(shape, enabled = !selected)
            .clickable { onClick() }
            .padding(horizontal = 8.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ProviderInitialBadge(name, size = 18.dp)
        Spacer(Modifier.width(8.dp))
        Text(
            name,
            style = MaterialTheme.typography.bodyMedium,
            color = if (selected) palette.accent else palette.text2,
            fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
            maxLines = 1,
            modifier = Modifier.weight(1f),
        )
        if (current) {
            Text("当前", style = MaterialTheme.typography.labelSmall, color = palette.text2)
            Spacer(Modifier.width(6.dp))
        }
        Box(
            Modifier.size(6.dp).clip(CircleShape)
                .background(if (configured) palette.add else Color(0xFFFF9F0A)),
        )
    }
}

@Composable
private fun AddProviderCatalog(
    onBack: () -> Unit,
    onPickPreset: (ProviderPreset) -> Unit,
    onPickCustom: () -> Unit,
) {
    val palette = QianyanTheme.palette
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "‹",
                style = MaterialTheme.typography.titleLarge,
                color = palette.text2,
                modifier = Modifier.clip(RoundedCornerShape(QianyanShapes.r))
                    .hoverBackground(RoundedCornerShape(QianyanShapes.r))
                    .clickable { onBack() }
                    .padding(horizontal = 8.dp, vertical = 2.dp),
            )
            Spacer(Modifier.width(6.dp))
            Text(
                "添加供应商",
                style = MaterialTheme.typography.titleMedium,
                color = palette.text,
                fontWeight = FontWeight.SemiBold,
            )
        }
        Spacer(Modifier.height(14.dp))
        Text("常用供应商", style = MaterialTheme.typography.labelSmall, color = palette.text2)
        Spacer(Modifier.height(8.dp))
        PROVIDER_PRESETS.chunked(2).forEach { rowPresets ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                rowPresets.forEach { preset ->
                    ProviderPresetCard(preset, Modifier.weight(1f)) { onPickPreset(preset) }
                }
                if (rowPresets.size == 1) Spacer(Modifier.weight(1f))
            }
            Spacer(Modifier.height(10.dp))
        }
        Spacer(Modifier.height(6.dp))
        Text("其他", style = MaterialTheme.typography.labelSmall, color = palette.text2)
        Spacer(Modifier.height(8.dp))
        val shape = RoundedCornerShape(QianyanShapes.r2)
        Row(
            Modifier.fillMaxWidth().clip(shape).background(palette.surface)
                .border(1.dp, palette.line, shape)
                .hoverBackground(shape)
                .clickable { onPickCustom() }
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.size(26.dp).clip(RoundedCornerShape(7.dp)).background(palette.soft),
                contentAlignment = Alignment.Center,
            ) {
                Text("＋", style = MaterialTheme.typography.titleMedium, color = palette.text2)
            }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    "创建自定义供应商",
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.text,
                    fontWeight = FontWeight.Medium,
                )
                Text(
                    "填写 Base URL、API Key 与模型",
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.text2,
                )
            }
            Text("›", style = MaterialTheme.typography.labelLarge, color = palette.text2)
        }
    }
}

@Composable
private fun ProviderPresetCard(preset: ProviderPreset, modifier: Modifier, onClick: () -> Unit) {
    val palette = QianyanTheme.palette
    val shape = RoundedCornerShape(QianyanShapes.r2)
    Row(
        modifier.clip(shape).background(palette.surface)
            .border(1.dp, palette.line, shape)
            .hoverBackground(shape)
            .clickable { onClick() }
            .padding(horizontal = 12.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ProviderBrandIcon(preset.icon, preset.name, size = 26.dp)
        Spacer(Modifier.width(9.dp))
        Column(Modifier.weight(1f)) {
            Text(
                preset.name,
                style = MaterialTheme.typography.bodyMedium,
                color = palette.text,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
            )
            Text(preset.subtitle, style = MaterialTheme.typography.labelSmall, color = palette.text2)
        }
        Text("›", style = MaterialTheme.typography.labelLarge, color = palette.text2)
    }
}

@Composable
private fun CreateCustomProviderForm(
    preset: ProviderPreset,
    enabled: Boolean,
    onCancel: () -> Unit,
    onCreate: (name: String, baseUrl: String, apiKey: String, modelId: String, label: String) -> Boolean,
) {
    val palette = QianyanTheme.palette
    var name by remember(preset) { mutableStateOf(preset.name) }
    var baseUrl by remember(preset) { mutableStateOf(preset.baseUrl) }
    var apiKey by remember { mutableStateOf("") }
    var modelId by remember { mutableStateOf("") }
    var label by remember { mutableStateOf("") }
    var reveal by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val title = if (preset.name.isBlank()) "创建自定义供应商" else "添加 ${preset.name}"

    Box(Modifier.fillMaxSize()) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 80.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "‹",
                style = MaterialTheme.typography.titleLarge,
                color = palette.text2,
                modifier = Modifier.clip(RoundedCornerShape(QianyanShapes.r))
                    .hoverBackground(RoundedCornerShape(QianyanShapes.r))
                    .clickable { onCancel() }
                    .padding(horizontal = 8.dp, vertical = 2.dp),
            )
            Spacer(Modifier.width(6.dp))
            Text(
                title,
                style = MaterialTheme.typography.titleMedium,
                color = palette.text,
                fontWeight = FontWeight.SemiBold,
            )
        }
        Spacer(Modifier.height(4.dp))
        Text(
            "Chat Completions（/chat/completions）· 不发送思考参数",
            style = MaterialTheme.typography.labelSmall,
            color = palette.text2,
            modifier = Modifier.padding(start = 34.dp),
        )
        Spacer(Modifier.height(14.dp))
        FieldLabel("名称")
        QuietField(
            value = name,
            onValueChange = { name = it },
            modifier = Modifier.fillMaxWidth(),
            placeholder = "例如 Kimi",
        )
        Spacer(Modifier.height(10.dp))
        FieldLabel("Base URL")
        QuietField(
            value = baseUrl,
            onValueChange = { baseUrl = it },
            modifier = Modifier.fillMaxWidth(),
            placeholder = "https://api.example.com/v1",
        )
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            FieldLabel("API Key", modifier = Modifier.weight(1f))
            Text(
                if (reveal) "隐藏" else "显示",
                style = MaterialTheme.typography.labelMedium,
                color = palette.accent,
                modifier = Modifier.clip(RoundedCornerShape(QianyanShapes.r))
                    .clickable { reveal = !reveal }
                    .padding(horizontal = 6.dp, vertical = 3.dp),
            )
        }
        QuietField(
            value = apiKey,
            onValueChange = { apiKey = it },
            modifier = Modifier.fillMaxWidth(),
            placeholder = "可稍后在供应商详情里填写",
            visualTransformation = if (reveal) VisualTransformation.None else PasswordVisualTransformation(),
        )
        Spacer(Modifier.height(10.dp))
        FieldLabel("第一个模型 ID（可选）")
        QuietField(
            value = modelId,
            onValueChange = { modelId = it },
            modifier = Modifier.fillMaxWidth(),
            placeholder = "例如 gpt-4o-mini",
        )
        Spacer(Modifier.height(10.dp))
        FieldLabel("显示名称（可选）")
        QuietField(
            value = label,
            onValueChange = { label = it },
            modifier = Modifier.fillMaxWidth(),
            placeholder = "留空则使用模型 ID",
        )
        error?.let {
            Spacer(Modifier.height(6.dp))
            Text(it, style = MaterialTheme.typography.bodySmall, color = palette.del)
        }
    }
    Column(
        Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(palette.raised),
    ) {
        HLine()
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.End,
        ) {
            ActionButton("取消", ActionLevel.TEXT, true, onCancel)
            Spacer(Modifier.width(10.dp))
            ActionButton("创建", ActionLevel.PRIMARY, enabled) {
                val cleanName = name.trim()
                val cleanUrl = baseUrl.trim()
                error = when {
                    cleanName.isEmpty() -> "名称不能为空"
                    cleanUrl.isEmpty() -> "Base URL 不能为空"
                    else -> null
                }
                if (error == null) {
                    val ok = onCreate(cleanName, cleanUrl, apiKey.trim(), modelId.trim(), label.trim())
                    if (!ok) error = "创建失败：无法写入本地供应商配置"
                }
            }
        }
    }
    }
}

@Composable
private fun CustomProviderDetail(
    state: DesktopAppState,
    provider: CustomProvider,
    statusRevision: Int,
    onChanged: () -> Unit,
    onDeleted: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = QianyanTheme.palette
    val current by state.graph.provider.collectAsState()
    val effectiveModel by state.graph.effectiveModel.collectAsState()
    val isActive = current == ProviderType.CUSTOM && state.graph.customProviderId.value == provider.id
    var name by remember(provider.id, provider.name) { mutableStateOf(provider.name) }
    var baseUrl by remember(provider.id, provider.baseUrl) { mutableStateOf(provider.baseUrl) }
    var apiKey by remember(provider.id) { mutableStateOf("") }
    var revealKey by remember(provider.id) { mutableStateOf(false) }
    var editingKey by remember(provider.id) { mutableStateOf(false) }
    var configured by remember(provider.id, statusRevision) {
        mutableStateOf(state.graph.isCustomConfigured(provider.id))
    }
    val savedKey = remember(provider.id, configured, statusRevision) {
        state.graph.savedCustomProviderKey(provider.id)
    }
    val scope = rememberCoroutineScope()
    var testingModel by remember { mutableStateOf<String?>(null) }

    fun testModel(id: String) {
        if (testingModel != null) return
        testingModel = id
        state.toast("正在测试连接：$id")
        scope.launch {
            val result = withTimeoutOrNull(20_000) {
                withContext(Dispatchers.IO) {
                    state.graph.testModelConnection(ProviderType.CUSTOM, id, provider.id)
                }
            }
            testingModel = null
            state.toast(
                when {
                    result == null -> "连接超时：$id"
                    result.isSuccess -> "连接成功：$id"
                    else -> userFacingErrorText(result.exceptionOrNull()?.message) ?: "连接失败：$id"
                },
            )
        }
    }
    var note by remember(provider.id) { mutableStateOf<String?>(null) }
    var adding by remember(provider.id) { mutableStateOf(false) }
    var editing by remember(provider.id) { mutableStateOf<CustomProviderModel?>(null) }
    var confirmDelete by remember(provider.id) { mutableStateOf(false) }
    val models = provider.models

    Box(modifier) {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 84.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                ProviderInitialBadge(name.ifBlank { provider.name }, size = 30.dp)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        name.ifBlank { provider.name },
                        style = MaterialTheme.typography.titleMedium,
                        color = palette.text,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                    )
                    Text(
                        if (configured) "已配置 · 可直接使用" else "未配置 · 保存 API Key 后可用",
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.text2,
                    )
                }
                if (isActive) {
                    Pill("当前使用", palette.selection, palette.accent)
                    Spacer(Modifier.width(8.dp))
                }
                Text(
                    if (confirmDelete) "确认删除" else "删除",
                    style = MaterialTheme.typography.labelMedium,
                    color = palette.del,
                    modifier = Modifier.clip(RoundedCornerShape(QianyanShapes.r))
                        .hoverBackground(RoundedCornerShape(QianyanShapes.r))
                        .clickable {
                            if (!confirmDelete) {
                                confirmDelete = true
                            } else {
                                confirmDelete = false
                                if (state.graph.removeCustomProvider(provider.id)) {
                                    onDeleted()
                                } else {
                                    note = "删除失败：无法写入本地供应商配置"
                                }
                            }
                        }
                        .padding(horizontal = 6.dp, vertical = 3.dp),
                )
            }
            Spacer(Modifier.height(10.dp))

            ConnectionCard {
                ConnectionRow("名称") {
                    QuietField(
                        value = name,
                        onValueChange = { name = it },
                        modifier = Modifier.fillMaxWidth(),
                        placeholder = "供应商名称",
                        minHeight = 30.dp,
                    )
                }
                HLine(Modifier.padding(start = 106.dp))
                ConnectionRow("Base URL") {
                    QuietField(
                        value = baseUrl,
                        onValueChange = { baseUrl = it },
                        modifier = Modifier.fillMaxWidth(),
                        placeholder = "https://api.example.com/v1",
                        minHeight = 30.dp,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        if (isActive) "生效端点：${baseUrl.trim().ifBlank { "未填写" }}"
                        else "保存并切换后生效",
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.text2,
                    )
                }
                HLine(Modifier.padding(start = 106.dp))
                ConnectionRow("API 格式") {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "Chat Completions（/chat/completions）",
                            style = MaterialTheme.typography.bodyMedium,
                            color = palette.text,
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(Modifier.width(8.dp))
                        Tag("只读", palette.text2)
                    }
                }
                HLine(Modifier.padding(start = 106.dp))
                ConnectionRow("API Key") {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (configured && !editingKey && apiKey.isEmpty()) {
                            MaskedKeyField(
                                text = if (revealKey) (savedKey ?: "•".repeat(16)) else "•".repeat(16),
                                modifier = Modifier.weight(1f),
                                onClick = { editingKey = true; apiKey = "" },
                            )
                        } else {
                            QuietField(
                                value = apiKey,
                                onValueChange = { apiKey = it },
                                modifier = Modifier.weight(1f),
                                placeholder = if (configured) "输入新 Key（留空保存则沿用）" else "sk-…",
                                visualTransformation = if (revealKey) VisualTransformation.None else PasswordVisualTransformation(),
                                minHeight = 30.dp,
                            )
                        }
                        if (editingKey && configured && apiKey.isEmpty()) {
                            Spacer(Modifier.width(6.dp))
                            Text(
                                "取消",
                                style = MaterialTheme.typography.labelMedium,
                                color = palette.text2,
                                modifier = Modifier.clip(RoundedCornerShape(QianyanShapes.r))
                                    .clickable { editingKey = false; revealKey = false }
                                    .padding(horizontal = 4.dp, vertical = 3.dp),
                            )
                        }
                        Spacer(Modifier.width(6.dp))
                        IconAction(if (revealKey) "隐藏 Key" else "显示 Key", onClick = { revealKey = !revealKey }) {
                            EyeGlyph(revealKey, palette.text2)
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier.size(6.dp).clip(CircleShape)
                                .background(if (configured) palette.add else palette.text2.copy(alpha = 0.5f)),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            if (configured) "已配置 Key" else "未配置 Key",
                            style = MaterialTheme.typography.labelSmall,
                            color = palette.text2,
                        )
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "当前模型",
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.text2,
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    if (isActive) effectiveModel.ifBlank { "—" } else "未在使用",
                    style = MaterialTheme.typography.labelMedium,
                    color = if (isActive) palette.accent else palette.text2,
                    fontWeight = FontWeight.Medium,
                )
            }
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "模型列表",
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.text2,
                    modifier = Modifier.weight(1f),
                )
                ActionButton("＋ 添加模型", ActionLevel.SECONDARY, !state.busy) {
                    adding = true
                    editing = null
                }
            }
            Spacer(Modifier.height(6.dp))
            Column(
                Modifier.fillMaxWidth()
                    .clip(RoundedCornerShape(QianyanShapes.r2))
                    .background(palette.surface)
                    .border(1.dp, palette.line, RoundedCornerShape(QianyanShapes.r2)),
            ) {
                models.forEachIndexed { index, model ->
                    CustomProviderModelRow(
                        model = model,
                        isCurrent = isActive && effectiveModel == model.modelId,
                        canUse = configured && !state.busy,
                        testing = testingModel == model.modelId,
                        onTest = { testModel(model.modelId) },
                        onUse = {
                            if (!state.chooseProviderModel(
                                    ProviderType.CUSTOM,
                                    modelId = model.modelId,
                                    customProviderId = provider.id,
                                )
                            ) {
                                note = state.graph.providerMessage.value
                                    ?: state.toast
                                    ?: "切换失败：请检查该供应商配置"
                            } else {
                                note = "当前模型已切换到 ${model.label}"
                            }
                        },
                        onToggle = {
                            state.graph.setCustomProviderModelEnabled(provider.id, model.modelId, it)
                        },
                        onEdit = { editing = model; adding = false },
                        onDelete = {
                            state.graph.removeCustomProviderModel(provider.id, model.modelId)
                            note = "已删除 ${model.label}"
                        },
                    )
                    if (index < models.lastIndex) HLine(Modifier.padding(horizontal = 12.dp))
                }
                if (models.isEmpty()) {
                    Text(
                        "还没有模型；添加至少一个模型后即可切换使用。",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.text2,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
        }

        Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                .background(palette.raised),
        ) {
            HLine()
            Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                note?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = palette.text2)
                    Spacer(Modifier.height(6.dp))
                }
                if (state.busy) {
                    Text(
                        "任务进行中，供应商设置已锁定（请等待任务结束）。",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.text2,
                    )
                    Spacer(Modifier.height(6.dp))
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (configured) {
                        ActionButton("清除 Key", ActionLevel.TEXT, !state.busy) {
                            if (state.graph.clearCustomProviderKey(provider.id)) {
                                apiKey = ""
                                editingKey = false
                                revealKey = false
                                configured = false
                                note = "已清除 ${provider.name} 的 API Key"
                                if (isActive) {
                                    // 当前供应商没有 Key 就无法装配，回退到离线示意。
                                    state.chooseProviderModel(ProviderType.MOCK)
                                }
                                onChanged()
                            } else {
                                note = "清除失败：无法写入本地凭据文件"
                            }
                        }
                    }
                    Spacer(Modifier.weight(1f))
                    ActionButton(
                        if (isActive) "保存" else "保存并切换",
                        ActionLevel.PRIMARY,
                        enabled = !state.busy && (configured || apiKey.isNotBlank()),
                    ) {
                        val cleanName = name.trim()
                        val cleanUrl = baseUrl.trim()
                        when {
                            cleanName.isEmpty() -> note = "名称不能为空"
                            cleanUrl.isEmpty() -> note = "Base URL 不能为空"
                            else -> {
                                val updated = provider.copy(name = cleanName, baseUrl = cleanUrl)
                                if (!state.graph.updateCustomProvider(updated)) {
                                    note = "保存失败：无法写入本地供应商配置"
                                } else {
                                    val ok = saveProviderFromSettings(
                                        state,
                                        ProviderType.CUSTOM,
                                        apiKey,
                                        cleanUrl,
                                        provider.id,
                                    )
                                    note = if (ok) {
                                        apiKey = ""
                                        editingKey = false
                                        revealKey = false
                                        configured = state.graph.isCustomConfigured(provider.id)
                                        onChanged()
                                        "已保存（模型 ${state.graph.modelId()}）"
                                    } else {
                                        state.graph.providerMessage.value ?: "保存失败：请检查 Base URL 与 API Key"
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        if (adding || editing != null) {
            Box(
                Modifier.fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.55f))
                    .clickable { adding = false; editing = null },
            ) {
                Box(
                    Modifier.fillMaxSize().padding(24.dp).verticalScroll(rememberScrollState()),
                    contentAlignment = Alignment.Center,
                ) {
                    if (adding) {
                        ModelConfigEditor(
                            title = "添加模型",
                            providerName = provider.name,
                            initial = null,
                            existingModelIds = provider.models.map { it.modelId }.toSet(),
                            onCancel = { adding = false },
                            onSave = { draft ->
                                val ok = state.graph.addCustomProviderModel(provider.id, draft.toCustomProviderModel())
                                if (ok) adding = false
                                ok
                            },
                            modifier = Modifier.widthIn(max = 720.dp).consumeClicks(),
                        )
                    }
                    editing?.let { original ->
                        ModelConfigEditor(
                            title = "编辑模型配置",
                            providerName = provider.name,
                            initial = original.toDraft(),
                            existingModelIds = provider.models.map { it.modelId }.toSet(),
                            onCancel = { editing = null },
                            onSave = { draft ->
                                val ok = state.graph.updateCustomProviderModel(
                                    provider.id,
                                    original.modelId,
                                    draft.toCustomProviderModel(),
                                )
                                if (ok) editing = null
                                ok
                            },
                            modifier = Modifier.widthIn(max = 720.dp).consumeClicks(),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CustomProviderModelRow(
    model: CustomProviderModel,
    isCurrent: Boolean,
    canUse: Boolean,
    testing: Boolean,
    onTest: () -> Unit,
    onUse: () -> Unit,
    onToggle: (Boolean) -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    val palette = QianyanTheme.palette
    val switchable = model.enabled && canUse && !isCurrent
    Row(
        Modifier.fillMaxWidth().padding(start = 12.dp, end = 8.dp, top = 9.dp, bottom = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier.weight(1f)
                .then(
                    if (switchable) {
                        Modifier.clip(RoundedCornerShape(QianyanShapes.r))
                            .hoverBackground(RoundedCornerShape(QianyanShapes.r))
                            .clickable { onUse() }
                    } else {
                        Modifier
                    },
                )
                .padding(vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                model.modelId,
                style = QianyanCodeStyle,
                color = if (model.enabled) palette.text else palette.text2,
                maxLines = 1,
                modifier = Modifier.weight(1f, fill = false),
            )
            contextWindowTag(model.contextWindow)?.let { tag ->
                Spacer(Modifier.width(6.dp))
                Tag(tag, palette.text2)
            }
            inputTypeTags(model.inputTypes).forEach { tag ->
                Spacer(Modifier.width(4.dp))
                Tag(tag, palette.text2)
            }
        }
        if (isCurrent) {
            Spacer(Modifier.width(8.dp))
            Pill("当前", palette.selection, palette.accent)
        }
        Spacer(Modifier.width(8.dp))
        ModelRowActions(
            testing = testing,
            onTest = onTest,
            onEdit = onEdit,
            onDelete = onDelete,
        )
        Spacer(Modifier.width(8.dp))
        SettingsSwitch(model.enabled) { onToggle(it) }
    }
}

@Composable
private fun ConnectionCard(content: @Composable ColumnScope.() -> Unit) {
    val palette = QianyanTheme.palette
    Column(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(QianyanShapes.r3))
            .background(palette.surface)
            .border(1.dp, palette.line, RoundedCornerShape(QianyanShapes.r3)),
        content = content,
    )
}

@Composable
private fun ConnectionRow(label: String, content: @Composable ColumnScope.() -> Unit) {
    val palette = QianyanTheme.palette
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            label,
            style = MaterialTheme.typography.bodyMedium,
            color = palette.text,
            modifier = Modifier.width(92.dp).padding(top = 7.dp),
        )
        Column(Modifier.weight(1f), content = content)
    }
}

@Composable
private fun ProviderDetail(
    state: DesktopAppState,
    provider: ProviderType,
    revision: Int,
    statusRevision: Int,
    onStatusChanged: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = QianyanTheme.palette
    val current by state.graph.provider.collectAsState()
    val effectiveModel by state.graph.effectiveModel.collectAsState()
    var apiKey by remember(provider) { mutableStateOf("") }
    var baseUrl by remember(provider, current) {
        val stored = if (provider == current) state.graph.baseUrl() else ""
        mutableStateOf(stored.ifBlank { state.graph.defaultBaseUrl(provider) })
    }
    var revealKey by remember(provider) { mutableStateOf(false) }
    var editingKey by remember(provider) { mutableStateOf(false) }
    var note by remember(provider) { mutableStateOf<String?>(null) }
    var configured by remember(provider, statusRevision) { mutableStateOf(state.graph.isConfigured(provider)) }
    val savedKey = remember(provider, configured, statusRevision) { state.graph.savedApiKey(provider) }
    val scope = rememberCoroutineScope()
    var testingModel by remember { mutableStateOf<String?>(null) }

    fun testModel(id: String) {
        if (testingModel != null) return
        testingModel = id
        state.toast("正在测试连接：$id")
        scope.launch {
            val result = withTimeoutOrNull(20_000) {
                withContext(Dispatchers.IO) { state.graph.testModelConnection(provider, id) }
            }
            testingModel = null
            state.toast(
                when {
                    result == null -> "连接超时：$id"
                    result.isSuccess -> "连接成功：$id"
                    else -> userFacingErrorText(result.exceptionOrNull()?.message) ?: "连接失败：$id"
                },
            )
        }
    }
    var adding by remember(provider) { mutableStateOf(false) }
    var editing by remember(provider) { mutableStateOf<CustomModel?>(null) }
    val isMock = provider == ProviderType.MOCK
    val section = remember(provider, revision, effectiveModel) {
        currentModelSection(
            provider = provider,
            currentModelId = effectiveModel,
            candidates = state.graph.customModels(provider),
            defaultModelId = state.graph.defaultModelId(provider),
        )
    }
    val models = remember(revision, provider) {
        state.graph.customModels().filter { it.provider == provider }
    }

    Box(modifier) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 84.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            ProviderGlyph(provider, size = 30.dp)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    providerLabel(provider),
                    style = MaterialTheme.typography.titleMedium,
                    color = palette.text,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    when {
                        isMock -> "离线示意 · 无需 Key"
                        configured -> "已配置 · 可直接使用"
                        else -> "未配置 · 保存 API Key 后可用"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.text2,
                )
            }
            if (provider == current) {
                Pill("当前使用", palette.selection, palette.accent)
            }
        }
        Spacer(Modifier.height(10.dp))

        if (!isMock) {
            ConnectionCard {
                ConnectionRow("Base URL") {
                    QuietField(
                        value = baseUrl,
                        onValueChange = { baseUrl = it },
                        modifier = Modifier.fillMaxWidth(),
                        placeholder = "留空用官方默认 · ${state.graph.defaultBaseUrl(provider)}",
                        minHeight = 30.dp,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        if (provider == current) {
                            "生效端点：${state.graph.baseUrl().ifBlank { state.graph.defaultBaseUrl(provider) }}"
                        } else {
                            "保存并切换后生效"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.text2,
                    )
                }
                HLine(Modifier.padding(start = 106.dp))
                ConnectionRow("API 格式") {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "Chat Completions（/chat/completions）",
                            style = MaterialTheme.typography.bodyMedium,
                            color = palette.text,
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(Modifier.width(8.dp))
                        Tag("只读", palette.text2)
                    }
                }
                HLine(Modifier.padding(start = 106.dp))
                ConnectionRow("API Key") {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (configured && !editingKey && apiKey.isEmpty()) {
                            MaskedKeyField(
                                text = if (revealKey) (savedKey ?: "•".repeat(16)) else "•".repeat(16),
                                modifier = Modifier.weight(1f),
                                onClick = { editingKey = true; apiKey = "" },
                            )
                        } else {
                            QuietField(
                                value = apiKey,
                                onValueChange = { apiKey = it },
                                modifier = Modifier.weight(1f),
                                placeholder = if (configured) "输入新 Key（留空保存则沿用）" else "sk-…",
                                visualTransformation = if (revealKey) VisualTransformation.None else PasswordVisualTransformation(),
                                minHeight = 30.dp,
                            )
                        }
                        if (editingKey && configured && apiKey.isEmpty()) {
                            Spacer(Modifier.width(6.dp))
                            Text(
                                "取消",
                                style = MaterialTheme.typography.labelMedium,
                                color = palette.text2,
                                modifier = Modifier.clip(RoundedCornerShape(QianyanShapes.r))
                                    .clickable { editingKey = false; revealKey = false }
                                    .padding(horizontal = 4.dp, vertical = 3.dp),
                            )
                        }
                        Spacer(Modifier.width(6.dp))
                        IconAction(if (revealKey) "隐藏 Key" else "显示 Key", onClick = { revealKey = !revealKey }) {
                            EyeGlyph(revealKey, palette.text2)
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier.size(6.dp).clip(CircleShape)
                                .background(if (configured) palette.add else palette.text2.copy(alpha = 0.5f)),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            if (configured) "已配置 Key" else "未配置 Key",
                            style = MaterialTheme.typography.labelSmall,
                            color = palette.text2,
                        )
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
        } else {
            Text(
                "离线示意稿：结构与持久化全部真实，AI 生成内容为确定性占位；不需要 API Key。",
                style = MaterialTheme.typography.bodySmall,
                color = palette.text2,
                modifier = Modifier.padding(bottom = 12.dp),
            )
        }

        if (!isMock) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "当前模型",
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.text2,
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    if (provider == current) section.currentLabel else "未在使用",
                    style = MaterialTheme.typography.labelMedium,
                    color = if (provider == current) palette.accent else palette.text2,
                    fontWeight = FontWeight.Medium,
                )
                if (provider == current) {
                    Spacer(Modifier.width(6.dp))
                    Text(section.currentModelId, style = MaterialTheme.typography.labelSmall, color = palette.text2)
                }
            }
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "模型列表",
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.text2,
                    modifier = Modifier.weight(1f),
                )
                ActionButton("＋ 添加模型", ActionLevel.SECONDARY, !state.busy) {
                    adding = true
                    editing = null
                }
            }
            Spacer(Modifier.height(6.dp))
            Column(
                Modifier.fillMaxWidth()
                    .clip(RoundedCornerShape(QianyanShapes.r2))
                    .background(palette.surface)
                    .border(1.dp, palette.line, RoundedCornerShape(QianyanShapes.r2)),
            ) {
                models.forEachIndexed { index, model ->
                    if (index > 0) HLine(Modifier.padding(horizontal = 12.dp))
                    CustomModelRow(
                        provider = provider,
                        model = model,
                        isCurrent = provider == current && effectiveModel == model.modelId,
                        canUse = configured && !state.busy,
                        testing = testingModel == model.modelId,
                        onTest = { testModel(model.modelId) },
                        onEdit = { editing = model; adding = false },
                        onToggle = { state.graph.setCustomModelEnabled(model.provider, model.modelId, it) },
                        onDelete = {
                            state.graph.removeCustomModel(model.provider, model.modelId)
                            note = "已删除 ${model.label}"
                            onStatusChanged()
                        },
                        onUse = {
                            if (!state.chooseProviderModel(provider, modelId = model.modelId)) {
                                note = state.graph.providerMessage.value
                                    ?: state.toast
                                    ?: "切换失败：请检查该供应商配置"
                            } else {
                                note = "当前模型已切换到 ${model.label}"
                            }
                        },
                    )
                }
                if (models.isEmpty()) {
                    Text(
                        "还没有自定义模型；可添加多个模型 ID 随时切换。",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.text2,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
        }
    }

    if (isMock) {
        if (provider != current) {
            Column(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                    .background(palette.raised),
            ) {
                HLine()
                Box(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                    ActionButton("切换到离线示意", ActionLevel.PRIMARY, !state.busy) {
                        if (!state.chooseProviderModel(ProviderType.MOCK)) {
                            note = state.toast ?: "切换失败"
                        }
                    }
                }
            }
        }
    } else {
        Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                .background(palette.raised),
        ) {
            HLine()
            Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                note?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = palette.text2)
                    Spacer(Modifier.height(6.dp))
                }
                if (state.busy) {
                    Text(
                        "任务进行中，供应商设置已锁定（请等待任务结束）。",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.text2,
                    )
                    Spacer(Modifier.height(6.dp))
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (configured) {
                        ActionButton("清除 Key", ActionLevel.TEXT, !state.busy) {
                            val attempt = runCatching { state.graph.clearApiKey(provider) }
                            if (attempt.getOrDefault(false)) {
                                apiKey = ""
                                editingKey = false
                                revealKey = false
                                configured = false
                                note = "已清除 ${providerLabel(provider)} 的 API Key"
                                onStatusChanged()
                            } else {
                                note = "清除失败：${state.graph.providerMessage.value ?: "无法写入本地凭据文件"}"
                            }
                        }
                    }
                    Spacer(Modifier.weight(1f))
                    ActionButton(
                        if (provider == current) "保存" else "保存并切换",
                        ActionLevel.PRIMARY,
                        enabled = !state.busy && (configured || apiKey.isNotBlank()),
                    ) {
                        val attempt = runCatching { saveProviderFromSettings(state, provider, apiKey, baseUrl) }
                        val ok = attempt.getOrDefault(false)
                        note = if (ok) {
                            apiKey = ""
                            editingKey = false
                            revealKey = false
                            configured = state.graph.isConfigured(provider)
                            onStatusChanged()
                            "已保存（模型 ${state.graph.modelId()}）"
                        } else {
                            state.graph.providerMessage.value ?: "保存失败：请检查 Key 与端点"
                        }
                    }
                }
            }
        }
        if (adding || editing != null) {
            Box(
                Modifier.fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.55f))
                    .clickable { adding = false; editing = null },
            ) {
                Box(
                    Modifier.fillMaxSize().padding(24.dp).verticalScroll(rememberScrollState()),
                    contentAlignment = Alignment.Center,
                ) {
                    if (adding) {
                        ModelConfigEditor(
                            title = "添加模型",
                            providerName = providerLabel(provider),
                            initial = null,
                            existingModelIds = models.map { it.modelId }.toSet(),
                            onCancel = { adding = false },
                            onSave = { draft ->
                                val ok = state.graph.addCustomModel(draft.toCustomModel(provider))
                                if (ok) adding = false
                                ok
                            },
                            modifier = Modifier.widthIn(max = 720.dp).consumeClicks(),
                        )
                    }
                    editing?.let { original ->
                        ModelConfigEditor(
                            title = "编辑模型配置",
                            providerName = providerLabel(provider),
                            initial = original.toDraft(),
                            existingModelIds = models.map { it.modelId }.toSet(),
                            onCancel = { editing = null },
                            onSave = { draft ->
                                val ok = state.graph.updateCustomModel(original, draft.toCustomModel(provider))
                                if (ok) editing = null
                                ok
                            },
                            modifier = Modifier.widthIn(max = 720.dp).consumeClicks(),
                        )
                    }
                }
            }
        }
    }
    }
}

@Composable
private fun CustomModelRow(
    provider: ProviderType,
    model: CustomModel,
    isCurrent: Boolean,
    canUse: Boolean,
    testing: Boolean,
    onTest: () -> Unit,
    onEdit: () -> Unit,
    onToggle: (Boolean) -> Unit,
    onDelete: () -> Unit,
    onUse: () -> Unit,
) {
    val palette = QianyanTheme.palette
    val switchable = model.enabled && canUse && !isCurrent
    Row(
        Modifier.fillMaxWidth().padding(start = 12.dp, end = 8.dp, top = 9.dp, bottom = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier.weight(1f)
                .then(
                    if (switchable) {
                        Modifier.clip(RoundedCornerShape(QianyanShapes.r))
                            .hoverBackground(RoundedCornerShape(QianyanShapes.r))
                            .clickable { onUse() }
                    } else {
                        Modifier
                    },
                )
                .padding(vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                model.modelId,
                style = QianyanCodeStyle,
                color = if (model.enabled) palette.text else palette.text2,
                maxLines = 1,
                modifier = Modifier.weight(1f, fill = false),
            )
            contextWindowTag(model.contextWindow)?.let { tag ->
                Spacer(Modifier.width(6.dp))
                Tag(tag, palette.text2)
            }
            inputTypeTags(model.inputTypes).forEach { tag ->
                Spacer(Modifier.width(4.dp))
                Tag(tag, palette.text2)
            }
        }
        if (isCurrent) {
            Spacer(Modifier.width(8.dp))
            Pill("当前", palette.selection, palette.accent)
        }
        Spacer(Modifier.width(8.dp))
        ModelRowActions(
            testing = testing,
            onTest = onTest,
            onEdit = onEdit,
            onDelete = onDelete,
        )
        Spacer(Modifier.width(8.dp))
        SettingsSwitch(model.enabled) { onToggle(it) }
    }
}

@Composable
private fun FieldLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = QianyanTheme.palette.text,
        modifier = modifier.padding(bottom = 5.dp),
    )
}

@Composable
private fun Pill(text: String, background: Color, foreground: Color) {
    Box(
        Modifier.clip(RoundedCornerShape(QianyanShapes.pill)).background(background)
            .padding(horizontal = 8.dp, vertical = 3.dp),
    ) {
        Text(text, style = MaterialTheme.typography.labelSmall, color = foreground)
    }
}

@Composable
private fun ModelConfigEditor(
    title: String,
    providerName: String,
    initial: ModelDraft?,
    existingModelIds: Set<String>,
    onCancel: () -> Unit,
    onSave: (ModelDraft) -> Boolean,
    modifier: Modifier = Modifier,
) {
    val palette = QianyanTheme.palette
    var modelId by remember(initial) { mutableStateOf(initial?.modelId ?: "") }
    var label by remember(initial) { mutableStateOf(initial?.label ?: "") }
    var smart by remember(initial) { mutableStateOf(initial?.smartConfig ?: true) }
    var contextWindow by remember(initial) { mutableStateOf(initial?.contextWindow ?: "") }
    var maxOutput by remember(initial) { mutableStateOf(initial?.maxOutputTokens ?: "") }
    var inputs by remember(initial) { mutableStateOf(initial?.inputTypes ?: listOf("文本")) }
    var capabilities by remember(initial) { mutableStateOf(initial?.capabilities ?: emptyList()) }
    var levels by remember(initial) { mutableStateOf(initial?.reasoningLevels ?: DEFAULT_REASONING_LEVELS) }
    var mapping by remember(initial) { mutableStateOf(initial?.reasoningMapping ?: "") }
    var advanced by remember(initial) { mutableStateOf(initial?.smartConfig == false) }
    var addingLevel by remember(initial) { mutableStateOf(false) }
    var newLevel by remember(initial) { mutableStateOf("") }
    var error by remember(initial) { mutableStateOf<String?>(null) }

    fun resetForm() {
        smart = true
        contextWindow = ""
        maxOutput = ""
        inputs = listOf("文本")
        capabilities = emptyList()
        levels = DEFAULT_REASONING_LEVELS
        mapping = ""
        advanced = false
        addingLevel = false
        newLevel = ""
        error = null
    }

    Column(
        modifier.fillMaxWidth()
            .clip(RoundedCornerShape(QianyanShapes.r3))
            .background(palette.raised)
            .border(1.dp, palette.lineStrong, RoundedCornerShape(QianyanShapes.r3))
            .padding(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                title,
                style = MaterialTheme.typography.titleMedium,
                color = palette.text,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.weight(1f))
            Text(
                "×",
                style = MaterialTheme.typography.titleMedium,
                color = palette.text2,
                modifier = Modifier.clip(RoundedCornerShape(QianyanShapes.r))
                    .clickable { onCancel() }
                    .padding(horizontal = 8.dp, vertical = 2.dp),
            )
        }
        Text(providerName, style = MaterialTheme.typography.labelSmall, color = palette.text2)
        Spacer(Modifier.height(8.dp))

        Row(
            Modifier.fillMaxWidth().padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("智能配置", style = MaterialTheme.typography.bodyMedium, color = palette.text)
            Spacer(Modifier.width(6.dp))
            HelpDot()
            Spacer(Modifier.weight(1f))
            SettingsSwitch(smart) { on ->
                smart = on
                if (on) advanced = false
            }
        }
        HintText("开启时使用供应商默认推理参数；关闭后按下方等级/映射发送。")
        Spacer(Modifier.height(6.dp))

        FieldLabel("模型 ID")
        QuietField(
            value = modelId,
            onValueChange = { modelId = it },
            modifier = Modifier.fillMaxWidth(),
            placeholder = "例如 deepseek-v4-pro",
        )
        Spacer(Modifier.height(4.dp))
        HintText("列表与对话中展示的模型标识；保存后不可与同供应商现有模型重复。")
        Spacer(Modifier.height(10.dp))

        FieldLabel("上下文窗口")
        QuietField(
            value = contextWindow,
            onValueChange = { contextWindow = it },
            modifier = Modifier.fillMaxWidth(),
            placeholder = "例如 1000000",
        )
        Spacer(Modifier.height(4.dp))
        HintText("模型一次可处理的上下文容量，单位为 Token；用于界面标注。")
        Spacer(Modifier.height(10.dp))

        FieldLabel("最大输出 Token")
        QuietField(
            value = maxOutput,
            onValueChange = { maxOutput = it },
            modifier = Modifier.fillMaxWidth(),
            placeholder = "例如 64000",
        )
        Spacer(Modifier.height(4.dp))
        HintText("会作为请求的最大输出 Token；参考模型实际上限填写。")
        Spacer(Modifier.height(10.dp))

        Row(
            Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(QianyanShapes.r))
                .clickable { advanced = !advanced }
                .padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(if (advanced) "▴" else "▾", style = MaterialTheme.typography.bodySmall, color = palette.text2)
            Spacer(Modifier.width(6.dp))
            Text("高级配置", style = MaterialTheme.typography.bodyMedium, color = palette.text, fontWeight = FontWeight.Medium)
        }

        if (advanced) {
            FieldLabel("输入类型")
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                ConfigChip("文本", selected = true, locked = true) { }
                listOf("图片", "视频", "PDF").forEach { type ->
                    ConfigChip(type, selected = type in inputs) {
                        inputs = toggleIn(inputs, type)
                    }
                }
            }
            Spacer(Modifier.height(10.dp))

            FieldLabel("模型能力")
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("结构化输出", "原生联网搜索", "对话中系统消息").forEach { cap ->
                    ConfigChip(cap, selected = cap in capabilities) {
                        capabilities = toggleIn(capabilities, cap)
                    }
                }
            }
            Spacer(Modifier.height(10.dp))

            Row(verticalAlignment = Alignment.CenterVertically) {
                FieldLabel("推理等级（从低到高）", modifier = Modifier.weight(1f))
                Text(
                    "点击可移除",
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.text2,
                )
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                levels.forEach { level ->
                    ConfigChip(level, selected = true) {
                        if (levels.size > 1) levels = levels - level
                    }
                }
                Box(
                    Modifier.size(30.dp).clip(RoundedCornerShape(QianyanShapes.r))
                        .border(1.dp, palette.line, RoundedCornerShape(QianyanShapes.r))
                        .clickable { addingLevel = !addingLevel },
                    contentAlignment = Alignment.Center,
                ) {
                    Text("＋", style = MaterialTheme.typography.bodyMedium, color = palette.text2)
                }
            }
            if (addingLevel) {
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    QuietField(
                        value = newLevel,
                        onValueChange = { newLevel = it },
                        modifier = Modifier.weight(1f),
                        placeholder = "新增等级名称（例如 minimal）",
                    )
                    Spacer(Modifier.width(8.dp))
                    ActionButton("添加", ActionLevel.SECONDARY, true) {
                        val value = newLevel.trim()
                        if (value.isNotEmpty() && value !in levels) {
                            levels = levels + value
                            newLevel = ""
                            addingLevel = false
                        }
                    }
                }
            }
            Spacer(Modifier.height(10.dp))

            FieldLabel("推理参数映射")
            QuietField(
                value = mapping,
                onValueChange = { mapping = it },
                modifier = Modifier.fillMaxWidth(),
                placeholder = "例如 {\"low\":{\"reasoning_effort\":\"low\"}}",
                singleLine = false,
                minHeight = 56.dp,
            )
            Spacer(Modifier.height(4.dp))
            HintText("关闭智能配置后，按当前推理等级把对应字段合并进请求体。")
        }

        error?.let {
            Spacer(Modifier.height(8.dp))
            Text(it, style = MaterialTheme.typography.bodySmall, color = palette.del)
        }
        Spacer(Modifier.height(12.dp))

        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            ActionButton("重置表单", ActionLevel.TEXT, true) { resetForm() }
            Spacer(Modifier.weight(1f))
            ActionButton("取消", ActionLevel.TEXT, true, onCancel)
            Spacer(Modifier.width(8.dp))
            ActionButton("保存", ActionLevel.PRIMARY, true) {
                val id = modelId.trim()
                error = when {
                    id.isEmpty() -> "模型 ID 不能为空"
                    id == ModelProfile.MOCK.id -> "离线示意模型不在自定义清单中"
                    id != initial?.modelId && id in existingModelIds -> "该供应商下已有相同模型 ID"
                    contextWindow.isNotBlank() && contextWindow.trim().toLongOrNull() == null ->
                        "上下文窗口必须是数字"
                    maxOutput.isNotBlank() && maxOutput.trim().toLongOrNull() == null ->
                        "最大输出 Token 必须是数字"
                    !smart && mapping.isNotBlank() && !isValidReasoningMapping(mapping) ->
                        "推理参数映射必须是 {等级: {字段: 值}} 的 JSON 对象"
                    else -> null
                }
                if (error == null) {
                    val ok = onSave(
                        ModelDraft(
                            modelId = id,
                            label = label.trim().ifEmpty { id },
                            enabled = initial?.enabled ?: true,
                            smartConfig = smart,
                            contextWindow = contextWindow.trim(),
                            maxOutputTokens = maxOutput.trim(),
                            inputTypes = inputs,
                            capabilities = capabilities,
                            reasoningLevels = levels,
                            reasoningMapping = mapping.trim(),
                        ),
                    )
                    if (!ok) error = "保存失败，请检查清单文件权限"
                }
            }
        }
    }
}

private fun toggleIn(list: List<String>, value: String): List<String> =
    if (value in list) list - value else list + value

@Composable
private fun MaskedKeyField(text: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val palette = QianyanTheme.palette
    val shape = RoundedCornerShape(QianyanShapes.r2)
    Box(
        modifier.clip(shape).background(palette.soft)
            .border(1.dp, palette.line, shape)
            .clickable { onClick() }
            .padding(horizontal = 12.dp, vertical = 9.dp),
    ) {
        Text(text, style = MaterialTheme.typography.bodyMedium, color = palette.text, maxLines = 1)
    }
}

@Composable
private fun EyeGlyph(revealed: Boolean, tint: Color) {
    Canvas(Modifier.size(15.dp)) {
        val d = density
        val stroke = 1.2f * d
        val eye = Path().apply {
            moveTo(1.5f * d, 7.5f * d)
            quadraticBezierTo(7.5f * d, 1.8f * d, 13.5f * d, 7.5f * d)
            quadraticBezierTo(7.5f * d, 13.2f * d, 1.5f * d, 7.5f * d)
            close()
        }
        drawPath(eye, tint, style = Stroke(stroke))
        drawCircle(tint, radius = 1.8f * d, center = Offset(7.5f * d, 7.5f * d))
        if (revealed) {
            drawLine(
                tint,
                Offset(2.5f * d, 12.5f * d),
                Offset(12.5f * d, 2.5f * d),
                strokeWidth = stroke,
                cap = StrokeCap.Round,
            )
        }
    }
}

@Composable
private fun ModelRowActions(
    testing: Boolean,
    onTest: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    val palette = QianyanTheme.palette
    IconAction("测试连接", onTest, enabled = !testing) {
        SlidersGlyph(if (testing) palette.accent else palette.text)
    }
    Spacer(Modifier.width(4.dp))
    IconAction("编辑", onEdit) { PencilGlyph(palette.text) }
    Spacer(Modifier.width(4.dp))
    IconAction("删除", onDelete) { TrashGlyph(palette.text) }
}

@Composable
private fun IconAction(
    description: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    content: @Composable () -> Unit,
) {
    val shape = RoundedCornerShape(QianyanShapes.r)
    Box(
        Modifier.size(28.dp).clip(shape)
            .then(
                if (enabled) {
                    Modifier.hoverBackground(shape).clickable { onClick() }
                } else {
                    Modifier
                },
            )
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        content()
    }
}

@Composable
private fun SlidersGlyph(tint: Color) {
    Canvas(Modifier.size(18.dp)) {
        val d = density
        val stroke = 1.8f * d
        fun p(x: Float, y: Float) = Offset(x * d, y * d)
        val rows = listOf(4.5f to 10.5f, 9f to 6f, 13.5f to 12f)
        rows.forEach { (y, knobX) ->
            drawLine(tint, p(2.5f, y), p(15.5f, y), strokeWidth = stroke, cap = StrokeCap.Round)
            drawCircle(tint, radius = 2f * d, center = p(knobX, y))
        }
    }
}

@Composable
private fun PencilGlyph(tint: Color) {
    Canvas(Modifier.size(18.dp)) {
        val d = density
        val stroke = 1.8f * d
        fun p(x: Float, y: Float) = Offset(x * d, y * d)
        // 笔身（两段平行线 + 尾端），笔尖收在左下角
        drawLine(tint, p(4.5f, 13.5f), p(13.5f, 4.5f), strokeWidth = stroke, cap = StrokeCap.Round)
        drawLine(tint, p(6.5f, 15.5f), p(15.5f, 6.5f), strokeWidth = stroke, cap = StrokeCap.Round)
        drawLine(tint, p(4.5f, 13.5f), p(6.5f, 15.5f), strokeWidth = stroke, cap = StrokeCap.Round)
        drawLine(tint, p(13.5f, 4.5f), p(15.5f, 6.5f), strokeWidth = stroke, cap = StrokeCap.Round)
        drawLine(tint, p(4.5f, 13.5f), p(2.5f, 16.5f), strokeWidth = stroke, cap = StrokeCap.Round)
        drawLine(tint, p(6.5f, 15.5f), p(2.5f, 16.5f), strokeWidth = stroke, cap = StrokeCap.Round)
    }
}

@Composable
private fun TrashGlyph(tint: Color) {
    Canvas(Modifier.size(18.dp)) {
        val d = density
        val stroke = 1.8f * d
        fun p(x: Float, y: Float) = Offset(x * d, y * d)
        drawLine(tint, p(2.5f, 4.8f), p(15.5f, 4.8f), strokeWidth = stroke, cap = StrokeCap.Round)
        drawLine(tint, p(7f, 2.5f), p(11f, 2.5f), strokeWidth = stroke, cap = StrokeCap.Round)
        drawRoundRect(
            color = tint,
            topLeft = p(4f, 6.2f),
            size = Size(10f * d, 9.3f * d),
            cornerRadius = androidx.compose.ui.geometry.CornerRadius(1.6f * d),
            style = Stroke(stroke),
        )
        drawLine(tint, p(7.5f, 8.5f), p(7.5f, 13.2f), strokeWidth = stroke, cap = StrokeCap.Round)
        drawLine(tint, p(10.5f, 8.5f), p(10.5f, 13.2f), strokeWidth = stroke, cap = StrokeCap.Round)
    }
}

private fun isValidReasoningMapping(raw: String): Boolean {
    val root = runCatching { Json.parseToJsonElement(raw) as? JsonObject }.getOrNull() ?: return false
    return root.isNotEmpty() && root.values.all { it is JsonObject }
}

@Composable
private fun HintText(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelSmall,
        color = QianyanTheme.palette.text2,
    )
}

@Composable
private fun HelpDot() {
    val palette = QianyanTheme.palette
    Box(
        Modifier.size(14.dp).clip(CircleShape).border(1.dp, palette.lineStrong, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Text("?", style = MaterialTheme.typography.labelSmall, color = palette.text2)
    }
}

@Composable
private fun ConfigChip(
    label: String,
    selected: Boolean,
    locked: Boolean = false,
    onClick: () -> Unit,
) {
    val palette = QianyanTheme.palette
    val shape = RoundedCornerShape(QianyanShapes.r)
    Row(
        Modifier.clip(shape)
            .background(if (selected) palette.soft else Color.Transparent)
            .border(1.dp, if (selected) palette.lineStrong else palette.line, shape)
            .then(if (locked) Modifier else Modifier.clickable { onClick() })
            .padding(horizontal = 9.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(14.dp).clip(RoundedCornerShape(3.dp))
                .background(if (selected) palette.accent else Color.Transparent)
                .border(1.dp, if (selected) palette.accent else palette.lineStrong, RoundedCornerShape(3.dp)),
            contentAlignment = Alignment.Center,
        ) {
            if (selected) {
                Text("✓", style = MaterialTheme.typography.labelSmall, color = Color.White, fontWeight = FontWeight.Bold)
            }
        }
        Spacer(Modifier.width(6.dp))
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
            color = if (selected) palette.text else palette.text2,
        )
        if (locked) {
            Spacer(Modifier.width(4.dp))
            Text("锁", style = MaterialTheme.typography.labelSmall, color = palette.text2)
        }
    }
}
