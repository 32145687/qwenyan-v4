package com.qianyan.application.usecase.agent

import com.qianyan.model.novelagent.NovelAgentOutcome
import com.qianyan.provider.ChatMessage
import com.qianyan.provider.ChatRole
import com.qianyan.provider.FinishReason
import com.qianyan.provider.LLMGateway
import com.qianyan.provider.ProviderException
import com.qianyan.provider.ProviderRequest
import com.qianyan.provider.ProviderResponse
import com.qianyan.provider.Usage
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * M-14-FIX2 · 自然语言入口（NovelAgent）的 Planner 有界纠正重试。
 *
 * 识别口径：以请求中的 system prompt 含 `StoryPlannerAgent` 认定一次 Planner 调用，其余 Agent
 * （Writer / Critic / Revision / KnowledgeUpdate）委托 [routingGateway] 的合法应答。
 * 计数口径：`plannerCalls` 为实际发往 Planner 的请求数（含首次尝试）。
 *
 * 覆盖：a) 一次畸形后成功；b) 连续 3 次畸形（上界 3，绝无第 4 次）；c) 非 InvalidPlanningOutput 不重试；
 *       d) WRITING 与 PLAN 两个技能入口都已接线。
 */
class NovelAgentPlanningRetryTest {

    private val malformed = "这不是 JSON"

    private fun validPlan(goal: String = "突破到筑基期"): String =
        """{"chapterGoal":"$goal","mainConflict":"conf-c","expectedEvents":["闭关"]}"""

    /** 仅替换 Planner 的应答（其余委托真实路由网关）。 */
    private class PlanningScriptGateway(
        private val plannerReplies: List<String>,
        private val failure: (() -> ProviderException)? = null,
        writerContent: String = "第一章正文（重试后）。",
    ) : LLMGateway {
        private val base = routingGateway(writerContent = writerContent)
        val plannerCalls = AtomicInteger()
        val plannerInputs = mutableListOf<String>()

        override fun chat(request: ProviderRequest): ProviderResponse {
            val system = request.messages.first { it.role == ChatRole.SYSTEM }.content
            if ("StoryPlannerAgent" in system) {
                plannerInputs += request.messages.last { it.role == ChatRole.USER }.content
                val index = plannerCalls.getAndIncrement()
                failure?.let { throw it() }
                val reply = plannerReplies[minOf(index, plannerReplies.lastIndex)]
                return ProviderResponse(
                    message = ChatMessage(ChatRole.ASSISTANT, buildJsonObject { put("answer", reply) }.toString()),
                    usage = Usage(5, 5, 10),
                    finishReason = FinishReason.STOP,
                )
            }
            return base.chat(request)
        }
    }

    /* a) 第 1 次畸形、第 2 次合法：不失败，恰 2 次调用，第 2 次带【修正】，不新增 Activity 行 */
    @Test
    fun `writing path retries planner once and succeeds with same activity rows`() {
        val baseline = novelAgentFixture(routingGateway())
        val baselineWorld = seedNovelWorld(baseline)
        val baselineResult = baseline.app.novelAgent.run(request(baselineWorld, "继续写第一章"))
        val baselineActivities = countRows(baseline.handle, "Activity")
        baseline.close()

        val gateway = PlanningScriptGateway(listOf(malformed, validPlan()))
        val f = novelAgentFixture(gateway)
        val w = seedNovelWorld(f)

        val result = f.app.novelAgent.run(request(w, "继续写第一章"))

        assertEquals(2, gateway.plannerCalls.get(), "首次失败 + 一次纠正重试 = 恰 2 次 Planner 调用")
        assertTrue(gateway.plannerInputs[1].contains("【修正】"), "第二次输入必须带【修正】指令")
        assertEquals(baselineResult.outcome, result.outcome, "结局必须与不重试的成功路径相同")
        assertFalse(result.outcome == NovelAgentOutcome.FAILED, "重试成功后不得失败")
        assertEquals(baselineActivities, countRows(f.handle, "Activity"), "重试不得新增相位 Activity 行")
        f.close()
    }

    /* b) 连续 3 次畸形：FAILED，错误仍是 InvalidPlanningOutput，恰 3 次调用，绝无第 4 次 */
    @Test
    fun `three malformed planner outputs fail after exactly three calls`() {
        val gateway = PlanningScriptGateway(listOf(malformed, malformed, malformed))
        val f = novelAgentFixture(gateway)
        val w = seedNovelWorld(f)

        val result = f.app.novelAgent.run(request(w, "继续写第一章"))

        assertEquals(NovelAgentOutcome.FAILED, result.outcome, "耗尽重试后必须失败")
        val failure = assertNotNull(result.failure, "失败必须携带类型化 failure")
        assertTrue(
            "InvalidPlanningOutput" in failure.detail,
            "错误必须仍是 InvalidPlanningOutput：${failure.detail}",
        )
        assertEquals(3, gateway.plannerCalls.get(), "总尝试 ≤3，不得出现第 4 次调用")
        f.close()
    }

    /* c) 非 InvalidPlanningOutput 的失败（鉴权）：不重试，恰 1 次调用 */
    @Test
    fun `non planning output failure is not retried`() {
        val gateway = PlanningScriptGateway(
            plannerReplies = listOf(validPlan()),
            failure = { ProviderException.AuthenticationFailed("401") },
        )
        val f = novelAgentFixture(gateway)
        val w = seedNovelWorld(f)

        val result = f.app.novelAgent.run(request(w, "继续写第一章"))

        assertEquals(NovelAgentOutcome.FAILED, result.outcome)
        assertEquals(1, gateway.plannerCalls.get(), "鉴权类错误不得重试")
        f.close()
    }

    /* e) 修正文案追加：重试时 correction 含「英文双引号」（M-14-FIX2 步骤 3） */
    @Test
    fun `retry correction mentions english double quotes`() {
        val gateway = PlanningScriptGateway(listOf(malformed, validPlan()))
        val f = novelAgentFixture(gateway)
        val w = seedNovelWorld(f)

        f.app.novelAgent.run(request(w, "继续写第一章"))

        assertEquals(2, gateway.plannerCalls.get())
        // 只看【修正】之后的部分：输出契约本身已含「英文双引号」，不能拿整段输入冒充修正文案。
        val correctionPart = gateway.plannerInputs[1].substringAfterLast("【修正】")
        assertTrue(
            "英文双引号" in correctionPart,
            "修正文案必须包含「英文双引号」一句：$correctionPart",
        )
        f.close()
    }

    /* d) PLAN 技能入口也已接线：第 2 次成功 → COMPLETED 且带【修正】 */
    @Test
    fun `plan skill path retries planner once and completes`() {
        val gateway = PlanningScriptGateway(listOf(malformed, validPlan(goal = "规划第一章的大纲")))
        val f = novelAgentFixture(gateway)
        val w = seedNovelWorld(f)

        val result = f.app.novelAgent.run(request(w, "规划第一章大纲"))

        assertEquals(2, gateway.plannerCalls.get(), "PLAN 入口同样必须有界重试 1 次")
        assertTrue(gateway.plannerInputs[1].contains("【修正】"), "PLAN 入口第二次输入必须带【修正】")
        assertEquals(NovelAgentOutcome.COMPLETED, result.outcome, "规划成功 → COMPLETED（不产生正文变更）")
        assertTrue("规划就绪" in result.summary, "summary=${result.summary}")
        f.close()
    }
}
