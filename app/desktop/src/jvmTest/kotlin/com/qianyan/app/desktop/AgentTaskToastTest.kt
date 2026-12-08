package com.qianyan.app.desktop

import com.qianyan.app.desktop.ui.agentTaskToast
import com.qianyan.model.IntentType
import com.qianyan.model.ProjectId
import com.qianyan.model.novelagent.NovelAgentFailure
import com.qianyan.model.novelagent.NovelAgentOutcome
import com.qianyan.model.novelagent.NovelAgentResult
import com.qianyan.model.novelagent.NovelIntentAnalysis
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 新执行链路 · 桌面 NL 任务结果 → 用户可见文案（internal [agentTaskToast]，Common.kt）。
 * 五种结局必须可区分：完成摘要透出；已进入正式审批；候选未桥接；失败带类型化 detail；取消明说。
 */
class AgentTaskToastTest {

    private fun result(
        outcome: NovelAgentOutcome,
        summary: String,
        failure: NovelAgentFailure? = null,
    ): NovelAgentResult = NovelAgentResult(
        outcome = outcome,
        projectId = ProjectId("p-1"),
        intent = NovelIntentAnalysis(IntentType.CONTINUE, "继续", "测试"),
        summary = summary,
        failure = failure,
    )

    @Test
    fun `completed outcome surfaces the orchestration summary as is`() {
        assertEquals(
            "已完成 skill.story-planning：规划就绪",
            agentTaskToast(result(NovelAgentOutcome.COMPLETED, "已完成 skill.story-planning：规划就绪")),
        )
    }

    @Test
    fun `waiting human outcome points to the formal chapter approval`() {
        val msg = agentTaskToast(result(NovelAgentOutcome.WAITING_HUMAN, "变更已就绪，等待人工确认"))
        assertTrue(msg.contains("正式审批"), msg)
        assertTrue(msg.contains("待确认"), msg)
        assertTrue(msg.contains("正文"), msg)
    }

    @Test
    fun `unbridged candidate is not presented as pending approval`() {
        val msg = agentTaskToast(
            result(
                NovelAgentOutcome.CANDIDATE_UNBRIDGED,
                "候选未进入正式审批",
                NovelAgentFailure("BRIDGE_FAILED", "章节已存在待确认的正式审批"),
            ),
        )
        assertTrue(msg.contains("未进入正式审批"), msg)
        assertTrue(msg.contains("章节已存在待确认的正式审批"), msg)
        assertTrue(!msg.contains("已进入正式审批——"), "未桥接不得伪装成待审批：$msg")
    }

    @Test
    fun `failed outcome carries the typed failure detail`() {
        val msg = agentTaskToast(
            result(
                NovelAgentOutcome.FAILED,
                "运行中止（PROJECT_NOT_FOUND）",
                NovelAgentFailure("PROJECT_NOT_FOUND", "Project 不存在"),
            ),
        )
        assertTrue(msg.contains("任务失败"), msg)
        assertTrue(msg.contains("Project 不存在"), msg)
    }

    @Test
    fun `cancelled outcome is named as cancelled`() {
        assertEquals("任务已取消", agentTaskToast(result(NovelAgentOutcome.CANCELLED, "运行被取消")))
    }

    /** M-19：detail 只带「需要 activeChapterId」、不带错误码时，toast 也必须用主行同一句。 */
    @Test
    fun `missing focus chapter detail never leaks internal field`() {
        val msg = agentTaskToast(
            result(
                NovelAgentOutcome.FAILED,
                "运行失败（MISSING_FOCUS_CHAPTER）",
                NovelAgentFailure("MISSING_FOCUS_CHAPTER", "该任务类型需要 activeChapterId（I11 不自行创建章节）"),
            ),
        )

        assertEquals("任务失败：这个任务需要先选中一个章节。请在左侧选择章节后再试。", msg)
        assertFalse("activeChapterId" in msg, "toast 不得泄露内部字段：$msg")
        assertFalse("I11" in msg, "toast 不得泄露内部规则编号：$msg")
    }

    /** M-9 残留 b：通用句「执行失败，请重试。」不得与「任务失败」叠成两个失败。 */
    @Test
    fun `generic failure translation is not doubled in toast`() {
        val msg = agentTaskToast(
            result(
                NovelAgentOutcome.FAILED,
                "运行失败（EXECUTION_FAILED）",
                NovelAgentFailure("EXECUTION_FAILED", "NullPointerException at Foo.kt:42"),
            ),
        )

        assertEquals("任务失败：请重试。", msg)
        assertFalse(msg.contains("执行失败"), "不得出现「任务失败：执行失败…」双失败：$msg")
    }

    /** M-9-FIX：失败 toast 不得直出内部异常细节（detail 经翻译）。 */
    @Test
    fun `failed toast never leaks internal exception details`() {
        val msg = agentTaskToast(
            result(
                NovelAgentOutcome.FAILED,
                "运行中止（EXECUTION_FAILED）",
                NovelAgentFailure(
                    "EXECUTION_FAILED",
                    "InvalidPlanningOutput(detail=Planner 输出无法解析: illegal json … JSON input: {\"a\":1})",
                ),
            ),
        )
        assertTrue(msg.contains("任务失败"), msg)
        listOf("InvalidPlanningOutput", "detail=", "JSON").forEach {
            assertFalse(it.lowercase() in msg.lowercase(), "toast 不得泄露内部细节：$it in $msg")
        }
    }
}
