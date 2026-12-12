package com.qianyan.application.usecase.writing

import com.qianyan.application.error.ApplicationError
import com.qianyan.application.error.ApplicationException
import com.qianyan.application.error.ErrorMapper
import com.qianyan.application.error.userFacingFailureText
import com.qianyan.application.usecase.UseCase
import com.qianyan.application.usecase.chapter.ChapterUseCases
import com.qianyan.application.usecase.commit.CommitUseCases
import com.qianyan.application.usecase.task.TaskManagerUseCases
import com.qianyan.application.usecase.vocabulary.VocabularyRuleEngine
import com.qianyan.application.usecase.vocabulary.VocabularyRuleUseCases
import com.qianyan.application.usecase.workflow.ChapterPhase
import com.qianyan.application.usecase.workflow.ChapterWorkflowGateway
import com.qianyan.application.usecase.workflow.ChapterWorkflowProgress
import com.qianyan.application.usecase.writing.critique.CritiqueExecutionUseCase
import com.qianyan.application.usecase.writing.revision.RevisionExecutionUseCase
import com.qianyan.model.ChapterId
import com.qianyan.model.DraftId
import com.qianyan.model.NovelId
import com.qianyan.model.VariantId
import com.qianyan.model.change.TextDiff
import com.qianyan.model.change.TextDiffer
import com.qianyan.model.task.TaskType
import com.qianyan.model.workingdraft.WorkingDraft
import com.qianyan.model.workingdraft.WorkingDraftTarget
import com.qianyan.model.workflow.WorkflowKind
import com.qianyan.model.writing.Draft
import com.qianyan.model.writing.DraftStatus
import kotlinx.datetime.Clock
import com.qianyan.storage.repository.NovelRepository

/**
 * P20-P3 · WriterFacade —— Android Writer 与既有 Application 能力之间的**用户层 Application API**。
 *
 * **不是第二套写作 Pipeline**，也不复刻任何业务规则；只做两件事：
 *   1) 用户意图 → 既有 Application API 的参数转换（novelId/variantId/chapterId → 既有 UseCase 调用）；
 *   2) 持久化状态 → 用户层上下文投影（[WriterChapterContext]）。
 *
 * 委托关系（全部复用既有能力）：
 *  - Draft 读 / 保存 → [WriterUseCases]（→ DraftRepository）；
 *  - **AI 继续写** → 既有 [ChapterWorkflowGateway]（startChapter / advance 驱动 durable Workflow →
 *    Planning → Writing，DecisionPolicy 由 Application orchestration 注入，Writer 只消费）；
 *  - **AI 改写** → 既有 [CritiqueExecutionUseCase] + [RevisionExecutionUseCase]（与 WorkflowOrchestrator
 *    的 CRITIQUE / REVISION 步骤**同一对** UseCase，不新增业务规则 / Gate）。
 *
 * 明确不做：UI 不接触 Repository / Provider / Agent（本 Facade 是其唯一出口）；不 Decision（无 DecisionModel）；
 * 不新建数据库表 / 不改 Markdown Contract。
 */
