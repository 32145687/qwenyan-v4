package com.qianyan.application.usecase.session

import com.qianyan.model.ProjectId
import com.qianyan.model.session.ConversationMessage
import com.qianyan.model.session.ConversationRole
import com.qianyan.provider.ChatMessage
import com.qianyan.provider.ChatRole
import com.qianyan.provider.LLMGateway
import com.qianyan.provider.ModelProfile
import com.qianyan.provider.ProviderRequest
import com.qianyan.provider.ProviderResponse
import com.qianyan.provider.Usage
import kotlinx.datetime.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * BASE-CMP-1 · 长会话上下文压缩测试。
 *
 * 覆盖：触发阈值与 LLM 单次调用、缓存幂等（同输入不重算）、摘要块有界、失败回退不阻断、
 * 开关关 = 既有输出逐字一致、固定样本关键事实保留（管道保真）。
 */
class ConversationCompactorTest {

    private val projectId = ProjectId("p-cmp")

    private fun msg(seq: Int, role: ConversationRole, content: String): ConversationMessage =
        ConversationMessage(
            messageId = "m-$seq",
            projectId = projectId,
            novelId = com.qianyan.model.NovelId("n-cmp"),
            role = role,
            content = content,
            createdAt = Instant.fromEpochMilliseconds(1_700_000_000_000 + seq * 1_000L),
        )

    /** 可脚本化网关：按序返回内容或抛错；记录调用次数与最近一次 USER 输入。 */
    private class ScriptedGateway(
        private val script: List<String?>,
        private val failAll: Boolean = false,
    ) : LLMGateway {
        var calls = 0
            private set
        var lastUserPrompt: String = ""
            private set

        override fun chat(request: ProviderRequest): ProviderResponse {
            calls += 1
            lastUserPrompt = request.messages.last { it.role == ChatRole.USER }.content
            if (failAll) throw IllegalStateException("模拟 LLM 故障")
            val content = script.getOrElse(calls - 1) { "" } ?: ""
            if (content.isEmpty()) return ProviderResponse(
                message = ChatMessage(ChatRole.ASSISTANT, ""),
                usage = Usage(0, 0, 0),
            )
            return ProviderResponse(message = ChatMessage(ChatRole.ASSISTANT, content), usage = Usage(0, 0, 0))
        }
    }

    /** 六条消息样本（含固定关键事实；两条超过 recent 保留窗口的早期消息承载要点）。 */
    private fun sampleMessages(): List<ConversationMessage> = listOf(
        msg(1, ConversationRole.USER, "设定一下：沈青梧是北境剑修，目标是夺回家产。"),
        msg(2, ConversationRole.ASSISTANT, "好的，主线锚定沈青梧的夺产之路。"),
        msg(3, ConversationRole.USER, "地点放在青州城，雨夜开场。"),
        msg(4, ConversationRole.ASSISTANT, "青州城雨夜开场已记入背景。"),
        msg(5, ConversationRole.USER, "第一章写沈青梧进城，遇到旧仆。"),
        msg(6, ConversationRole.ASSISTANT, "第一章草稿方向已确认。"),
    )

    private fun summaryGateway(summary: String): ScriptedGateway = ScriptedGateway(List(10) { summary })

    // ---------- ① 触发阈值：超阈值触发摘要，LLM 恰好 1 次，近期原文保留 ----------

    @Test
    fun `over threshold triggers one llm call and keeps recent verbatim`() {
        val gateway = summaryGateway("沈青梧（北境剑修）谋夺回家产；地点青州城雨夜开场；第一章进城遇旧仆。")
        val compactor = ConversationCompactor(
            gateway, ModelProfile.MOCK,
            thresholdMessages = 4, recentCount = 2, summaryMaxChars = 800,
        ).apply { enabled = true }
        val messages = sampleMessages()

        val result = compactor.compact(messages)

        assertTrue(result != null, "6 > 4：应触发摘要")
        assertEquals(1, gateway.calls, "LLM 恰好调用 1 次")
        assertEquals(2, result.recent.size, "近期保留 recentCount=2 条原文")
        assertEquals(msg(5, ConversationRole.USER, "第一章写沈青梧进城，遇到旧仆。").content, result.recent[0].content)
        assertEquals(msg(6, ConversationRole.ASSISTANT, "第一章草稿方向已确认。").content, result.recent[1].content)
        assertTrue(gateway.lastUserPrompt.contains("沈青梧是北境剑修"), "摘要输入必须携带早期原文")
    }

    // ---------- ② 缓存幂等：同输入不重算；早期部分变化才重算 ----------

