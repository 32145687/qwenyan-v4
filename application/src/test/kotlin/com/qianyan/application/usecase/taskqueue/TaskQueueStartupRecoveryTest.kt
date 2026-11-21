package com.qianyan.application.usecase.taskqueue

import com.qianyan.application.di.ApplicationContainer
import com.qianyan.model.task.TaskStatus
import com.qianyan.model.task.TaskType
import com.qianyan.model.taskqueue.TaskKind
import com.qianyan.model.taskqueue.TaskQueueItemStatus
import com.qianyan.provider.impl.MockLLMGateway
import com.qianyan.storage.db.QianyanDbFactory
import kotlinx.datetime.Instant
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * BASE-2 · 启动恢复（T-STARTUP-RECOVERY）：recoverExpiredLeases 接入启动生命周期（策略 = 续跑）。
 *
 * 覆盖：lease 过期两分支回收（回 QUEUED / 收敛 CANCELLED）、幂等（第二次回收 = 0）、
 * 真库重启集成（临时文件 SQLite，关闭后重开 = 杀进程模拟，容器重建后断言落库）、
 * 桌面启动接线守卫（Main.kt 源码文本断言）。
 */
class TaskQueueStartupRecoveryTest {

    @Test
    fun `startup recovery reclaims expired leases in both branches`() {
        val f = taskQueueFixture()
        val projectId = f.newProject()
        // 分支 1：未请求取消 → 回 QUEUED（续跑）
        val resume = f.queue.enqueue(f.newTask(), projectId, TaskKind.PROJECT_INDEX_REBUILD)
        f.queue.claim(resume.taskId, "worker-a", projectId)
        // 分支 2：已请求取消 → 收敛 CANCELLED 出队
        val cancelled = f.queue.enqueue(f.newTask(), projectId, TaskKind.PROJECT_INDEX_REBUILD)
        f.queue.claim(cancelled.taskId, "worker-b", projectId)
        f.queue.cancel(cancelled.taskId)
        // 双双越过 lease 过期线
        f.clock.advanceBy(TaskQueueUseCases.DEFAULT_LEASE_MILLIS + 1)

        val recovered = f.queue.recoverOnStartup()
        assertEquals(2, recovered, "两条过期 CLAIMED 条目都应被回收")

        // 分支 1：QUEUED、claim 释放、重新可领取（续跑）
        val resumed = f.queue.findByTask(resume.taskId)
        assertNotNull(resumed)
        assertEquals(TaskQueueItemStatus.QUEUED, resumed.status)
        assertNull(resumed.claimedBy, "lease 应释放")
        assertNull(resumed.claimedAt)
        assertTrue(resumed.isClaimable, "回收后应重新可领取")
        assertEquals(TaskStatus.RUNNING, f.app.tasks.findById(resume.taskId).status, "续跑：Task 保持 RUNNING 等待重试执行")

        // 分支 2：CANCELLED 出队（领取者已消失，无法再经执行边界收敛）
        assertNull(f.queue.findByTask(cancelled.taskId))
        assertEquals(TaskStatus.CANCELLED, f.app.tasks.findById(cancelled.taskId).status)

        // 续跑语义：恢复后的条目可被既有领取机制重新领取执行（不自动 drain）
        val worker = TaskWorker(
            workerId = "worker-resume",
            queue = f.queue,
            executors = mapOf(TaskKind.PROJECT_INDEX_REBUILD to TaskExecutor { }),
        )
        val reclaimed = worker.runOnce(projectId)
        assertEquals(resume.taskId, reclaimed?.taskId, "恢复后的条目应可重新领取")
        f.close()
    }