class WriterFacade(
    private val chapters: ChapterUseCases,
    private val projects: com.qianyan.application.usecase.project.ProjectUseCases,
    private val novelRepository: NovelRepository,
    private val drafts: WriterUseCases,
    private val workflow: ChapterWorkflowGateway,
    private val critique: CritiqueExecutionUseCase,
    private val revision: RevisionExecutionUseCase,
    private val taskManager: TaskManagerUseCases,
    private val commits: CommitUseCases,
    private val workingDrafts: com.qianyan.application.usecase.draft.WorkingDraftUseCases,
    private val vocabularyRules: VocabularyRuleUseCases,
    /** M-26：修订链观测（AgentSession + Activity 发射用；复用既有 I4 语义，不造第二套日志）。 */
    private val sessions: com.qianyan.application.usecase.session.AgentSessionUseCases,
    private val activities: com.qianyan.application.usecase.log.ActivityUseCases,
    errorMapper: ErrorMapper,
) : WriterGateway, UseCase(errorMapper) {

    /** 只读打开上下文：章节信息 + 章节最新 Draft + durable Workflow 阶段投影（不推进任何状态）。 */
    override fun loadContext(novelId: NovelId, variantId: VariantId?, chapterId: ChapterId): WriterChapterContext {
        val chapter = guard { chapters.findById(chapterId) }
            ?: throw ApplicationException(ApplicationError.EntityNotFound("Chapter 不存在: ${chapterId.value}"))
        val progress = workflow.getChapterProgress(chapterId)
        // P1-02c+d：AI 待审工作产物（WorkingDraft）——按 Project 内的章节工作产物投影；
        // 它是 WorkingDraftId（非 DraftId），只投影**正文**，不伪装成 Draft。
        val pending = latestWorking(guard { projects.projectOf(novelId) }.projectId, chapterId)
        return WriterChapterContext(
            novelId = novelId,
            novelTitle = guard { novelRepository.getNovel(novelId) }?.title ?: "",
            chapterId = chapterId,
            chapterTitle = chapter.title,
            draft = drafts.latestDraft(chapterId),
            phase = progress.phase,
            waitingForUser = progress.waitingForUser,
            pendingWorkingContent = pending?.content,
            // 只有 Gate 仍 PENDING 时才投影候选/原文/Diff；已拒绝的候选不再作为待审内容展示。
            pendingProposal = pending
                ?.takeIf { progress.waitingForUser }
                ?.let { proposalOf(it) },
        )
    }

    /** 该章节**最新创建**的 AI 待审工作产物（无 / 已丢弃 → null；同时间按 id 稳定）。 */
    private fun latestWorking(projectId: com.qianyan.model.ProjectId, chapterId: ChapterId): WorkingDraft? =
        guard { workingDrafts.list(projectId) }
            .filter { it.target.chapterId == chapterId && !it.status.isTerminal }
            .maxWithOrNull(compareBy({ it.createdAt }, { it.workingDraftId.value }))

    /** 候选审查投影：原文（基线） + 候选正文 + 既有 TextDiffer 行级 Diff。 */
    private fun proposalOf(working: WorkingDraft): WriterPendingProposal {
        val baseContent = working.base.baseDraftId
            ?.let { baseDraftId -> drafts.draft(baseDraftId)?.content }
            .orEmpty()
        return WriterPendingProposal(
            baseContent = baseContent,
            candidateContent = working.content,
            diff = TextDiffer.diff(baseContent, working.content),
            ruleHits = working.ruleHits,
            ruleSkips = working.ruleSkips,
        )
    }

    /** **作者手动保存正文**（P1-01f「保存即批准」）：保存后经既有 [CommitUseCases] 形成 **Canonical Commit**
     *  （同一 DB 事务：正文与 Canonical 一起成功或一起回滚）。
     *  AI 产出**不走**本入口（continue / rewrite 走既有 Workflow + Human Gate），因此不会被自动 Canonical 化。 */
    override fun saveContent(draftId: DraftId, content: String): Draft {
        commits.commitAuthorSave(draftId, content)
        return drafts.draft(draftId)
            ?: throw ApplicationException(ApplicationError.EntityNotFound("Draft 不存在: ${draftId.value}"))
    }

    /**
     * **空章节作者首稿**（O-84）：章节尚无 Draft 时，作者手写正文直接建立首稿并写入 Canonical。
     *
     * 语义与 TXT 导入初始化一致：`DraftId("${chapterId}#author-first")` 确定性 ID（重复调用不产生第二行）、
     * status=WRITTEN、format=null、planId/previousDraftId=null；正文 trim 后落库。
     * 正典写入**复用**既有 [CommitUseCases.commitAuthorSave]（same-row，summary 仍为「作者手动保存（保存即批准）」），
     * 不新增 Commit 入口、不改 Schema / 枚举。
     */
    override fun saveFirstDraft(chapterId: ChapterId, content: String): Draft {
        val body = content.trim()
        if (body.isBlank()) {
            throw ApplicationException(ApplicationError.InvalidOperation("正文为空，无法保存首稿：chapter ${chapterId.value}"))
        }
        val chapter = guard { chapters.findById(chapterId) }
            ?: throw ApplicationException(ApplicationError.EntityNotFound("Chapter 不存在: ${chapterId.value}"))
        val draftId = DraftId("${chapterId.value}#author-first")
        val existing = guard { drafts.draft(draftId) }
        val now = Clock.System.now()
        val draft = Draft(
            draftId = draftId,
            novelId = chapter.novelId,
            variantId = chapter.variantId,
            scope = chapter.scope,
            chapterId = chapter.chapterId,
            planId = null,
            previousDraftId = null,
            content = body,
            format = null,
            status = DraftStatus.WRITTEN,
            createdAt = existing?.createdAt ?: now,
            updatedAt = now,
        )
        drafts.save(draft)
        commits.commitAuthorSave(draftId, body)
        return drafts.draft(draftId) ?: draft
    }

    /**
     * AI 继续写：驱动既有章节 Workflow 前进（PLANNING → WRITING → …），返回进度投影。
     * 尚无 Workflow 时先创建骨架（与既有 ChapterWorkflowGateway 语义一致），不由 UI 决定步骤。
     */
    override fun continueWriting(novelId: NovelId, variantId: VariantId?, chapterId: ChapterId): ChapterWorkflowProgress =
        continueWriting(novelId, variantId, chapterId, onDelta = null)

    /**
     * DSH-07R：带增量回调的继续写。增量只经 [WriterDeltaSink] 传给显示层，
     * 不改变 Workflow / 候选 / 人工门语义；进入 [novelId] 与进行中任务无关。
     */
    override fun continueWriting(
        novelId: NovelId,
        variantId: VariantId?,
        chapterId: ChapterId,
        onDelta: ((String) -> Unit)?,
    ): ChapterWorkflowProgress {
        return WriterDeltaSink.withSink(onDelta) {
            // M-26B：观测窗口起点——两步法 CREATED → ACTIVE（照 M-26 先例），kind 沿用既有词汇。
            val obsSessionId = sessions.activate(sessions.startSession(novelId).sessionId).sessionId
            // M-26B：活动句柄（抛错兜底收敛用；吸收式失败在推进结果处收敛）。
            var openActivityId: com.qianyan.model.ActivityId? = null
            try {
            // P2/FD-1：只有**本次推进真正新产生**的 Draft 才打受控 Markdown 标记。
            // 先记录推进前的 Draft 身份，避免把章节上已有的 legacy Draft（format=null）当成"新 AI Draft"回溯迁移
            // ——例如章节 Workflow 已 COMPLETED、本次 advance 不产生新 Draft 的情况。
            val draftBefore = drafts.latestDraft(chapterId)?.draftId
            if (workflow.getChapterProgress(chapterId).phase == ChapterPhase.NOT_STARTED) {
                openActivityId = activities.start(obsSessionId, "PLANNING", "「继续写」创作链：创建章节工作流并规划").activityId
                workflow.startChapter(novelId, variantId, chapterId)
                activities.complete(openActivityId!!, "「继续写」创作链：创建章节工作流并规划完成")
                openActivityId = null
            }
            openActivityId = activities.start(obsSessionId, "WRITING", "「继续写」创作链：推进").activityId
            // M-26D：本类已自包观测窗口（PLANNING / WRITING），推进走显式 quiet 契约，避免双重计数。
            val progress = workflow.advanceQuiet(chapterId)
            // M-26B：推进结果相位记入 summary；吸收式失败（runForward 既有语义：LLM 链失败以
            // FAILED 相位投影呈现、不抛错）在此收敛观测（活动 fail + 会话 fail，清洗口径同 M-26）。
            if (progress.phase == ChapterPhase.FAILED) {
                activities.fail(openActivityId!!, userFacingFailureText("", progress.failureMessage ?: "创作链推进失败"))
                openActivityId = null
                runCatching { sessions.fail(obsSessionId) }
            } else {
                activities.complete(openActivityId!!, "「继续写」创作链：推进至 ${progress.phase.name}")
                openActivityId = null
            }
            drafts.latestDraft(chapterId)
                ?.takeIf { it.draftId != draftBefore }
                ?.let { drafts.stampControlledMarkdown(it) }
            if (progress.phase != ChapterPhase.FAILED) {
                sessions.complete(obsSessionId)
            }
            progress
            } catch (t: Throwable) {
                // M-26B：抛错兜底——先收敛观测再 throw（诊断原文保留；清洗口径同 M-26）。
                openActivityId?.let { id -> runCatching { activities.fail(id, userFacingFailureText("", describeFailure(t))) } }
                runCatching { sessions.fail(obsSessionId) }
                throw t
            }
        }
    }

    /** 拒绝当前待决 Gate（薄委托既有章节 Workflow reject；Canonical 不变）。 */
    override fun rejectGate(chapterId: ChapterId): ChapterWorkflowProgress = workflow.reject(chapterId)

    /**
     * AI 改写：对章节最新 Draft 复用既有 Critique → Revision，但产物进入 **WorkingDraft**，
     * 再经既有章节 Workflow 进入 **CONFIRMATION → Human Gate**。
     *
     * 硬保证：本入口**不写** `ChapterDraft`、不产生 Canonical；只有人工批准后才由既有
     * Change/Commit 链形成正式正文。原稿在批准前保持不变。
     */
    override fun rewrite(novelId: NovelId, variantId: VariantId?, chapterId: ChapterId): ChapterWorkflowProgress {
        val current = drafts.latestDraft(chapterId)
            ?: throw ApplicationException(ApplicationError.EntityNotFound("章节 $chapterId 尚无 Draft，无法改写"))
        // 已有未决候选 / 工作流仍在进行 ⇒ 先收敛当前轮次，避免并行提案与无谓 LLM 调用。
        val progress = workflow.getChapterProgress(chapterId)
        if (progress.waitingForUser) {
            throw ApplicationException(
                ApplicationError.InvalidOperation("chapter $chapterId 已有待确认的 AI 提案，请先批准或拒绝"),
            )
        }
        when (progress.phase) {
            ChapterPhase.PLANNING,
            ChapterPhase.WRITING,
            ChapterPhase.REVIEWING,
            ChapterPhase.REVISING,
            ChapterPhase.UPDATING_STORY,
            -> throw ApplicationException(
                ApplicationError.InvalidOperation(
                    "chapter $chapterId 当前工作流仍在进行（${progress.phase.name}），请先继续或恢复",
                ),
            )
            else -> Unit
        }
        val projectId = guard { projects.projectOf(novelId) }.projectId
        // 先建工作产物（基线 = 当前 Draft），修订结果写回同一 WorkingDraft（不产生新 Draft 行）。
        val working = workingDrafts.create(
            projectId = projectId,
            target = WorkingDraftTarget(novelId, chapterId, variantId),
            content = current.content,
            baseDraftId = current.draftId,
        )
        // O-76（A-26）：Task 生命周期归创建方——create → start → 成功 complete / 失败 fail。
        // 两个任务都成功才 complete；任一阶段失败，另一任务按当前状态补偿（RUNNING→fail，PENDING→cancel）。
        // O-92：start 单独 try——start 抛错时新任务仍停在 PENDING，只能 cancel（状态机禁止 PENDING→FAILED）。
        // M-26：修订链观测窗口起点——复用既有 I4 语义（AgentSession + ActivityUseCases），
        // kind 沿用既有词汇 CRITIQUE / REVISION（与 WorkflowStep 相位同名），不造第二套日志。
        // 会话经既有状态机 CREATED → ACTIVE（进入工作）后，收尾 complete / fail 均为合法单步转换。
        val obsSessionId = sessions.activate(sessions.startSession(novelId).sessionId).sessionId
        val critiqueTaskId = taskManager.create(TaskType.WRITING)
        try {
            taskManager.start(critiqueTaskId)
        } catch (t: Throwable) {
            // M-26：失败先收敛观测再补偿、再 throw（诊断原文保留）。
            runCatching { sessions.fail(obsSessionId) }
            runCatching { taskManager.cancel(critiqueTaskId) }
            throw t
        }
        val revisionTaskId = taskManager.create(TaskType.WRITING)
        try {
            taskManager.start(revisionTaskId)
        } catch (t: Throwable) {
            runCatching { sessions.fail(obsSessionId) }
            failOrCancel(critiqueTaskId, describeFailure(t))
            runCatching { taskManager.cancel(revisionTaskId) }
            throw t
        }
        val critiqueActivity = activities.start(obsSessionId, "CRITIQUE", "「让 Qianyan 修改」修订链：评审")
        val verdict = try {
            critique.execute(critiqueTaskId, current)
        } catch (t: Throwable) {
            val reason = describeFailure(t)
            runCatching { activities.fail(critiqueActivity.activityId, userFacingFailureText("", reason)) }
            runCatching { sessions.fail(obsSessionId) }
            failOrCancel(critiqueTaskId, reason)
            failOrCancel(revisionTaskId, reason)
            throw t
        }
        activities.complete(critiqueActivity.activityId, "「让 Qianyan 修改」修订链：评审完成")
        val revisionActivity = activities.start(obsSessionId, "REVISION", "「让 Qianyan 修改」修订链：修订")
        val revised = try {
            revision.reviseWorking(
                revisionTaskId,
                working.workingDraftId.value,
                current.content,
                verdict,
                novelId,
            )
        } catch (t: Throwable) {
            val reason = describeFailure(t)
            runCatching { activities.fail(revisionActivity.activityId, userFacingFailureText("", reason)) }
            runCatching { sessions.fail(obsSessionId) }
            failOrCancel(revisionTaskId, reason)
            failOrCancel(critiqueTaskId, reason)
            throw t
        }
        activities.complete(revisionActivity.activityId, "「让 Qianyan 修改」修订链：修订完成")
        taskManager.complete(critiqueTaskId)
        taskManager.complete(revisionTaskId)
        // M-26：观测窗口收尾（评审 + 修订均完成）——会话收敛 COMPLETED。
        sessions.complete(obsSessionId)
        // T-O37-A：改写路径与继续写共用同一引擎/同一规则读取（不复制实现）。
        val applied = VocabularyRuleEngine.apply(
            revised,
            vocabularyRules.activeFor(novelId, variantId),
        )
        workingDrafts.replace(working.workingDraftId, applied.content, applied.hits, applied.skipped)
        // 无实际变化 ⇒ 不建立无法提交的 Human Gate（Commit 会以 NO_CHANGES 拒绝）。
        // 无实际变化以**规则应用后**的候选为准（规则命中也是真实变化）。
        if (applied.content == current.content) {
            workingDrafts.discard(working.workingDraftId)
            throw ApplicationException(
                ApplicationError.InvalidOperation("AI 改写未产生实际变化，未进入人工确认"),
            )
        }
        workflow.startChapter(novelId, variantId, chapterId, WorkflowKind.REWRITE_CHAPTER)
        return try {
            workflow.proposeRewrite(chapterId, working.workingDraftId)
        } catch (t: Throwable) {
            // 提案失败不得留下无 Gate 的孤儿候选污染后续投影。
            runCatching { workingDrafts.discard(working.workingDraftId) }
            throw t
        }
    }

    /** 失败原因文本：类型化错误取 error 描述，其余取 message（保证 Task.error 非空）。 */
    private fun describeFailure(t: Throwable): String =
        (t as? ApplicationException)?.error?.toString() ?: (t.message ?: t.toString())

    /**
     * 任务补偿：已 start（RUNNING）→ fail；仍在 PENDING → cancel（状态机禁止 PENDING→FAILED）。
     * 补偿本身失败不覆盖原始异常（调用方仍抛原异常）。
     */
    private fun failOrCancel(taskId: com.qianyan.model.TaskId, reason: String) {
        val status = runCatching { taskManager.findById(taskId).status }.getOrNull() ?: return
        runCatching {
            if (status == com.qianyan.model.task.TaskStatus.PENDING) {
                taskManager.cancel(taskId)
            } else {
                taskManager.fail(taskId, reason)
            }
        }
    }
}

