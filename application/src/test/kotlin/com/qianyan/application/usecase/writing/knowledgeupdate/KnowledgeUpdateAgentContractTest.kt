package com.qianyan.application.usecase.writing.knowledgeupdate

import com.qianyan.application.error.ErrorMapper
import com.qianyan.model.DraftId
import com.qianyan.model.NovelId
import com.qianyan.model.writing.Draft
import com.qianyan.provider.ChatMessage
import com.qianyan.provider.ChatRole
import com.qianyan.provider.FinishReason
import com.qianyan.provider.ProviderException
import com.qianyan.provider.ProviderResponse
import com.qianyan.provider.Usage
import com.qianyan.provider.impl.MockLLMGateway
import kotlinx.datetime.Instant
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * M-21（T-KU-FENCE）· KU 输出剥围栏 + **≤1 次**纠正重试。
 *
 * 真机证据（M-17 报告 §6）：Knowledge Update 输出被 ```` ```json ```` 包裹，
 * 解析在 offset 0 直接失败（Expected '{' but had '`'），Workflow 卡 RUNNING。
 * 本类锁定三件事：
 *  - 带围栏的合法 JSON 能正常解析（Parser 结构归一化）；
 *  - 只有 InvalidOutput 才纠正重试，且最多 1 次（总调用 2 次）；
 *  - Provider / 网络类失败不重试（调用次数 = 1）。
 */
class KnowledgeUpdateAgentContractTest {

    private val calls = AtomicInteger()

    private fun agent(vararg bodies: String): KnowledgeUpdateAgent {
        val gateway = MockLLMGateway { _ ->
            val index = calls.getAndIncrement()
            val body = bodies[minOf(index, bodies.lastIndex)]
            ProviderResponse(
                message = ChatMessage(ChatRole.ASSISTANT, buildJsonObject { put("answer", body) }.toString()),
                usage = Usage(10, 10, 20),
                finishReason = FinishReason.STOP,
            )
        }
        return KnowledgeUpdateAgent(gateway, ErrorMapper)
    }

    private fun draft() = Draft(
        draftId = DraftId("draft-ku"),
        novelId = NovelId("novel-ku"),
        content = "雨从城外一路跟着她，落在青石板上。",
        createdAt = Instant.fromEpochMilliseconds(0),
        updatedAt = Instant.fromEpochMilliseconds(0),
    )

    private fun bare(): String =
        """{"changes":[{"changeId":"c1","operation":"ADD","target":"主角","content":"已突破筑基期"}]}"""

    private fun fenced(): String = "```json\n${bare()}\n```"

    /* (a) 带围栏的合法输出：解析成功，且不触发纠正重试 */
    @Test
    fun `fenced valid output parses without retry`() {
        val agent = agent(fenced())
        calls.set(0)

        val list = agent.propose(draft(), emptyList())

        assertEquals(1, list.size)
        assertEquals("主角", list.single().target)
        assertEquals(1, calls.get(), "围栏剥离后应一次成功，不得额外重试")
    }

    /* (b) 首次解析非法 → 恰好 1 次纠正重试后成功 */
    @Test
    fun `invalid output is corrected once and succeeds on retry`() {
        val agent = agent("随便一段话", bare())
        calls.set(0)

        val list = agent.propose(draft(), emptyList())

        assertEquals(1, list.size)
        assertEquals(2, calls.get(), "解析失败必须恰好纠正重试 1 次（共 2 次调用）")
    }

    /* (c) 两次都非法 → 类型化错误、不无限重试 */
    @Test
    fun `retry happens at most once`() {
        val agent = agent("随便一段话", "还是不是 JSON")
        calls.set(0)

        // propose 对外按既有映射抛 ApplicationException（InvalidKnowledgeUpdateOutput），
        // 关键断言是"不无限重试"与错误里带两次摘要。
        val error = assertFailsWith<com.qianyan.application.error.ApplicationException> {
            agent.propose(draft(), emptyList())
        }

        assertTrue(
            "第二次" in (error.message ?: ""),
            "最终错误必须带上两次摘要，实际=${error.message}",
        )
        assertEquals(2, calls.get(), "不得无限重试：严格 ≤1 次纠正（总调用 2 次）")
    }

    /* (d) 非解析失败不重试（与 T-O109 一致） */
    @Test
    fun `provider failure is not retried`() {
        val gateway = MockLLMGateway { _ ->
            calls.incrementAndGet()
            throw ProviderException.Timeout("provider timeout")
        }
        calls.set(0)

        assertFailsWith<com.qianyan.application.error.ApplicationException> {
            KnowledgeUpdateAgent(gateway, ErrorMapper).propose(draft(), emptyList())
        }

        assertEquals(1, calls.get(), "Provider 类失败不重试（调用次数必须为 1）")
    }
}
