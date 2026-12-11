package com.qianyan.app.desktop.ui.workspace

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.qianyan.app.desktop.ui.ActionButton
import com.qianyan.app.desktop.ui.ActionLevel
import com.qianyan.app.desktop.ui.DesktopAppState
import com.qianyan.app.desktop.ui.ErrorState
import com.qianyan.app.desktop.ui.HLine
import com.qianyan.app.desktop.ui.LoadingState
import com.qianyan.app.desktop.ui.PanelToggle
import com.qianyan.app.desktop.ui.SectionLabel
import com.qianyan.app.desktop.ui.Tag
import com.qianyan.app.desktop.ui.formatCount
import com.qianyan.app.desktop.ui.hoverBackground
import com.qianyan.app.desktop.ui.importTxtFromPicker
import com.qianyan.app.desktop.ui.preview
import com.qianyan.app.desktop.ui.shortTime
import com.qianyan.app.desktop.ui.statusLabel
import com.qianyan.app.desktop.ui.statusTint
import com.qianyan.app.desktop.ui.taskTypeLabel
import com.qianyan.app.desktop.ui.theme.QianyanCodeStyle
import com.qianyan.app.desktop.ui.theme.QianyanDimens
import com.qianyan.app.desktop.ui.theme.QianyanShapes
import com.qianyan.app.desktop.ui.theme.QianyanTheme
import com.qianyan.app.desktop.ui.userFacingErrorText
import com.qianyan.model.change.DiffLineKind
import com.qianyan.model.context.ContextSourceKind
import com.qianyan.model.log.AgentLogStatus
import com.qianyan.model.workspace.InspectorActivityView
import com.qianyan.model.workspace.InspectorChangeView
import com.qianyan.model.workspace.InspectorContextView
import com.qianyan.model.workspace.InspectorTaskContextState
import com.qianyan.model.workspace.InspectorTaskContextView
import com.qianyan.model.workspace.InspectorTaskView
import com.qianyan.model.workspace.WorkspaceInspectorView
import com.qianyan.model.workspace.WorkspaceObjectKind
import kotlinx.coroutines.launch

/**
 * Context Inspector（右栏；**只读投影**）。
 *
 * 桌面 UI 四页：`任务 / 上下文 / 活动 / 修改`。
 * 领域侧三标签（[com.qianyan.model.workspace.InspectorTab]）保持 LOCKED 不变；「任务」只是桌面端的只读总览，
 * 不派生不同检查器、不创建任务、不发起 LLM 调用。
 * 展示只使用**普通作者能理解的字段**：内部字段（packId / packVersion / 预算 / 版本号 /
 * 内部 ID / 指纹）一律不显示。
 */
@Composable
fun ContextInspector(
    app: DesktopAppState,
    width: Dp = QianyanDimens.Inspector,
    modifier: Modifier = Modifier,
) {
    val palette = QianyanTheme.palette
    val c = app.workspace
    val scope = rememberCoroutineScope()

    Column(
        modifier.width(width).fillMaxHeight().background(palette.bg),
    ) {
        InspectorHeader(app, c)
        InspectorTabBar(c)
        HLine()

        val view = c.view
        when {
            c.projectId == null -> InspectorWelcome(app)

            c.loading && view == null -> Column(Modifier.padding(QianyanDimens.Gutter)) {
                LoadingState()
            }

            c.message != null -> Column(Modifier.padding(QianyanDimens.Gutter)) {
                ErrorState(c.message, onRetry = { scope.launch { c.load() } })
            }

            c.selection == null -> InspectorCenteredEmpty(
                title = "未选择对象",
                hint = "从上方选择一个对象后，这里会显示它的上下文与修改。",
            )

            view == null -> Column(Modifier.padding(QianyanDimens.Gutter)) {
                LoadingState()
            }

            else -> Column(
                Modifier.fillMaxWidth().weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = QianyanDimens.Gutter, vertical = 12.dp),
            ) {
                when (c.pane) {
                    InspectorPane.TASK -> TaskTab(app, view)
                    InspectorPane.CONTEXT -> ContextTab(view)
                    InspectorPane.ACTIVITY -> ActivityTab(view.activities)
                    InspectorPane.CHANGES -> ChangesTab(app, view)
                }
                Spacer(Modifier.height(18.dp))
            }
        }
    }
}