/** AI 候选审查投影（原文 + 候选 + 行级 Diff；不是 Draft，也不可直接保存）。 */
data class WriterPendingProposal(
    val baseContent: String,
    val candidateContent: String,
    val diff: TextDiff,
    /** T-O37-A：候选正文应用过的词库规则命中（空 = 未命中）；仅供审查展示。 */
    val ruleHits: List<com.qianyan.model.vocabulary.VocabularyRuleHit> = emptyList(),
    /** T-O37-A2：本次候选可见但未执行的规则（与对应 WorkingDraft 一致）；仅供审查展示。 */
    val ruleSkips: List<com.qianyan.model.vocabulary.VocabularyRuleSkip> = emptyList(),
)

/** Writer 用户层上下文（章节信息 + 最新 Draft + 阶段投影；不含 Repository / Agent / Workflow 内部对象）。 */
data class WriterChapterContext(
    val novelId: NovelId,
    val novelTitle: String,
    val chapterId: ChapterId,
    val chapterTitle: String,
    /** 章节最新 Draft；尚无草稿 → null（UI 不伪造，需先由 AI 生成初稿）。 */
    val draft: Draft?,
    /** durable Workflow 阶段投影（[ChapterPhase]；无 Workflow → NOT_STARTED）。 */
    val phase: ChapterPhase,
    /** 当前是否停在**未决** Human Gate（已拒绝/已批准后收敛中均为 false）。 */
    val waitingForUser: Boolean = false,
    /**
     * P1-02c+d：AI **待审工作产物**正文（WorkingDraft）。
     * 它不是章节 Draft（无 DraftId、不可直接保存）；作者批准（人工门）后经正式 Commit 才产生 Canonical 载体 Draft。
     * 无待审工作产物 → null。
     */
    val pendingWorkingContent: String? = null,
    /** 审批前的候选审查投影；仅当 Gate 仍 PENDING 时非空（已拒绝的候选不再作为待审内容展示）。 */
    val pendingProposal: WriterPendingProposal? = null,
)

