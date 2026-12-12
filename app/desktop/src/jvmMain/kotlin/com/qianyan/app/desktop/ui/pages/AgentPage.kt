package com.qianyan.app.desktop.ui.pages

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.qianyan.app.desktop.ui.ActionButton
import com.qianyan.app.desktop.ui.ActionLevel
import com.qianyan.app.desktop.ui.CreationMessage
import com.qianyan.app.desktop.ui.CreationMessageRole
import com.qianyan.app.desktop.ui.DesktopAppState
import com.qianyan.app.desktop.ui.durableReviseEntryVisible
import com.qianyan.app.desktop.ui.ExecutionTraceRow
import com.qianyan.app.desktop.ui.HLine
import com.qianyan.app.desktop.ui.Workspace
import com.qianyan.app.desktop.ui.convergenceOutcomeLabel
import com.qianyan.app.desktop.ui.importTxtFromPicker
import com.qianyan.app.desktop.ui.consumeClicks
import com.qianyan.app.desktop.ui.shortcutLabel
import com.qianyan.app.desktop.ui.theme.QianyanCodeStyle
import com.qianyan.app.desktop.ui.theme.QianyanShapes
import com.qianyan.app.desktop.ui.theme.QianyanTheme
import com.qianyan.app.desktop.ui.userFacingErrorText
import com.qianyan.app.desktop.ui.userFacingMessageText
import com.qianyan.app.desktop.ui.workspace.TaskComposer
import com.qianyan.model.novelagent.NovelAgentApprovalState
import com.qianyan.model.novelagent.NovelAgentErrorCodes
import com.qianyan.model.workspace.WorkspaceSelection

/**
 * 创作工作区：自然语言任务入口 + 连续会话 + 底部固定输入框。
 *
 * 空状态只呈现标题与输入框，不做 Dashboard、作品列表或能力卡片墙；
 * 作品切换与新建放在顶部栏与左栏，TXT 导入放在输入框「添加」菜单。
 */
@Composable
fun AgentPage(state: DesktopAppState) {
    val palette = QianyanTheme.palette
    // 草稿放在 DesktopAppState：切到正文 / 故事再回来仍保留；切换作品时由 applyNovelSwitch 清空。
    val input = state.creationDraft
    val messages = state.creationMessages
    // DSH-03：新会话只换视图标识（滚动归零），不删除库中历史。
    val scroll = remember(state.conversationViewKey) { ScrollState(0) }

    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) scroll.animateScrollTo(scroll.maxValue)
    }

    fun submit() {
        val text = state.creationDraft.trim()
        if (text.isEmpty() || state.busy) return
        if (state.launchAgentTask(text)) state.creationDraft = ""
    }

    if (messages.isEmpty()) {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Column(Modifier.widthIn(max = 706.dp).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    "开始你的创作",
                    style = MaterialTheme.typography.displaySmall,
                    color = palette.text,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(10.dp))
                Text(
                    "一句话说出你想写的故事。千言会帮你搭好开头、人物和节奏，你随时可以接手继续写。",
                    style = MaterialTheme.typography.bodyLarge,
                    color = palette.text2,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(26.dp))

                TaskComposer(state, input, { state.creationDraft = it }, ::submit)

                Spacer(Modifier.height(12.dp))
                ComposerHint()

                if (shouldShowUnselectedChapterHint(
                        state.novel != null,
                        state.workspace.selection?.chapterId != null,
                    )
                ) {
                    UnselectedChapterHint(state)
                }

                if (state.novel == null) {
                    Spacer(Modifier.height(18.dp))
                    Text(
                        "还没有打开作品。先新建一部，或导入 TXT 初稿。",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.text3,
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ActionButton("新建作品", ActionLevel.SECONDARY, true) { state.createNovelOpen = true }
                        ActionButton("导入 TXT", ActionLevel.TEXT, true) {
                            state.importTxtFromPicker()
                        }
                    }
                }
            }
        }
    } else {
        Column(Modifier.fillMaxSize()) {
            // DSH-03：「新会话」入口（只清空当前显示；历史仍在库，重开作品可回灌）。
            // DSH-06：busy 时同排出现「停止」（点击后置灰显示「正在停止…」，终态恢复并走既有失败条）。
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (state.busy) {
                    ActionButton(
                        if (state.stopping) "正在停止…" else "停止",
                        ActionLevel.SECONDARY,
                        !state.stopping,
                    ) { state.cancelCurrentRun() }
                    Spacer(Modifier.width(8.dp))
                }
                ActionButton("新会话", ActionLevel.TEXT, !state.busy) { state.startNewConversation() }
            }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                Column(
                    Modifier.align(Alignment.TopCenter).widthIn(max = 706.dp).fillMaxWidth()
                        .verticalScroll(scroll).padding(horizontal = 24.dp, vertical = 20.dp),
                ) {
                    messages.forEach { message -> MessageBlock(message) }
                    AgentResultCard(state)
                    // M-22：重启形态修订恢复入口（durable 相位判定，不依赖内存任务结果）。
                    DurableReviseEntry(state)
                    // DSH-08B：最近一轮执行过程（只读既有 Activity / ToolCallLog；开关控制显示）。
                    if (state.showExecutionTrace && state.lastExecutionTrace.isNotEmpty()) {
                        ExecutionTracePanel(state)
                    }
                    Spacer(Modifier.height(12.dp))
                }
            }
            HLine()
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp),
            ) {
                if (shouldShowUnselectedChapterHint(
                        state.novel != null,
                        state.workspace.selection?.chapterId != null,
                    )
                ) {
                    Box(Modifier.align(Alignment.CenterHorizontally).widthIn(max = 706.dp).fillMaxWidth()) {
                        UnselectedChapterHint(state)
                    }
                    Spacer(Modifier.height(10.dp))
                }
                Box(Modifier.align(Alignment.CenterHorizontally).widthIn(max = 706.dp).fillMaxWidth()) {
                    TaskComposer(state, input, { state.creationDraft = it }, ::submit)
                }
                Spacer(Modifier.height(6.dp))
                Box(Modifier.align(Alignment.CenterHorizontally).widthIn(max = 706.dp).fillMaxWidth()) {
                    ComposerHint()
                }
            }
        }
    }
}

