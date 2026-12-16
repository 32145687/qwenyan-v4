package com.qianyan.application.usecase.workflow

import com.qianyan.application.error.ApplicationError
import com.qianyan.application.error.ApplicationException
import com.qianyan.application.error.ErrorMapper
import com.qianyan.application.error.userFacingFailureText
import com.qianyan.application.usecase.UseCase
import com.qianyan.application.usecase.author.ObservationCollector
import com.qianyan.application.usecase.writing.WritingSnapshot
import com.qianyan.model.AuthorObservationId
import com.qianyan.model.ChapterId
import com.qianyan.model.DraftId
import com.qianyan.model.NovelId
import com.qianyan.model.VariantId
import com.qianyan.model.author.AuthorCoreScope
import com.qianyan.model.author.AuthorEvidenceType
import com.qianyan.model.author.AuthorObservation
import com.qianyan.model.author.AuthorObservationSource
import com.qianyan.model.change.TextDiffer
import com.qianyan.model.workflow.HumanDecision
import com.qianyan.model.workflow.HumanGateStatus
import com.qianyan.model.workflow.Workflow
import com.qianyan.model.workflow.WorkflowAttemptStatus
import com.qianyan.model.workflow.WorkflowId
import com.qianyan.model.workflow.WorkflowKind
import com.qianyan.model.workflow.WorkflowStatus
import com.qianyan.model.workflow.WorkflowStep
import com.qianyan.model.workflow.WorkflowStepPhase
import com.qianyan.model.workflow.WorkflowStepStatus
import com.qianyan.model.workingdraft.WorkingDraft
import com.qianyan.model.workingdraft.WorkingDraftId
import com.qianyan.model.workingdraft.WorkingDraftStatus
import com.qianyan.storage.repository.DraftRepository
import com.qianyan.storage.repository.WorkflowRepository
import java.util.UUID
import kotlinx.datetime.Clock

/**
 * P12.2 M1-M2 · ChapterWorkflowFacade —— Android / 未来 Desktop 与 Durable Workflow 之间的**用户层 Application API**。
 *
 * **不是新的 Workflow Engine / 不是第二套状态机 / 不是 retry-revision-recovery 逻辑的复刻。**
 * 它只做两件事：
 *   1) 用户意图 → 现有 Application API 的参数转换（chapterId/novelId/variantId → workflowId/gateId）；
 *   2) 持久化 durable Workflow 状态 → 用户层进度投影（[ChapterWorkflowProgress]）。
 *
 * 所有实际推进/审批/续篇/恢复都委托给底层 [WorkflowOrchestrator] / [WorkflowService]（其内部再经
 * 既有 UseCase→Task→AgentRuntime→Repository 链路）。Facade 不复制 [Workflow]/[WorkflowStep]/[WorkflowHumanGate]
 * 到内存、不在方法内维护 currentStep/currentGate，一切以 DB durable state 为准。
 *
 * 对外一致使用 [ApplicationException]（[ApplicationError]），不泄漏 Workflow/Task/Provider/SQLDelight 细节。
 *
 * 本文件还承载两个用户层最小 DTO：[ChapterPhase]（用户可读阶段）与 [ChapterWorkflowProgress]（进度投影），
 * 以及一个用户层访问 seam [ChapterWorkflowGateway]（仅用户层方法签名，供 Android/Desktop 注入与测试替身）。
 */
