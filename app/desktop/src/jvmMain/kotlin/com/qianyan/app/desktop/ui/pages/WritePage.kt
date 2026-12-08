package com.qianyan.app.desktop.ui.pages

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.qianyan.app.desktop.ui.ActionButton
import com.qianyan.app.desktop.ui.ActionLevel
import com.qianyan.app.desktop.ui.DesktopAppState
import com.qianyan.app.desktop.ui.EmptyState
import com.qianyan.app.desktop.ui.HLine
import com.qianyan.app.desktop.ui.LoadingState
import com.qianyan.app.desktop.ui.Workspace
import com.qianyan.app.desktop.ui.ProseSize
import com.qianyan.app.desktop.ui.exportChapterToTxt
import com.qianyan.app.desktop.ui.formatCount
import com.qianyan.app.desktop.ui.shortTime
import com.qianyan.app.desktop.ui.statusLabel
import com.qianyan.app.desktop.ui.theme.QianyanCodeStyle
import com.qianyan.app.desktop.ui.theme.QianyanDimens
import com.qianyan.app.desktop.ui.theme.QianyanFonts
import com.qianyan.app.desktop.ui.theme.QianyanShapes
import com.qianyan.app.desktop.ui.theme.QianyanTheme
import com.qianyan.app.desktop.ui.theme.qianyanProseStyle
import com.qianyan.app.desktop.ui.wordCount
import com.qianyan.app.desktop.ui.write.CANDIDATE_LOST_MESSAGE
import com.qianyan.app.desktop.ui.write.RewriteDialog
import com.qianyan.app.desktop.ui.write.WriterController
import com.qianyan.app.desktop.ui.write.WriterUiState
import com.qianyan.app.desktop.ui.write.WriterPostCommitState
import com.qianyan.app.desktop.ui.write.approvalProgressLabel
import com.qianyan.application.usecase.memory.WritingMemorySummary
import com.qianyan.application.usecase.writing.WriterPendingProposal
import com.qianyan.application.usecase.writing.knowledgeupdate.LatestKnowledgeUpdate
import com.qianyan.model.change.DiffLineKind
import com.qianyan.model.story.Chapter
import com.qianyan.model.task.TaskStatus
import com.qianyan.model.vocabulary.VocabularyRuleSkip
import com.qianyan.model.vocabulary.VocabularyRuleSkipReason
import com.qianyan.model.workspace.WorkspaceObjectKind
import com.qianyan.model.workspace.WorkspaceSelection

/**
 * O-101：写作页忙态结束（true→false）时才需要刷新待确认门计数。
 *
 * 与 `onDecision` 共用 `state.refreshKey` 刷新源；纯函数便于单测。
 */
internal fun shouldRefreshAfterBusy(previous: Boolean, next: Boolean): Boolean = previous && !next

/**
 * 12.2 · 正文（**内容优先**）。
 *
 * 整页只有三件事：章节标题行、稿纸正文、稿纸脚注（字数 / 状态 / 修订）。
 * 正文使用衬线体与宽行距、居中的窄栏（[QianyanDimens.EditorWidth]）——不是 TextArea，也不是工具栏面板。
 *
 * 真实能力：`WriterController`（既有 Writer Gateway + Chapter Workflow Gateway）——
 * 保存 / 继续写 / 让 Qianyan 修改 / 人工通过 全部走既有 UseCase，不新增业务逻辑。
 */
