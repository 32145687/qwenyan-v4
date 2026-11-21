package com.qianyan.application.usecase.taskqueue

import com.qianyan.model.task.TaskStatus
import com.qianyan.model.taskqueue.TaskBudget
import com.qianyan.model.taskqueue.TaskKind
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * BASE-1 · 有界并发（TaskWorker.concurrency）+ 每任务预算（TaskBudget）。
 *
 * 覆盖：concurrency=2 真实并发且 in-flight 不超上限、预算耗尽落 FAILED 不无限重试、
 * 预算内正常完成、空队列有界返回不忙等、执行器异常不吞（并发路径）。
 */
class TaskQueueConcurrencyBudgetTest {

    @Test
    fun `drain with concurrency 2 runs tasks in parallel and keeps in flight bounded`() {
        val f = taskQueueFixture()
        val projectId = f.newProject()
        val reached = CountDownLatch(2)
        val release = CountDownLatch(1)
        val inFlight = AtomicInteger(0)
        val maxInFlight = AtomicInteger(0)
        val worker = TaskWorker(
            workerId = "worker-conc",
            queue = f.queue,
            executors = mapOf(
                TaskKind.PROJECT_INDEX_REBUILD to TaskExecutor {
                    val cur = inFlight.incrementAndGet()
                    maxInFlight.updateAndGet { prev -> maxOf(prev, cur) }
                    reached.countDown()
                    assertTrue(reached.await(5, TimeUnit.SECONDS), "concurrency=2 应出现 2 个并发 in-flight")
                    // 两者都到位后放行：任一执行体先把 release 减到 0，另一个立即通过
                    release.countDown()
                    release.await(5, TimeUnit.SECONDS)
                    inFlight.decrementAndGet()
                },
            ),
            concurrency = 2,
        )
        repeat(2) { f.queue.enqueue(f.newTask(), projectId, TaskKind.PROJECT_INDEX_REBUILD) }

        val processed = worker.drain(projectId, maxTasks = 2)

        assertEquals(2, processed.size)
        assertEquals(TaskStatus.COMPLETED, f.app.tasks.findById(processed[0].taskId).status)
        assertEquals(TaskStatus.COMPLETED, f.app.tasks.findById(processed[1].taskId).status)
        assertEquals(2, maxInFlight.get(), "真实并发到达 2")
        assertTrue(maxInFlight.get() <= 2, "in-flight 不超过 concurrency=2")
        f.close()
    }

    @Test
    fun `budget exhausted task lands FAILED with no unbounded retry`() {
        val f = taskQueueFixture()
        val projectId = f.newProject()
        val item = f.queue.enqueue(
            f.newTask(), projectId, TaskKind.PROJECT_INDEX_REBUILD, budget = TaskBudget(100), maxAttempts = 3,
        )
        val worker = TaskWorker(
            workerId = "worker-budget",
            queue = f.queue,
            executors = mapOf(TaskKind.PROJECT_INDEX_REBUILD to TaskExecutor { f.clock.advanceBy(150) }),
            clock = f.clock,
        )

        worker.runOnce(projectId)

        // 150ms > 100ms：超预算视为一次失败（NON_RETRYABLE）⇒ 终态 FAILED，maxAttempts 兜底不无限重试
        assertEquals(TaskStatus.FAILED, f.app.tasks.findById(item.taskId).status)
        assertNull(f.queue.findByTask(item.taskId), "预算耗尽终态后条目出队")
        f.close()
    }

    @Test
    fun `task within budget completes normally`() {
        val f = taskQueueFixture()
        val projectId = f.newProject()
        val item = f.queue.enqueue(f.newTask(), projectId, TaskKind.PROJECT_INDEX_REBUILD, budget = TaskBudget(100))
        val worker = TaskWorker(
            workerId = "worker-budget",
            queue = f.queue,
            executors = mapOf(TaskKind.PROJECT_INDEX_REBUILD to TaskExecutor { f.clock.advanceBy(50) }),
            clock = f.clock,
        )

        worker.runOnce(projectId)

        assertEquals(TaskStatus.COMPLETED, f.app.tasks.findById(item.taskId).status, "50ms <= 100ms：预算内正常完成")
        assertNull(f.queue.findByTask(item.taskId))
        f.close()
    }

    @Test
    fun `drain on empty queue is bounded and returns empty for both paths`() {
        val f = taskQueueFixture()
        val projectId = f.newProject()
        val worker = TaskWorker(
            workerId = "worker-idle",
            queue = f.queue,
            executors = mapOf(TaskKind.PROJECT_INDEX_REBUILD to TaskExecutor { }),
            concurrency = 2,
        )

        assertTrue(worker.drain(projectId, maxTasks = 8).isEmpty(), "并发路径：空队列有界返回，不忙等")
        assertTrue(worker.drain(projectId, maxTasks = 8).isEmpty(), "重复 drain 同样有界结束")
        f.close()
    }

    @Test
    fun `executor exception is not swallowed and lands FAILED on concurrent path`() {
        val f = taskQueueFixture()
        val projectId = f.newProject()
        val item = f.queue.enqueue(f.newTask(), projectId, TaskKind.PROJECT_INDEX_REBUILD)
        val worker = TaskWorker(
            workerId = "worker-boom",
            queue = f.queue,
            executors = mapOf(
                TaskKind.PROJECT_INDEX_REBUILD to TaskExecutor { throw IllegalStateException("执行器炸了") },
            ),
            concurrency = 2,
        )

        val processed = worker.drain(projectId, maxTasks = 1)

        assertEquals(1, processed.size)
        assertEquals(TaskStatus.FAILED, f.app.tasks.findById(item.taskId).status, "异常不吞：落失败处置")
        assertNull(f.queue.findByTask(item.taskId), "不可重试异常终态出队")
        f.close()
    }
}
