package com.qianyan.app.desktop.ui.workspace

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.qianyan.app.desktop.ui.ActionButton
import com.qianyan.app.desktop.ui.ActionLevel
import com.qianyan.app.desktop.ui.DesktopAppState
import com.qianyan.app.desktop.ui.HLine
import com.qianyan.app.desktop.ui.ProviderGlyph
import com.qianyan.app.desktop.ui.ProviderInitialBadge
import com.qianyan.app.desktop.ui.hoverBackground
import com.qianyan.app.desktop.ui.importTxtFromPicker
import com.qianyan.app.desktop.ui.providerLabel
import com.qianyan.app.desktop.ui.settings.SETTINGS_MODELS_SECTION
import com.qianyan.app.desktop.ui.settings.SETTINGS_PROVIDER_SECTION
import com.qianyan.app.desktop.ui.shortcutLabel
import com.qianyan.app.desktop.ui.theme.QianyanCodeStyle
import com.qianyan.app.desktop.ui.theme.QianyanElevation
import com.qianyan.app.desktop.ui.theme.QianyanShapes
import com.qianyan.app.desktop.ui.theme.QianyanTheme
import com.qianyan.provider.ProviderType
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * 创作工作区的多行任务输入框与底部工具栏。
 *
 * 工具栏只放真实可控的入口：添加（含真实 TXT 导入）、模型选择、发送。
 * 模型菜单是三级选择：厂商 → 模型 → 思考强度（选择模型/强度都经 DesktopGraph.saveProviderConfig，
 * 触发容器整体重建）；思考强度按厂商能力分形态，离线示意不发送任何思考参数。
 */
@Composable
fun TaskComposer(
    state: DesktopAppState,
    value: String,
    onValueChange: (String) -> Unit,
    onSubmit: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = QianyanTheme.palette
    var focused by remember { mutableStateOf(false) }
    // 主输入区：暖白静默底 + 大圆角 + 极轻投影——视觉上是明确的"主操作区"，而不是普通表单
    val shape = RoundedCornerShape(QianyanShapes.window)

    Column(
        modifier.fillMaxWidth()
            .shadow(QianyanElevation.Composer, shape, clip = false)
            .clip(shape)
            .background(palette.soft)
            .border(1.dp, if (focused) palette.accent else palette.line, shape)
            .padding(start = 15.dp, end = 15.dp, top = 15.dp, bottom = 10.dp),
    ) {
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = false,
            textStyle = MaterialTheme.typography.bodyLarge.copy(
                fontSize = 14.5.sp,
                lineHeight = 26.sp,
                color = palette.text,
            ),
            cursorBrush = SolidColor(palette.accent),
            modifier = Modifier.fillMaxWidth()
                .heightIn(min = 94.dp, max = 220.dp)
                .onFocusChanged { focused = it.isFocused }
                .onPreviewKeyEvent { event ->
                    if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    // 普通 Enter 只换行：中文输入法用 Enter 选词时不得误提交任务。
                    val sendChord = event.isCtrlPressed || event.isMetaPressed
                    if (event.key == Key.Enter && sendChord && value.isNotBlank() && !state.busy) {
                        onSubmit()
                        true
                    } else {
                        false
                    }
                },
            decorationBox = { inner ->
                Box(Modifier.fillMaxWidth().heightIn(min = 94.dp)) {
                    if (value.isEmpty()) {
                        Text(
                            "描述你的故事，或直接写下第一句……",
                            style = MaterialTheme.typography.bodyLarge.copy(fontSize = 14.5.sp, lineHeight = 26.sp),
                            color = palette.text3,
                        )
                    }
                    inner()
                }
            },
        )

        Spacer(Modifier.height(7.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            AddMenu(state)
            Spacer(Modifier.width(2.dp))
            Spacer(Modifier.weight(1f))
            ProviderMarker(state)
            Spacer(Modifier.width(6.dp))
            ModelMenu(state)
            Spacer(Modifier.width(4.dp))
            SendButton(
                busy = state.busy,
                onClick = {
                    when {
                        state.busy -> Unit
                        value.isBlank() -> state.toast("请先输入内容，再发送")
                        else -> onSubmit()
                    }
                },
            )
        }
    }
}