    @Test
    fun `startup recovery is idempotent on repeated invocation`() {
        val f = taskQueueFixture()
        val projectId = f.newProject()
        val item = f.queue.enqueue(f.newTask(), projectId, TaskKind.PROJECT_INDEX_REBUILD)
        f.queue.claim(item.taskId, "worker-crash", projectId)
        f.clock.advanceBy(TaskQueueUseCases.DEFAULT_LEASE_MILLIS + 1)

        assertEquals(1, f.queue.recoverOnStartup(), "第一次启动恢复回收 1 条")
        assertEquals(0, f.queue.recoverOnStartup(), "第二次启动恢复回收数应为 0（幂等）")

        // 状态无双重变更：仍 QUEUED、Task 仍 RUNNING、attempt 不变（恢复不计失败）
        val recovered = f.queue.findByTask(item.taskId)
        assertNotNull(recovered)
        assertEquals(TaskQueueItemStatus.QUEUED, recovered.status)
        assertEquals(TaskStatus.RUNNING, f.app.tasks.findById(item.taskId).status)
        assertEquals(0, recovered.attempt, "启动恢复是续跑回收，不计失败次数")
        f.close()
    }

    @Test
    fun `startup recovery survives a real process restart on file-backed sqlite`() {
        // 真库集成：临时文件 SQLite；关闭后重开同一文件 = 杀进程重启模拟（非内存假件）。
        val dir = Files.createTempDirectory("qianyan-base2-recovery")
        val url = "jdbc:sqlite:${dir.resolve("qianyan.db").toAbsolutePath()}"
        val claimedAtMs: Long
        val taskId: com.qianyan.model.TaskId
        val projectId: com.qianyan.model.ProjectId

        // 第一次「进程」：建库、入队、领取（claim 落库），然后关闭（= 进程被杀）
        val h1 = QianyanDbFactory.open(url)
        val app1 = ApplicationContainer.fromDriver(h1.driver, MockLLMGateway())
        try {
            projectId = app1.projects.createProject("重启恢复之书").projectId
            taskId = app1.tasks.create(TaskType.BACKGROUND)
            val queue1 = TaskQueueUseCases(
                queue = app1.taskQueueRepository,
                taskManager = app1.tasks,
                clock = MutableClock(),
                errorMapper = app1.errorMapper,
            )
            queue1.enqueue(taskId, projectId, TaskKind.PROJECT_INDEX_REBUILD)
            val claimed = queue1.claim(taskId, "worker-crash", projectId)
            claimedAtMs = claimed.claimedAt!!.toEpochMilliseconds()
        } finally {
            h1.driver.close()
        }

        // 第二次「进程」：全新 driver 重开同一文件，容器重建，启动恢复入口回收过期 lease
        val h2 = QianyanDbFactory.open(url)
        val app2 = ApplicationContainer.fromDriver(h2.driver, MockLLMGateway())
        try {
            val recoveryNow = Instant.fromEpochMilliseconds(claimedAtMs + 2 * TaskQueueUseCases.DEFAULT_LEASE_MILLIS)
            val recovered = app2.taskQueue.recoverOnStartup(now = recoveryNow)
            assertEquals(1, recovered, "重启后应回收 1 条过期 CLAIMED 条目")

            // 落库断言（经新容器读回，不依赖第一次进程的任何内存状态）
            val resumed = app2.taskQueue.findByTask(taskId)
            assertNotNull(resumed)
            assertEquals(TaskQueueItemStatus.QUEUED, resumed.status)
            assertNull(resumed.claimedBy, "重启恢复应释放 claim（落库）")

            // 幂等：重启后重复调用回收数 = 0
            assertEquals(0, app2.taskQueue.recoverOnStartup(now = recoveryNow))
        } finally {
            h2.driver.close()
        }
    }

    @Test
    fun `desktop startup wires the queue startup recovery entry`() {
        // 接线守卫：desktop Main.kt 必须在启动生命周期调用启动恢复入口（源码文本断言）。
        val mainKt = java.io.File("../app/desktop/src/jvmMain/kotlin/com/qianyan/app/desktop/Main.kt")
        assertTrue(mainKt.exists(), "Main.kt 不存在（工作目录应为 application 模块根）: ${mainKt.path}")
        val code = mainKt.readText()
        assertTrue(
            "recoverOnStartup" in code,
            "desktop 启动必须调用 TaskQueueUseCases.recoverOnStartup（BASE-2 启动恢复接线）",
        )
        assertTrue(
            "LaunchedEffect" in code && "Dispatchers.IO" in code,
            "启动恢复应在 LaunchedEffect + Dispatchers.IO 上执行（照 PostCommitFinalizer.resumeOnStartup 先例）",
        )
    }
}