/* ---------------- 输入提示 ---------------- */

/** 发送键与写入路径的说明（生成内容先进入「修改」，不直接写正文）。 */
@Composable
private fun ComposerHint() {
    Text(
        "${shortcutLabel()} + Enter 发送 · Enter 换行 · 生成内容会先进入「修改」，由你确认后写入正文。",
        style = MaterialTheme.typography.labelSmall,
        color = QianyanTheme.palette.text3,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth(),
    )
}

/* ---------------- 未选章节提示（A-38 / O-113） ---------------- */

/** 未选章节常驻提示的可见性：已打开作品且当前无焦点章节（纯函数，便于单测）。 */
internal fun shouldShowUnselectedChapterHint(novelOpen: Boolean, hasChapterSelection: Boolean): Boolean =
    novelOpen && !hasChapterSelection

/**
 * M-8（A-38 修正）· 未选章节常驻提示。
 *
 * 事实：NovelAgent 五个可执行技能（写作 / 改写 / 规划 / 分析 / 人物一致性）全部要求焦点章节，
 * 世界观维护技能当前不可执行——界面不再承诺「某些任务可直接下达」，改为如实要求先创建或选择章节。
 * 提供「创建第一章」（复用既有 createNextChapter，见 [DesktopAppState.launchCreateFirstChapter]）+ 三步引导。
 */
@Composable
private fun UnselectedChapterHint(state: DesktopAppState) {
    val palette = QianyanTheme.palette
    Column(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(QianyanShapes.r3))
            .background(palette.surface)
            .border(1.dp, palette.line, RoundedCornerShape(QianyanShapes.r3))
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "未选章节：当前的任务都需要章节——请先创建或选择一个章节。",
                style = MaterialTheme.typography.labelSmall,
                color = palette.text3,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(10.dp))
            ActionButton("创建第一章", ActionLevel.SECONDARY, !state.busy) { state.launchCreateFirstChapter() }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            "① 点「创建第一章」或到「故事 · 章节」创建、选择章节　② 下达规划 / 大纲 / 写作任务　③ 审批候选后入库正文",
            style = MaterialTheme.typography.labelSmall,
            color = palette.text3,
        )
    }
}

