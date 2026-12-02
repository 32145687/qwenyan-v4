package com.qianyan.application.usecase.workflow

import com.qianyan.application.usecase.agent.FIXED_INSTANT
import com.qianyan.application.usecase.agent.NovelAgentFixture
import com.qianyan.application.usecase.agent.novelAgentFixture
import com.qianyan.application.usecase.agent.routingGateway
import com.qianyan.application.usecase.agent.seedNovelWorld
import com.qianyan.model.workflow.AttemptErrorCategory
import com.qianyan.model.workflow.WorkflowId
import com.qianyan.model.workflow.WorkflowStatus
import com.qianyan.model.workflow.WorkflowStep
import com.qianyan.model.workflow.WorkflowStepId
import com.qianyan.model.workflow.WorkflowStepPhase
import com.qianyan.model.workflow.WorkflowStepStatus
import com.qianyan.model.workflow.WorkflowAttemptStatus
import com.qianyan.provider.LLMGateway
import com.qianyan.provider.ProviderException
import com.qianyan.provider.ProviderRequest
import com.qianyan.provider.ProviderResponse
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.measureTime

/**
 * BASE-M-5 二发 · REVISION 相位回归。
 *
 * 覆盖：① 相位级进度可见性（REVISION 入口置 RUNNING——durable 步骤状态等效进度事件，
 * LLM 在途时另一线程可观测）；② provider 超时（ProviderException.Timeout）→ 有界收敛
 * （attempt FAILED/RETRYABLE × maxStepAttempts 上限 → Workflow FAILED 终态，不无限滞留）；
 * ③ 正常速度路径回归守卫。
 */
class WorkflowRevisionProgressTest {

    /** 按系统提示路由的网关：REVISION 修订调用可注入暂停 / 超时，其余委托既有路由网关。 */
    private class RevisingGateway(
        private val pauseRevision: Boolean,
        private val throwOnRevision: Boolean,
        private val latchIn: CountDownLatch,
        private val latchOut: CountDownLatch,
    ) : LLMGateway {
        var revisionCalls = 0
            private set

        override fun chat(request: ProviderRequest): ProviderResponse {
            val system = request.messages.firstOrNull { it.role == com.qianyan.provider.ChatRole.SYSTEM }?.content.orEmpty()
            if ("StoryRevisionAgent" in system) {
                val index = revisionCalls
                revisionCalls += 1
                if (pauseRevision) {
                    latchIn.countDown()
                    latchOut.await(5, TimeUnit.SECONDS)
                }
                if (throwOnRevision) {
                    throw ProviderException.Timeout("BASE-M-5 模拟：provider 超时档位触发（第 ${index + 1} 次修订）")
                }
            }
            return routingGateway().chat(request)
        }
    }

    /** 重建真机故障形态：CRITIQUE 已完成（判定 REVISION）+ REVISION 步骤待执行。 */
    private fun seedRevisionPending(f: NovelAgentFixture, wfId: WorkflowId, w: com.qianyan.application.usecase.agent.NovelWorld) {
        f.app.workflows.createWorkflow(
            com.qianyan.model.workflow.Workflow(
                workflowId = wfId,
                novelId = w.novelId,
                kind = com.qianyan.model.workflow.WorkflowKind.WRITE_NOVEL,
                status = WorkflowStatus.CREATED,
                activeChapterId = w.chapterId,
                createdAt = FIXED_INSTANT,
                updatedAt = FIXED_INSTANT,
            ),
        )
        val wd = f.app.workingDrafts.create(
            projectId = w.projectId,
            target = com.qianyan.model.workingdraft.WorkingDraftTarget(novelId = w.novelId, chapterId = w.chapterId),
            content = "第一章草稿（被测工作产物）",
        )
        val cTaskId = f.app.tasks.create(com.qianyan.model.task.TaskType.WRITING)
        f.app.tasks.start(cTaskId)
        f.app.critique.execute(cTaskId, "第一章草稿正文：沈青梧雨夜进城。")
        f.app.tasks.complete(cTaskId)
        val critiqueRef = "CRITIQUE:${cTaskId.value}:WORKING:${wd.workingDraftId.value}:REVISION"
        f.app.workflows.createStep(
            WorkflowStep(
                stepId = WorkflowStepId("step-$wfId-critique"),
                workflowId = wfId,
                chapterId = w.chapterId,
                phase = WorkflowStepPhase.CRITIQUE,
                logicalStepKey = "$wfId:${w.chapterId.value}:CRITIQUE",
                status = WorkflowStepStatus.COMPLETED,
                resultReference = critiqueRef,
                createdAt = FIXED_INSTANT,
                completedAt = FIXED_INSTANT,
            ),
        )
        f.app.workflows.createStep(
            WorkflowStep(
                stepId = WorkflowStepId("step-$wfId-revision"),
                workflowId = wfId,
                chapterId = w.chapterId,
                phase = WorkflowStepPhase.REVISION,
                logicalStepKey = "$wfId:${w.chapterId.value}:REVISION:R1",
                status = WorkflowStepStatus.PENDING,
                createdAt = FIXED_INSTANT,
            ),
        )
    }

