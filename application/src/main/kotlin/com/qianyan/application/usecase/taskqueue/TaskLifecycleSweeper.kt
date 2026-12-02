package com.qianyan.application.usecase.taskqueue

import com.qianyan.application.usecase.task.TaskManagerUseCases
import com.qianyan.model.task.TaskStatus
import com.qianyan.storage.repository.TaskQueueRepository
import com.qianyan.storage.repository.TaskRepository
import kotlinx.datetime.Clock
import kotlinx.datetime.Instant

/**
 * M-6 · T-TASK-LIFECYCLE2 · 启动清扫器（方案 b「终态复位统一」）：回收**进程崩溃遗留**的内联任务孤儿。
 *
 * 真机普查实锤（M-1 二次执行 + M-6 首发诊断）：内联 WRITING/KU 任务从不入队（TaskQueueItem 0 行），
 * BASE-2 lease 恢复只扫队列条目 → 崩溃遗留的 PENDING/RUNNING 孤儿（存量 72+11+2）无任何恢复路径。
 *
 * 边界（安全关键，M-6 首发报告定案 + 续做单 §1.④）：
 *  - 只碰**无 TaskQueueItem 条目**的非终态 Task——有队列条目者（QUEUED/CLAIMED 均算存在）归
 *    BASE-2 lease 恢复射程，本类不触碰（互不覆盖：TaskLifecycleSweeperTest ⑤ 双顺序断言）；
 *  - 收敛语义：RUNNING → fail（一步）；PENDING → start → fail（两步——既有状态机禁止
 *    PENDING→FAILED，两步均为合法转换，**不造新状态、零加列**）；error 统一写回收原因；
 *  - 启动时刻阈值：只收 created_at <= [sweepOnStartup] 时刻的任务——清扫跑完后用户新建的
 *    任务永不误杀（LaunchedEffect 启动时序之外的第二道防线）；
 *  - 幂等：清扫后任务为终态，重复调用 = 0 命中；
 *  - PAUSED 不在查询射程（用户主动暂停的活跃任务，不归崩溃恢复管）。
 *
 * 无状态（判定事实全在 Task / TaskQueueItem 表），进程内单实例 @Synchronized（与
 * TaskQueueUseCases.recoverExpiredLeases / PostCommitFinalizer 同一并发纪律）。
 */
class TaskLifecycleSweeper(
    private val taskRepository: TaskRepository,
    private val queueRepository: TaskQueueRepository,
    private val taskManager: TaskManagerUseCases,
    /** 可注入固定时钟保证测试确定性（照 TaskQueueUseCases 先例）。 */
    private val clock: Clock = Clock.System,
) {
    /** 回收原因（Task.error 可读文案；复用既有 FAILED 终态，不造新状态）。 */
    private val sweepReason = "启动清扫：进程崩溃遗留任务回收（M-6）"

    /**
     * 启动清扫：无队列条目的 PENDING/RUNNING Task → FAILED（error = 回收原因）。
     * 返回清扫条数；单条失败（状态机拒绝等）跳过不中断、不计入（保守不误杀）。幂等：重复调用 = 0。
     */
    @Synchronized
    fun sweepOnStartup(now: Instant = clock.now()): Int {
        val threshold = Instant.fromEpochMilliseconds(now.toEpochMilliseconds())
        var swept = 0
        taskRepository.findNonTerminalTasks(threshold).forEach { task ->
            // 边界排除：有队列条目者归 BASE-2 lease 恢复（QUEUED / CLAIMED 均算存在）
            if (queueRepository.getByTask(task.taskId) != null) return@forEach
            val converged = runCatching {
                // PENDING → start → fail（状态机禁止 PENDING→FAILED；两步均既有合法转换）
                if (task.status == TaskStatus.PENDING) taskManager.start(task.taskId)
                taskManager.fail(task.taskId, sweepReason)
            }
            if (converged.isSuccess) swept++
        }
        return swept
    }
}
