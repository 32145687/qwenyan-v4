package com.qianyan.application.usecase.writing

import com.qianyan.application.error.ErrorMapper
import com.qianyan.application.usecase.writing.planning.PlanningContext
import com.qianyan.application.usecase.writing.planning.PlannerAgent
import com.qianyan.model.ActId
import com.qianyan.model.ArcId
import com.qianyan.model.BaseNovelId
import com.qianyan.model.ChapterPlanId
import com.qianyan.model.IntentType
import com.qianyan.model.NovelId
import com.qianyan.model.PlanningScope
import com.qianyan.model.RequestId
import com.qianyan.model.VariantScope
import com.qianyan.model.context.TargetKind
import com.qianyan.model.context.TargetRef
import com.qianyan.model.context.UserWritingRequest
import com.qianyan.model.story.ChapterPlan
import com.qianyan.provider.ChatMessage
import com.qianyan.provider.ChatRole
import com.qianyan.provider.FinishReason
import com.qianyan.provider.ModelProfile
import com.qianyan.provider.ProviderRequest
import com.qianyan.provider.ProviderResponse
import com.qianyan.provider.Usage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * DSH-10C · 工具查证资料注入路径测试（Writer / Planner）。
 *
 * 断言：
 *  - 传入 referenceContext → prompt 含固定标注段落，位置符合约定（Writer 在【本章规划】前、
 *    conversation 之后；Planner 在【输出契约】前、correction 之前）；
 *  - 默认 / 显式 null → 既有 prompt 逐字不变（不产生空标题）；
 *  - 超长 → 按条目截断并注明，总长 ≤2000 字。
 */
class DshReferenceContextPromptTest {

    private val title = "【查证资料（仅参考，不是正典，不得据此改写设定）】"

    private val reference = "- query_worldview（3 条）：主角林昭是北境剑修\n" +
        "- query_foundation（2 条）：世界观为低魔设定"

    private fun recordingGateway(answer: String): RecordingGateway =
        RecordingGateway { ProviderResponse(
            message = ChatMessage(ChatRole.ASSISTANT, "{\"answer\":${jsonString(answer)}}"),
            usage = Usage(10, 10, 20),
            finishReason = FinishReason.STOP,
        ) }

    private fun jsonString(value: String): String =
        "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\""

    private fun context(): PlanningContext {
        val request = UserWritingRequest(
            requestId = RequestId("req-dsh10c"),
            intentType = IntentType.CONTINUE,
            target = TargetRef(TargetKind.CHAPTER, null),
            planningScope = PlanningScope.CHAPTER,
            baseNovelId = BaseNovelId("novel-1"),
        )
        return PlanningContext(
            request = request,
            novelId = NovelId("novel-1"),
            scope = VariantScope.ORIGINAL,
            novelTitle = "测试小说",
        )
    }

    private fun plan(): ChapterPlan = ChapterPlan(
        chapterPlanId = ChapterPlanId("plan-1"),
        chapterId = com.qianyan.model.ChapterId("ch-1"),
        arcId = ArcId("arc-1"),
        actId = ActId("act-1"),
        novelId = NovelId("novel-1"),
        scope = VariantScope.ORIGINAL,
        chapterGoal = "救下女主",
    )

    private fun writerPrompt(referenceContext: String?, conversation: String? = null): String {
        val gateway = recordingGateway("{\"content\":\"正文\"}")
        WriterAgent(gateway, ErrorMapper, ModelProfile.MOCK)
            .write(context(), plan(), emptyList(), conversation = conversation, referenceContext = referenceContext)
        return gateway.lastUserPrompt()
    }

    private fun plannerPrompt(
        referenceContext: String?,
        conversation: String? = null,
        correction: String? = null,
    ): String {
        val gateway = recordingGateway("{\"chapterGoal\":\"救下女主\"}")
        PlannerAgent(gateway, ErrorMapper, ModelProfile.MOCK)
            .plan(context(), emptyList(), correction = correction, conversation = conversation, referenceContext = referenceContext)
        return gateway.lastUserPrompt()
    }