@Composable
fun WritePage(state: DesktopAppState) {
    val palette = QianyanTheme.palette
    val workspace = state.workspace
    val chapterId = workspace.selection?.takeIf { it.kind == WorkspaceObjectKind.CHAPTER }?.chapterId
    var chapter by remember { mutableStateOf<Chapter?>(null) }
    var controller by remember { mutableStateOf<WriterController?>(null) }
    var ui by remember { mutableStateOf(WriterUiState()) }
    var menuOpen by remember { mutableStateOf(false) }
    var rewriting by remember { mutableStateOf(false) }
    var allChapters by remember { mutableStateOf<List<Chapter>>(emptyList()) }
    var knowledgeUpdate by remember { mutableStateOf<WritingMemorySummary?>(null) }
    var latestKu by remember { mutableStateOf<LatestKnowledgeUpdate?>(null) }

    // O-08：知识更新结果视图（按作品 + layer=WRITING + effective；只读投影）。
    // T-O108：后台收尾完成时只递增 gateRefreshKey（不重建控制器），面板需随之一并刷新。
    LaunchedEffect(state.novel?.novelId, state.refreshKey, state.gateRefreshKey) {
        val novelId = state.novel?.novelId
        if (novelId == null) {
            knowledgeUpdate = null
            latestKu = null
            return@LaunchedEffect
        }
        knowledgeUpdate = runCatching { state.load { it.memories.writingLayerSummary(novelId) } }.getOrNull()
        // O-08-S：最近一次 KU 状态（Checkpoint 快照 → Task.status）；无记录保持空态。
        latestKu = runCatching { state.load { it.knowledgeUpdateStatus.latestForNovel(novelId) } }.getOrNull()
    }

    LaunchedEffect(chapterId, state.novel?.novelId, state.refreshKey) {
        val novelId = state.novel?.novelId
        if (novelId == null || chapterId == null) {
            chapter = null
            controller = null
            state.status = state.status.copy(chapter = "—", words = "—", save = "—", task = "空闲")
            return@LaunchedEffect
        }
        allChapters = runCatching { state.load { it.chapters.listByNovel(novelId, null) } }.getOrDefault(emptyList())
        val loaded = runCatching { state.load { it.chapters.findById(chapterId) } }.getOrNull()
        chapter = loaded
        if (loaded == null) {
            controller = null
            return@LaunchedEffect
        }
        val c = WriterController(
            novelId = novelId,
            chapter = loaded,
            // O-88：传提供者而不是实例——设置页切换 Provider 重建容器后，下一次动作自动用新服务。
            gatewayProvider = { state.container.writerGateway },
            workflowProvider = { state.container.workflowFacade },
            scope = state.scope,
            autoSave = true,
            onDecision = { state.gateRefreshKey++ },
            // O-96②：忙标志由控制器真实忙态驱动；离页后任务仍在跑，只有任务收敛才复位。
            onBusyChange = { state.writerBusy = it },
        )
        controller = c
        c.load()
    }

    val s by (controller?.uiState?.collectAsState() ?: remember { mutableStateOf(WriterUiState()) })

    // T-O108（A-32）：后台收尾进行中时每 2s 重读一次投影（完成后提示消失 / 失败后出现重试）。
    LaunchedEffect(s.postCommitState) {
        if (s.postCommitState == WriterPostCommitState.PENDING) {
            while (true) {
                kotlinx.coroutines.delay(2000)
                controller?.refreshPostCommit()
            }
        }
    }
    ui = s

    val paperScroll = rememberScrollState()
    LaunchedEffect(chapterId) { paperScroll.scrollTo(0) }

    // 稿纸样式（衬线 + 行距；字号来自用户在「设置 · 写作 · 排版」或 ··· 菜单中的选择）
    val prose = qianyanProseStyle(state.proseSize.size.sp)

    LaunchedEffect(ui) {
        state.status = state.status.copy(
            chapter = chapter?.let { "第 ${it.order} 章" } ?: "—",
            words = formatCount(wordCount(ui.draftContent)),
            save = if (ui.dirty) "未保存" else if (ui.hasDraft) "已保存" else "无草稿",
            // O-90：已拒绝轮次不再显示误导性的「等待人工确认」。
            task = if (ui.rejectedRound) "上一轮已拒绝" else ui.taskStatus.label,
        )
    }

    Column(
        Modifier.fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .shadow(2.dp, RoundedCornerShape(QianyanShapes.r3), clip = false)
            .clip(RoundedCornerShape(QianyanShapes.r3))
            .background(palette.raised)
            .border(1.dp, palette.line, RoundedCornerShape(QianyanShapes.r3)),
    ) {
        ChapterBar(
            state = state,
            chapter = chapter,
            ui = ui,
            menuOpen = menuOpen,
            setMenuOpen = { menuOpen = it },
            onSave = { controller?.save() },
            onRewrite = { if (ui.canRewrite) rewriting = true },
            onContinue = { controller?.continueWriting() },
            onApprove = { controller?.approveGate() },
            onReject = { controller?.rejectGate() },
            onRetryPostCommit = { controller?.retryPostCommit() },
            onPrev = {
                val list = allChapters.sortedBy { it.order }
                val idx = list.indexOfFirst { it.chapterId == chapterId }
                val target = list.getOrNull(idx - 1)
                if (idx > 0 && target != null) workspace.select(selectionFor(state, target))
            },
            onNext = {
                val list = allChapters.sortedBy { it.order }
                val idx = list.indexOfFirst { it.chapterId == chapterId }
                val target = list.getOrNull(idx + 1)
                if (idx in 0 until list.size - 1 && target != null) workspace.select(selectionFor(state, target))
            },
            // O-33：续篇入口。复用既有 2A 链（durable continuation 幂等 + advance 到人工门），
            // 成功后导航到下一章；前置不满足由 Controller 给明确文案，不静默导航。
            onContinueNext = {
                controller?.continueToNextChapter { targetChapterId ->
                    val projectId = state.workspace.selection?.projectId ?: state.novel?.projectId
                    val novelId = state.novel?.novelId
                    if (projectId != null && novelId != null) {
                        workspace.select(
                            WorkspaceSelection.chapter(
                                projectId = projectId,
                                novelId = novelId,
                                chapterId = targetChapterId,
                            ),
                        )
                    }
                }
            },
            onExport = {
                val loaded = chapter
                if (loaded == null) state.toast("尚未加载章节") else state.exportChapterToTxt(loaded, ui.draftContent)
            },
            onConfirmFinal = {
                val draftId = ui.draftId
                when {
                    draftId == null -> state.toast("尚无草稿：请先生成或保存正文")
                    ui.waitingForUser -> state.toast("当前有待决人工门：请在正文审批区「通过确认」或「拒绝」")
                    ui.draftStatus == "CONFIRMED" -> state.toast("该草稿已确认")
                    ui.draftStatus != "PENDING_CONFIRMATION" -> state.toast(
                        "当前草稿状态为 ${statusLabel(ui.draftStatus)}，需先经人工门「通过确认」进入定稿",
                    )
                    else -> state.io(then = { controller?.load(); state.toast("已定稿确认") }) {
                        state.container.confirmations.confirmFinalDraft(draftId, state.novel!!.novelId, null)
                    }
                }
            },
        )
        HLine()

        when {
            chapterId == null -> Box(Modifier.fillMaxSize().padding(QianyanDimens.PageX)) {
                EmptyState("未选择章节", "在左侧章节目录中选择一章，或打开「故事 · 章节」")
            }

            chapter == null -> Box(Modifier.fillMaxSize().padding(QianyanDimens.PageX)) { LoadingState() }

            else -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                Column(
                    Modifier.fillMaxHeight()
                        .widthIn(max = QianyanDimens.EditorWidth)
                        .fillMaxWidth()
                        .verticalScroll(paperScroll)
                        .padding(start = 62.dp, end = 62.dp, top = 40.dp, bottom = 40.dp),
                ) {
                    // T-O82-F：失败可见 —— 最近一次写作 / 改写失败时，在编辑器上方常驻原因 + 重试。
                    ui.failure?.let { summary ->
                        FailureBanner(
                            summary = summary,
                            enabled = !ui.busy,
                            onRetry = { controller?.retryFailed() },
                        )
                        Spacer(Modifier.height(16.dp))
                    }

                    // DSH-07R：流式增量只显示在候选区（带光标）；正文编辑器绑定不变。
                    ui.streamingPreview?.let { preview ->
                        StreamingPreview(preview, prose)
                        Spacer(Modifier.height(20.dp))
                    }

                    // BASE-M-5 R3：未提交 WorkingDraft 候选预览（呈现缺口修补）——
                    // 修复 M-1 真机「候选消失（正文 0 字）」误导：候选持久化在 WorkingDraft，
                    // 未提交前在此预览（口径与「仅预览，尚未写入正文」横幅一致，不伪装已提交）。
                    val workingCandidate = ui.workingCandidatePreview
                    if (ui.streamingPreview == null && !ui.waitingForUser && !workingCandidate.isNullOrBlank()) {
                        Column(
                            Modifier.fillMaxWidth()
                                .background(palette.surface, RoundedCornerShape(10.dp))
                                .border(1.dp, palette.accent.copy(alpha = 0.35f), RoundedCornerShape(10.dp))
                                .padding(16.dp),
                        ) {
                            Text(
                                "未提交候选 · 预览",
                                style = prose.copy(color = palette.text3),
                            )
                            Spacer(Modifier.height(8.dp))
                            Text(
                                workingCandidate.take(600),
                                style = prose.copy(color = palette.text),
                            )
                            if (workingCandidate.length > 600) {
                                Spacer(Modifier.height(6.dp))
                                Text("…（候选完整内容以正式审批为准）", style = prose.copy(color = palette.text3))
                            }
                        }
                        Spacer(Modifier.height(20.dp))
                    }

                    val proposal = ui.pendingProposal
                    if (ui.waitingForUser && proposal != null) {
                        PendingProposalReview(proposal)
                    } else {
                        BasicTextField(
                            value = ui.draftContent,
                            onValueChange = { controller?.onContentChange(it) },
                            textStyle = prose.copy(color = palette.text),
                            cursorBrush = SolidColor(palette.accent),
                            modifier = Modifier.fillMaxWidth(),
                            decorationBox = { inner ->
                                if (ui.draftContent.isEmpty()) {
                                    Text(
                                        "本章还没有正文。点「继续写」让 Qianyan 起草，或直接在这里开始写。",
                                        style = prose.copy(color = palette.text3),
                                    )
                                }
                                inner()
                            },
                        )
                    }

                    Spacer(Modifier.height(32.dp))
                    HLine()
                    Spacer(Modifier.height(14.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                        Text(
                            "本章 ${formatCount(wordCount(ui.draftContent))} 字",
                            style = QianyanCodeStyle,
                            color = palette.text3,
                        )
                        Text(
                            if (ui.dirty) "未保存" else if (ui.hasDraft) "已保存" else "无草稿",
                            style = QianyanCodeStyle,
                            color = palette.text3,
                        )
                    }

                    Spacer(Modifier.height(18.dp))
                    KnowledgeUpdateCard(knowledgeUpdate, latestKu)
                    Spacer(Modifier.height(16.dp))
                }
            }
        }
    }

    if (rewriting) {
        RewriteDialog(
            state = ui,
            onDismiss = { rewriting = false },
            onConfirm = {
                rewriting = false
                controller?.rewrite()
            },
        )
    }
}

