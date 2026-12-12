package com.qianyan.application.usecase.taskqueue

import com.qianyan.application.usecase.agent.novelAgentFixture
import com.qianyan.application.usecase.agent.request
import com.qianyan.application.usecase.agent.seedNovelWorld
import com.qianyan.model.session.AgentSessionStatus
import com.qianyan.model.workflow.WorkflowAttemptStatus
import com.qianyan.model.workflow.WorkflowStepAttempt
import com.qianyan.model.workflow.WorkflowStepAttemptId
import kotlinx.datetime.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * M-22-23 · M-23 僵尸清扫（AgentSession / Activity 层）回归。
 *
 * M-17 库证缺口：进程强杀后 session ACTIVE、Activity EXECUTE RUNNING、WorkflowStepAttempt
 * RUNNING 遗留（重启至今不收敛）。照 TaskLifecycleSweeperTest 先例：阈值 / 幂等 / 不误杀 /
 * PAUSED 不收 / 状态机合法转换（CREATED 两步法）。
 *
 * WorkflowStepAttempt 收敛按提示词兜底条款**申报裁剪**（既有语义无合规收敛路径，见执行报告）；
 * 本类对 attempt 只钉**只读发现能力**（findRunningAttempts 能看到遗留），不动其状态。
 */
class AgentLogLifecycleSweeperTest {

    /** 真实系统时间 +1 天（覆盖全部预置行的 created_at / started_at）。 */
    private fun futureThreshold(): Instant =
        Instant.fromEpochMilliseconds(System.currentTimeMillis() + 86_400_000)

    /** 真实系统时间 -1 天（早于全部预置行 → 阈值边界零命中）。 */
    private fun pastThreshold(): Instant =
        Instant.fromEpochMilliseconds(System.currentTimeMillis() - 86_400_000)

    @Test
    fun `sweep converges orphan sessions and activities`() {
        val f = novelAgentFixture()
        try {
            val w = seedNovelWorld(f)
            f.app.novelAgent.run(request(w, "继续写第一章"))
            val workflow = assertNotNull(f.app.workflowRepository.getWorkflowByActiveChapter(w.chapterId))
            val step = assertNotNull(f.app.workflowRepository.listSteps(workflow.workflowId).firstOrNull())

            // M-17 同形遗留：ACTIVE 会话 + CREATED 会话 + RUNNING 活动 + RUNNING attempt
            val activeSession = f.app.agentSessions.startSession(w.novelId)
                .also { f.app.agentSessions.activate(it.sessionId) }
            val createdSession = f.app.agentSessions.startSession(w.novelId)
            val activity = f.app.activities.start(activeSession.sessionId, "EXECUTE", "执行 Skill")
            val attempt = WorkflowStepAttempt(
                attemptId = WorkflowStepAttemptId("attempt-orphan-1"),
                stepId = step.stepId, attemptNo = 99,
                status = WorkflowAttemptStatus.RUNNING,
                startedAt = Instant.fromEpochMilliseconds(System.currentTimeMillis()),
            )
            f.app.workflowRepository.createAttempt(attempt)

            val sweptSessions = f.app.agentSessions.sweepOrphanedSessions(futureThreshold())
            val sweptActivities = f.app.activities.sweepOrphanedActivities(futureThreshold())
            assertTrue(sweptSessions >= 2, "会话遗留必须全部被清扫，实测 sweptSessions=$sweptSessions")
            assertTrue(sweptActivities >= 1, "活动遗留必须全部被清扫，实测 sweptActivities=$sweptActivities")

            // 会话收敛（ACTIVE 一步；CREATED 两步法）→ FAILED
            assertEquals(
                AgentSessionStatus.FAILED,
                f.app.agentSessions.sessionOf(activeSession.sessionId).status,
                "ACTIVE 孤儿会话必须收敛为 FAILED",
            )
            assertEquals(
                AgentSessionStatus.FAILED,
                f.app.agentSessions.sessionOf(createdSession.sessionId).status,
                "CREATED 孤儿会话必须经两步法收敛为 FAILED",
            )
            // 活动收敛 → FAILED + 回收原因
            val sweptActivity = f.app.activities.get(activity.activityId)
            assertEquals(com.qianyan.model.log.AgentLogStatus.FAILED, sweptActivity.status, "RUNNING 孤儿活动必须收敛为 FAILED")
            assertTrue(
                sweptActivity.error.orEmpty().contains("启动清扫"),
                "活动 error 必须写回收原因（M-6 句式）：${sweptActivity.error}",
            )
            // attempt：申报裁剪——只读发现能力在位（遗留可被查出），状态不动（待规划层裁决）
            val found = f.app.workflowRepository.findRunningAttempts(futureThreshold())
            assertTrue(found.any { it.attemptId.value == "attempt-orphan-1" }, "只读查询必须能发现 RUNNING attempt 遗留")
            assertEquals(
                WorkflowAttemptStatus.RUNNING,
                assertNotNull(f.app.workflowRepository.getAttempt(step.stepId, 99)).status,
                "申报裁剪：attempt 状态保持现状（无合规收敛路径，不得硬造）",
            )
        } finally {
            f.close()
        }
    }