class ChapterWorkflowFacade(
    private val workflowRepository: WorkflowRepository,
    private val draftRepository: DraftRepository,
    private val orchestrator: WorkflowOrchestrator,
    private val workflowService: WorkflowService,
    private val postCommitFinalizerProvider: () -> PostCommitFinalizer,
    /** BASE-M-5 R3 · 未提交候选预览取数（WorkingDraft 工作区；di 注入）。 */
    private val workingDrafts: com.qianyan.application.usecase.draft.WorkingDraftUseCases,
    /** M-26C · 驱动链可观测性：复用既有 I4 会话语义（不造第二套日志）。 */
    private val sessions: com.qianyan.application.usecase.session.AgentSessionUseCases,
    /** M-26C · 驱动链可观测性：复用既有 I4 活动语义。 */
    private val activities: com.qianyan.application.usecase.log.ActivityUseCases,
    /** M-36 · P1 决策观测接线：门决策 → AuthorObservation（best-effort，fail-open）。 */
    private val observations: ObservationCollector,
    errorMapper: ErrorMapper,
) : ChapterWorkflowGateway, UseCase(errorMapper) {

    /** 延迟解析（容器初始化期间 facade 可能先于 finalizer 被引用）。 */
    private val postCommitFinalizer: PostCommitFinalizer get() = postCommitFinalizerProvider()

    /* ---------- 用户意图 → 现有 Application API（薄转换） ---------- */

    /**
     * 启动一个章节 Workflow（幂等：该 chapter 已有 Workflow 则直接返回进度）。
     * 仅创建 durability 骨架（Workflow 行）；不自动推进（后续调 [advance]/[resume]）。
     */
    override fun startChapter(novelId: NovelId, variantId: VariantId?, chapterId: ChapterId, kind: WorkflowKind): ChapterWorkflowProgress {
        if (findWorkflowByChapter(chapterId) == null) {
            val now = Clock.System.now()
            guard {
                workflowRepository.createWorkflow(
                    Workflow(
                        workflowId = WorkflowId(UUID.randomUUID().toString()),
                        novelId = novelId, variantId = variantId, kind = kind,
                        status = WorkflowStatus.CREATED, activeChapterId = chapterId,
                        createdAt = now, updatedAt = now,
                    ),
                )
            }
        }
        return getChapterProgress(chapterId)
    }

    /**
     * 推进当前章节 workflow（runForward 到 WAITING_HUMAN / 完成 / 未接入处），返回进度投影。
     *
     * P1-02g：本入口语义为**显式作者请求**（继续创作 / 推进任务）⇒ 若当前待决 Gate 已被**拒绝**，
     * 允许在同一 Workflow 上开启新的决议轮次（新 Gate，旧 Gate 保持 REJECTED；不重新生成内容）。
     * 与 [resume] 的区别：恢复路径**不得**因刷新 / 恢复而自动创建新 Gate。
     */
    override fun advance(chapterId: ChapterId): ChapterWorkflowProgress {
        val wf = requireWorkflowByChapter(chapterId)
        // M-26C：一次调用 = 一个观测窗口（kind 用入口语义词 ADVANCE；推进结果相位记入 summary）。
        return observeDriverEntry(wf.novelId, "ADVANCE", "「继续创作」推进链") {
            advanceCore(wf, chapterId)
        }
    }

    /**
     * M-26D：不发射观测的推进变体（显式契约，替换 M-26C 的调用栈嗅探式嵌套抑制）。
     *
     * 供**上游已自包观测窗口**的调用方使用（当前唯一：WriterFacade「继续写」链，已发
     * PLANNING / WRITING 活动）；与 [advance] 的推进语义逐字一致，仅去掉观测发射。
     */
    override fun advanceQuiet(chapterId: ChapterId): ChapterWorkflowProgress {
        val wf = requireWorkflowByChapter(chapterId)
        return advanceCore(wf, chapterId)
    }

    /** advance 的推进主体（原语义零改动；观测版与 quiet 版共享）。 */
    private fun advanceCore(wf: Workflow, chapterId: ChapterId): ChapterWorkflowProgress {
        guard { orchestrator.runForward(wf.workflowId, allowReentryAfterReject = true) }
        return projectAfterRun(wf, chapterId)
    }

    /**
     * 恢复并推进章节 workflow。建立在既有 durable recovery 之上（Orchestrator.runForward 按
     * resultReference-first 幂等恢复），不维护任何 Facade 内存 current state；不依赖 ChapterWritingSession。
     */
    override fun resume(chapterId: ChapterId): ChapterWorkflowProgress {
        val wf = requireWorkflowByChapter(chapterId)
        // M-26C：kind = RESUME（M-22「继续推进修订」入口即此链）。
        return observeDriverEntry(wf.novelId, "RESUME", "「恢复」推进链") {
            guard { orchestrator.runForward(wf.workflowId) }
            projectAfterRun(wf, chapterId)
        }
    }

    /** 只读进度投影（不推进、不改变任何 durable 状态）。 */
    override fun getChapterProgress(chapterId: ChapterId): ChapterWorkflowProgress {
        val wf = findWorkflowByChapter(chapterId) ?: return ChapterWorkflowProgress.blank(chapterId)
        return project(wf)
    }

    /**
     * BASE-M-5 R3 · 未提交 AI 候选预览（呈现用；只读）。
     *
     * 来源 = 该章节 Workflow 最近一个携带 `WORKING:<id>` 引用的 WRITING/REVISION Step
     * → WorkingDraft（status=WORKING 未提交）。修复 M-1 真机「候选消失」呈现缺口：
     * 候选一直持久化在 WorkingDraft（Checkpoint 快照），正文区此前不显示 → 「0 字」误导。
     */
    override fun workingCandidatePreview(chapterId: ChapterId): String? {
        val wf = findWorkflowByChapter(chapterId) ?: return null
        val ref = workflowRepository.listSteps(wf.workflowId)
            .lastOrNull { step ->
                step.chapterId == chapterId &&
                    (step.phase == WorkflowStepPhase.WRITING || step.phase == WorkflowStepPhase.REVISION) &&
                    step.resultReference?.startsWith(WritingSnapshot.WORKING_REF_PREFIX) == true
            }
            ?.resultReference
            ?: return null
        val workingDraftId = ref.removePrefix(WritingSnapshot.WORKING_REF_PREFIX)
        return runCatching { workingDrafts.get(WorkingDraftId(workingDraftId)) }.getOrNull()
            ?.takeIf { it.status == com.qianyan.model.workingdraft.WorkingDraftStatus.WORKING }
            ?.content
    }

    /** HITL：批准当前待确认闸门（幂等，重复 approve 不产生副作用）。审批后**同一次调用内**显式推进到收尾。 */
    override fun approve(chapterId: ChapterId): ChapterWorkflowProgress {
        val wf = requireWorkflowByChapter(chapterId)
        // M-26C：幂等分支与主分支共享同一观测窗口（一次调用 = 一个窗口），kind = APPROVE。
        return observeDriverEntry(wf.novelId, "APPROVE", "「通过确认」推进链") { sessionId ->
            approveAndAdvance(wf, chapterId, sessionId)
        }
    }

    /** M-26C：approve 的决议 + 推进主体（原语义零改动，仅被观测窗口包裹）。 */
    private fun approveAndAdvance(
        wf: Workflow,
        chapterId: ChapterId,
        sessionId: String,
    ): ChapterWorkflowProgress {
        val gateId = wf.pendingGateId
        if (gateId == null) {
            // O-52：批准已收尾（pendingGateId 已清空）⇒ 幂等 no-op，覆盖同一次双击的第二击 / 重复恢复。
            if (wf.status == WorkflowStatus.RUNNING || wf.status == WorkflowStatus.COMPLETED) {
                guard { orchestrator.runForward(wf.workflowId) }
                return getChapterProgress(chapterId)
            }
            throw ApplicationException(ApplicationError.InvalidOperation("chapter $chapterId 无待确认闸门"))
        }
        val pendingWorkingDraft = latestWorkingDraft(chapterId, wf)
        guard { orchestrator.approveGate(gateId) }
        // M-36：决议已成立 → 采集作者决策观测（fail-open；不阻塞后续推进）。
        recordDecisionObservation(wf, chapterId, gateId.value, AuthorEvidenceType.ADOPT, sessionId, pendingWorkingDraft)
        // O-52：批准 = 决议 + 提交事实；显式推进完成 CONFIRMATION（清 pendingGateId）→ KNOWLEDGE_UPDATE → COMPLETED。
        guard { orchestrator.runForward(wf.workflowId) }
        return getChapterProgress(chapterId)
    }

    /**
     * T-O108（A-32）· **批准快路径**：决议 + Canonical 提交 + 投递后台收尾，**不**执行 runForward。
     *
     * 调用返回时：Gate 已 RESOLVED、CommitHistory 已落、后台任务已入队 —— UI 可立即恢复按钮行与新正文；
     * WMU 与 KNOWLEDGE_UPDATE 由 [PostCommitFinalizer] 在后台完成（失败可见、可手动重试）。
     */
    override fun approveDecision(chapterId: ChapterId): ChapterWorkflowProgress {
        val wf = requireWorkflowByChapter(chapterId)
        val gateId = wf.pendingGateId
        if (gateId == null) {
            if (wf.status != WorkflowStatus.RUNNING && wf.status != WorkflowStatus.COMPLETED) {
                throw ApplicationException(ApplicationError.InvalidOperation("chapter $chapterId 无待确认闸门"))
            }
        } else {
            // M-36：决议前取工作产物（提交后可能已废弃，取不到则如实留空）。
            val pendingWorkingDraft = latestWorkingDraft(chapterId, wf)
            guard { orchestrator.approveDecisionOnly(gateId) }
            // M-36：快路径决议同样采集（无驱动会话窗口 ⇒ sessionId 留空）。
            recordDecisionObservation(wf, chapterId, gateId.value, AuthorEvidenceType.ADOPT, null, pendingWorkingDraft)
        }
        ensurePostCommitJob(chapterId)
        return getChapterProgress(chapterId)
    }

    /** 幂等投递后台收尾（不推进、不提交）：仅 RUNNING 且仍有 pendingGateId（= 已批准未收尾）时入队。 */
    override fun ensurePostCommitJob(chapterId: ChapterId) {
        val wf = findWorkflowByChapter(chapterId) ?: return
        if (wf.status != WorkflowStatus.RUNNING) return
        val gateId = wf.pendingGateId ?: return
        postCommitFinalizer.enqueue(
            historyId = null,
            gateId = gateId.value,
            workflowId = wf.workflowId.value,
            chapterId = chapterId.value,
        )
    }

    /** 异步启动该章节的后台收尾（不阻塞调用方；调用方须在 IO 线程/协程调用本方法）。 */
    override fun runPostCommit(chapterId: ChapterId) {
        ensurePostCommitJob(chapterId)
        postCommitFinalizer.runPending(chapterId.value)
    }

    /** 手动重试：按该章节最近一次收尾负载新建后台任务并立即执行（失败会再次可见，不静默）。 */
    override fun retryPostCommit(chapterId: ChapterId): ChapterWorkflowProgress {
        postCommitFinalizer.retryChapter(chapterId.value)
        postCommitFinalizer.runPending(chapterId.value)
        return getChapterProgress(chapterId)
    }

    override fun postCommitState(chapterId: ChapterId): PostCommitStage =
        postCommitFinalizer.stateOf(chapterId.value)

    /**
     * HITL：拒绝当前待确认闸门（幂等）。复用既有 [WorkflowService.rejectGate]：
     * PENDING → RESOLVED+REJECTED；Canonical 不变；旧 Gate 永不复用。
     * 已批准 → 类型化拒绝（批准只能走 [approve] 收敛，绝不改写为拒绝）。
     * 拒绝后 Workflow 保持 `WAITING_HUMAN` 且 `pendingGateId` 指向已决议 Gate；
     * 仅显式 [advance] 才会由既有 `reopenRejectedRound` 开启**新**决议轮次。
     */
    override fun reject(chapterId: ChapterId): ChapterWorkflowProgress {
        val wf = requireWorkflowByChapter(chapterId)
        val gateId = wf.pendingGateId
            ?: throw ApplicationException(ApplicationError.InvalidOperation("chapter $chapterId 无待确认闸门"))
        val gate = guard { workflowRepository.getGate(gateId) }
            ?: throw ApplicationException(ApplicationError.EntityNotFound("Gate 不存在: ${gateId.value}"))
        if (gate.status == HumanGateStatus.RESOLVED) {
            if (gate.decision != HumanDecision.REJECTED) {
                throw ApplicationException(
                    ApplicationError.InvalidOperation("Gate ${gateId.value} 已 ${gate.decision.name}，不能拒绝"),
                )
            }
            return getChapterProgress(chapterId)
        }
        guard { workflowService.rejectGate(gateId, HumanDecision.REJECTED) }
        // M-36：拒绝决议已成立 → 采集 REJECT 观测（fail-open，不改拒绝语义）。
        recordDecisionObservation(wf, chapterId, gateId.value, AuthorEvidenceType.REJECT, null, null)
        return getChapterProgress(chapterId)
    }

    /**
     * AI 改写提案进入既有章节 Workflow 的人工门（不新开 Workflow / 不重跑 Writing）。
     * 具体 Step/Gate 追加由 [WorkflowOrchestrator.proposeRewrite] 承担。
     */
    override fun proposeRewrite(chapterId: ChapterId, workingDraftId: WorkingDraftId): ChapterWorkflowProgress {
        val wf = requireWorkflowByChapter(chapterId)
        guard { orchestrator.proposeRewrite(wf.workflowId, workingDraftId) }
        return getChapterProgress(chapterId)
    }

    /**
     * **显式作废失效轮次**（P1-02j A1）：当前 Gate 已被拒绝、但其工作产物已失效时，关闭该轮并在同一
     * Workflow 上开启新一轮（只建立新一轮骨架，**不**重跑 LLM —— 由后续显式 [advance] 驱动生成）。
     *
     * 非自动：本方法是唯一的作废入口；[resume] / [getChapterProgress] 等只读路径**绝不**触发作废。
     * 前置不满足（未拒绝 / 已批准 / 产物仍可用 / 计划不可验证）→ 类型化失败，不改动任何状态。
     */
    override fun abandonRound(chapterId: ChapterId): ChapterWorkflowProgress {
        val wf = requireWorkflowByChapter(chapterId)
        val gateId = wf.pendingGateId
            ?: throw ApplicationException(ApplicationError.InvalidOperation("chapter $chapterId 无待决闸门，无法作废"))
        guard { orchestrator.abandonRound(gateId) }
        return getChapterProgress(chapterId)
    }

    /** 续篇：由已 COMPLETED 的 source 章节创建/复用下一章的 Workflow，返回**下一章**的用户层进度。幂等。 */
    override fun continueToNextChapter(chapterId: ChapterId): ChapterWorkflowProgress {
        val wf = requireWorkflowByChapter(chapterId)
        // M-26C 实测申报：orchestrator.continueToNextWorkflow 只建/复用目标章 Workflow 骨架
        // （createWorkflow），**不驱动 LLM、不调 runForward** ⇒ 按 M-26B 适配② 骨架处理，不发射观测；
        // 真实写作由后续 advance/resume 驱动时自有观测窗口。CONTINUE_TO_NEXT 语义词本单未启用。
        val targetWf = guard { orchestrator.continueToNextWorkflow(wf.workflowId) }
        return project(requireWorkflow(targetWf))
    }

    /**
     * M-26C · 同步驱动入口的观测窗口（复用既有 I4 语义，不造第二套日志）。
     *
     * 机制（照 M-26 / M-26B 先例）：
     *  - 会话两步法 CREATED → ACTIVE（`sessions.startSession` + `sessions.activate`）；
     *  - 活动 `RUNNING` 起，成功 → COMPLETED（summary 记推进结果相位）；吸收式失败（runForward 既有
     *    语义：LLM 链失败以 FAILED 相位投影呈现、不抛错）→ 活动 fail + 会话 fail；
     *  - 抛错 → catch 兜底先收敛观测（error 经 [userFacingFailureText] 清洗）再 throw 原文。
     *
     * kind 用**入口方法语义词**（ADVANCE / RESUME / APPROVE / CONTINUE_TO_NEXT）：一次 runForward 可跨
     * CONFIRMATION→UPDATING_STORY→COMPLETED，无单一 WorkflowStep 相位可同名。
     */
    private fun observeDriverEntry(
        novelId: NovelId,
        kind: String,
        label: String,
        block: (String) -> ChapterWorkflowProgress,
    ): ChapterWorkflowProgress {
        val sessionId = sessions.activate(sessions.startSession(novelId).sessionId).sessionId
        val activityId = activities.start(sessionId, kind, "$label：推进").activityId
        return try {
            // M-36：把驱动会话 ID 交给调用体，供决策观测记录归属（既有语义零改动）。
            val progress = block(sessionId.value)
            if (progress.phase == ChapterPhase.FAILED) {
                activities.fail(activityId, userFacingFailureText("", progress.failureMessage ?: "$label 推进失败"))
                runCatching { sessions.fail(sessionId) }
            } else {
                activities.complete(activityId, "$label：推进至 ${progress.phase.name}")
                runCatching { sessions.complete(sessionId) }
            }
            progress
        } catch (t: Throwable) {
            // 抛错兜底：先收敛观测再 throw（诊断原文保留于异常本身）。
            runCatching { activities.fail(activityId, userFacingFailureText("", describeFailure(t))) }
            runCatching { sessions.fail(sessionId) }
            throw t
        }
    }

    /** 失败原因文本：类型化错误取 error 描述，其余取 message（照 WriterFacade 同款口径）。 */
    private fun describeFailure(t: Throwable): String =
        (t as? ApplicationException)?.error?.toString() ?: (t.message ?: t.toString())

    /**
     * M-36 · P1 决策观测接线：把一次**已成立**的人工门决议写入既有 Observation 链路
     * （`ObservationCollector.record` → Evidence → CoreCandidate）。
     *
     * 边界（§二/§三）：
     *  - **best-effort fail-open**：整体 `runCatching`，采集异常绝不影响决议结果与后续推进；
     *  - **零新事实源**：复用既有 AuthorObservation / Evidence / Candidate 链路，不新增表/列/迁移；
     *  - **不携带正文**：metadata 只放归属与 diff 统计（novelId / chapterId / gateId / sessionId /
     *    chain / workingDraftId / diffAddedLines / diffRemovedLines）；
     *  - **幂等**：observationId 由 `gateId + decision` 确定性推导，同一决议重复提交不产生第二条观测。
     */
    private fun recordDecisionObservation(
        wf: Workflow,
        chapterId: ChapterId,
        gateId: String,
        decision: AuthorEvidenceType,
        sessionId: String?,
        workingDraft: WorkingDraft?,
    ) {
        runCatching {
            val metadata = buildMap {
                put("novelId", wf.novelId.value)
                put("chapterId", chapterId.value)
                put("gateId", gateId)
                if (sessionId != null) put("sessionId", sessionId)
                // 修改链（WriterFacade.rewrite → startChapter(REWRITE_CHAPTER)）与生成链区分。
                put("chain", if (wf.kind == WorkflowKind.REWRITE_CHAPTER) "REWRITE" else "GENERATE")
                if (workingDraft != null) {
                    put("workingDraftId", workingDraft.workingDraftId.value)
                    val baseText = workingDraft.base.baseDraftId
                        ?.let { id -> draftRepository.getById(id)?.content }
                        .orEmpty()
                    val diff = TextDiffer.diff(baseText, workingDraft.content)
                    put("diffAddedLines", diff.addedLines.toString())
                    put("diffRemovedLines", diff.removedLines.toString())
                }
            }
            observations.record(
                AuthorObservation(
                    observationId = AuthorObservationId("decision-$gateId-${decision.name.lowercase()}"),
                    scope = AuthorCoreScope.NOVEL,
                    decisionType = decision,
                    novelId = wf.novelId,
                    source = AuthorObservationSource.USER_DECISION,
                    metadata = metadata,
                    occurredAt = Clock.System.now(),
                ),
            )
        }
    }

    /**
     * M-36 · 该章节 Workflow 最近一个携带 `WORKING:<id>` 引用的 WRITING/REVISION Step 对应的
     * WorkingDraft（未提交工作产物；DISCARDED 视为已废弃）；取不到 → null。只读，best-effort。
     */
    private fun latestWorkingDraft(chapterId: ChapterId, wf: Workflow): WorkingDraft? = runCatching {
        val ref = workflowRepository.listSteps(wf.workflowId)
            .lastOrNull { step ->
                step.chapterId == chapterId &&
                    (step.phase == WorkflowStepPhase.WRITING || step.phase == WorkflowStepPhase.REVISION) &&
                    step.resultReference?.startsWith(WritingSnapshot.WORKING_REF_PREFIX) == true
            }
            ?.resultReference
            ?: return null
        val workingDraftId = ref.removePrefix(WritingSnapshot.WORKING_REF_PREFIX)
        // 候选未提交即有效：校验后状态为 VALIDATED / INVALID 仍属该轮工作产物（DISCARDED 才是废弃）。
        workingDrafts.get(WorkingDraftId(workingDraftId))
            .takeIf { it.status != WorkingDraftStatus.DISCARDED }
    }.getOrNull()

    /* ---------- 用户层进度投影（只读；不推进状态） ---------- */

    private fun project(wf: Workflow): ChapterWorkflowProgress {
        val chapterId = wf.activeChapterId ?: return blankFrom(wf)
        val steps = guard { workflowRepository.listSteps(wf.workflowId) }
        val revisionCount = steps.count { it.phase == WorkflowStepPhase.REVISION }
        val gate = wf.pendingGateId?.let { guard { workflowRepository.getGate(it) } }
        val waitingForUser = gate?.status == HumanGateStatus.PENDING
        val draftId = guard { draftRepository.latestByChapter(chapterId) }?.draftId
        // P0-3B D4：当前审批轮次绑定的候选工作产物引用。
        // 绑定由 Workflow 的最近一个 WRITING/REVISION Step 的 `WORKING:<id>` 承载（CONFIRMATION Step 本身不写 resultReference）。
        val pendingWorkingRef = gate?.let {
            steps.lastOrNull { step ->
                step.chapterId == chapterId &&
                    (step.phase == WorkflowStepPhase.WRITING || step.phase == WorkflowStepPhase.REVISION) &&
                    step.resultReference?.startsWith(WritingSnapshot.WORKING_REF_PREFIX) == true
            }?.resultReference
        }
        // P0-3B D6：当前 Gate 的决议（PENDING/APPROVED/REJECTED/REQUEST_REVISION；无 Gate → null）。
        val pendingGateDecision = gate?.decision
        // T-O82b-F：FAILED/CANCELLED 时暴露**最近一个 failed attempt** 的真实错误摘要（只读投影）。
        val failureMessage = if (wf.status == WorkflowStatus.FAILED || wf.status == WorkflowStatus.CANCELLED) {
            lastFailedAttemptMessage(steps)
        } else {
            null
        }

        return ChapterWorkflowProgress(
            chapterId = chapterId,
            novelId = wf.novelId,
            variantId = wf.variantId,
            phase = derivePhase(wf, steps),
            waitingForUser = waitingForUser,
            revisionCount = revisionCount,
            draftId = draftId,
            pendingWorkingRef = pendingWorkingRef,
            pendingGateDecision = pendingGateDecision,
            failureMessage = failureMessage,
        )
    }

    /**
     * T-O82b-F：推进后的投影。成功 / 等待人工门时与 [getChapterProgress] 等价；
     * FAILED/CANCELLED 时 Orchestrator 会清空 `activeChapterId`（释放章节占位），
     * 按 chapter 反查只能得到 blank —— 这里用**本次调用已知的 chapterId** 补回，保证失败原因可见。
     */
    private fun projectAfterRun(before: Workflow, chapterId: ChapterId): ChapterWorkflowProgress {
        val current = requireWorkflow(before.workflowId)
        val restored = if (current.activeChapterId == null) current.copy(activeChapterId = chapterId) else current
        return project(restored)
    }

    /**
     * 取该 Workflow **最近一个 failed attempt** 的 `error_message`（Step 倒序 → Attempt 倒序），
     * 单行化 + trim + 截断 ≤[FAILURE_MESSAGE_LIMIT]；无 attempt / 无 message → null。
     * 只读，不改状态机 / 重试策略。
     */
    private fun lastFailedAttemptMessage(steps: List<WorkflowStep>): String? =
        steps.asReversed().asSequence()
            .flatMap { step -> guard { workflowRepository.listAttempts(step.stepId) }.asReversed().asSequence() }
            .firstOrNull { it.status == WorkflowAttemptStatus.FAILED && !it.errorMessage.isNullOrBlank() }
            ?.errorMessage
            ?.let(::normalizeAttemptMessage)

    private fun normalizeAttemptMessage(text: String): String =
        text.replace('\r', ' ').replace('\n', ' ').trim().take(FAILURE_MESSAGE_LIMIT)

    /** 用户层阶段：仅把 durable Workflow/Step 状态投影为可理解阶段（不在此做任何状态迁移）。 */
    private fun derivePhase(wf: Workflow, steps: List<com.qianyan.model.workflow.WorkflowStep>): ChapterPhase = when (wf.status) {
        WorkflowStatus.COMPLETED -> ChapterPhase.COMPLETED
        WorkflowStatus.FAILED -> ChapterPhase.FAILED
        WorkflowStatus.CANCELLED -> ChapterPhase.FAILED
        WorkflowStatus.WAITING_HUMAN -> ChapterPhase.WAITING_CONFIRMATION
        WorkflowStatus.PAUSED,
        WorkflowStatus.CREATED,
        WorkflowStatus.RUNNING,
        -> {
            val current = steps.firstOrNull { it.status != WorkflowStepStatus.COMPLETED && it.status != WorkflowStepStatus.SKIPPED }
            when (current?.phase) {
                WorkflowStepPhase.PLANNING -> ChapterPhase.PLANNING
                WorkflowStepPhase.WRITING -> ChapterPhase.WRITING
                WorkflowStepPhase.CRITIQUE, WorkflowStepPhase.FINALIZE -> ChapterPhase.REVIEWING
                WorkflowStepPhase.REVISION -> ChapterPhase.REVISING
                WorkflowStepPhase.CONFIRMATION -> ChapterPhase.WAITING_CONFIRMATION
                WorkflowStepPhase.KNOWLEDGE_UPDATE -> ChapterPhase.UPDATING_STORY
                null -> ChapterPhase.NOT_STARTED
                else -> ChapterPhase.NOT_STARTED
            }
        }
    }

    private fun findWorkflowByChapter(chapterId: ChapterId): Workflow? =
        guard { workflowRepository.getWorkflowByActiveChapter(chapterId) }

    private fun requireWorkflowByChapter(chapterId: ChapterId): Workflow =
        findWorkflowByChapter(chapterId)
            ?: throw ApplicationException(ApplicationError.EntityNotFound("chapter $chapterId 尚无 Workflow，请先 startChapter"))

    private fun requireWorkflow(id: WorkflowId): Workflow =
        guard { workflowRepository.getWorkflow(id) }
            ?: throw ApplicationException(ApplicationError.EntityNotFound("Workflow 不存在: ${id.value}"))

    private fun blankFrom(wf: Workflow): ChapterWorkflowProgress = ChapterWorkflowProgress(
        chapterId = wf.activeChapterId ?: ChapterId(""),
        novelId = wf.novelId,
        variantId = wf.variantId,
        phase = ChapterPhase.NOT_STARTED,
        waitingForUser = false,
        revisionCount = 0,
        draftId = null,
    )

    private companion object {
        /** T-O82b-F：失败摘要上限（attempt 原文可能很长，UI 只展示这一段）。 */
        const val FAILURE_MESSAGE_LIMIT: Int = 200
    }
}

