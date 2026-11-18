package com.qianyan.application.usecase.writing.planning

import com.qianyan.agent.runtime.AgentException
import com.qianyan.agent.runtime.AgentRuntime
import com.qianyan.agent.tool.ToolException
import com.qianyan.agent.tool.ToolExecutor
import com.qianyan.agent.tool.ToolRegistry
import com.qianyan.application.error.ApplicationError
import com.qianyan.application.error.ApplicationException
import com.qianyan.application.error.ErrorMapper
import com.qianyan.application.usecase.tool.AgentToolBridge
import com.qianyan.application.usecase.tool.ProductToolNames
import com.qianyan.model.ActivityId
import com.qianyan.model.AgentId
import com.qianyan.model.agent.AgentContract
import com.qianyan.model.agent.ToolName
import com.qianyan.model.decision.DecisionPolicy
import com.qianyan.model.story.ChapterPlan
import com.qianyan.provider.LLMGateway
import com.qianyan.provider.ModelProfile
import com.qianyan.provider.ProviderException

/**
 * Planner Agent（P11.2）。
 *
 * 职责：把 [PlanningContext] 经 P10 的 [AgentRuntime] → [LLMGateway] 交给 Planner LLM，
 * 并把其最终输出解析为 [ChapterPlan]。
 *
 * 依赖约束（架构硬约束）：
 *  - 只依赖 :provider:api 的 [LLMGateway] 抽象，**禁止** DeepSeek/MiMo/HTTP/API Key/Storage；
 *  - 复用 P10 [AgentRuntime]，不重写 Agent loop；
 *  - **工具（最小权限，按职责分配）**：规划需要了解既有章节与正文载体 ⇒ 经 [AgentToolBridge] 注册
 *    只读 Product Tool（`list_chapters` / `get_chapter` / `get_latest_draft`），执行、权限（ActionPolicy）、
 *    审计（ToolCallLog）与项目作用域全部走 [com.qianyan.application.usecase.tool.ProductToolService]
 *    既有调度链。**未注入桥或无 Activity 锚时保持空注册 + 空 allowedTools（无工具声明）**——
 *    不为形式统一而授权；声明清单 == 注册清单（桥内 fail-fast 保证）。
 *  - 输出解析经 [ChapterPlanParser]，非法/空/类型错误 → 类型化错误（不经 String.contains）。
 */