/**
 * DSH-07R：流式预览块（只显示，不提供编辑 / 保存入口）。
 *
 * 它不是正文、不是候选、不是 Canonical：编辑器仍绑定 `ui.draftContent`，
 * 任务结束由既有候选 / 人工门决定正文变更。
 */
@Composable
private fun StreamingPreview(text: String, style: TextStyle) {
    val palette = QianyanTheme.palette
    Column(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(QianyanShapes.r3))
            .background(palette.soft)
            .padding(16.dp),
    ) {
        Text(
            "AI 正在生成 · 仅预览，尚未写入正文",
            style = MaterialTheme.typography.labelSmall,
            color = palette.text3,
        )
        Spacer(Modifier.height(6.dp))
        Text(text + "▍", style = style, color = palette.text)
    }
}

/**
 * T-O37-A2：把"未执行"规则按原因汇总为**一行**（按规则条数计数，不按命中次数）。
 * 顺序固定：已停用 → 非确定性 → 链式风险 → 超出作用域，其余按枚举声明顺序。
 */
private fun ruleSkipSummary(skips: List<VocabularyRuleSkip>): String {
    val preferred = listOf(
        VocabularyRuleSkipReason.DISABLED,
        VocabularyRuleSkipReason.NON_DETERMINISTIC,
        VocabularyRuleSkipReason.CHAIN_RISK,
        VocabularyRuleSkipReason.OUT_OF_SCOPE,
    )
    val order = preferred + VocabularyRuleSkipReason.entries.filterNot { it in preferred }
    return order.mapNotNull { reason ->
        val count = skips.count { it.reason == reason }
        if (count == 0) null else "${ruleSkipLabel(reason)} ×$count"
    }.joinToString("、")
}

