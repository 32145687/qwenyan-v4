package com.qianyan.application.usecase.agent

import com.qianyan.model.ProjectId
import com.qianyan.model.novelagent.NovelAgentOutcome
import com.qianyan.model.novelagent.NovelAgentRequest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * M-9-FIX · 失败摘要措辞：非作者中止的失败 run 必须以「运行失败（」开头、不得含「运行中止」。
 *
 * 真机事实（M-13 S2）：失败 run 的存库摘要为「运行中止（EXECUTION_FAILED）：InvalidPlanningOutput(…)」，
 * 与作者中止（CANCELLED 路径）的「中止」混淆。本用例锁源头措辞（NovelAgent catch RunAbort 分支）。
 */
class NovelAgentFailureSummaryTest {

    @Test
    fun `non author abort failure summary uses failure wording not abort wording`() {
        val f = novelAgentFixture()
        try {
            // 缺失 Project → RunAbort(PROJECT_NOT_FOUND)（照 AgentTaskClosedLoopTest 先例，非作者中止路径）
            val result = f.app.novelAgent.run(
                NovelAgentRequest(projectId = ProjectId("no-such-project"), userIntent = "继续写第一章"),
            )

            assertEquals(NovelAgentOutcome.FAILED, result.outcome, "缺失 Project 必须类型化失败")
            assertTrue(
                result.summary.startsWith("运行失败（"),
                "失败摘要必须以「运行失败（」开头：${result.summary}",
            )
            assertFalse(
                "运行中止" in result.summary,
                "非作者中止的失败不得用「运行中止」措辞：${result.summary}",
            )
            assertTrue("PROJECT_NOT_FOUND" in result.summary, "摘要保留错误码供翻译层处理：${result.summary}")
        } finally {
            f.close()
        }
    }
}
