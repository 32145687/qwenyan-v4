package com.qianyan.application.usecase.taskqueue

import com.qianyan.model.task.TaskStatus
import com.qianyan.model.task.TaskType
import com.qianyan.model.taskqueue.TaskKind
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
 * M-6 · T-TASK-LIFECYCLE2 启动清扫（方案 b 终态复位统一）。
 *
 * 覆盖：① repository 非终态查询（真实 SQLite、参数绑定、阈值边界）；② 孤儿（无队列条目
 * PENDING/RUNNING）清扫 → FAILED + 回收原因；③ 边界排除（有队列条目者不动，BASE-2 射程）；
 * ④ 幂等（二次清扫 = 0）；⑤ 与 BASE-2 lease 恢复同次启动互不覆盖（两顺序）；⑥ 桌面接线守卫
 * （Main.kt 源码断言，照 TaskQueueStartupRecoveryTest ④ 先例）；⑦ 启动时刻阈值防线
 * （启动后新建任务永不误杀）。
 */
class TaskLifecycleSweeperTest {

    /** 真实系统时间 +1 天（覆盖全部测试预置任务的 created_at）。 */
    private fun futureThreshold(): Instant =
        Instant.fromEpochMilliseconds(System.currentTimeMillis() + 86_400_000)

    /** 真实系统时间 -1 天（早于全部预置任务的 created_at）。 */
    private fun pastThreshold(): Instant =
        Instant.fromEpochMilliseconds(System.currentTimeMillis() - 86_400_000)

    // ---------- ① repository 非终态查询 ----------

    @Test
    fun `repository query returns only non terminal tasks created before threshold`() {
        val f = taskQueueFixture()
        val pending = f.newTask(TaskType.BACKGROUND) // PENDING
        val running = f.newTask(TaskType.BACKGROUND).also { f.app.tasks.start(it) }
        val paused = f.newTask(TaskType.BACKGROUND).also {
            f.app.tasks.start(it); f.app.tasks.pause(it, 0.5f)
        }
        val completed = f.newTask(TaskType.BACKGROUND).also {
            f.app.tasks.start(it); f.app.tasks.complete(it)
        }
        val failed = f.newTask(TaskType.BACKGROUND).also {
            f.app.tasks.start(it); f.app.tasks.fail(it, "x")
        }

        val found = f.app.taskRepository.findNonTerminalTasks(futureThreshold())
        assertEquals(
            setOf(pending.value, running.value),
            found.map { it.taskId.value }.toSet(),
            "查询应只返回 PENDING/RUNNING（PAUSED 是活跃任务，终态天然排除）",
        )
        // 阈值边界：早于全部创建时刻的阈值 → 0 条（created_at > createdBefore 排除）
        assertTrue(
            f.app.taskRepository.findNonTerminalTasks(pastThreshold()).isEmpty(),
            "阈值之前的查询不得返回任何任务（参数绑定阈值生效）",
        )
        f.close()
    }

    // ---------- ② 孤儿清扫 → FAILED + 回收原因 ----------

    @Test
    fun `sweeper converges orphan tasks to failed with recovery reason`() {
        val f = taskQueueFixture()
        val pendingOrphan = f.newTask(TaskType.WRITING) // PENDING，无队列条目
        val runningOrphan = f.newTask(TaskType.WRITING).also { f.app.tasks.start(it) }

        val swept = f.app.taskLifecycleSweeper.sweepOnStartup(futureThreshold())
        assertEquals(2, swept, "两条孤儿（PENDING/RUNNING，无队列条目）都应被清扫")

        assertEquals(TaskStatus.FAILED, f.app.tasks.findById(pendingOrphan).status, "PENDING 孤儿收敛 FAILED")
        assertEquals(TaskStatus.FAILED, f.app.tasks.findById(runningOrphan).status, "RUNNING 孤儿收敛 FAILED")
        assertTrue(
            f.app.tasks.findById(runningOrphan).error.orEmpty().contains("启动清扫"),
            "error 必须携带可读回收原因",
        )
        assertTrue(
            f.app.tasks.findById(pendingOrphan).error.orEmpty().contains("启动清扫"),
            "PENDING 孤儿同样携带回收原因（经既有状态机两步收敛，不造新状态）",
        )
        assertNull(f.app.taskQueueRepository.getByTask(pendingOrphan), "孤儿无队列条目（前提自证）")
        f.close()
    }

    // ---------- ③ 边界排除：有队列条目者不动 ----------

    @Test
    fun `sweeper skips tasks that have queue entries`() {
        val f = taskQueueFixture()
        val projectId = f.newProject()
        // QUEUED 条目（Task PENDING）
        val queued = f.queue.enqueue(f.newTask(), projectId, TaskKind.PROJECT_INDEX_REBUILD)
        // CLAIMED 条目（Task RUNNING）
        val claimed = f.queue.enqueue(f.newTask(), projectId, TaskKind.PROJECT_INDEX_REBUILD)
        f.queue.claim(claimed.taskId, "worker-x", projectId)

        val swept = f.app.taskLifecycleSweeper.sweepOnStartup(futureThreshold())
        assertEquals(0, swept, "有队列条目的 Task 属 BASE-2 射程，清扫不得触碰")

        assertEquals(TaskStatus.PENDING, f.app.tasks.findById(queued.taskId).status, "QUEUED 条目的 Task 不动")
        assertEquals(TaskStatus.RUNNING, f.app.tasks.findById(claimed.taskId).status, "CLAIMED 条目的 Task 不动")
        f.close()
    }