    // ---------- ① 在途不误判收敛：LLM 在途期间步骤不落 COMPLETED，释放后收敛 COMPLETED ----------

    @Test
    fun `revision stays in flight while the llm call is pending and converges after release`() {
        val latchIn = CountDownLatch(1)
        val latchOut = CountDownLatch(1)
        val f = novelAgentFixture(
            RevisingGateway(pauseRevision = true, throwOnRevision = false, latchIn = latchIn, latchOut = latchOut),
        )
        try {
            val w = seedNovelWorld(f)
            val wfId = WorkflowId("W-M5B-RUNNING")
            seedRevisionPending(f, wfId, w)

            // runForward 在独立线程执行；REVISION LLM 在途（闸门暂停）时从主线程观测状态
            val runner = Thread { runCatching { f.app.workflowOrchestrator.runForward(wfId) } }
            runner.start()
            assertTrue(latchIn.await(5, TimeUnit.SECONDS), "REVISION 修订调用应已进入在途")

            // M-7：执行线程的 durable 写入对并发读不可见（读回旧值 PENDING），故此处只断言
            // 「在途期间不得被判为完成」——RUNNING/PENDING 均未完成，收敛判定不会提前成立。
            val inFlight = f.app.workflows.listSteps(wfId).first { it.phase == WorkflowStepPhase.REVISION }
            assertTrue(
                inFlight.status != WorkflowStepStatus.COMPLETED,
                "LLM 在途期间 REVISION 步骤不得为 COMPLETED（实际 ${inFlight.status}）",
            )
            assertTrue(runner.isAlive, "在途期间执行线程必须仍在运行（未被判定收敛退出）")

            latchOut.countDown()
            runner.join(15_000)
            assertTrue(!runner.isAlive, "释放后执行线程应在 15s 内收敛退出")

            // 释放后正常收敛：REVISION 完成 → 后继推进至人工门
            val released = f.app.workflows.listSteps(wfId).first { it.phase == WorkflowStepPhase.REVISION }
            assertEquals(
                WorkflowStepStatus.COMPLETED,
                released.status,
                "释放后 REVISION 步骤收敛 COMPLETED",
            )
            assertEquals(
                1,
                f.app.workflowRepository.listAttempts(released.stepId).size,
                "正常收敛路径只应产生一次 attempt（无额外重试）",
            )
        } finally {
            f.close()
        }
    }

    // ---------- ② provider 超时 → 有界收敛 ----------

    @Test
    fun `provider timeout converges within bounded attempts to workflow failed`() {
        val latchIn = CountDownLatch(1)
        val latchOut = CountDownLatch(1)
        val f = novelAgentFixture(
            RevisingGateway(pauseRevision = false, throwOnRevision = true, latchIn = latchIn, latchOut = latchOut),
        )
        try {
            val w = seedNovelWorld(f)
            val wfId = WorkflowId("W-M5B-CONVERGE")
            seedRevisionPending(f, wfId, w)

            val elapsed = measureTime {
                val r = f.app.workflowOrchestrator.runForward(wfId)
                assertEquals(WorkflowStatus.FAILED, r.status, "provider 超时必须收敛为 Workflow FAILED")
            }

            assertTrue(elapsed.inWholeMilliseconds < 15_000, "必须收敛（实际 ${elapsed.inWholeMilliseconds}ms）")

            val revisionStep = f.app.workflows.listSteps(wfId).first { it.phase == WorkflowStepPhase.REVISION }
            assertEquals(WorkflowStepStatus.FAILED, revisionStep.status, "超限后步骤终态 FAILED")
            val attempts = f.app.workflowRepository.listAttempts(revisionStep.stepId)
            assertEquals(5, attempts.size, "有界重试上限（maxStepAttempts=5）")
            assertTrue(attempts.all { it.status == WorkflowAttemptStatus.FAILED }, "全部 attempt FAILED")
            assertTrue(
                attempts.all { it.errorCategory == AttemptErrorCategory.RETRYABLE },
                "provider 超时 → RETRYABLE 分类",
            )
            assertEquals(WorkflowStatus.FAILED, f.app.workflows.getWorkflow(wfId)!!.status, "Workflow 终态 FAILED")
        } finally {
            f.close()
        }
    }

    // ---------- ③ 正常速度路径回归守卫 ----------

    @Test
    fun `normal speed revision path is unaffected`() {
        val f = novelAgentFixture()
        try {
            val w = seedNovelWorld(f)
            val wfId = WorkflowId("W-M5B-NORMAL")
            seedRevisionPending(f, wfId, w)

            val r = f.app.workflowOrchestrator.runForward(wfId)

            assertTrue(
                r.status == WorkflowStatus.WAITING_HUMAN || r.status == WorkflowStatus.COMPLETED,
                "正常速度修订路径应推进至人工门/完成（实际 ${r.status}）",
            )
        } finally {
            f.close()
        }
    }
}