private fun ruleSkipLabel(reason: VocabularyRuleSkipReason): String = when (reason) {
    VocabularyRuleSkipReason.DISABLED -> "已停用"
    VocabularyRuleSkipReason.NON_DETERMINISTIC -> "非确定性"
    VocabularyRuleSkipReason.CHAIN_RISK -> "链式风险"
    VocabularyRuleSkipReason.OUT_OF_SCOPE -> "超出作用域"
    VocabularyRuleSkipReason.EMPTY_FROM -> "空匹配词"
    VocabularyRuleSkipReason.NO_OP -> "无变化"
    VocabularyRuleSkipReason.NON_IDEMPOTENT -> "非幂等"
}

/**
 * T-O82-F：写作 / 改写失败条（编辑器上方，仅在 [WriterUiState.failure] 非空时渲染）。
 *
 * 只做「看得见」：原因来自 Controller 已拿到的失败文本（≤200 字），「重试」重新触发同一动作；
 * 不新增业务规则、不改工作流语义。
 */
@Composable
private fun FailureBanner(summary: String, enabled: Boolean, onRetry: () -> Unit) {
    val palette = QianyanTheme.palette
    Row(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(QianyanShapes.r3))
            .background(palette.delSoft)
            .border(1.dp, palette.del.copy(alpha = 0.55f), RoundedCornerShape(QianyanShapes.r3))
            .padding(horizontal = 18.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                "上次写作未完成",
                style = MaterialTheme.typography.labelSmall,
                color = palette.del,
            )
            Text(
                summary,
                style = MaterialTheme.typography.bodySmall,
                color = palette.text2,
                maxLines = 3,
            )
        }
        Spacer(Modifier.width(16.dp))
        ActionButton("重试", ActionLevel.SECONDARY, enabled, onRetry)
    }
}

