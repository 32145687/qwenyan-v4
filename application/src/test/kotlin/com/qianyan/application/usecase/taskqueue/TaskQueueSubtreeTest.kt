package com.qianyan.application.usecase.taskqueue

import com.qianyan.application.error.ApplicationError
import com.qianyan.application.error.ApplicationException
import com.qianyan.model.TaskId
import com.qianyan.model.task.TaskStatus
import com.qianyan.model.taskqueue.TaskKind
import com.qianyan.model.workflow.AttemptErrorCategory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * BASE-1 · 子任务树（parentId + 级联取消）。
 *
 * 覆盖：父取消递归级联（QUEUED 立即取消 / CLAIMED 置 cancelRequested / 间接子任务）、
 * 子任务失败不反卡父、enqueue 父任务校验、cancelChildren 只动子树。
 */
class TaskQueueSubtreeTest {

    @Test
    fun `parent cancel cascades queued claimed and indirect children recursively`() {
        val f = taskQueueFixture()
        val projectId = f.newProject()
        val parent = f.queue.enqueue(f.newTask(), projectId, TaskKind.PROJECT_INDEX_REBUILD)
        val childA = f.queue.enqueue(f.newTask(), projectId, TaskKind.PROJECT_INDEX_REBUILD, parentId = parent.taskId)
        val childB = f.queue.enqueue(f.newTask(), projectId, TaskKind.PROJECT_INDEX_REBUILD, parentId = parent.taskId)
        val grandchild = f.queue.enqueue(f.newTask(), projectId, TaskKind.PROJECT_INDEX_REBUILD, parentId = childA.taskId)

        // childB 领取 → CLAIMED（Task PENDING → RUNNING）
        val claimed = f.queue.claim(childB.taskId, "worker-x", projectId)
        assertEquals(com.qianyan.model.taskqueue.TaskQueueItemStatus.CLAIMED, claimed.status)

        val disposition = f.queue.cancel(parent.taskId)
        assertEquals(TaskCancelDisposition.CANCELLED, disposition)

        // QUEUED 子任务：立即取消（Task → CANCELLED + 出队）
        assertNull(f.queue.findByTask(childA.taskId), "QUEUED 子任务应立即取消出队")
        assertEquals(TaskStatus.CANCELLED, f.app.tasks.findById(childA.taskId).status)

        // CLAIMED 子任务：只置 cancelRequested，由 Worker 执行边界收敛（不强制杀执行）
        val stillClaimed = f.queue.findByTask(childB.taskId)
        assertNotNull(stillClaimed)
        assertTrue(stillClaimed.cancelRequested, "CLAIMED 子任务置 cancelRequested，等执行边界收敛")
        assertEquals(TaskStatus.RUNNING, f.app.tasks.findById(childB.taskId).status)

        // 间接子任务：递归级联
        assertNull(f.queue.findByTask(grandchild.taskId), "间接子任务递归级联取消")
        assertEquals(TaskStatus.CANCELLED, f.app.tasks.findById(grandchild.taskId).status)

        // 执行边界收敛 CLAIMED 子任务（复用既有 convergeCancellation）
        f.queue.convergeCancellation(childB.taskId)
        assertEquals(TaskStatus.CANCELLED, f.app.tasks.findById(childB.taskId).status)
        assertNull(f.queue.findByTask(childB.taskId))
        f.close()
    }

    @Test
    fun `child failure does not affect parent task`() {
        val f = taskQueueFixture()
        val projectId = f.newProject()
        val parent = f.queue.enqueue(f.newTask(), projectId, TaskKind.PROJECT_INDEX_REBUILD)
        val child = f.queue.enqueue(
            f.newTask(), projectId, TaskKind.PROJECT_INDEX_REBUILD, parentId = parent.taskId, maxAttempts = 1,
        )

        // 子任务领取后失败到终态（maxAttempts=1 ⇒ 一次 NON_RETRYABLE 失败即 FAILED）
        f.queue.claim(child.taskId, "worker-x", projectId)
        f.queue.fail(child.taskId, "子任务失败", AttemptErrorCategory.NON_RETRYABLE)
        assertEquals(TaskStatus.FAILED, f.app.tasks.findById(child.taskId).status)

        // 父任务不受影响：条目仍在、Task 仍 PENDING，仍可领取并完成
        assertNotNull(f.queue.findByTask(parent.taskId), "子任务失败不影响父任务条目")
        assertEquals(TaskStatus.PENDING, f.app.tasks.findById(parent.taskId).status)
        f.queue.claim(parent.taskId, "worker-y", projectId)
        f.queue.complete(parent.taskId)
        assertEquals(TaskStatus.COMPLETED, f.app.tasks.findById(parent.taskId).status)
        f.close()
    }

    @Test
    fun `enqueue with missing parent fails with entity not found`() {
        val f = taskQueueFixture()
        val projectId = f.newProject()
        val ghost = TaskId("t-no-such-parent")
        val e = assertFailsWith<ApplicationException> {
            f.queue.enqueue(f.newTask(), projectId, TaskKind.PROJECT_INDEX_REBUILD, parentId = ghost)
        }
        assertTrue(e.error is ApplicationError.TaskNotFound, "父 Task 不存在 → 既有 TaskNotFound（错误代数复用），实际 ${e.error}")
        f.close()
    }

    @Test
    fun `enqueue rejects self referencing parent`() {
        val f = taskQueueFixture()
        val projectId = f.newProject()
        val taskId = f.newTask()
        assertFailsWith<IllegalArgumentException> {
            f.queue.enqueue(taskId, projectId, TaskKind.PROJECT_INDEX_REBUILD, parentId = taskId)
        }
        assertNull(f.queue.findByTask(taskId), "自环入队被拒后不产生条目")
        f.close()
    }

    @Test
    fun `cancelChildren cancels only children and keeps parent untouched`() {
        val f = taskQueueFixture()
        val projectId = f.newProject()
        val parent = f.queue.enqueue(f.newTask(), projectId, TaskKind.PROJECT_INDEX_REBUILD)
        val child = f.queue.enqueue(f.newTask(), projectId, TaskKind.PROJECT_INDEX_REBUILD, parentId = parent.taskId)

        val outcomes = f.queue.cancelChildren(parent.taskId)

        assertEquals(1, outcomes.size)
        assertEquals(TaskCancelDisposition.CANCELLED, outcomes[child.taskId])
        assertNull(f.queue.findByTask(child.taskId))
        assertEquals(TaskStatus.CANCELLED, f.app.tasks.findById(child.taskId).status)
        // 父任务自身不动：条目仍在、Task 仍 PENDING
        assertNotNull(f.queue.findByTask(parent.taskId), "cancelChildren 不取消父任务自身")
        assertEquals(TaskStatus.PENDING, f.app.tasks.findById(parent.taskId).status)
        f.close()
    }
}