    @Test
    fun `same input does not re call llm until early part changes`() {
        val gateway = summaryGateway("固定摘要输出。")
        val compactor = ConversationCompactor(
            gateway, ModelProfile.MOCK,
            thresholdMessages = 4, recentCount = 2, summaryMaxChars = 800,
        ).apply { enabled = true }
        val messages = sampleMessages()

        compactor.compact(messages)
        compactor.compact(messages)
        compactor.compact(messages)
        assertEquals(1, gateway.calls, "同输入二次 / 三次压缩不重复调 LLM（缓存命中）")

        // 追加新消息 → 早期窗口内容变化（takeLast 边界后移）→ 指纹变化 → 重算
        val grown = messages + msg(7, ConversationRole.USER, "第二章继续。") + msg(8, ConversationRole.ASSISTANT, "第三章。")
        compactor.compact(grown)
        assertEquals(2, gateway.calls, "早期消息集变化 → 重新调 LLM")

        // 新会话再压一次同 grown 输入 → 缓存命中
        compactor.compact(grown)
        assertEquals(2, gateway.calls, "同输入再次压缩仍命中缓存")
    }

    // ---------- ③ 摘要有界 ----------

    @Test
    fun `summary block is bounded by summary max chars`() {
        val gateway = summaryGateway("长".repeat(2000))
        val compactor = ConversationCompactor(
            gateway, ModelProfile.MOCK,
            thresholdMessages = 4, recentCount = 2, summaryMaxChars = 800,
        ).apply { enabled = true }

        val result = compactor.compact(sampleMessages())

        assertTrue(result != null)
        assertTrue(
            ConversationWindow.codePoints(result.summary) <= 800,
            "摘要块 ≤800 字（实际 ${ConversationWindow.codePoints(result.summary)}）",
        )
    }

    // ---------- ④ 失败回退：异常 / 空结果 → null（回退既有截断） ----------

    @Test
    fun `llm failure empty and whitespace all fall back to null`() {
        val throwing = ConversationCompactor(
            ScriptedGateway(emptyList(), failAll = true), ModelProfile.MOCK,
            thresholdMessages = 4, recentCount = 2,
        ).apply { enabled = true }
        assertNull(throwing.compact(sampleMessages()), "LLM 抛错 → null（回退）")

        val empty = ConversationCompactor(
            summaryGateway(""), ModelProfile.MOCK,
            thresholdMessages = 4, recentCount = 2,
        ).apply { enabled = true }
        assertNull(empty.compact(sampleMessages()), "空结果 → null（回退）")

        val blank = ConversationCompactor(
            summaryGateway("   "), ModelProfile.MOCK,
            thresholdMessages = 4, recentCount = 2,
        ).apply { enabled = true }
        assertNull(blank.compact(sampleMessages()), "空白结果 → null（回退）")
    }

    // ---------- ⑤ 开关关 / 未超阈值 = 输出与既有路径逐字一致 ----------

    @Test
    fun `disabled or under threshold keeps byte identical legacy output`() {
        val gateway = summaryGateway("不应被消费的摘要。")
        val messages = sampleMessages()
        val legacy = ConversationPromptSection.build(messages)!!

        // 开关关（enabled=false 默认）：注入 compactor 但输出与既有路径逐字一致
        val off = ConversationCompactor(gateway, ModelProfile.MOCK, thresholdMessages = 4, recentCount = 2)
        assertEquals(legacy, ConversationPromptSection.build(messages, compactor = off), "开关关 = 逐字一致")
        assertEquals(0, gateway.calls, "开关关不调 LLM")

        // 开关开但未超阈值（3 条 ≤ 4）：同样逐字一致
        val on = ConversationCompactor(gateway, ModelProfile.MOCK, thresholdMessages = 4, recentCount = 2).apply { enabled = true }
        val shortMessages = messages.take(3)
        assertEquals(
            ConversationPromptSection.build(shortMessages),
            ConversationPromptSection.build(shortMessages, compactor = on),
            "未超阈值 = 逐字一致",
        )
    }

    // ---------- ⑥ 固定样本关键事实：压缩 prompt 含关键事实（管道保真） ----------

    @Test
    fun `compacted prompt keeps key facts from fixed sample`() {
        val summary = "沈青梧（北境剑修）谋夺回家产；地点青州城，雨夜开场；第一章进城遇旧仆。"
        val gateway = summaryGateway(summary)
        val compactor = ConversationCompactor(
            gateway, ModelProfile.MOCK,
            thresholdMessages = 4, recentCount = 2, summaryMaxChars = 800,
        ).apply { enabled = true }
        val messages = sampleMessages()

        val prompt = ConversationPromptSection.build(messages, compactor = compactor)!!

        assertTrue(prompt.startsWith(ConversationPromptSection.TITLE), "注入标记（标题行）保持")
        assertTrue(ConversationPromptSection.EARLY_SUMMARY_HEADER in prompt, "压缩路径出现早期摘要行头")
        assertTrue("沈青梧" in prompt && "青州城" in prompt && "夺回家产" in prompt, "人名 / 地点 / 情节要点保留在摘要块")
        assertTrue("[用户] 第一章写沈青梧进城，遇到旧仆。" in prompt, "近期原文逐行保留（USER 前缀）")
        assertTrue("[千言] 第一章草稿方向已确认。" in prompt, "近期原文逐行保留（ASSISTANT 前缀）")
        assertTrue(ConversationWindow.codePoints(prompt) <= 2000, "压缩后总长仍在 maxChars=2000 内")
    }
}