/**
 * 审批前的只读审查区：原文 / 候选稿 / 行级 Diff。
 *
 * 不提供编辑与保存入口 —— 未批准的 AI 候选只能经「通过确认」进入现有 Commit，或经「拒绝」结束当前 Gate。
 */
@Composable
private fun PendingProposalReview(proposal: WriterPendingProposal) {
    val palette = QianyanTheme.palette
    Column(Modifier.fillMaxWidth()) {
        Text(
            "AI 候选稿 · 尚未批准",
            style = MaterialTheme.typography.labelSmall,
            color = palette.accent,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            "批准前不会写入正典。下面是原文、AI 候选稿与行级变更；编辑器在决议前不可用。",
            style = MaterialTheme.typography.bodySmall,
            color = palette.text3,
        )
        Spacer(Modifier.height(20.dp))

        // T-O85G-F：命中与跳过各自独立成节——只有跳过、零命中时不再出现空的「词库规则已替换」标题。
        if (proposal.ruleHits.isNotEmpty()) {
            ReviewSection("词库规则已替换") {
                val total = proposal.ruleHits.sumOf { it.count }
                Text(
                    "词库规则已替换 $total 处：" +
                        proposal.ruleHits.joinToString("、") { "${it.from}→${it.to} ×${it.count}" },
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.text2,
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    "替换已包含在候选稿与 Diff 中，批准前不会写入正文。",
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.text3,
                )
            }
            Spacer(Modifier.height(18.dp))
        }

        if (proposal.ruleSkips.isNotEmpty()) {
            ReviewSection("词库规则未执行") {
                Text(
                    "另有 ${proposal.ruleSkips.size} 条规则未执行：${ruleSkipSummary(proposal.ruleSkips)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.text2,
                )
            }
            Spacer(Modifier.height(18.dp))
        }

        ReviewSection("原文（已提交）") {
            Text(
                proposal.baseContent.ifBlank { "（本章尚无已提交正文）" },
                style = MaterialTheme.typography.bodyMedium,
                color = palette.text2,
            )
        }
        Spacer(Modifier.height(18.dp))

        ReviewSection("候选稿（AI 提议，不是已保存正文）") {
            Text(
                proposal.candidateContent,
                style = MaterialTheme.typography.bodyMedium,
                color = palette.text,
            )
        }
        Spacer(Modifier.height(18.dp))

        ReviewSection("变更（TextDiffer）") {
            if (!proposal.diff.hasChanges) {
                Text("（与原文没有差异）", style = MaterialTheme.typography.bodySmall, color = palette.text3)
            } else {
                proposal.diff.hunks.forEach { hunk ->
                    val prefix = when (hunk.kind) {
                        DiffLineKind.ADDED -> "+ "
                        DiffLineKind.REMOVED -> "- "
                        DiffLineKind.UNCHANGED -> "  "
                    }
                    val color = when (hunk.kind) {
                        DiffLineKind.ADDED -> palette.accent
                        DiffLineKind.REMOVED -> palette.del
                        DiffLineKind.UNCHANGED -> palette.text3
                    }
                    Text(
                        hunk.lines.joinToString("\n") { prefix + it },
                        style = QianyanCodeStyle,
                        color = color,
                    )
                    Spacer(Modifier.height(4.dp))
                }
            }
        }
    }
}