    // ---------- ④ 幂等 ----------

    @Test
    fun `sweeper is idempotent on repeated invocation`() {
        val f = taskQueueFixture()
        f.newTask(TaskType.WRITING).also { f.app.tasks.start(it) } // RUNNING 孤儿

        assertEquals(1, f.app.taskLifecycleSweeper.sweepOnStartup(futureThreshold()), "首次清扫 1 条")
        assertEquals(0, f.app.taskLifecycleSweeper.sweepOnStartup(futureThreshold()), "二次清扫应为 0（幂等）")
        assertEquals(0, f.app.taskLifecycleSweeper.sweepOnStartup(futureThreshold()), "三次清扫仍为 0")
        f.close()
    }

    // ---------- ⑤ 与 BASE-2 lease 恢复同次启动互不覆盖 ----------

    @Test
    fun `sweep and lease recovery do not clobber each other on the same startup`() {
        // 顺序 A（desktop 实际顺序）：先 recoverOnStartup 后 sweepOnStartup
        val a = taskQueueFixture()
        val projectIdA = a.newProject()
        val itemA = a.queue.enqueue(a.newTask(), projectIdA, TaskKind.PROJECT_INDEX_REBUILD)
        a.queue.claim(itemA.taskId, "worker-crash", projectIdA)
        a.clock.advanceBy(TaskQueueUseCases.DEFAULT_LEASE_MILLIS + 1)

        assertEquals(1, a.queue.recoverOnStartup(), "lease 恢复先跑：回收 1 条过期 CLAIMED")
        assertEquals(
            0,
            a.app.taskLifecycleSweeper.sweepOnStartup(futureThreshold()),
            "续跑条目已回 QUEUED（仍在表内），清扫不得误杀其 Task",
        )
        assertEquals(
            TaskStatus.RUNNING,
            a.app.tasks.findById(itemA.taskId).status,
            "恢复续跑的 Task 保持 RUNNING（清扫未覆盖）",
        )
        a.close()

        // 顺序 B：先 sweep 后 recover（反向时序也不互相覆盖）
        val b = taskQueueFixture()
        val projectIdB = b.newProject()
        val itemB = b.queue.enqueue(b.newTask(), projectIdB, TaskKind.PROJECT_INDEX_REBUILD)
        b.queue.claim(itemB.taskId, "worker-crash", projectIdB)
        b.clock.advanceBy(TaskQueueUseCases.DEFAULT_LEASE_MILLIS + 1)

        assertEquals(
            0,
            b.app.taskLifecycleSweeper.sweepOnStartup(futureThreshold()),
            "过期 CLAIMED 条目存在 → 清扫先跑也不触碰（Task 交 BASE-2）",
        )
        assertEquals(1, b.queue.recoverOnStartup(), "lease 恢复后跑照常回收")
        assertEquals(TaskStatus.RUNNING, b.app.tasks.findById(itemB.taskId).status)
        b.close()
    }

    // ---------- ⑥ 桌面接线守卫（照 TaskQueueStartupRecoveryTest ④ 先例） ----------

    @Test
    fun `desktop startup wires the lifecycle sweeper after queue recovery`() {
        val mainKt = java.io.File("../app/desktop/src/jvmMain/kotlin/com/qianyan/app/desktop/Main.kt")
        assertTrue(mainKt.exists(), "Main.kt 不存在（工作目录应为 application 模块根）: ${mainKt.path}")
        val code = mainKt.readText()
        assertTrue(
            "taskLifecycleSweeper.sweepOnStartup" in code,
            "desktop 启动必须调用 TaskLifecycleSweeper.sweepOnStartup（M-6 启动清扫接线）",
        )
        val recoverAt = code.indexOf("recoverOnStartup")
        val sweepAt = code.indexOf("taskLifecycleSweeper.sweepOnStartup")
        assertTrue(recoverAt in 0 until sweepAt, "启动顺序必须先队列 lease 恢复、后孤儿清扫（与测试⑤顺序A一致）")
        assertTrue(
            "LaunchedEffect" in code && "Dispatchers.IO" in code,
            "清扫应与 BASE-2 恢复同处 LaunchedEffect + Dispatchers.IO 启动块",
        )
    }

    // ---------- ⑦ 启动时刻阈值防线：启动后新建任务永不误杀 ----------

    @Test
    fun `sweeper threshold excludes tasks created after the startup instant`() {
        val f = taskQueueFixture()
        // 阈值取过去（= 模拟「启动时刻」早于本任务创建——启动清扫跑完后用户新建的任务）
        val swept = f.app.taskLifecycleSweeper.sweepOnStartup(pastThreshold())
        assertEquals(0, swept, "晚于启动时刻创建的任务不得被清扫（阈值防线）")
        val newcomer = f.newTask(TaskType.WRITING) // 阈值之后创建的真实新任务
        assertEquals(0, f.app.taskLifecycleSweeper.sweepOnStartup(pastThreshold()))
        assertEquals(TaskStatus.PENDING, f.app.tasks.findById(newcomer).status, "新任务必须原样存活")
        f.close()
    }
}