/* ---------------- 标题 + 当前对象 + 收起 ---------------- */

@Composable
private fun InspectorHeader(app: DesktopAppState, c: WorkspaceController) {
    val palette = QianyanTheme.palette
    val subtitle = when {
        c.projectId == null -> "未打开作品"
        c.selection == null -> "未选择对象"
        else -> workspaceKindLabel(c.selection!!.kind)
    }
    Row(
        Modifier.fillMaxWidth().height(54.dp)
            .padding(start = QianyanDimens.Gutter, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                "检查器",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = palette.text,
            )
            Spacer(Modifier.height(1.dp))
            Text(
                subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = palette.text3,
                maxLines = 1,
            )
        }
        IconTile(
            onClick = { app.toggle(PanelToggle.INSPECTOR) },
        ) {
            PanelGlyph(tint = palette.text3, size = 14.dp)
        }
    }
}

@Composable
private fun IconTile(
    onClick: () -> Unit,
    content: @Composable () -> Unit,
) {
    val shape = RoundedCornerShape(QianyanShapes.r)
    Box(
        Modifier.size(28.dp).clip(shape)
            .hoverBackground(shape)
            .clickable { onClick() },
        contentAlignment = Alignment.Center,
    ) {
        content()
    }
}

/** 侧栏图标（细线面板轮廓）；收起按钮与空态共用。 */
@Composable
private fun PanelGlyph(tint: Color, size: Dp) {
    Canvas(Modifier.size(size)) {
        val stroke = 1.2.dp.toPx()
        val inset = 1.dp.toPx()
        drawRoundRect(
            color = tint,
            topLeft = Offset(inset, inset),
            size = Size(this.size.width - inset * 2, this.size.height - inset * 2),
            cornerRadius = CornerRadius(3.dp.toPx()),
            style = Stroke(stroke),
        )
        drawLine(
            color = tint,
            start = Offset(this.size.width * 0.62f, inset + stroke),
            end = Offset(this.size.width * 0.62f, this.size.height - inset - stroke),
            strokeWidth = stroke,
        )
    }
}

/* ---------------- 四页胶囊标签 ---------------- */

@Composable
private fun InspectorTabBar(c: WorkspaceController) {
    val palette = QianyanTheme.palette
    val tabs = listOf(
        InspectorPane.TASK to "任务",
        InspectorPane.CONTEXT to "上下文",
        InspectorPane.ACTIVITY to "活动",
        InspectorPane.CHANGES to "修改",
    )
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
            .padding(horizontal = QianyanDimens.Gutter, vertical = 7.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        tabs.forEach { (pane, label) ->
            val on = c.pane == pane
            val source = remember { MutableInteractionSource() }
            val hovered by source.collectIsHoveredAsState()
            Text(
                label,
                style = MaterialTheme.typography.bodySmall,
                fontWeight = if (on) FontWeight.Medium else FontWeight.Normal,
                color = when {
                    on -> palette.accent
                    hovered -> palette.text
                    else -> palette.text2
                },
                modifier = Modifier
                    .clip(RoundedCornerShape(QianyanShapes.r))
                    .background(
                        when {
                            on -> palette.selection
                            hovered -> palette.hover
                            else -> Color.Transparent
                        },
                    )
                    .clickable(interactionSource = source, indication = null) { c.selectPane(pane) }
                    .padding(horizontal = 10.dp, vertical = 6.dp),
            )
        }
    }
}

/* ---------------- 空态 ---------------- */

@Composable
private fun InspectorWelcome(app: DesktopAppState) {
    val palette = QianyanTheme.palette
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp, vertical = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        InspectorArt()
        Spacer(Modifier.height(14.dp))
        Text(
            "还没有打开作品",
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            color = palette.text,
        )
        Spacer(Modifier.height(5.dp))
        Text(
            "打开作品或导入 TXT 后，这里会显示任务、上下文与修改记录。",
            style = MaterialTheme.typography.bodySmall,
            color = palette.text3,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(14.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ActionButton("新建作品", ActionLevel.PRIMARY, !app.busy) { app.createNovelOpen = true }
            ActionButton("导入 TXT", ActionLevel.SECONDARY, !app.busy) { app.importTxtFromPicker() }
        }
        Spacer(Modifier.height(16.dp))
        InspectorCard {
            HintRow("任务", "当前任务、队列与待审批")
            HLine(Modifier.padding(vertical = 7.dp))
            HintRow("上下文", "本次任务带入的事实与来源")
            HLine(Modifier.padding(vertical = 7.dp))
            HintRow("修改", "本会话提案与已提交历史")
        }
    }
}