@Composable
private fun ReviewSection(title: String, content: @Composable () -> Unit) {
    val palette = QianyanTheme.palette
    Text(title, style = MaterialTheme.typography.labelSmall, color = palette.text3)
    Spacer(Modifier.height(6.dp))
    content()
}

private fun selectionFor(state: DesktopAppState, chapter: Chapter): WorkspaceSelection {
    val current = state.workspace.selection
    return WorkspaceSelection.chapter(
        projectId = current?.projectId ?: state.novel!!.projectId,
        novelId = state.novel!!.novelId,
        chapterId = chapter.chapterId,
    )
}

/**
 * 章节标题行：左侧是"第 N 章 · 标题"，右侧是动作。
 *
 * 一屏内 PRIMARY 至多一个：停在人工门时是「通过确认」（走 [WriterController.approveGate]，
 * 即既有 Human Gate 决议路径），否则是「继续写」。两者**不是同一个回调**：
 * 「通过确认」决议闸门，「继续写」只推进一步；用 advance 去"通过"会命中同一 PENDING gate 而无副作用。
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun ChapterBar(
    state: DesktopAppState,
    chapter: Chapter?,
    ui: WriterUiState,
    menuOpen: Boolean,
    setMenuOpen: (Boolean) -> Unit,
    onSave: () -> Unit,
    onRewrite: () -> Unit,
    onContinue: () -> Unit,
    onApprove: () -> Unit,
    onReject: () -> Unit,
    onRetryPostCommit: () -> Unit,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onContinueNext: () -> Unit,
    onExport: () -> Unit,
    onConfirmFinal: () -> Unit,
) {
    val palette = QianyanTheme.palette
    val density = LocalDensity.current
    val windowInfo = LocalWindowInfo.current
    // 窄窗口下把「让 Qianyan 修改」压成「修改」，否则章节标题会被按钮挤出省略。
    val compact = with(density) { windowInfo.containerSize.width.toDp() } < 1200.dp

    // O-108（方案 D）：批准整链（含同步 KU）可能数十秒，进行态用本地秒数计时（不改任何业务状态）。
    var approvalSeconds by remember { mutableStateOf(0) }
    LaunchedEffect(ui.isApproving) {
        approvalSeconds = 0
        if (!ui.isApproving) return@LaunchedEffect
        while (true) {
            kotlinx.coroutines.delay(1000)
            approvalSeconds++
        }
    }

    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().height(QianyanDimens.TopBar).padding(horizontal = QianyanDimens.PageX),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                chapter?.let { "第 ${it.order} 章 · ${it.title.ifBlank { "未命名" }}" } ?: "正文",
                style = TextStyle(fontFamily = QianyanFonts.serif, fontSize = 16.sp, color = palette.text),
                maxLines = 1,
                modifier = Modifier.weight(1f),
            )

            if (ui.isApproving) {
                // O-108：批准整链进行中——给出阶段 + 已用秒数，替代「只禁用按钮」的静默观感。
                Text(
                    approvalProgressLabel(approvalSeconds),
                    style = TextStyle(fontFamily = QianyanFonts.serif, fontSize = 13.sp, color = palette.text2),
                    maxLines = 1,
                )
                Spacer(Modifier.width(8.dp))
            } else if (ui.waitingForUser) {
                if (ui.candidateLost) {
                    // 候选已失效：批准没有对象；拒绝只结束当前 Gate、不依赖候选，仍可用。
                    ActionButton("拒绝失效提案", ActionLevel.SECONDARY, ui.canReject, onReject)
                } else {
                    ActionButton("通过确认", ActionLevel.PRIMARY, ui.canApprove, onApprove)
                    Spacer(Modifier.width(8.dp))
                    // 拒绝只结束当前 Gate；Canonical 不变，旧 Gate 不复用。
                    ActionButton("拒绝", ActionLevel.TEXT, ui.canReject, onReject)
                }
            } else {
                ActionButton("保存", ActionLevel.SECONDARY, ui.canSave, onSave)
                Spacer(Modifier.width(8.dp))
                ActionButton(if (compact) "修改" else "让 Qianyan 修改", ActionLevel.SECONDARY, ui.canRewrite, onRewrite)
                Spacer(Modifier.width(8.dp))
                // M-10：已完成章上「继续写」无效（advance 对 COMPLETED 直接返回）——
                // 主操作位改放既有的续篇（同一 onContinueNext；前置不满足时由 Controller 给降级文案）。
                if (ui.chapterCompleted) {
                    ActionButton("续篇 · 从本章续写下一章", ActionLevel.PRIMARY, ui.canGenerate, onContinueNext)
                } else {
                    ActionButton("继续写", ActionLevel.PRIMARY, ui.canGenerate, onContinue)
                }
            }
            Box {
                ActionButton("···", ActionLevel.TEXT, true) { setMenuOpen(true) }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { setMenuOpen(false) }) {
                    MenuEntry("上一章") { setMenuOpen(false); onPrev() }
                    MenuEntry("下一章") { setMenuOpen(false); onNext() }
                    // O-33：续篇（生成下一章并进入人工门）；前置不满足时由 Controller 给明确降级文案。
                    MenuEntry("续篇 · 从本章续写下一章") { setMenuOpen(false); onContinueNext() }
                    MenuSeparator()
                    ProseSize.entries.forEach { p ->
                        MenuEntry("字号 · ${p.label}${if (p == state.proseSize) "  ✓" else ""}") {
                            setMenuOpen(false)
                            state.proseSize = p
                        }
                    }
                    MenuSeparator()
                    MenuEntry("专注模式") { setMenuOpen(false); state.toggle(com.qianyan.app.desktop.ui.PanelToggle.FOCUS) }
                    MenuEntry("历史") { setMenuOpen(false); state.nav = Workspace.HISTORY }
                    MenuEntry("导出当前章节为 TXT…") { setMenuOpen(false); onExport() }
                    MenuEntry("定稿确认") { setMenuOpen(false); onConfirmFinal() }
                    // 只有 Gate 已关闭时才引导去 Agent 重新发起；PENDING Gate 未关闭时会被 Gate 阻塞。
                    if (!ui.waitingForUser) {
                        MenuEntry("去 Agent 重新发起") { setMenuOpen(false); state.nav = Workspace.CREATE }
                    }
                    MenuPending("自动保存 · 已开启", "停止输入 1.2 秒后写入当前 Draft（待审候选不会自动保存）")
                }
            }
        }
        HLine()

        // T-O108（A-32）：决议已生效、故事状态后台更新中 / 更新失败（非阻塞；不替换按钮行）。
        if (ui.postCommitState == WriterPostCommitState.PENDING) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = QianyanDimens.PageX, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "已通过 · 故事状态后台更新中…",
                    style = TextStyle(fontFamily = QianyanFonts.serif, fontSize = 13.sp, color = palette.text2),
                    maxLines = 1,
                )
            }
        } else if (ui.postCommitState == WriterPostCommitState.FAILED) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = QianyanDimens.PageX, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "故事状态更新失败（正文已保存）",
                    style = TextStyle(fontFamily = QianyanFonts.serif, fontSize = 13.sp, color = palette.del),
                    maxLines = 1,
                )
                Spacer(Modifier.width(8.dp))
                ActionButton("重试", ActionLevel.SECONDARY, true, onRetryPostCommit)
            }
        }

        // 错误 / 人工门提示：安静的一行，不弹窗
        if (ui.error != null) {
            Row(Modifier.fillMaxWidth().padding(horizontal = QianyanDimens.PageX, vertical = 6.dp)) {
                Text("无法完成操作", style = MaterialTheme.typography.labelSmall, color = palette.del)
                Spacer(Modifier.width(10.dp))
                Text(ui.error ?: "", style = MaterialTheme.typography.bodySmall, color = palette.text2, maxLines = 2)
            }
        } else if (ui.candidateLost) {
            Row(Modifier.fillMaxWidth().padding(horizontal = QianyanDimens.PageX, vertical = 6.dp)) {
                Text(
                    CANDIDATE_LOST_MESSAGE,
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.text2,
                )
            }
        } else if (ui.waitingForUser) {
            Row(Modifier.fillMaxWidth().padding(horizontal = QianyanDimens.PageX, vertical = 6.dp)) {
                Text(
                    "已停在人工确认：请阅读原文与 AI 候选稿后决定「通过确认」或「拒绝」（不会自动批准）。",
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.text3,
                )
            }
        } else if (ui.rejectedRound) {
            // O-90：拒绝后的轮次已结束，不再停留在「等待人工确认」投影；提示可重新发起改写。
            Row(Modifier.fillMaxWidth().padding(horizontal = QianyanDimens.PageX, vertical = 6.dp)) {
                Text(
                    "上一轮候选已拒绝：可重新发起「让 Qianyan 修改」。",
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.text3,
                )
            }
        }
    }
}

@Composable
private fun MenuEntry(label: String, onClick: () -> Unit) {
    DropdownMenuItem(
        text = { Text(label, style = MaterialTheme.typography.bodyMedium, color = QianyanTheme.palette.text2) },
        onClick = onClick,
    )
}

@Composable
private fun MenuSeparator() {
    HLine(Modifier.padding(horizontal = 6.dp, vertical = 4.dp))
}

/** 菜单里的「未接入」说明行（不可点击，只说明接入点）。 */
@Composable
private fun MenuPending(label: String, useCase: String) {
    val palette = QianyanTheme.palette
    Column(Modifier.padding(horizontal = 12.dp, vertical = 5.dp)) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = palette.text3)
        Text(useCase, style = QianyanCodeStyle, color = palette.text3)
    }
}