/* ---------------- 连续会话 ---------------- */

@Composable
private fun MessageBlock(message: CreationMessage) {
    val palette = QianyanTheme.palette
    when (message.role) {
        CreationMessageRole.USER -> Row(
            Modifier.fillMaxWidth().padding(vertical = 6.dp),
            horizontalArrangement = Arrangement.End,
        ) {
            Column(
                Modifier.widthIn(max = 560.dp).fillMaxWidth(0.86f),
                horizontalAlignment = Alignment.End,
            ) {
                Text("你", style = MaterialTheme.typography.labelSmall, color = palette.text3)
                Spacer(Modifier.height(4.dp))
                Box(
                    Modifier.clip(RoundedCornerShape(QianyanShapes.r3))
                        .background(palette.selection)
                        .padding(12.dp),
                ) {
                    Text(message.text, style = MaterialTheme.typography.bodyLarge, color = palette.text)
                }
            }
        }

        CreationMessageRole.ERROR -> Row(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
            Box(
                Modifier.width(3.dp).heightIn(min = 22.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(palette.del),
            )
            Spacer(Modifier.width(9.dp))
            Column(Modifier.weight(1f)) {
                Text("错误", style = MaterialTheme.typography.labelSmall, color = palette.del)
                Spacer(Modifier.height(3.dp))
                Text(
                    userFacingErrorText(message.text) ?: message.text,
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.del,
                )
                message.detail?.let {
                    Spacer(Modifier.height(3.dp))
                    Text(it, style = MaterialTheme.typography.bodySmall, color = palette.text3)
                }
            }
        }

        else -> Row(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
            Box(
                Modifier.size(22.dp).clip(CircleShape)
                    .background(palette.accent.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    "千",
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.accent,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text("千言", style = MaterialTheme.typography.labelSmall, color = palette.text3)
                Spacer(Modifier.height(3.dp))
                Text(
                    userFacingMessageText(message.text),
                    style = MaterialTheme.typography.bodyLarge,
                    color = palette.text,
                )
                message.detail?.let {
                    Spacer(Modifier.height(4.dp))
                    Text(it, style = MaterialTheme.typography.bodySmall, color = palette.text3)
                }
            }
        }
    }
}

/* ---------------- 任务状态与后续操作 ---------------- */

/**
 * M-22 · 「继续推进修订（REVISION）」按钮（UNBRIDGED 分支与重启形态 durable 入口共用；字面与行为不变）。
 * 动作沿用既有 workflowFacade.resume（runForward 驱动 REVISION → … → 人工门收敛）。
 */
@Composable
private fun ContinueRevisionButton(state: DesktopAppState, taskChapterId: com.qianyan.model.ChapterId) {
    val scope = rememberCoroutineScope()
    ActionButton("继续推进修订（REVISION）", ActionLevel.SECONDARY, !state.busy) {
        scope.launch(Dispatchers.IO) {
            runCatching { state.container.workflowFacade.resume(taskChapterId) }
                .onFailure { state.toast("推进失败：${it.message ?: it::class.simpleName}") }
            withContext(Dispatchers.Main) { state.refreshAgentCandidate() }
        }
    }
}

/**
 * M-22 · 重启形态修订恢复入口：内存无任务结果（lastAgentResult 重启即失）但当前章 durable 相位
 * 为 REVISING 时，仍给出「继续推进修订」入口（可见性投影 [durableReviseEntryVisible] 纯函数；
 * getChapterProgress 查询失败 runCatching 降级不显示）。
 */
@Composable
private fun DurableReviseEntry(state: DesktopAppState) {
    val palette = QianyanTheme.palette
    val chapterId = state.workspace.selection?.chapterId ?: return
    val phase = runCatching {
        state.container.workflowFacade.getChapterProgress(chapterId).phase.name
    }.getOrNull()
    if (!durableReviseEntryVisible(state.lastAgentResult != null, phase)) return
    Column(
        Modifier.fillMaxWidth().padding(top = 6.dp)
            .clip(RoundedCornerShape(QianyanShapes.r3))
            .border(1.dp, palette.lineStrong, RoundedCornerShape(QianyanShapes.r3))
            .padding(14.dp),
    ) {
        Text("任务状态", style = MaterialTheme.typography.titleSmall, color = palette.text2)
        Spacer(Modifier.height(6.dp))
        Text(
            "检测到本章修订链尚未完成（REVISING）。重启后无需重新发起任务，可直接继续推进。",
            style = MaterialTheme.typography.bodyMedium,
            color = palette.text,
        )
        Spacer(Modifier.height(10.dp))
        ContinueRevisionButton(state, chapterId)
    }
}

@Composable
private fun AgentResultCard(state: DesktopAppState) {
    val result = state.lastAgentResult ?: return
    val palette = QianyanTheme.palette
    val failureCode = result.failure?.code
    val candidateLost = failureCode == NovelAgentErrorCodes.ARTIFACT_NOT_FOUND
    val approvedNotCommitted = failureCode == NovelAgentErrorCodes.CANDIDATE_APPROVED_NOT_COMMITTED
    val approvalState = result.approvalState
    val commitId = result.commitId
    // 任务卡展示所属章节，避免用户在跨章节操作后误判。
    val taskChapterLabel = state.lastAgentRequest
        ?.activeChapterId
        ?.let { chapterId ->
            state.workspace.candidates
                .firstOrNull { it.selection.chapterId == chapterId }
                ?.label
                ?.takeIf { it.isNotBlank() }
        }
    val visible = candidateLost || approvedNotCommitted || commitId != null ||
        approvalState == NovelAgentApprovalState.BRIDGED || approvalState == NovelAgentApprovalState.UNBRIDGED
    if (!visible) return

    Column(
        Modifier.fillMaxWidth().padding(top = 6.dp)
            .clip(RoundedCornerShape(QianyanShapes.r3))
            .border(1.dp, palette.lineStrong, RoundedCornerShape(QianyanShapes.r3))
            .padding(14.dp),
    ) {
        Text("任务状态", style = MaterialTheme.typography.titleSmall, color = palette.text2)
        Spacer(Modifier.height(6.dp))
        Text(
            when {
                candidateLost -> "候选已失效（可能因进程重启）：请重新发起任务。"
                approvedNotCommitted -> "正式 Gate 已批准，但尚未提交完成；请在「正文」页重试批准收敛。"
                commitId != null ->
                    "已提交 Canonical（commit=${commitId.value}）；可执行只读收敛检查。"
                approvalState == NovelAgentApprovalState.BRIDGED ->
                    "已进入正式审批：请在「正文」页对该章节的待确认提案执行批准或拒绝。"
                else -> {
                    val reason = userFacingErrorText(result.failure?.detail) ?: "候选已保留"
                    "未进入正式审批：$reason"
                }
            },
            style = MaterialTheme.typography.bodyMedium,
            color = palette.text,
        )
        if (taskChapterLabel != null) {
            Spacer(Modifier.height(6.dp))
            Text(
                "任务章节 · $taskChapterLabel",
                style = MaterialTheme.typography.labelSmall,
                color = palette.text3,
            )
        }
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            when {
                approvedNotCommitted -> ActionButton("刷新任务状态", ActionLevel.SECONDARY, true) {
                    state.refreshAgentCandidate()
                }
                commitId != null -> ActionButton("收敛检查", ActionLevel.SECONDARY, !state.busy) {
                    state.launchConvergenceReview()
                }
                approvalState == NovelAgentApprovalState.UNBRIDGED -> {
                    // BASE-M-5 R2 · 恢复入口改线：章节工作流有在途未完成步骤（如 REVISION-pending，
                    // 长 LLM 修订执行中）时，proposeRewrite 必拒（WorkflowOrchestrator :205-217）——
                    // 改调 facade.resume（runForward 驱动 REVISION → … → 人工门收敛）；仅当无在途
                    // 步骤时才重试桥接（proposeRewrite）。分支以 durable Workflow 进度投影判定。
                    val scope = rememberCoroutineScope()
                    val taskChapterId = state.lastAgentRequest?.activeChapterId
                    val revising = taskChapterId != null && runCatching {
                        state.container.workflowFacade.getChapterProgress(taskChapterId).phase ==
                            com.qianyan.application.usecase.workflow.ChapterPhase.REVISING
                    }.getOrDefault(false)
                    if (revising && taskChapterId != null) {
                        ContinueRevisionButton(state, taskChapterId)
                    } else {
                        ActionButton("重试接入审批", ActionLevel.SECONDARY, true) { state.retryAgentBridge() }
                        ActionButton("丢弃候选", ActionLevel.TEXT, true) { state.discardAgentCandidate() }
                    }
                }
                approvalState == NovelAgentApprovalState.BRIDGED -> ActionButton(
                    "去正文处理",
                    ActionLevel.SECONDARY,
                    true,
                ) { openTaskChapter(state) }
            }
        }
        state.lastConvergenceReview
            ?.takeIf { it.sourceCommitId == commitId }
            ?.let { review ->
                Spacer(Modifier.height(10.dp))
                Text(
                    "收敛评审 · round ${review.round} · ${convergenceOutcomeLabel(review.outcome)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.text2,
                )
                Text(
                    "ERROR ${review.errorCount} / WARNING ${review.warningCount} · ${review.summary}",
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.text,
                )
            }
        if (approvalState != NovelAgentApprovalState.NOT_REQUIRED && !candidateLost) {
            Spacer(Modifier.height(8.dp))
            Text(
                "正式批准 / 拒绝仅在「正文」页完成；此处只同步任务状态，不会提交正文。",
                style = MaterialTheme.typography.labelSmall,
                color = palette.text3,
            )
        }
    }
}

/**
 * 从任务请求定位到原章节，再进入正文；不依赖用户当前的 Workspace Selection。
 * 若任务所属作品/章节已经不可用，明确提示，不猜测其他章节。
 */
private fun openTaskChapter(state: DesktopAppState) {
    val request = state.lastAgentRequest
    val chapterId = request?.activeChapterId
    val novel = state.novel
    if (request == null || chapterId == null || novel == null || novel.projectId != request.projectId) {
        state.toast("无法定位任务所属章节，请在左侧章节目录中重新选择")
        state.openWorkspace(Workspace.WRITE, 0)
        return
    }
    val chapterExists = state.workspace.candidates.isEmpty() ||
        state.workspace.candidates.any { it.selection.chapterId == chapterId }
    if (!chapterExists) {
        state.toast("任务所属章节已不存在，请在左侧章节目录中重新选择")
        state.openWorkspace(Workspace.WRITE, 0)
        return
    }
    state.workspace.select(WorkspaceSelection.chapter(novel.projectId, novel.novelId, chapterId))
    state.openWorkspace(Workspace.WRITE, 0)
}

/* ---------------- 新建作品 ---------------- */

/**
 * 新建作品（走既有 `novels.createOriginal`）。
 *
 * 只收集标题：题材 / 简介属于 Story Foundation 阶段，不在此处伪造。
 */
@Composable
fun CreateNovelDialog(state: DesktopAppState, onClose: () -> Unit) {
    val palette = QianyanTheme.palette
    var title by remember { mutableStateOf("") }
    var working by remember { mutableStateOf(false) }

    DisposableEffect(Unit) {
        state.modalOpen = true
        onDispose { state.modalOpen = false }
    }

    Box(Modifier.fillMaxSize()) {
        Box(
            Modifier.fillMaxSize()
                .background(Color.Black.copy(alpha = if (QianyanTheme.isDark) 0.55f else 0.32f))
                .clickable { if (!working) onClose() },
        )
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(
                Modifier.width(460.dp)
                    .clip(RoundedCornerShape(QianyanShapes.window))
                    .background(palette.raised)
                    .border(1.dp, palette.line, RoundedCornerShape(QianyanShapes.window))
                    .consumeClicks()
                    .padding(24.dp),
            ) {
                Text("新建作品", style = MaterialTheme.typography.titleLarge, color = palette.text)
                Spacer(Modifier.height(4.dp))
                Text(
                    "创建一本 Original 作品。题材与故事方向在「故事」中确认（不在此处伪造）。",
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.text3,
                )
                Spacer(Modifier.height(14.dp))
                androidx.compose.foundation.text.BasicTextField(
                    value = title,
                    onValueChange = { title = it },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = palette.text),
                    cursorBrush = androidx.compose.ui.graphics.SolidColor(palette.accent),
                    modifier = Modifier.fillMaxWidth()
                        .clip(RoundedCornerShape(QianyanShapes.r3))
                        .background(palette.bg)
                        .border(1.dp, palette.lineStrong, RoundedCornerShape(QianyanShapes.r3))
                        .padding(horizontal = 9.dp, vertical = 8.dp),
                    decorationBox = { inner ->
                        Box {
                            if (title.isEmpty()) {
                                Text("作品标题", style = MaterialTheme.typography.bodyLarge, color = palette.text3)
                            }
                            inner()
                        }
                    },
                )
                Spacer(Modifier.height(16.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    ActionButton("取消", ActionLevel.SECONDARY, !working, onClose)
                    Spacer(Modifier.width(8.dp))
                    ActionButton("创建", ActionLevel.PRIMARY, title.isNotBlank() && !working && !state.busy) {
                        val name = title.trim()
                        working = true
                        state.io(
                            then = { novel ->
                                working = false
                                onClose()
                                // 复用与「打开作品」相同的状态重置：新作品不得残留旧作品的会话 / 候选 / 检查器状态
                                state.applyNovelSwitch(novel)
                                state.toast("已创建《$name》")
                            },
                            onFailure = { working = false },
                        ) {
                            val novelId = state.container.novels.createOriginal(title = name)
                            state.container.projects.openProject(novelId)
                            state.container.novels.getNovel(novelId)
                        }
                    }
                }
            }
        }
    }
}