    @Test
    fun `sweep is idempotent and paused sessions are untouched`() {
        val f = novelAgentFixture()
        try {
            val w = seedNovelWorld(f)
            val paused = f.app.agentSessions.startSession(w.novelId)
                .also { f.app.agentSessions.activate(it.sessionId) }
                .also { f.app.agentSessions.pause(it.sessionId) }
            val active = f.app.agentSessions.startSession(w.novelId)
                .also { f.app.agentSessions.activate(it.sessionId) }
            f.app.activities.start(active.sessionId, "EXECUTE", "执行 Skill")

            val firstSessions = f.app.agentSessions.sweepOrphanedSessions(futureThreshold())
            val firstActivities = f.app.activities.sweepOrphanedActivities(futureThreshold())
            assertTrue(firstSessions >= 1, "首轮必须收敛 ACTIVE 会话，实测 $firstSessions")
            assertTrue(firstActivities >= 1, "首轮必须收敛 RUNNING 活动，实测 $firstActivities")
            assertEquals(0, f.app.agentSessions.sweepOrphanedSessions(futureThreshold()), "幂等：二次清扫必须 0 命中")
            assertEquals(0, f.app.activities.sweepOrphanedActivities(futureThreshold()), "幂等：二次清扫必须 0 命中")
            assertEquals(
                AgentSessionStatus.PAUSED,
                f.app.agentSessions.sessionOf(paused.sessionId).status,
                "PAUSED 会话是用户主动暂停，不归崩溃恢复管",
            )
        } finally {
            f.close()
        }
    }

    @Test
    fun `sweep threshold protects rows created after the sweep moment`() {
        val f = novelAgentFixture()
        try {
            val w = seedNovelWorld(f)
            // 阈值边界：早于全部预置行 → 0 命中、一行不收
            assertEquals(0, f.app.agentSessions.sweepOrphanedSessions(pastThreshold()), "阈值外的行不得被清扫")
            val later = f.app.agentSessions.startSession(w.novelId)
                .also { f.app.agentSessions.activate(it.sessionId) }
            val laterActivity = f.app.activities.start(later.sessionId, "EXECUTE", "执行 Skill")
            // 清扫时刻在前、新建行在后 → 新建行不误杀
            assertEquals(0, f.app.agentSessions.sweepOrphanedSessions(pastThreshold()), "清扫跑完后新建的会话永不误杀")
            assertEquals(0, f.app.activities.sweepOrphanedActivities(pastThreshold()), "清扫跑完后新建的活动永不误杀")
            assertEquals(
                AgentSessionStatus.ACTIVE,
                f.app.agentSessions.sessionOf(later.sessionId).status,
                "阈值外新建 ACTIVE 会话必须保持原状",
            )
            assertEquals(
                com.qianyan.model.log.AgentLogStatus.RUNNING,
                f.app.activities.get(laterActivity.activityId).status,
                "阈值外新建 RUNNING 活动必须保持原状",
            )
        } finally {
            f.close()
        }
    }

    @Test
    fun `sweep does not touch task layer (m6 and base2 territory)`() {
        val f = novelAgentFixture()
        try {
            val w = seedNovelWorld(f)
            val taskId = f.app.tasks.create(com.qianyan.model.task.TaskType.BACKGROUND)
            val before = f.app.taskRepository.findNonTerminalTasks(futureThreshold()).size
            f.app.agentSessions.sweepOrphanedSessions(futureThreshold())
            f.app.activities.sweepOrphanedActivities(futureThreshold())
            val after = f.app.taskRepository.findNonTerminalTasks(futureThreshold()).size
            assertEquals(before, after, "Agent 日志清扫不得触碰 Task 层（M-6 / BASE-2 射程）")
            assertTrue(after >= 1, "前置：PENDING Task 应仍在（未被本清扫收敛）")
            assertTrue(taskId.value.isNotBlank())
        } finally {
            f.close()
        }
    }
}