/** 发送：暖蓝主按钮（↑）；空输入点击只提示，不提交。 */
@Composable
private fun SendButton(busy: Boolean, onClick: () -> Unit) {
    val palette = QianyanTheme.palette
    Box(
        Modifier
            .width(33.dp)
            .height(33.dp)
            .clip(RoundedCornerShape(QianyanShapes.r3))
            .background(palette.accent)
            .clickable(enabled = !busy) { onClick() },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            if (busy) "…" else "↑",
            style = MaterialTheme.typography.titleMedium,
            color = palette.onAccent,
        )
    }
}

/* ---------------- 添加 ---------------- */

@Composable
private fun AddMenu(state: DesktopAppState) {
    val palette = QianyanTheme.palette
    var open by remember { mutableStateOf(false) }

    Box {
        ActionButton("＋ 添加上下文", ActionLevel.TEXT, !state.busy) { open = true }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }, modifier = Modifier.width(280.dp)) {
            Text(
                "添加",
                style = MaterialTheme.typography.labelSmall,
                color = palette.text3,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
            )
            HLine()
            DropdownMenuItem(
                text = { Text("导入 TXT…", style = MaterialTheme.typography.bodyLarge, color = palette.text) },
                onClick = {
                    open = false
                    state.importTxtFromPicker()
                },
            )
            DropdownMenuItem(
                text = {
                    Column {
                        Text("添加上下文…", style = MaterialTheme.typography.bodyLarge, color = palette.text2)
                        Text(
                            "未接入 · 当前任务自动使用所选章节",
                            style = MaterialTheme.typography.labelSmall,
                            color = palette.text3,
                        )
                    }
                },
                // 不再用「点了没反应的禁用项」：明确提示未接入，但绝不把用户输入变成 Agent 任务
                onClick = {
                    open = false
                    state.toast("「添加上下文」暂未接入；当前任务会自动使用所选章节")
                },
            )
        }
    }
}

/* ---------------- Provider 状态（原左栏页脚的诚实标记） ---------------- */

/**
 * 「已配置 / 未配置 / 离线示意」唯一常驻标记：只有已配置的真实 Provider 才点绿点，
 * MOCK 是离线示意，不得显示成在线模型的样子。
 */
@Composable
private fun ProviderMarker(state: DesktopAppState) {
    val palette = QianyanTheme.palette
    val provider by state.graph.provider.collectAsState()
    val displayName by state.graph.providerDisplayName.collectAsState()
    val configured = provider != ProviderType.MOCK && state.graph.isConfigured(provider)
    val text = when {
        provider == ProviderType.MOCK -> "离线示意"
        configured -> "可用"
        else -> "未配置"
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier.size(7.dp).clip(CircleShape)
                .background(if (configured) palette.add else palette.text3.copy(alpha = 0.5f)),
        )
        Spacer(Modifier.width(6.dp))
        Text(
            "$displayName · $text",
            style = MaterialTheme.typography.labelSmall,
            color = palette.text3,
            maxLines = 1,
        )
    }
}