class PlannerAgent(
    private val gateway: LLMGateway,
    private val errorMapper: ErrorMapper,
    private val model: ModelProfile = ModelProfile.MOCK,
    private val toolBridge: AgentToolBridge? = null,
) {

    /** 实际执行 Agent 身份（供 Skill.bindings 的生产一致性校验）。 */
    val agentId: AgentId get() = PLANNER_AGENT.agentId

    /** 执行了一次 Planner 运行（同步，无网络除非装配方注入真实 Provider）。 */
    fun plan(context: PlanningContext): ChapterPlan = plan(context, emptyList())

    /**
     * P20-P5：带上本任务使用的 [DecisionPolicy]（只读消费；Planner **不重新计算** Decision）。
     *
     * @param activityId 本次运行的编排 Activity 锚（NovelAgent EXECUTE 相位）：有桥时据此把工具调用
     * 记入既有 ToolCallLog 并取得 Project 作用域；null = 无工具运行（行为与既有完全一致）。
     * @param allowedTools 本次运行的**唯一**工具集（Skill 驱动路径传 `Skill.allowedTools`）；
     * 默认 [PLANNER_TOOLS] 仅服务非 Skill 调用方。无桥 / 无 Activity 锚时空注册 + 空 allowedTools。
     */
    fun plan(
        context: PlanningContext,
        policies: List<DecisionPolicy>,
        activityId: ActivityId? = null,
        allowedTools: List<ToolName> = PLANNER_TOOLS,
        /**
         * O-73 P1：上一次输出解析失败时，由调用方（[PlanningExecutionUseCase]）注入的修正指令，
         * 追加在输入末尾；null = 首次调用（行为不变）。
         */
        correction: String? = null,
        /**
         * DSH-02：由 UseCase 层拼好的只读对话段落（null = 不注入，行为与既有完全一致）。
         * Agent 不持有 Repository，只消费已拼好的文本；位置在输出契约之前、correction 仍最末。
         */
        conversation: String? = null,
        /**
         * DSH-10C：本轮工具查证结果（每行一条；null / 空 = 不注入）。位置在【输出契约】之前、
         * [correction] 之前（correction 仍最末）；总长由 [referenceContextSection] 有界化。
         */
        referenceContext: String? = null,
    ): ChapterPlan {
        val structure = ChapterPlanStructure(
            novelId = context.novelId,
            arcId = DEFAULT_ARC,
            actId = DEFAULT_ACT,
            variantId = context.variantId,
            scope = context.scope,
            chapterPlanId = java.util.UUID.randomUUID().toString(),
        )
        return try {
            val result = toolRuntime(activityId, allowedTools).run(
                contract(activityId, allowedTools),
                renderInput(context, policies, correction, conversation, referenceContext),
            )
            val raw = result.answer
                ?: throw PlanningException.InvalidOutput("planner returned no answer")
            ChapterPlanParser.parse(raw, structure)
        } catch (e: ApplicationException) {
            throw e
        } catch (e: PlanningException) {
            throw errorMapper.map(e)
        } catch (e: ProviderException) {
            throw when (e) {
                is ProviderException.InvalidResponse,
                is ProviderException.MalformedOutput,
                -> ApplicationException(ApplicationError.InvalidPlanningOutput(e.message ?: "planner output malformed"))
                else -> errorMapper.map(e)
            }
        } catch (e: AgentException) {
            throw ApplicationException(ApplicationError.PlanningFailed(e.message ?: "agent runtime failed"))
        } catch (e: ToolException) {
            throw ApplicationException(ApplicationError.PlanningFailed(e.message ?: "tool failed"))
        }
    }

    /** 构造供 Planner LLM 使用的输入文本。 */
    private fun renderInput(
        context: PlanningContext,
        policies: List<DecisionPolicy>,
        correction: String? = null,
        conversation: String? = null,
        referenceContext: String? = null,
    ): String = buildString {
        appendLine("【创作请求】")
        appendLine("intent: ${context.request.intentType}")
        appendLine("target: ${context.request.target.kind}${context.request.target.id?.let { "(${it.value})" } ?: ""}")
        appendLine("scope: ${context.request.planningScope}")
        if (context.request.rawText.isNotBlank()) appendLine("rawText: ${context.request.rawText}")
        if (context.request.constraints.isNotEmpty()) appendLine("constraints: ${context.request.constraints}")
        if (context.request.styleHints.isNotEmpty()) appendLine("styleHints: ${context.request.styleHints}")

        appendLine("【小说背景】${context.novelTitle}")
        // novelId 供工具调用（list_chapters 等）定位本项目数据；工具内部再做项目归属校验
        appendLine("novelId: ${context.novelId.value}")
        if (context.novelGenre.isNotEmpty()) appendLine("genre: ${context.novelGenre}")
        if (context.novelSynopsis.isNotBlank()) appendLine("synopsis: ${context.novelSynopsis}")
        if (context.variantName.isNotBlank()) appendLine("variant: ${context.variantName}")
        if (context.variantDirective.isNotBlank()) appendLine("variantDirective: ${context.variantDirective}")

        // P14-F.4：用户已确认的 Story Foundation（只读投影；null 时保持旧行为）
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
                val scope = if (p.scope.name == "NOVEL") "(本书)" else "(全局)"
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
        context.currentDraft?.let { appendLine(it.toPromptSection()) }
        if (context.memories.isNotEmpty()) {
            appendLine("【相关记忆】")
            context.memories.forEach { appendLine("- $it") }
        }
        if (context.vocabulary.isNotEmpty()) {
            appendLine("【词库】")
            context.vocabulary.forEach { appendLine(it.toPromptLine()) }
        }

        // P12.1.3 / Phase 6：续篇来源标识 + 前章 Canonical 正文摘录（仅摘录，不复制整章）
        val src = context.sourceChapter
        if (context.continuationReference != null && src != null) {
            appendLine("【续篇来源】")
            appendLine("sourceChapterId: ${src.chapterId.value}")
            appendLine("sourceChapterTitle: ${src.title}")
            appendLine("sourceDraftId: ${context.sourceFinalDraft?.draftId?.value ?: "?"}")
            appendLine("sourceDraftStatus: ${context.sourceFinalDraft?.status ?: "?"}")

            // Phase 6：前章 Canonical 正文摘录（Planner 上限 1200 code point，按 code point 截尾）。
            val sourceContent = context.sourceFinalDraft?.content
            if (!sourceContent.isNullOrBlank()) {
                val excerpt = continuationExcerpt(sourceContent, PLANNER_CONTINUATION_MAX_CODE_POINTS)
                appendLine("【前章 Canonical 摘录】")
                appendLine(excerpt.annotation())
                appendLine(excerpt.text)
            }
        }

        // P20-P5（FD-4）：本任务已决定的创作决策政策（只读消费；Planner 不重算 Decision）
        if (policies.isNotEmpty()) {
            appendLine("【创作决策 Decision Policy】")
            policies.forEach { p ->
                appendLine("- ${p.decisionType} → ${p.outcome} (source=${p.source})")
            }
        }

        // DSH-02：只读对话上下文（UseCase 层拼好；null 时不加任何行，既有行为逐字不变）
        conversation?.let { appendLine(it); appendLine() }

        // DSH-10C：本轮工具查证资料（有界 + 固定标注来源性质；null / 空 → 不产生任何行）
        referenceContextSection(referenceContext)?.let { appendLine(it); appendLine() }

        // O-73：输出契约（T-O73-D 实测：无契约时模型把 answer 当小说正文，解析必然失败）。
        // T-O73-F2：首版"作为 answer 的值"被 DeepSeek 字面执行成 {"answer": {…}}（对象），而运行时只接受字符串 answer，
        // 故明确二选一：顶层直接输出，或 answer 为规划 JSON 的转义字符串。
        appendLine("【输出契约（必须遵守）】")
        appendLine("- 本题没有可用工具：禁止返回 tool 调用，禁止要求补充信息。")
        appendLine("- 直接输出规划 JSON 对象本身：顶层键就是 chapterGoal，禁止再用 {\"answer\": …} 包一层。")
        appendLine("- 若你坚持遵循运行时的 answer 协议，则 answer 必须是字符串，其内容是规划 JSON 的转义字符串（不是嵌套对象）。")
        appendLine("- 不要输出小说正文、解释或 Markdown 代码块；字符串里的引号必须转义。")
        appendLine("- 字符串值内禁止出现未转义的英文双引号；需要引用时改用中文引号「」，或写成 \\\"。")
        appendLine(
            "- 字段：{\"chapterGoal\":\"…\",\"mainConflict\":\"…\",\"characterGoals\":{\"角色\":\"目标\"}," +
                "\"expectedEvents\":[\"…\"],\"emotionalDirection\":\"…\",\"endingHook\":\"…\"," +
                "\"constraints\":[\"…\"],\"forbiddenEvents\":[\"…\"]}",
        )
        appendLine("- chapterGoal 必填非空；其余可缺省。")
        if (correction != null) {
            appendLine("【修正】$correction")
        }
    }.trimEnd()

    /** 无工具运行的静态运行时（最小权限缺省；与既有行为逐字节一致）。 */
    private val bareRuntime: AgentRuntime = AgentRuntime(
        gateway = gateway,
        toolExecutor = ToolExecutor(ToolRegistry()),
        model = model,
    )

    /** 有桥 + 有 Activity 锚 + 非空工具集 ⇒ 本次运行重建注册表（桥接工具捕获本次 activityId，经调度层执行）。 */
    private fun toolRuntime(activityId: ActivityId?, allowedTools: List<ToolName>): AgentRuntime {
        val bridge = toolBridge ?: return bareRuntime
        activityId ?: return bareRuntime
        if (allowedTools.isEmpty()) return bareRuntime
        return AgentRuntime(
            gateway = gateway,
            toolExecutor = ToolExecutor(bridge.runtimeRegistry(activityId, allowedTools)),
            model = model,
        )
    }

    private fun contract(activityId: ActivityId?, allowedTools: List<ToolName>): AgentContract =
        if (toolBridge != null && activityId != null && allowedTools.isNotEmpty()) {
            AgentContract(
                agentId = PLANNER_AGENT.agentId,
                name = PLANNER_AGENT.name,
                capabilities = listOf(),
                allowedTools = allowedTools,
            )
        } else {
            PLANNER_AGENT
        }

    private companion object {
        /**
         * 非 Skill 调用方的默认工具集（Skill 驱动路径由调用方显式传入 `Skill.allowedTools`）：
         *  - `list_chapters`：规划下一章前了解既有章节与全书进度；
         *  - `get_chapter` / `get_latest_draft`：读取既有章节信息与最新正文载体（连贯性依据）。
         */
        val PLANNER_TOOLS: List<ToolName> = listOf(
            ToolName(ProductToolNames.LIST_CHAPTERS),
            ToolName(ProductToolNames.GET_CHAPTER),
            ToolName(ProductToolNames.GET_LATEST_DRAFT),
        )

        val PLANNER_AGENT: AgentContract = AgentContract(
            agentId = AgentId("story-planner"),
            name = "StoryPlannerAgent",
            capabilities = listOf(),
            allowedTools = emptyList(),
        )
        val DEFAULT_ARC: com.qianyan.model.ArcId = com.qianyan.model.ArcId("default-arc")
        val DEFAULT_ACT: com.qianyan.model.ActId = com.qianyan.model.ActId("default-act")
    }
}

