package com.qianyan.application.usecase.writing

import com.qianyan.agent.runtime.AgentException
import com.qianyan.agent.runtime.AgentRuntime
import com.qianyan.agent.tool.ToolException
import com.qianyan.agent.tool.ToolExecutor
import com.qianyan.agent.tool.ToolRegistry
import com.qianyan.application.error.ApplicationError
import com.qianyan.application.error.ApplicationException
import com.qianyan.application.error.ErrorMapper
import com.qianyan.application.usecase.writing.planning.PlanningContext
import com.qianyan.application.usecase.writing.planning.WRITER_CONTINUATION_MAX_CODE_POINTS
import com.qianyan.application.usecase.writing.planning.continuationExcerpt
import com.qianyan.application.usecase.writing.planning.referenceContextSection
import com.qianyan.application.usecase.writing.planning.toPromptLine
import com.qianyan.application.usecase.writing.planning.toPromptSection
import com.qianyan.application.usecase.writing.planning.worldModelPromptSection
import com.qianyan.model.AgentId
import com.qianyan.model.IntentType
import com.qianyan.model.agent.AgentContract
import com.qianyan.model.decision.DecisionPolicy
import com.qianyan.model.story.ChapterPlan
import com.qianyan.model.writing.Draft
import com.qianyan.provider.LLMGateway
import com.qianyan.provider.ModelProfile
import com.qianyan.provider.ProviderException
import kotlinx.datetime.Clock

/**
 * Writer Agent（P11.3）。
 *
 * 职责：把 [PlanningContext] + [ChapterPlan] 经 P10 的 [AgentRuntime] → [LLMGateway] 交给
 * Writer LLM，并把其最终输出解析为 [Draft]。
 *
 * 依赖约束（架构硬约束）：
 *  - 只依赖 :provider:api 的 [LLMGateway] 抽象，**禁止** DeepSeek/MiMo/HTTP/API Key/Storage/SQLite；
 *  - 复用 P10 [AgentRuntime]，不重写 Agent loop；P11.3 不要求 writing Tool，allowedTools 为空，
 *    [ToolExecutor] 用空注册（不新增 Tool）；
 *  - 输入复用 [PlanningContext]（不创建第二套 WritingContext），结构信息（novelId / chapterId /
 *    planId / variant）由 [ChapterPlan] 提供；
 *  - Writer 默认使用 Mock 模型（[ModelProfile.MOCK]），保持测试确定性；
 *  - 输出解析经 [DraftParser]，非法/空/缺 content/类型错误 → 类型化错误（不经 String.contains）。
 */