/** 用户可读章节阶段（Facade 投影；外部为 Android/Desktop 消费，非 WorkflowStepPhase）。 */
enum class ChapterPhase {
    NOT_STARTED, PLANNING, WRITING, REVIEWING, REVISING, WAITING_CONFIRMATION, UPDATING_STORY, COMPLETED, FAILED,
}

/** 用户层章节进度（生命周期由 [ChapterWorkflowFacade] 从 durable Workflow 投影）。非 Workflow 内部对象。 */
data class ChapterWorkflowProgress(
    val chapterId: ChapterId,
    val novelId: NovelId,
    val variantId: VariantId?,
    val phase: ChapterPhase,
    val waitingForUser: Boolean,
    val revisionCount: Int,
    val draftId: DraftId?,
    /**
     * P0-3B D4 · 当前待决 Gate 绑定的**工作产物引用**（`WORKING:<workingDraftId>`；无待决 Gate / 非 AI 候选 → null）。
     * 供幂等桥接判定"待确认审批是否属于本候选"；原始 resultReference 透传，不解析语义。
     */
    val pendingWorkingRef: String? = null,
    /**
     * P0-3B D6 · 当前 Gate 的决议（无 Gate → null）。
     * 供 Agent 侧收敛判断"正式 Gate 是否已拒绝/已批准"；不改变 Gate 状态。
     */
    val pendingGateDecision: HumanDecision? = null,
    /**
     * T-O82b-F · FAILED/CANCELLED 时的**失败原因摘要**（该 Workflow 最近一个 failed attempt 的
     * `error_message`，单行化 + trim + ≤200 字）；成功 / 进行中 / 无 attempt 文本 → null。
     */
    val failureMessage: String? = null,
) {
    companion object {
        fun blank(chapterId: ChapterId): ChapterWorkflowProgress = ChapterWorkflowProgress(
            chapterId = chapterId, novelId = NovelId(""), variantId = null,
            phase = ChapterPhase.NOT_STARTED, waitingForUser = false, revisionCount = 0, draftId = null,
        )
    }
}