@Composable
private fun InspectorArt() {
    val palette = QianyanTheme.palette
    Canvas(Modifier.size(104.dp, 80.dp)) {
        val stroke = 1.4.dp.toPx()
        drawRoundRect(
            color = palette.lineStrong,
            topLeft = Offset(10.dp.toPx(), 8.dp.toPx()),
            size = Size(58.dp.toPx(), 42.dp.toPx()),
            cornerRadius = CornerRadius(10.dp.toPx()),
            style = Stroke(stroke),
        )
        drawRoundRect(
            color = palette.accent.copy(alpha = 0.14f),
            topLeft = Offset(30.dp.toPx(), 26.dp.toPx()),
            size = Size(58.dp.toPx(), 42.dp.toPx()),
            cornerRadius = CornerRadius(10.dp.toPx()),
        )
        drawRoundRect(
            color = palette.accent.copy(alpha = 0.55f),
            topLeft = Offset(30.dp.toPx(), 26.dp.toPx()),
            size = Size(58.dp.toPx(), 42.dp.toPx()),
            cornerRadius = CornerRadius(10.dp.toPx()),
            style = Stroke(stroke),
        )
        val line = palette.accent.copy(alpha = 0.35f)
        drawLine(line, Offset(40.dp.toPx(), 40.dp.toPx()), Offset(74.dp.toPx(), 40.dp.toPx()), 1.dp.toPx())
        drawLine(line, Offset(40.dp.toPx(), 49.dp.toPx()), Offset(64.dp.toPx(), 49.dp.toPx()), 1.dp.toPx())
        drawCircle(palette.accent, radius = 2.5.dp.toPx(), center = Offset(78.dp.toPx(), 58.dp.toPx()))
    }
}

@Composable
private fun HintRow(title: String, desc: String) {
    val palette = QianyanTheme.palette
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(6.dp).clip(CircleShape).background(palette.accent.copy(alpha = 0.65f)))
        Spacer(Modifier.width(9.dp))
        Column {
            Text(title, style = MaterialTheme.typography.bodySmall, color = palette.text, fontWeight = FontWeight.Medium)
            Text(desc, style = MaterialTheme.typography.labelSmall, color = palette.text3)
        }
    }
}