/**
 * 用户层 Writer 访问 seam（P20-P3）：Android 只依赖此接口 + [WriterChapterContext] / 既有
 * [ChapterWorkflowProgress]，不接触 Repository / Provider / Agent / Workflow 内部。
 * 唯一实现即 [WriterFacade]；测试提供替身。
 */
interface WriterGateway {
    fun loadContext(novelId: NovelId, variantId: VariantId?, chapterId: ChapterId): WriterChapterContext
    fun saveContent(draftId: DraftId, content: String): Draft
    /** 空章节首稿：章节尚无 Draft 时由作者手写正文建立首稿并写 Canonical（O-84）。 */
    fun saveFirstDraft(chapterId: ChapterId, content: String): Draft
    fun continueWriting(novelId: NovelId, variantId: VariantId?, chapterId: ChapterId): ChapterWorkflowProgress
    /**
     * DSH-07R：带增量回调的继续写（显示缓冲）。
     *
     * 默认实现忽略回调、委托三参版本——既有替身零改动即兼容；
     * 生产实现 [WriterFacade] 覆盖它并把增量透传给 Writing 执行链。
     */
    fun continueWriting(
        novelId: NovelId,
        variantId: VariantId?,
        chapterId: ChapterId,
        onDelta: ((String) -> Unit)?,
    ): ChapterWorkflowProgress = continueWriting(novelId, variantId, chapterId)
    /** AI 改写 ⇒ WorkingDraft + Human Gate（批准前不产生 Draft / Canonical）。 */
    fun rewrite(novelId: NovelId, variantId: VariantId?, chapterId: ChapterId): ChapterWorkflowProgress
    /** 拒绝当前待决 Gate（幂等；委托既有章节 Workflow 生产入口）。 */
    fun rejectGate(chapterId: ChapterId): ChapterWorkflowProgress
}