/**
 * 用户层 Chapter 工作流访问 seam（P12.2 M3）：Android/未来 Desktop 只依赖此接口 + 用户层
 * [ChapterWorkflowProgress]/[ChapterPhase]，不接触 Workflow/Step/Attempt/Gate/Continuation 内部。
 * 唯一实现即 [ChapterWorkflowFacade]；测试可为它提供替身。
 */
interface ChapterWorkflowGateway {
    fun startChapter(novelId: NovelId, variantId: VariantId?, chapterId: ChapterId, kind: WorkflowKind = WorkflowKind.WRITE_NOVEL): ChapterWorkflowProgress
    fun advance(chapterId: ChapterId): ChapterWorkflowProgress
    /**
     * M-26D：不发射观测的推进变体——供**上游已自包观测窗口**的调用方使用
     * （当前唯一：WriterFacade「继续写」链，已发 PLANNING / WRITING 活动）。
     * 默认委托 [advance]，既有测试替身零改动（未实现即用默认，不破编译、不动断言）。
     */
    fun advanceQuiet(chapterId: ChapterId): ChapterWorkflowProgress = advance(chapterId)
    fun resume(chapterId: ChapterId): ChapterWorkflowProgress
    fun getChapterProgress(chapterId: ChapterId): ChapterWorkflowProgress
    fun approve(chapterId: ChapterId): ChapterWorkflowProgress
    /**
     * T-O108（A-32）：批准快路径（决议 + 提交 + 投递后台收尾，不 runForward）。
     * 默认实现仅供既有测试替身兼容（委托整链 [approve]）；生产实现由 [ChapterWorkflowFacade] 覆盖。
     */
    fun approveDecision(chapterId: ChapterId): ChapterWorkflowProgress = approve(chapterId)
    /** 幂等投递后台收尾（补偿 / 启动恢复使用）。 */
    fun ensurePostCommitJob(chapterId: ChapterId) {}
    /** 异步启动后台收尾（ui 调用后立即返回）。 */
    fun runPostCommit(chapterId: ChapterId) { ensurePostCommitJob(chapterId) }
    /** 手动重试后台收尾。 */
    fun retryPostCommit(chapterId: ChapterId): ChapterWorkflowProgress = approveDecision(chapterId)
    /** 后台收尾阶段投影（NONE / PENDING / FAILED）。 */
    fun postCommitState(chapterId: ChapterId): PostCommitStage = PostCommitStage.NONE
    /** P0-2.1：拒绝当前待决 Gate（幂等；旧 Gate 复用禁止；Canonical 不变）。 */
    fun reject(chapterId: ChapterId): ChapterWorkflowProgress
    /** P0-2.1：把 AI 改写产生的 WorkingDraft 送入既有章节 Workflow 的人工门。 */
    fun proposeRewrite(chapterId: ChapterId, workingDraftId: WorkingDraftId): ChapterWorkflowProgress
    /** P1-02j A1：显式作废失效轮次并在同一 Workflow 上开启新一轮（非自动；只读路径绝不触发）。 */
    fun abandonRound(chapterId: ChapterId): ChapterWorkflowProgress
    fun continueToNextChapter(chapterId: ChapterId): ChapterWorkflowProgress

    /**
     * BASE-M-5 R3 · 章节当前**未提交 AI 候选**预览（WorkingDraft 正文，呈现用）。
     *
     * 来源 = 该章节 Workflow 最近一个携带 `WORKING:<id>` 引用的 WRITING/REVISION Step
     * → WorkingDraft（status=WORKING 未提交）。无候选 / 已提交（非 WORKING）→ null。
     * 默认实现 null：既有测试替身零改动；生产实现由 [ChapterWorkflowFacade] 覆盖。
     */
    fun workingCandidatePreview(chapterId: ChapterId): String? = null
}