@Composable
private fun InspectorCenteredEmpty(title: String, hint: String) {
    val palette = QianyanTheme.palette
    Column(
        Modifier.fillMaxSize().padding(horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            Modifier.size(38.dp).clip(RoundedCornerShape(QianyanShapes.r2)).background(palette.soft),
            contentAlignment = Alignment.Center,
        ) {
            PanelGlyph(tint = palette.text3, size = 16.dp)
        }
        Spacer(Modifier.height(12.dp))
        Text(title, style = MaterialTheme.typography.bodyMedium, color = palette.text2)
        Spacer(Modifier.height(4.dp))
        Text(
            hint,
            style = MaterialTheme.typography.bodySmall,
            color = palette.text3,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun InspectorEmpty(title: String, hint: String) {
    Column(
        Modifier.fillMaxWidth().padding(vertical = 18.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(title, style = MaterialTheme.typography.bodyMedium, color = QianyanTheme.palette.text3)
        Spacer(Modifier.height(4.dp))
        Text(
            hint,
            style = MaterialTheme.typography.bodySmall,
            color = QianyanTheme.palette.text3,
            textAlign = TextAlign.Center,
        )
    }
}

/* ---------------- 卡片容器 ---------------- */

@Composable
private fun InspectorCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val palette = QianyanTheme.palette
    Column(
        modifier.fillMaxWidth()
            .clip(RoundedCornerShape(QianyanShapes.r3))
            .background(palette.raised)
            .border(1.dp, palette.line, RoundedCornerShape(QianyanShapes.r3))
            .padding(13.dp),
        content = content,
    )
}

/* ---------------- 任务（只读总览） ---------------- */

@Composable
private fun TaskTab(app: DesktopAppState, view: WorkspaceInspectorView) {
    val palette = QianyanTheme.palette
    val model by app.graph.effectiveModel.collectAsState()

    Column(Modifier.fillMaxWidth()) {
        val task = view.task
        if (task != null) {
            TaskCard(task)
        } else {
            SectionLabel("当前任务")
            InspectorCard {
                Text("暂无任务", style = MaterialTheme.typography.bodyMedium, color = palette.text2)
                Spacer(Modifier.height(3.dp))
                Text(
                    "在「创作」页下达任务后，这里会显示任务进度与队列。",
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.text3,
                )
            }
        }
        Spacer(Modifier.height(14.dp))

        view.taskContext?.let {
            TaskContextBlock(it)
            Spacer(Modifier.height(14.dp))
        }

        SectionLabel("活动记录")
        if (view.activities.isEmpty()) {
            InspectorEmpty("暂无活动", "任务运行后，这里会按时间显示阶段与工具记录。")
        } else {
            ActivityTimeline(view.activities.reversed().take(4), compact = true)
        }
        Spacer(Modifier.height(14.dp))

        SectionLabel("待审批")
        PendingGatesSection(app, view.pendingGateCount, view.pendingGates)
        Spacer(Modifier.height(14.dp))

        SectionLabel("本会话提案（内存，重启清空）")
        // M-27：提案生命周期挂提交事实（既有 committedByArtifact 查询），两个「本会话提案」区共用投影。
        val proposals = com.qianyan.app.desktop.ui.sessionProposalItems(view.changes) { change ->
            app.container.commits.committedByArtifact(change.artifactId) != null
        }
        if (proposals.isEmpty()) {
            Text("本会话暂无提案", style = MaterialTheme.typography.bodySmall, color = palette.text3)
        } else {
            val first = proposals.last()
            InspectorCard {
                Text(
                    first.change.title.ifBlank { first.change.summary },
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.text,
                    maxLines = 2,
                )
                Spacer(Modifier.height(5.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Tag(first.tag, palette.text2)
                    Spacer(Modifier.width(6.dp))
                    Text(shortTime(first.change.createdAt), style = QianyanCodeStyle, color = palette.text3)
                }
                if (proposals.size > 1) {
                    Spacer(Modifier.height(5.dp))
                    Text("另有 ${proposals.size - 1} 项", style = MaterialTheme.typography.labelSmall, color = palette.text3)
                }
            }
        }
        Spacer(Modifier.height(14.dp))

        SectionLabel("任务信息")
        InspectorCard {
            FieldLine("发起方式", "手动")
            FieldLine("模型", model)
            val taskChapter = app.lastAgentRequest
                ?.takeIf { it.projectId == app.projectId }
                ?.activeChapterId
                ?.let { chapterId ->
                    app.workspace.candidates.firstOrNull { it.selection.chapterId == chapterId }?.label
                }
            taskChapter?.let { FieldLine("任务章节", it) }
            FieldLine(
                "状态",
                when {
                    app.busy -> "运行中"
                    task != null -> statusLabel(task.taskStatus)
                    app.lastAgentResult != null -> "最近任务已结束"
                    else -> "暂无任务"
                },
                if (app.busy) palette.accent else palette.text2,
            )
        }
    }
}

@Composable
private fun TaskCard(task: InspectorTaskView) {
    val palette = QianyanTheme.palette
    SectionLabel("当前任务")
    InspectorCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Tag(taskTypeLabel(task.taskType), palette.text2)
            Spacer(Modifier.width(6.dp))
            Tag(statusLabel(task.taskStatus), statusTint(task.taskStatus))
            Spacer(Modifier.weight(1f))
            Text("${(task.progress * 100).toInt()}%", style = QianyanCodeStyle, color = palette.text3)
        }
        Spacer(Modifier.height(9.dp))
        ProgressBar(task.progress)
        Spacer(Modifier.height(10.dp))
        if (task.queueStatus != null) FieldLine("队列", statusLabel(task.queueStatus))
        if (task.attempt != null) FieldLine("尝试", "${task.attempt}/${task.maxAttempts ?: 0}")
        task.lastError?.takeIf { it.isNotBlank() }?.let {
            Spacer(Modifier.height(4.dp))
            Text(preview(it, 80), style = MaterialTheme.typography.bodySmall, color = palette.del, maxLines = 3)
        }
    }
}

@Composable
private fun ProgressBar(value: Float) {
    val palette = QianyanTheme.palette
    val fraction = value.coerceIn(0f, 1f)
    Box(
        Modifier.fillMaxWidth().height(6.dp)
            .clip(RoundedCornerShape(QianyanShapes.pill))
            .background(palette.soft),
    ) {
        if (fraction > 0f) {
            Box(
                Modifier.fillMaxWidth(fraction).fillMaxHeight()
                    .clip(RoundedCornerShape(QianyanShapes.pill))
                    .background(palette.accent),
            )
        }
    }
}

/** 活动时间只显示时:分（来自真实记录，不做推测）。 */
private fun activityTime(instant: kotlinx.datetime.Instant): String =
    shortTime(instant).substringAfter(' ', shortTime(instant)).take(5)

/* ---------------- 上下文 ---------------- */

@Composable
private fun ContextTab(view: WorkspaceInspectorView) {
    val palette = QianyanTheme.palette
    Column(Modifier.fillMaxWidth()) {
        if (view.currentFacts.isNotEmpty()) {
            SectionLabel("当前事实 · 只读")
            InspectorCard {
                view.currentFacts.forEach { fact -> FieldLine(fact.label, fact.value) }
            }
            Spacer(Modifier.height(14.dp))
        }
        // A2 才会提供真实任务 Pack；4B.1a 固定为 null。
        view.context?.let { ContextPackBlock(it) }
        if (view.context == null && view.currentFacts.isEmpty()) {
            InspectorEmpty("暂无内容", "当前对象没有可展示的当前事实或任务上下文。")
        }
    }
}

/** 4B.1a：任务上下文占位。只显示契约文案，不显示伪造的 Pack / 版本号 / 条目。 */
@Composable
private fun TaskContextBlock(context: InspectorTaskContextView) {
    val palette = QianyanTheme.palette
    SectionLabel("任务上下文")
    InspectorCard {
        Text(
            context.message,
            style = MaterialTheme.typography.bodySmall,
            color = if (context.state == InspectorTaskContextState.PACK_AVAILABLE) palette.text2 else palette.text3,
        )
        context.taskId?.let {
            Spacer(Modifier.height(4.dp))
            FieldLine("任务", preview(it.value, 18))
        }
        context.sessionId?.let {
            Spacer(Modifier.height(2.dp))
            FieldLine("会话", preview(it.value, 18))
        }
    }
}

/** A2 的真实 Pack 投影；4B.1a 不产生该分支。 */
@Composable
private fun ContextPackBlock(context: InspectorContextView) {
    val palette = QianyanTheme.palette
    if (context.notices.isNotEmpty()) {
        InspectorCard {
            context.notices.forEachIndexed { index, notice ->
                if (index > 0) Spacer(Modifier.height(5.dp))
                Text(notice, style = MaterialTheme.typography.bodySmall, color = palette.text3)
            }
        }
        Spacer(Modifier.height(14.dp))
    }
    if (context.groups.isEmpty()) {
        InspectorEmpty("暂无内容", "当前对象没有可进入 Context 的来源。")
        return
    }
    context.groups.forEach { group ->
        SectionLabel("${group.title} · ${group.entries.size}")
        InspectorCard {
            // Context 条目的内容可能是**结构化引用**（内部标识 / key=value 记录）。
            // 这类内容不展示（§15：不把内部字段与 ID 暴露给作者）；散文内容照常展示。
            val prose = group.entries.filterNot { looksStructured(it.preview) }
            if (group.source in STRUCTURAL_SOURCES || prose.isEmpty()) {
                Text("结构化引用 · 内部标识不展示", style = MaterialTheme.typography.bodySmall, color = palette.text3)
            } else {
                prose.forEachIndexed { index, entry ->
                    if (index > 0) Spacer(Modifier.height(8.dp))
                    Text(
                        entry.preview.ifBlank { "（无预览）" },
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.text2,
                        maxLines = 5,
                    )
                }
            }
        }
        Spacer(Modifier.height(14.dp))
    }
}

/**
 * 判断一段 Context 预览是否为**结构化记录**（而非散文）。
 *
 * 判定：包含 `标识符=` 形式，或包含 GUID 形态的长标识。
 * 只影响展示（不改变 Context 内容），用于隐藏内部字段与 ID。
 */
private fun looksStructured(text: String): Boolean {
    if (text.isBlank()) return true
    if (Regex("""[A-Za-z_][A-Za-z0-9_]*=""").containsMatchIn(text)) return true
    if (Regex("""[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}""").containsMatchIn(text)) return true
    return false
}

/** 内容是结构化元数据（而非散文）的来源：不把内部字段展示给作者。 */
private val STRUCTURAL_SOURCES = setOf(
    ContextSourceKind.PROJECT,
    ContextSourceKind.PROJECT_STATE,
    ContextSourceKind.NOVEL,
)

@Composable
private fun FieldLine(label: String, value: String, tint: Color = QianyanTheme.palette.text2) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.Top) {
        Text(
            label,
            style = MaterialTheme.typography.bodySmall,
            color = QianyanTheme.palette.text3,
            modifier = Modifier.width(52.dp),
        )
        Text(value, style = MaterialTheme.typography.bodySmall, color = tint, modifier = Modifier.weight(1f))
    }
}