/* ---------------- 模型（三级：厂商 → 模型 → 思考强度） ---------------- */

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ModelMenu(state: DesktopAppState) {
    val palette = QianyanTheme.palette
    val current by state.graph.provider.collectAsState()
    val effectiveModel by state.graph.effectiveModel.collectAsState()
    val effort by state.graph.effectiveReasoningEffort.collectAsState()
    val revision by state.graph.customModelsRevision.collectAsState()
    val customRevision by state.graph.customProvidersRevision.collectAsState()
    val customProviders = remember(customRevision) { state.graph.customProviders() }
    val activeCustomId by state.graph.customProviderId.collectAsState()
    val displayName by state.graph.providerDisplayName.collectAsState()
    var open by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var showProviders by remember { mutableStateOf(false) }
    val models = remember(revision, customRevision, current) { state.graph.customModels(current) }
    val openModelManagement: () -> Unit = {
        showProviders = false
        open = false
        state.openSettingsSection(SETTINGS_MODELS_SECTION)
    }
    val filtered = models.filter {
        query.isBlank() || it.label.contains(query, ignoreCase = true) || it.modelId.contains(query, ignoreCase = true)
    }

    Box {
        ActionButton("$effectiveModel  ⌄", ActionLevel.TEXT, !state.busy) { open = true }
        DropdownMenu(
            expanded = open,
            onDismissRequest = { open = false; query = ""; showProviders = false },
            modifier = Modifier.width(380.dp),
            shape = RoundedCornerShape(QianyanShapes.r3),
            containerColor = palette.raised,
            tonalElevation = 0.dp,
            shadowElevation = 16.dp,
            border = BorderStroke(1.dp, palette.lineStrong),
        ) {
            Column(Modifier.padding(vertical = 8.dp)) {
                if (showProviders) {
                    MenuRow(onClick = { showProviders = false }) {
                        Text(
                            "‹  厂商",
                            style = MaterialTheme.typography.titleSmall,
                            color = palette.text,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    MenuDivider()
                    MenuSectionLabel("内置供应商")
                    listOf(ProviderType.MOCK, ProviderType.DEEPSEEK, ProviderType.MIMO).forEach { type ->
                        val configured = type == ProviderType.MOCK || state.graph.isConfigured(type)
                        val status = when {
                            type == ProviderType.MOCK -> "无需 Key"
                            configured -> "可用"
                            else -> "未配置"
                        }
                        MenuRow(
                            onClick = {
                                when {
                                    state.busy -> state.toast("任务进行中，暂时不能切换模型")
                                    !configured -> {
                                        showProviders = false
                                        open = false
                                        state.openSettingsSection(SETTINGS_PROVIDER_SECTION, type)
                                        state.toast("请先配置 ${providerLabel(type)} 的 API Key")
                                    }
                                    type != current -> {
                                        showProviders = false
                                        state.chooseProviderModel(type)
                                    }
                                    else -> showProviders = false
                                }
                            },
                        ) {
                            ProviderGlyph(type)
                            Spacer(Modifier.width(9.dp))
                            Text(
                                providerLabel(type),
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (type == current) palette.text else palette.text2,
                                modifier = Modifier.weight(1f),
                            )
                            Box(
                                Modifier.clip(RoundedCornerShape(6.dp)).background(palette.soft)
                                    .padding(horizontal = 6.dp, vertical = 2.dp),
                            ) {
                                Text(
                                    if (type == ProviderType.MOCK) "离线" else "API",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = palette.text3,
                                )
                            }
                            Spacer(Modifier.width(8.dp))
                            Text(status, style = MaterialTheme.typography.labelSmall, color = palette.text3)
                            if (type == current) {
                                Spacer(Modifier.width(6.dp))
                                Text("✓", style = MaterialTheme.typography.labelMedium, color = palette.accent)
                            }
                        }
                    }
                    if (customProviders.isNotEmpty()) {
                        MenuSectionLabel("自定义供应商")
                        customProviders.forEach { custom ->
                            val configured = state.graph.isCustomConfigured(custom.id)
                            val isActive = current == ProviderType.CUSTOM && activeCustomId == custom.id
                            MenuRow(
                                onClick = {
                                    showProviders = false
                                    if (!isActive) {
                                        open = false
                                        // 未配置时由统一入口引导到设置并预选该供应商。
                                        state.chooseProviderModel(
                                            ProviderType.CUSTOM,
                                            customProviderId = custom.id,
                                        )
                                    }
                                },
                            ) {
                                ProviderInitialBadge(custom.name)
                                Spacer(Modifier.width(9.dp))
                                Text(
                                    custom.name,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = if (isActive) palette.text else palette.text2,
                                    modifier = Modifier.weight(1f),
                                    maxLines = 1,
                                )
                                Box(
                                    Modifier.clip(RoundedCornerShape(6.dp)).background(palette.soft)
                                        .padding(horizontal = 6.dp, vertical = 2.dp),
                                ) {
                                    Text(
                                        "API",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = palette.text3,
                                    )
                                }
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    if (configured) "可用" else "未配置",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = palette.text3,
                                )
                                if (isActive) {
                                    Spacer(Modifier.width(6.dp))
                                    Text("✓", style = MaterialTheme.typography.labelMedium, color = palette.accent)
                                }
                            }
                        }
                    }
                    MenuDivider()
                    MenuRow(onClick = openModelManagement) {
                        Text(
                            "管理模型",
                            style = MaterialTheme.typography.bodyMedium,
                            color = palette.text2,
                            modifier = Modifier.weight(1f),
                        )
                        Text("›", style = MaterialTheme.typography.labelLarge, color = palette.text3)
                    }
                } else {
                // 厂商头：点击展开二级厂商页。
                Row(
                    Modifier.fillMaxWidth()
                        .clip(RoundedCornerShape(QianyanShapes.r2))
                        .clickable { showProviders = true }
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (current == ProviderType.CUSTOM) {
                        ProviderInitialBadge(displayName)
                    } else {
                        ProviderGlyph(current)
                    }
                    Spacer(Modifier.width(8.dp))
                    Text(
                        if (current == ProviderType.MOCK) displayName else "$displayName API",
                        style = MaterialTheme.typography.titleSmall,
                        color = palette.text,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                    )
                    Spacer(Modifier.width(8.dp))
                    Box(
                        Modifier.clip(RoundedCornerShape(6.dp)).background(palette.soft)
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    ) {
                        Text(
                            if (current == ProviderType.MOCK) "离线" else "API",
                            style = MaterialTheme.typography.labelSmall,
                            color = palette.text3,
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    Text(
                        effectiveModel,
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.text3,
                        maxLines = 1,
                    )
                    Spacer(Modifier.width(6.dp))
                    Text("›", style = MaterialTheme.typography.labelLarge, color = palette.text3)
                }

                MenuDivider()

                // 模型 + 搜索
                Row(
                    Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, top = 8.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("模型", style = MaterialTheme.typography.labelSmall, color = palette.text3)
                    Spacer(Modifier.width(10.dp))
                    Row(
                        Modifier.weight(1f).height(28.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(palette.soft)
                            .border(1.dp, palette.line, RoundedCornerShape(8.dp))
                            .padding(horizontal = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        SearchGlyph(palette.text3)
                        Spacer(Modifier.width(6.dp))
                        BasicTextField(
                            value = query,
                            onValueChange = { query = it },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodySmall.copy(color = palette.text2),
                            cursorBrush = SolidColor(palette.accent),
                            modifier = Modifier.weight(1f),
                            decorationBox = { inner ->
                                if (query.isEmpty()) {
                                    Text(
                                        "搜索模型…",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = palette.text3,
                                    )
                                }
                                inner()
                            },
                        )
                    }
                }

                when {
                    current == ProviderType.MOCK -> MenuRow(onClick = { open = false }) {
                        Text(
                            "离线示意：不提供模型选择",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.text3,
                        )
                    }

                    models.isEmpty() -> MenuRow(
                        onClick = {
                            open = false
                            if (current == ProviderType.CUSTOM) {
                                state.openSettingsSection(
                                    SETTINGS_PROVIDER_SECTION,
                                    ProviderType.CUSTOM,
                                    activeCustomId,
                                )
                            } else {
                                state.openSettingsSection(SETTINGS_MODELS_SECTION)
                            }
                            state.toast("请在「设置 · 模型设置」中添加或启用模型")
                        },
                    ) {
                        Text(
                            if (current == ProviderType.CUSTOM) "该供应商还没有模型，去设置添加"
                            else "清单为空，在「设置 · 模型」中添加",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.text3,
                            modifier = Modifier.weight(1f),
                        )
                        Text("›", style = MaterialTheme.typography.labelMedium, color = palette.text3)
                    }

                    filtered.isEmpty() -> MenuRow(onClick = {}) {
                        Text(
                            "没有匹配「$query」的模型",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.text3,
                        )
                    }

                    else -> filtered.forEach { model ->
                        val isCurrent = model.modelId == effectiveModel
                        MenuRow(
                            onClick = {
                                open = false
                                query = ""
                                if (!isCurrent) {
                                    state.chooseProviderModel(
                                        current,
                                        modelId = model.modelId,
                                        customProviderId = if (current == ProviderType.CUSTOM) activeCustomId else null,
                                    )
                                }
                            },
                        ) {
                            Text(
                                model.label,
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (isCurrent) palette.text else palette.text2,
                                modifier = Modifier.weight(1f),
                                maxLines = 1,
                            )
                            Text(
                                model.modelId,
                                style = MaterialTheme.typography.labelSmall,
                                color = palette.text3,
                                maxLines = 1,
                            )
                            if (isCurrent) {
                                Spacer(Modifier.width(6.dp))
                                Text("✓", style = MaterialTheme.typography.labelMedium, color = palette.accent)
                            }
                        }
                    }
                }

                MenuDivider()

                // 思考强度：绿→蓝渐变轨道 + 白色圆点；档位仍按厂商真实能力。
                val note = reasoningNote(current)
                if (note != null) {
                    MenuRow(
                        onClick = {
                            open = false
                            state.toast(note)
                        },
                    ) {
                        Text(note, style = MaterialTheme.typography.bodySmall, color = palette.text3)
                    }
                } else {
                    val choices = reasoningChoices(current)
                    val committed = effectiveChoice(current, effort)
                    val committedIndex = choices.indexOfFirst { it.effort == committed }.coerceAtLeast(0)
                    val scope = rememberCoroutineScope()
                    var sliderValue by remember(current, open) { mutableFloatStateOf(committedIndex.toFloat()) }
                    var labelIndex by remember(current, open) { mutableIntStateOf(committedIndex) }
                    var snapJob by remember(current, open) { mutableStateOf<Job?>(null) }
                    LaunchedEffect(committedIndex) {
                        labelIndex = committedIndex
                        snapJob?.cancel()
                        snapJob = scope.launch {
                            animate(
                                initialValue = sliderValue,
                                targetValue = committedIndex.toFloat(),
                                animationSpec = spring(dampingRatio = 1f, stiffness = 260f),
                            ) { value, _ -> sliderValue = value }
                        }
                    }
                    // 最高档（DeepSeek「最高」/ MiMo「开启」）轨道上显示粒子流动。
                    val atMax = choices.lastIndex > 0 && labelIndex >= choices.lastIndex
                    val flowTransition = rememberInfiniteTransition(label = "thinking-flow")
                    val flowPhase by flowTransition.animateFloat(
                        initialValue = 0f,
                        targetValue = 1f,
                        animationSpec = infiniteRepeatable(
                            animation = tween(durationMillis = 2400, easing = LinearEasing),
                        ),
                        label = "thinking-flow-phase",
                    )
                    val flowAlpha by animateFloatAsState(
                        targetValue = if (atMax) 1f else 0f,
                        animationSpec = tween(durationMillis = 320),
                        label = "thinking-flow-alpha",
                    )
                    Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp)) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "思考强度",
                                style = MaterialTheme.typography.labelSmall,
                                color = palette.text3,
                            )
                            Spacer(Modifier.width(8.dp))
                            AnimatedContent(
                                targetState = labelIndex,
                                transitionSpec = {
                                    val forward = targetState > initialState
                                    (slideInVertically { h -> if (forward) h else -h } + fadeIn()) togetherWith
                                        (slideOutVertically { h -> if (forward) -h else h } + fadeOut())
                                },
                                label = "thinking-strength-label",
                            ) { index ->
                                Text(
                                    choices[index].label,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = palette.accent,
                                    fontWeight = FontWeight.Medium,
                                )
                            }
                            Spacer(Modifier.weight(1f))
                            Box(
                                Modifier.clip(RoundedCornerShape(6.dp)).background(palette.soft)
                                    .padding(horizontal = 7.dp, vertical = 2.dp),
                            ) {
                                Text("Ctrl+T", style = QianyanCodeStyle, color = palette.text3)
                            }
                        }
                        Spacer(Modifier.height(4.dp))
                        Slider(
                            value = sliderValue,
                            onValueChange = { value ->
                                // 拖动时连续跟随手指，不做档位跳变。
                                snapJob?.cancel()
                                sliderValue = value
                                labelIndex = value.roundToInt().coerceIn(0, choices.lastIndex)
                            },
                            onValueChangeFinished = {
                                val snapped = sliderValue.roundToInt().coerceIn(0, choices.lastIndex)
                                labelIndex = snapped
                                snapJob?.cancel()
                                snapJob = scope.launch {
                                    animate(
                                        initialValue = sliderValue,
                                        targetValue = snapped.toFloat(),
                                        animationSpec = spring(dampingRatio = 0.9f, stiffness = 300f),
                                    ) { value, _ -> sliderValue = value }
                                    val target = choices[snapped].effort
                                    if (target != committed) {
                                        state.chooseProviderModel(current, reasoningEffort = target)
                                    }
                                }
                            },
                            valueRange = 0f..choices.lastIndex.toFloat(),
                            steps = 0,
                            enabled = !state.busy,
                            colors = SliderDefaults.colors(
                                thumbColor = Color.White,
                                activeTrackColor = Color.Transparent,
                                inactiveTrackColor = Color.Transparent,
                                activeTickColor = Color.Transparent,
                                inactiveTickColor = Color.Transparent,
                            ),
                            thumb = {
                                Box(
                                    Modifier.size(34.dp).clip(CircleShape)
                                        .background(Color.White)
                                        .border(1.dp, Color.Black.copy(alpha = 0.08f), CircleShape),
                                )
                            },
                            track = { slider ->
                                val start = slider.valueRange.start
                                val end = slider.valueRange.endInclusive
                                val fraction = if (end > start) {
                                    ((slider.value - start) / (end - start)).coerceIn(0f, 1f)
                                } else {
                                    0f
                                }
                                Canvas(Modifier.fillMaxWidth().height(24.dp)) {
                                    val w = size.width
                                    val h = size.height
                                    val radius = h / 2f
                                    drawRoundRect(
                                        color = palette.soft,
                                        size = Size(w, h),
                                        cornerRadius = CornerRadius(radius),
                                    )
                                    if (fraction > 0f) {
                                        clipRect(right = w * fraction) {
                                            drawRoundRect(
                                                brush = Brush.horizontalGradient(
                                                    colors = listOf(
                                                        Color(0xFF34C759),
                                                        Color(0xFF32ADE6),
                                                        Color(0xFF0A84FF),
                                                    ),
                                                    startX = 0f,
                                                    endX = w,
                                                ),
                                                size = Size(w, h),
                                                cornerRadius = CornerRadius(radius),
                                            )
                                        }
                                    }
                                    val stopCount = choices.lastIndex
                                    if (stopCount > 1) {
                                        val dot = Color.White.copy(alpha = 0.5f)
                                        for (i in 1 until stopCount) {
                                            val p = i.toFloat() / stopCount
                                            drawCircle(
                                                dot,
                                                radius = 3.dp.toPx(),
                                                center = Offset(w * p, h / 2f),
                                            )
                                        }
                                    }
                                    if (flowAlpha > 0.01f) {
                                        val count = 16
                                        val band = h * 0.15f
                                        for (i in 0 until count) {
                                            val t = (flowPhase + i / count.toFloat()) % 1f
                                            val x = t * w
                                            val y = h / 2f + sin(t * 2f * PI.toFloat() + i * 1.7f) * band
                                            val core = (1.15f + (i % 3) * 0.5f).dp.toPx()
                                            val breathe = 0.75f + 0.25f * sin(t * PI.toFloat())
                                            val fade = sin(t * PI.toFloat()).coerceAtLeast(0f)
                                            val a = flowAlpha * (0.25f + 0.75f * fade)
                                            val streak = (6f + (i % 4) * 3.5f).dp.toPx()
                                            drawLine(
                                                color = Color(0xFFBFEAFF).copy(alpha = 0.5f * a),
                                                start = Offset((x - streak).coerceAtLeast(0f), y),
                                                end = Offset(x, y),
                                                strokeWidth = core * 1.2f,
                                                cap = StrokeCap.Round,
                                            )
                                            drawCircle(
                                                color = Color(0xFF7CC8FF).copy(alpha = 0.28f * a),
                                                radius = core * 2.6f * breathe,
                                                center = Offset(x, y),
                                            )
                                            drawCircle(
                                                color = Color.White.copy(alpha = 0.92f * a),
                                                radius = core * breathe,
                                                center = Offset(x, y),
                                            )
                                        }
                                    }
                                }
                            },
                            modifier = Modifier.fillMaxWidth().height(60.dp),
                        )
                    }
                }

                MenuDivider()
                MenuRow(onClick = openModelManagement) {
                    Text(
                        "模型管理",
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.text2,
                        modifier = Modifier.weight(1f),
                    )
                    Text("›", style = MaterialTheme.typography.labelLarge, color = palette.text3)
                }
                }
            }
        }
    }
}

@Composable
private fun SearchGlyph(tint: Color) {
    Canvas(Modifier.size(12.dp)) {
        val d = density
        val stroke = 1.3f * d
        drawCircle(tint, radius = 4f * d, center = Offset(5f * d, 5f * d), style = Stroke(stroke))
        drawLine(tint, Offset(8.2f * d, 8.2f * d), Offset(11f * d, 11f * d), strokeWidth = stroke)
    }
}

@Composable
private fun MenuSectionLabel(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelSmall,
        color = QianyanTheme.palette.text3,
        modifier = Modifier.padding(start = 14.dp, end = 14.dp, top = 8.dp, bottom = 2.dp),
    )
}

@Composable
private fun MenuDivider() {
    HLine(Modifier.padding(horizontal = 14.dp, vertical = 5.dp))
}

@Composable
private fun MenuRow(onClick: () -> Unit, content: @Composable RowScope.() -> Unit) {
    val shape = RoundedCornerShape(QianyanShapes.r)
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 6.dp)
            .clip(shape)
            .hoverBackground(shape)
            .clickable { onClick() }
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}