    /* Writer：查证资料位于 conversation 之后、【本章规划】之前，且只出现一次 */
    @Test
    fun `writer injects reference context between conversation and chapter plan`() {
        val input = writerPrompt(reference, conversation = "【对话上下文】\n[用户] 上一轮：主角在雨夜出发")

        assertTrue(input.contains(title), "prompt 必须包含固定标注标题")
        assertEquals(1, input.split(title).size - 1, "查证段落只能出现一次")
        assertTrue(input.indexOf("【对话上下文】") < input.indexOf(title), "查证资料必须在 conversation 之后")
        assertTrue(input.indexOf(title) < input.indexOf("【本章规划】"), "查证资料必须在【本章规划】之前")
        assertTrue(input.contains("- query_worldview（3 条）：主角林昭是北境剑修"), "必须带工具名与结果量")
    }

    /* Writer：默认 null / 显式 null 的 prompt 逐字一致，且不含标题 */
    @Test
    fun `writer without reference context keeps prompt byte identical`() {
        val gateway = recordingGateway("{\"content\":\"正文\"}")
        WriterAgent(gateway, ErrorMapper, ModelProfile.MOCK).write(context(), plan(), emptyList())
        val defaultPrompt = gateway.lastUserPrompt()

        val explicitNull = writerPrompt(null)

        assertEquals(defaultPrompt, explicitNull, "显式 null 与默认调用必须逐字一致")
        assertFalse(explicitNull.contains(title), "null 时不得出现空标题")
    }

    /* Writer：有/无查证资料之间只差这一段（其余 prompt 逐字不变） */
    @Test
    fun `writer only adds the reference block when provided`() {
        val without = writerPrompt(null)
        val withReference = writerPrompt(reference)

        assertEquals(without, withReference.replace("$title\n$reference\n\n", ""))
    }

    /* Writer：超长按条目截断并注明，段落总长 ≤2000 字 */
    @Test
    fun `oversized reference context is truncated per entry and marked`() {
        val longBody = (1..40).joinToString("\n") { index -> "- entry$index：" + "设定".repeat(30) }

        val input = writerPrompt(longBody)
        val section = input.substring(input.indexOf(title), input.indexOf("【本章规划】"))

        assertTrue(section.length <= 2000, "注入段落必须 ≤2000 字（实际 ${section.length}）")
        assertTrue(section.contains("已截断"), "截断必须注明")
    }

    /* Planner：查证资料在【输出契约】之前，correction 仍最末 */
    @Test
    fun `planner injects reference context before output contract and keeps correction last`() {
        val input = plannerPrompt(reference, conversation = "【对话上下文】\n[用户] 上一轮", correction = "请重试")

        assertTrue(input.contains(title), "prompt 必须包含固定标注标题")
        assertEquals(1, input.split(title).size - 1, "查证段落只能出现一次")
        assertTrue(input.indexOf("【对话上下文】") < input.indexOf(title), "查证资料必须在 conversation 之后")
        assertTrue(input.indexOf(title) < input.indexOf("【输出契约（必须遵守）】"), "查证资料必须在【输出契约】之前")
        assertEquals("【修正】请重试", input.lines().last { it.isNotBlank() }, "correction 必须仍是最末一段")
    }

    /* Planner：默认 null 的 prompt 逐字不变 */
    @Test
    fun `planner without reference context keeps prompt byte identical`() {
        val gateway = recordingGateway("{\"chapterGoal\":\"救下女主\"}")
        PlannerAgent(gateway, ErrorMapper, ModelProfile.MOCK).plan(context())
        val defaultPrompt = gateway.lastUserPrompt()

        assertEquals(defaultPrompt, plannerPrompt(null))
        assertFalse(plannerPrompt(null).contains(title))
    }

    /** 捕获每次请求的 USER prompt（AgentRuntime 以 SYSTEM + USER 两条消息发送）。 */
    private class RecordingGateway(private val handler: (ProviderRequest) -> ProviderResponse) :
        com.qianyan.provider.LLMGateway {
        private val prompts = mutableListOf<String>()

        override fun chat(request: ProviderRequest): ProviderResponse {
            prompts += request.messages.last { it.role == ChatRole.USER }.content
            return handler(request)
        }

        fun lastUserPrompt(): String = prompts.last()
    }
}
