package com.qianyan.application.usecase.session

import com.qianyan.model.session.ConversationMessage
import com.qianyan.model.session.ConversationRole
import com.qianyan.provider.ChatMessage
import com.qianyan.provider.ChatRole
import com.qianyan.provider.LLMGateway
import com.qianyan.provider.ModelProfile
import com.qianyan.provider.ProviderRequest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * BASE-CMP-1 · 长会话上下文压缩器（摘要瘦身层；纯文本压缩，零小说概念）。
 *
 * 触发：对话消息数超过 [thresholdMessages]（仅 USER/ASSISTANT 计入，与 ConversationWindow 过滤语义一致）
 * 时，把早期消息经既有 [LLMGateway.chat] 摘要为一个有界摘要块（≤ [summaryMaxChars] 字），
 * 保留近期 [recentCount] 条原文；[ConversationPromptSection.build] 把摘要块 + 近期原文拼成
 * 有界 prompt（提示词调用方不再消费超长原文）。
 *
 * 缓存：摘要结果**内存缓存**（键 = 早期消息指纹 SHA-256），同输入不重复调 LLM；
 * 消息追加使早期部分变化 → 键变化 → 按需重算。**不落库**（零 schema；重启后按需重算）。
 *
 * 失败回退：LLM 异常 / 空结果 / 未启用 → [compact] 返回 null → 调用方回退既有截断行为，
 * 写作 / 规划链路零异常（不阻断）。开关 [enabled] 默认 **关** = 摘要层停用，既有行为逐字不变。
 *
 * 超时语义：LLMGateway 实现负责超时/重试（既有契约）；本类不额外设超时，任何异常按失败回退。
 */
class ConversationCompactor(
    private val gateway: LLMGateway,
    private val model: ModelProfile = ModelProfile.MOCK,
    /** 触发阈值：USER/ASSISTANT 消息数超过该值才触发摘要。 */
    val thresholdMessages: Int = DEFAULT_THRESHOLD_MESSAGES,
    /** 近期保留原文条数。 */
    val recentCount: Int = DEFAULT_RECENT_COUNT,
    /** 摘要块长度上限（字符）。 */
    val summaryMaxChars: Int = DEFAULT_SUMMARY_MAX_CHARS,
    /** 开关：false = 摘要层停用（既有行为逐字不变）；默认关。 */
    @Volatile var enabled: Boolean = false,
) {

    private val cache = ConcurrentHashMap<String, String>()
    private val llmCalls = AtomicInteger(0)

    /** 压缩结果：早期摘要块 + 近期原文（时间升序）。 */
    data class Result(val summary: String, val recent: List<ConversationMessage>)

    /** 供测试观测的 LLM 调用次数（生产无消费者）。 */
    fun llmCallCount(): Int = llmCalls.get()

    /**
     * 压缩一条会话；未启用 / 未超阈值 / 无早期消息 / 摘要失败 → null（回退既有截断）。
     */
    fun compact(messages: List<ConversationMessage>): Result? {
        if (!enabled) return null
        val eligible = messages
            .filter { it.role == ConversationRole.USER || it.role == ConversationRole.ASSISTANT }
            .sortedBy { it.createdAt }
        if (eligible.size <= thresholdMessages) return null
        val recent = eligible.takeLast(recentCount)
        val early = eligible.dropLast(recentCount)
        if (early.isEmpty()) return null
        val key = cacheKey(early)
        val summary = cache[key] ?: summarize(early)?.also { cache[key] = it } ?: return null
        return Result(summary, recent)
    }

    /** 摘要早期消息（异常 / 空结果 → null，不抛给调用方）。 */
    private fun summarize(early: List<ConversationMessage>): String? = runCatching {
        llmCalls.incrementAndGet()
        val userContent = early.joinToString("\n") { message ->
            ConversationWindow.prefixOf(message.role) + ConversationWindow.normalize(message.content)
        }
        val reply = gateway.chat(
            ProviderRequest(
                model = model,
                messages = listOf(
                    ChatMessage(ChatRole.SYSTEM, summaryPrompt()),
                    ChatMessage(ChatRole.USER, userContent),
                ),
                temperature = 0.0,
            ),
        ).message.content.orEmpty().trim()
        if (reply.isEmpty()) null else clampToMax(reply)
    }.getOrNull()

    /** 摘要块按码点截断到 [summaryMaxChars]（超长保留前 N-1 字 + …）。 */
    private fun clampToMax(text: String): String {
        val points = ConversationWindow.codePoints(text)
        if (points <= summaryMaxChars) return text
        return text.substring(0, text.offsetByCodePoints(0, summaryMaxChars - 1)) + "…"
    }

    /** 早期消息指纹（SHA-256；角色 + 内容逐条入列，键变化 ⇔ 早期部分变化）。 */
    private fun cacheKey(early: List<ConversationMessage>): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        early.forEach { message ->
            digest.update("${message.role.name}\u0000${message.content}\u0000".toByteArray(Charsets.UTF_8))
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /** 摘要系统提示词全文（报告必载）。 */
    private fun summaryPrompt(): String =
        "你是小说创作会话的摘要助手。把下面这些早期对话压缩成一份摘要：必须保留人物名、地点、" +
            "关键情节与用户做过的决定；不要逐条罗列，不要添加对话里没有的信息；只输出摘要正文本身，" +
            "不要任何解释或前后缀。总长度不超过 800 字。"

    companion object {
        /** 默认触发阈值（与既有 20 条截断同口径）。 */
        const val DEFAULT_THRESHOLD_MESSAGES: Int = 20

        /** 默认近期保留原文条数。 */
        const val DEFAULT_RECENT_COUNT: Int = 6

        /** 默认摘要块上限（字符）。 */
        const val DEFAULT_SUMMARY_MAX_CHARS: Int = 800
    }
}