/* ---------------- 活动 ---------------- */

@Composable
private fun ActivityTab(activities: List<InspectorActivityView>) {
    if (activities.isEmpty()) {
        InspectorEmpty("暂无内容", "该项目还没有 Agent / Tool 行为记录。")
        return
    }
    Column(Modifier.fillMaxWidth()) {
        SectionLabel("执行活动 · ${activities.size}")
        ActivityTimeline(activities.reversed(), compact = false)
    }
}

@Composable
private fun ActivityTimeline(activities: List<InspectorActivityView>, compact: Boolean) {
    val palette = QianyanTheme.palette
    Column(Modifier.fillMaxWidth()) {
        activities.forEachIndexed { index, activity ->
            val last = index == activities.lastIndex
            val hasError = activity.error?.isNotBlank() == true
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                Column(
                    Modifier.width(12.dp).fillMaxHeight(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Spacer(Modifier.height(6.dp))
                    Box(
                        Modifier.size(7.dp).clip(CircleShape)
                            .background(
                                when {
                                    activity.status == AgentLogStatus.RUNNING -> palette.accent
                                    hasError -> palette.del
                                    else -> palette.lineStrong
                                },
                            ),
                    )
                    if (!last) {
                        Box(
                            Modifier.width(1.dp).weight(1f)
                                .background(palette.line),
                        )
                    }
                }
                Spacer(Modifier.width(9.dp))
                Column(
                    Modifier.weight(1f)
                        .padding(bottom = if (last) 0.dp else 14.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            activity.title,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (hasError) palette.del else palette.text,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        if (!compact) {
                            Spacer(Modifier.width(8.dp))
                            Text(activityTime(activity.startedAt), style = QianyanCodeStyle, color = palette.text3)
                        }
                    }
                    if (compact) {
                        Spacer(Modifier.height(2.dp))
                        Text(activityTime(activity.startedAt), style = QianyanCodeStyle, color = palette.text3)
                    }
                    val summary = activity.summary?.takeIf { it.isNotBlank() && it != activity.title }
                    summary?.let {
                        Spacer(Modifier.height(3.dp))
                        Text(
                            preview(it, 90),
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.text2,
                            maxLines = if (compact) 2 else 3,
                        )
                    }
                    activity.toolCalls.forEach { call ->
                        Spacer(Modifier.height(3.dp))
                        Text(
                            "工具 · ${call.toolName} · ${statusLabel(call.status.name)}",
                            style = QianyanCodeStyle,
                            color = palette.text3,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    activity.error?.let { raw ->
                        val friendly = userFacingErrorText(raw) ?: return@let
                        Spacer(Modifier.height(3.dp))
                        Text(
                            friendly,
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.del,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

/* ---------------- 修改（I9 待确认 + I10 历史） ---------------- */

@Composable
private fun ChangesTab(app: DesktopAppState, view: WorkspaceInspectorView) {
    val palette = QianyanTheme.palette
    Column(Modifier.fillMaxWidth()) {
        SectionLabel("待审批")
        PendingGatesSection(app, view.pendingGateCount, view.pendingGates)
        Spacer(Modifier.height(14.dp))

        // M-27：与「任务」页「本会话提案」区共用同一生命周期投影（sessionProposalItems）。
        val proposals = com.qianyan.app.desktop.ui.sessionProposalItems(view.changes) { change ->
            app.container.commits.committedByArtifact(change.artifactId) != null
        }
        SectionLabel("本会话提案（内存，重启清空） · ${proposals.size}")
        if (proposals.isEmpty()) {
            InspectorEmpty("暂无内容", "本会话还没有提案。")
        }
        proposals.reversed().forEach { item ->
            ChangeBlock(item)
            Spacer(Modifier.height(10.dp))
        }

        Spacer(Modifier.height(4.dp))
        SectionLabel("已提交历史 · ${view.history.size}")
        if (view.history.isEmpty()) {
            InspectorEmpty("暂无内容", "还没有提交记录。")
        }
        view.history.reversed().forEach { entry ->
            InspectorCard {
                Text(entry.title, style = MaterialTheme.typography.bodySmall, color = palette.text2, maxLines = 2)
                Spacer(Modifier.height(3.dp))
                Text(
                    statusLabel(entry.operation.name) + "  ·  " + shortTime(entry.createdAt) +
                        (entry.revertedHistoryId?.let { "  ·  回退提交" } ?: ""),
                    style = QianyanCodeStyle,
                    color = palette.text3,
                )
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}

/** O-50：待审批 Gate 区块（状态栏同源；只显示数量 + 首条章节/阶段）。 */
@Composable
private fun PendingGatesSection(
    app: DesktopAppState,
    count: Int,
    gates: List<com.qianyan.model.workspace.InspectorPendingGateView>,
) {
    Column(Modifier.fillMaxWidth()) {
        PendingGatesBlock(app, count, gates)
        // T-O06：世界观冲突是独立门，不计入 O-50 的 Gate 计数与状态栏。
        WorldModelConflictsHint(app)
    }
}

@Composable
private fun PendingGatesBlock(
    app: DesktopAppState,
    count: Int,
    gates: List<com.qianyan.model.workspace.InspectorPendingGateView>,
) {
    val palette = QianyanTheme.palette
    if (count == 0) {
        Text("没有待审批的修改", style = MaterialTheme.typography.bodySmall, color = palette.text3)
        return
    }
    Column(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(QianyanShapes.r3))
            .background(palette.selection)
            .border(1.dp, palette.accent.copy(alpha = 0.22f), RoundedCornerShape(QianyanShapes.r3))
            .padding(13.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("共 $count 项", style = MaterialTheme.typography.bodyMedium, color = palette.text)
            Spacer(Modifier.weight(1f))
            Tag("待处理", palette.accent)
        }
        Spacer(Modifier.height(5.dp))
        gates.firstOrNull()?.let { gate ->
            Text(
                gate.chapterLabel + " · " + gate.phaseLabel,
                style = MaterialTheme.typography.bodySmall,
                color = palette.text2,
            )
        }
        Spacer(Modifier.height(9.dp))
        // 正式批准 / 拒绝只在「正文」页完成；这里只负责把作者带到那里
        Text(
            "请在正文页处理 →",
            style = MaterialTheme.typography.bodySmall,
            color = palette.accent,
            fontWeight = FontWeight.Medium,
            modifier = Modifier
                .clip(RoundedCornerShape(QianyanShapes.r))
                .clickable { app.openWorkspace(com.qianyan.app.desktop.ui.Workspace.WRITE, 0) }
                .padding(vertical = 2.dp),
        )
        if (count > 1) {
            Spacer(Modifier.height(5.dp))
            Text("另有 ${count - 1} 项待确认", style = MaterialTheme.typography.labelSmall, color = palette.text3)
        }
    }
}

/** T-O06：世界观冲突提示行（只在有冲突时出现；跳转「故事 › 叙事账本」）。 */
@Composable
private fun WorldModelConflictsHint(app: DesktopAppState) {
    val palette = QianyanTheme.palette
    val novelId = app.novel?.novelId ?: return
    var count by remember(novelId, app.refreshKey) { mutableStateOf<Int?>(null) }
    LaunchedEffect(novelId, app.refreshKey) {
        count = runCatching { app.load { it.worldModelConflicts.pendingCountForNovel(novelId) } }.getOrNull()
    }
    val n = count ?: return
    if (n == 0) return
    Spacer(Modifier.height(8.dp))
    Text(
        "世界观冲突 $n 项 → 去处理",
        style = MaterialTheme.typography.bodySmall,
        color = palette.accent,
        fontWeight = FontWeight.Medium,
        modifier = Modifier
            .clip(RoundedCornerShape(QianyanShapes.r))
            .clickable { app.openWorkspace(com.qianyan.app.desktop.ui.Workspace.STORY, 6) }
            .padding(vertical = 2.dp),
    )
}

/**
 * 一处待确认修改：标题行 + 摘要行 + Diff。
 *
 * Diff 为**只读呈现**（行号是本次修改内的序号，不是文件行号——投影里没有文件行号）。
 * 接受 / 拒绝需要 `ChangeArtifact → Commit` 的真实写链路与一个尚不存在的丢弃入口，
 * 属行为新增，本次未接线（不伪造按钮）。
 */
@Composable
private fun ChangeBlock(item: com.qianyan.app.desktop.ui.SessionProposalItem) {
    val change = item.change
    val palette = QianyanTheme.palette
    InspectorCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Tag(statusLabel(change.kind.name), palette.text2)
            Spacer(Modifier.width(6.dp))
            Text(
                change.title.ifBlank { change.summary },
                style = MaterialTheme.typography.bodySmall,
                color = palette.text,
                maxLines = 2,
                modifier = Modifier.weight(1f),
            )
        }
        Spacer(Modifier.height(5.dp))
        Text(
            listOf(
                item.tag,
                "新增 ${formatCount(change.addedLines)}",
                "删除 ${formatCount(change.removedLines)}",
                shortTime(change.createdAt),
            ).joinToString("  ·  "),
            style = QianyanCodeStyle,
            color = palette.text3,
        )
        if (!change.validationPassed) {
            Spacer(Modifier.height(4.dp))
            Text("校验未通过", style = MaterialTheme.typography.bodySmall, color = palette.del)
        }
        if (change.diffLines.isNotEmpty()) {
            Spacer(Modifier.height(9.dp))
            DiffBlock(change.diffLines)
        }
    }
}

@Composable
private fun DiffBlock(lines: List<com.qianyan.model.workspace.InspectorDiffLineView>) {
    val palette = QianyanTheme.palette
    Column(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(QianyanShapes.r2))
            .border(1.dp, palette.line, RoundedCornerShape(QianyanShapes.r2)),
    ) {
        lines.forEachIndexed { index, line ->
            val (marker, bg, fg) = when (line.kind) {
                DiffLineKind.ADDED -> Triple("+", palette.addSoft, palette.add)
                DiffLineKind.REMOVED -> Triple("-", palette.delSoft, palette.del)
                else -> Triple("", Color.Transparent, palette.text2)
            }
            Row(Modifier.fillMaxWidth().background(bg)) {
                Text(
                    (index + 1).toString(),
                    style = QianyanCodeStyle.copy(fontSize = 10.sp),
                    color = palette.text3,
                    modifier = Modifier.width(24.dp).padding(start = 6.dp, top = 3.dp),
                )
                Text(
                    marker,
                    style = QianyanCodeStyle,
                    color = fg,
                    modifier = Modifier.width(12.dp).padding(top = 3.dp),
                )
                Text(
                    line.text,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (line.kind == DiffLineKind.UNCHANGED) palette.text3 else palette.text,
                    modifier = Modifier.weight(1f).padding(end = 8.dp, top = 3.dp, bottom = 3.dp),
                )
            }
        }
    }
}

/* ---------------- 小工具 ---------------- */

private fun workspaceKindLabel(kind: WorkspaceObjectKind): String = when (kind) {
    WorkspaceObjectKind.PROJECT -> "作品项目"
    WorkspaceObjectKind.NOVEL -> "作品"
    WorkspaceObjectKind.CHAPTER -> "章节"
    WorkspaceObjectKind.DRAFT -> "正文草稿"
    WorkspaceObjectKind.CHARACTER -> "人物"
    WorkspaceObjectKind.WORLD_RULE -> "世界规则"
    WorkspaceObjectKind.FORESHADOW -> "伏笔"
    WorkspaceObjectKind.TIMELINE_ENTRY -> "时间线"
    WorkspaceObjectKind.STORY_FOUNDATION -> "故事基础"
    WorkspaceObjectKind.VOCABULARY -> "词汇候选"
    WorkspaceObjectKind.TASK -> "任务"
    WorkspaceObjectKind.CHANGE -> "待确认修改"
    WorkspaceObjectKind.HISTORY -> "提交历史"
}