/** DSH-10C：工具查证资料的固定标注（来源性质：仅参考，不是正典）。 */
internal const val REFERENCE_CONTEXT_TITLE: String = "【查证资料（仅参考，不是正典，不得据此改写设定）】"

/** DSH-10C：注入段落总长上限（含标题）。 */
internal const val REFERENCE_CONTEXT_MAX_CHARS: Int = 2000

/**
 * DSH-10C：把工具查证结果（每行一条）包装成**有界**的 prompt 段落。
 *
 *  - null / 空白 → null（不产生空标题）；
 *  - 超出 [REFERENCE_CONTEXT_MAX_CHARS] → 按**整条**截断并注明剩余条数（绝不截断半条）。
 */
internal fun referenceContextSection(body: String?): String? {
    val lines = body?.lines()?.map { it.trim() }?.filter { it.isNotEmpty() } ?: return null
    if (lines.isEmpty()) return null
    fun compose(kept: Int): String {
        val note = if (kept < lines.size) "\n（其余 ${lines.size - kept} 条已截断）" else ""
        return (listOf(REFERENCE_CONTEXT_TITLE) + lines.take(kept)).joinToString("\n") + note
    }
    val full = compose(lines.size)
    if (full.length <= REFERENCE_CONTEXT_MAX_CHARS) return full
    for (kept in lines.size - 1 downTo 0) {
        val truncated = compose(kept)
        if (truncated.length <= REFERENCE_CONTEXT_MAX_CHARS) return truncated
    }
    return null
}