class WriterAgent(
    private val gateway: LLMGateway,
    private val errorMapper: ErrorMapper,
    private val model: ModelProfile = ModelProfile.MOCK,
) {

    /** 实际执行 Agent 身份（供 Skill.bindings 的生产一致性校验）。 */
    val agentId: AgentId get() = WRITER_AGENT.agentId

    /**
     * 执行一次 Writer 运行（同步，无网络除非装配方注入真实 Provider）。
     * 返回按 [ChapterPlan] 结构装配的 [Draft]；失败抛类型化 [ApplicationException]。
     */
    fun write(context: PlanningContext, plan: ChapterPlan): Draft = write(context, plan, emptyList())

    /**
     * P20-P5：带上**与 Planning 相同**的 [DecisionPolicy]（只读消费；Writer **不重新计算** Decision）。
     *
     * @param conversation DSH-02：由 UseCase 层拼好的只读对话段落（null = 不注入，行为与既有完全一致）。
     * Agent 不持有 Repository，只消费已拼好的文本。
     * @param onDelta DSH-07：流式增量回调（null = 走 chat 单块，行为与既有完全一致）。
     * @param referenceContext DSH-10C：本轮工具查证结果（每行一条；null / 空 = 不注入）。
     * 位置在 conversation 之后、【本章规划】之前；总长由 [referenceContextSection] 有界化。
     */
    fun write(
        context: PlanningContext,
        plan: ChapterPlan,
        policies: List<DecisionPolicy>,
        conversation: String? = null,
        onDelta: ((String) -> Unit)? = null,
        referenceContext: String? = null,
    ): Draft {
        val structure = DraftStructure(
            draftId = java.util.UUID.randomUUID().toString(),
            novelId = plan.novelId,
            variantId = plan.variantId,
            scope = plan.scope,
            chapterId = plan.chapterId,
            planId = plan.chapterPlanId,
            sourceModel = model.id,
            now = Clock.System.now(),
        )
        return try {
            val result = runtime.run(
                WRITER_AGENT,
                renderInput(context, plan, policies, conversation, referenceContext),
                onDelta,
            )
            val raw = result.answer
                ?: throw WritingException.InvalidOutput("writer returned no answer")
            DraftParser.parse(raw, structure)
        } catch (e: ApplicationException) {
            throw e
        } catch (e: WritingException) {
            throw errorMapper.map(e)
        } catch (e: ProviderException) {
            throw when (e) {
                is ProviderException.InvalidResponse,
                is ProviderException.MalformedOutput,
                -> ApplicationException(ApplicationError.InvalidWritingOutput(e.message ?: "writer output malformed"))
                else -> errorMapper.map(e)
            }
        } catch (e: AgentException) {
            throw ApplicationException(ApplicationError.WritingFailed(e.message ?: "agent runtime failed"))
        } catch (e: ToolException) {
            throw ApplicationException(ApplicationError.WritingFailed(e.message ?: "tool failed"))
        }
    }

    /** 构造供 Writer LLM 使用的输入文本（复用 PlanningContext 投影 + ChapterPlan 创作意图）。 */
    private fun renderInput(
        context: PlanningContext,
        plan: ChapterPlan,
        policies: List<DecisionPolicy>,
        conversation: String? = null,
        referenceContext: String? = null,
    ): String = buildString {
        appendLine("【创作请求】")
        appendLine("intent: ${context.request.intentType}")
        appendLine("target: ${context.request.target.kind}${context.request.target.id?.let { "(${it.value})" } ?: ""}")
        if (context.request.rawText.isNotBlank()) appendLine("rawText: ${context.request.rawText}")
        if (context.request.styleHints.isNotEmpty()) appendLine("styleHints: ${context.request.styleHints}")

        appendLine("【小说背景】${context.novelTitle}")
        if (context.novelGenre.isNotEmpty()) appendLine("genre: ${context.novelGenre}")
        if (context.novelSynopsis.isNotBlank()) appendLine("synopsis: ${context.novelSynopsis}")
        if (context.variantName.isNotBlank()) appendLine("variant: ${context.variantName}")
        if (context.variantDirective.isNotBlank()) appendLine("variantDirective: ${context.variantDirective}")

        // P14-F.4：用户已确认的 Story Foundation（经 PlanningContext 传递；不直读 Repository；null 时保持旧行为）
        context.foundation?.let { f ->
            appendLine("【已确认的故事基础 Story Foundation】")
            if (f.confirmedGenre.isNotEmpty()) appendLine("confirmedGenre: ${f.confirmedGenre}")
            appendLine("storyDirection: theme=${f.direction.theme}, conflict=${f.direction.conflict}, promise=${f.direction.promise}, storyType=${f.direction.storyType}")
            appendLine("audience: pov=${f.audience.pov}, readerTone=${f.audience.readerTone}")
            if (f.writingPolicy.rules.isNotEmpty()) appendLine("writingPolicy: ${f.writingPolicy.rules}")
        }

        // P16 AIL-1：AuthorContext（最小只读投影；只显式稳定且激活的作者偏好,不含原始 Evidence）
        context.authorContext?.takeIf { !it.isEmpty }?.let { a ->
            appendLine("【作者偏好 Author Preference】")
            a.preferences.forEach { p ->
                val scope = if (p.scope.name == "NOVEL") "(本节)" else "(全局)"
                appendLine("- ${p.statement} [${p.dimension}$scope 置信度=${p.confidence.value}]")
            }
        }

        // P17：AuthorCore 长期创作决策倾向（Core Lite；只显式 patternKey/statement/confidence/scope/condition）
        context.authorContext?.takeIf { it.cores.isNotEmpty() }?.let { a ->
            appendLine("【作者长期创作决策倾向 Author Core】")
            a.cores.forEach { c ->
                val cond = c.condition?.let { "(条件: $it)" } ?: ""
                appendLine("- ${c.statement} [${c.scope.name}$cond 置信度=${c.confidence.value}]")
            }
        }

        context.worldModelPromptSection()?.let { appendLine(it) }

        // DSH-02：只读对话上下文（UseCase 层拼好；null 时不加任何行，既有行为逐字不变）
        conversation?.let { appendLine(it); appendLine() }

        // DSH-10C：本轮工具查证资料（有界 + 固定标注来源性质；null / 空 → 不产生任何行）
        referenceContextSection(referenceContext)?.let { appendLine(it); appendLine() }

        appendLine("【本章规划】")
        if (plan.chapterGoal.isNotBlank()) appendLine("chapterGoal: ${plan.chapterGoal}")
        if (plan.expectedEvents.isNotEmpty()) appendLine("expectedEvents: ${plan.expectedEvents}")
        if (plan.emotionalDirection.isNotBlank()) appendLine("emotionalDirection: ${plan.emotionalDirection}")
        if (plan.endingHook.isNotBlank()) appendLine("endingHook: ${plan.endingHook}")
        if (plan.constraints.isNotEmpty()) appendLine("constraints: ${plan.constraints}")
        if (plan.forbiddenEvents.isNotEmpty()) appendLine("forbiddenEvents: ${plan.forbiddenEvents}")

        // Phase 6：前章 Canonical 正文摘录（Writer 上限 4000 code point，按 code point 截尾）。
        val sourceDraft = context.sourceFinalDraft
        val sourceContent = sourceDraft?.content
        if (context.continuationReference != null && sourceDraft != null && !sourceContent.isNullOrBlank()) {
            val excerpt = continuationExcerpt(sourceContent, WRITER_CONTINUATION_MAX_CODE_POINTS)
            appendLine("【前章 Canonical 摘录】")
            context.sourceChapter?.let { appendLine("sourceChapterId: ${it.chapterId.value}") }
            appendLine("sourceDraftId: ${sourceDraft.draftId.value}")
            appendLine(excerpt.annotation())
            appendLine(excerpt.text)
        }

        context.currentDraft?.let { appendLine(it.toPromptSection()) }
        // O-116：续写任务 + 已有正文 → 只输出追加段（装配层把原文 + 新段拼成候选），不重复/改写已有内容。
        continuationModeSection(context.request.intentType, context.currentDraft)?.let { appendLine(it) }
        if (context.memories.isNotEmpty()) {
            appendLine("【相关记忆】")
            context.memories.forEach { appendLine("- $it") }
        }
        if (context.vocabulary.isNotEmpty()) {
            appendLine("【词库】")
            context.vocabulary.forEach { appendLine(it.toPromptLine()) }
        }

        // P20-P5（FD-4）：与 Planning 同一份创作决策政策（只读消费；Writer 不重算 Decision）
        if (policies.isNotEmpty()) {
            appendLine("【创作决策 Decision Policy】")
            policies.forEach { p ->
                appendLine("- ${p.decisionType} → ${p.outcome} (source=${p.source})")
            }
        }

        // O-75：形态契约（自由正文；禁止结构化包装与说明文字）。
        appendLine("【输出契约】只输出本章正文本身（纯文本，可用换行分段）；不要输出 JSON、Markdown 代码块、" +
            "解释、\"我无法…\"之类说明或章节编号标题。正文中需要引用时使用中文引号「」。")
    }.trimEnd()

    private val runtime: AgentRuntime = AgentRuntime(
        gateway = gateway,
        toolExecutor = ToolExecutor(ToolRegistry()),
        model = model,
    )

    private companion object {
        val WRITER_AGENT: AgentContract = AgentContract(
            agentId = AgentId("story-writer"),
            name = "StoryWriterAgent",
            capabilities = listOf(),
            allowedTools = emptyList(),
        )
    }
}

/**
 * O-116：续写模式提示（纯函数便于单测）。
 *
 * 仅当任务意图为 CONTINUE 且本章已有正文时渲染——指示模型**只输出接续段**，
 * 候选由装配层拼接为「原文 + 新段」（见 WritingExecutionUseCase 的
 * [assembleCandidateContent]）。REWRITE / 空章节不渲染（保持替换 / 全文生成语义）。
 */
internal fun continuationModeSection(
    intentType: IntentType,
    currentDraft: com.qianyan.application.usecase.writing.planning.CurrentDraftLite?,
): String? {
    if (intentType != IntentType.CONTINUE || currentDraft == null) return null
    return "【续写模式】本章已有正文（见上）。只输出接续在其后的新段落：" +
        "不要重复、改写或总结已有内容，第一句自然衔接已有结尾；仍遵守【输出契约】。"
}