/* ---------------- 执行过程面板（DSH-08B） ---------------- */

/** 状态图标：COMPLETED ✓ / FAILED ✗ / RUNNING ⏳ / CANCELLED ⏸ / 其余 —。 */
private fun statusIconOf(status: String): String = when (status) {
    "COMPLETED" -> "✓"
    "FAILED" -> "✗"
    "RUNNING" -> "⏳"
    "CANCELLED" -> "⏸"
    else -> "—"
}

/**
 * 最近一轮 run 的执行过程（折叠可回看）：数据来自既有 Activity 表（重启不丢），
 * 只读展示，不进对话记忆正文、不进事实源；不显示 system prompt / 完整上下文 / 密钥。
 */
@Composable
private fun ExecutionTracePanel(state: com.qianyan.app.desktop.ui.DesktopAppState) {
    val palette = QianyanTheme.palette
    var expanded by remember(state.lastTraceSessionId) { mutableStateOf(false) }

    Column(
        Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 6.dp)
            .background(palette.soft, RoundedCornerShape(12.dp))
            .padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().clickable { expanded = !expanded },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "执行过程 · 共 ${state.lastExecutionTrace.size} 步",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = palette.text,
                modifier = Modifier.weight(1f),
            )
            Text(if (expanded) "收起" else "展开", style = MaterialTheme.typography.labelSmall, color = palette.accent)
        }
        if (expanded) {
            Spacer(Modifier.height(6.dp))
            state.lastExecutionTrace.forEach { row ->
                Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                    Text(
                        statusIconOf(row.status),
                        style = QianyanCodeStyle,
                        color = when (row.status) {
                            "COMPLETED" -> palette.add
                            "FAILED" -> palette.del
                            else -> palette.text3
                        },
                    )
                    Spacer(Modifier.width(10.dp))
                    Column {
                        Text(
                            "${row.kind} · ${row.summary}",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.text2,
                        )
                        row.error?.let {
                            Text(
                                userFacingErrorText(it) ?: return@let,
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.del,
                            )
                        }
                        row.toolCalls.forEach { tool ->
                            Text("↳ $tool", style = MaterialTheme.typography.labelSmall, color = palette.text3)
                        }
                    }
                }
            }
        }
    }
}