/**
 * O-08：知识更新结果卡片（只读）。
 *
 * 审批通过后由 Workflow 自动执行 KU；本卡片展示本作品**最近一次 KU 状态**（Checkpoint 快照 → Task.status）
 * 与 `layer=WRITING` 的有效记忆沉淀，**不提供手动触发**（入口即无重复触发）。
 */
@Composable
private fun KnowledgeUpdateCard(summary: WritingMemorySummary?, latest: LatestKnowledgeUpdate?) {
    val palette = QianyanTheme.palette
    Column(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(QianyanShapes.r3))
            .background(palette.raised)
            .border(1.dp, palette.line, RoundedCornerShape(QianyanShapes.r3))
            .padding(horizontal = 20.dp, vertical = 16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("知识更新", style = MaterialTheme.typography.bodyMedium, color = palette.text)
            Spacer(Modifier.weight(1f))
            Text("自动执行", style = QianyanCodeStyle, color = palette.text3)
        }
        Spacer(Modifier.height(6.dp))
        Text(
            "审批通过后自动执行，无需手动触发；结果以本作品的记忆沉淀为准。",
            style = MaterialTheme.typography.bodySmall,
            color = palette.text3,
        )
        Spacer(Modifier.height(10.dp))
        if (summary == null && latest == null) {
            Text("读取中…", style = MaterialTheme.typography.bodySmall, color = palette.text3)
        } else {
            if (latest != null) {
                Text(
                    "最近一次：${latest.status.name} · ${shortTime(latest.at)} · 采纳 ${latest.accepted} / 拒绝 ${latest.rejected}",
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.text2,
                )
                val reason = latest.error
                    ?.takeIf { latest.status == TaskStatus.FAILED }
                    ?.replace('\n', ' ')
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
                if (reason != null) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "失败原因：" + reason.take(80),
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.text3,
                        maxLines = 2,
                    )
                }
            }
            val memoryCount = summary?.count ?: 0
            if (memoryCount == 0) {
                if (latest == null) {
                    Text(
                        "本作品还没有知识更新沉淀（审批通过后自动执行）",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.text3,
                    )
                }
            } else {
                if (latest != null) Spacer(Modifier.height(6.dp))
                val last = summary?.lastUpdatedAt?.let { " · 最近更新 ${shortTime(it)}" } ?: ""
                Text(
                    "已沉淀 ${summary?.count ?: 0} 条事实$last",
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.text2,
                )
                summary?.recentContents?.forEach { content ->
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "· " + content.replace('\n', ' ').take(80),
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.text3,
                        maxLines = 2,
                    )
                }
            }
        }
    }
}
