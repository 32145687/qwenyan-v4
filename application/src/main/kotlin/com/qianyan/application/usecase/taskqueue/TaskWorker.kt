package com.qianyan.application.usecase.taskqueue

import com.qianyan.application.error.ApplicationError
import com.qianyan.application.error.ApplicationException
import com.qianyan.application.error.ErrorMapper
import com.qianyan.model.ProjectId
import com.qianyan.model.taskqueue.TaskBudget
import com.qianyan.model.taskqueue.TaskKind
import com.qianyan.model.taskqueue.TaskQueueItem
import com.qianyan.model.workflow.AttemptErrorCategory
import kotlinx.datetime.Clock
import kotlinx.datetime.Instant
import java.util.Vector
import java.util.concurrent.atomic.AtomicInteger

/**
 * 后台任务执行能力（I13 §19）：按 [TaskKind] 注册的**实际执行者**。
 *
 * 只负责"怎么执行"，不决定 Skill / Context / Workflow / Commit —— 那些仍属于既有
 * NovelAgent / Workflow / UseCase（§19 / §21 / §22）。
 */
fun interface TaskExecutor {
    /** 执行一个已领取的条目（实现方按 [TaskQueueItem.projectId] / kind 调用既有应用能力）。 */
    fun execute(item: TaskQueueItem)
}

/**
 * I13 · 最小 Worker（§19 / §27）：`claim → execute → complete / fail`。
 *
 * 硬边界（§19 / §20 / §24）：
 *  - 只经 [TaskQueueUseCases] 访问队列 / Task 生命周期，**不直接访问数据库**（无 SqlDriver / 无 SQLite）；
 *  - **不是 Workflow**：不实现 INTENT / PLAN / WRITE / REVIEW / COMMIT，只按 [TaskKind] 委派给注入的 [TaskExecutor]；
 *  - 不决定 Skill / Context / Commit，不重写既有 Agent；
 *  - 本地有界并发（BASE-1）：[concurrency] 默认 1 = 单步同步；> 1 用本地固定线程池，
 *    in-flight ≤ concurrency；**不引入分布式锁 / 外部队列**（§26 / §27）。
 */
class TaskWorker(
    /** Worker 标识（§8：最小 workerId，不是 WorkerSession / 状态机）。 */
    val workerId: String,
    private val queue: TaskQueueUseCases,
    /** 执行能力映射（只注册当前真实需要的 kind；缺失 = 不可执行，落 NON_RETRYABLE 失败）。 */
    private val executors: Map<TaskKind, TaskExecutor>,
    /** BASE-1 · 有界并发度（≥1）；默认 1 = 既有单步同步行为（向后兼容，行为逐字不变）。 */
    val concurrency: Int = 1,
    /** BASE-1 · 预算计时来源（可注入固定时钟保证测试确定性）。 */
    private val clock: Clock = Clock.System,
    private val errorMapper: ErrorMapper = ErrorMapper,
) {
    init {
        require(concurrency >= 1) { "concurrency 必须 >= 1（有界并发，禁止 0 / 负值）" }
    }

    /**
     * 领取并执行**一个**任务；无可领取条目返回 null。
     *
     * 执行结果一律落回既有 Task 生命周期：成功 → [TaskQueueUseCases.complete]；
     * 失败 → [TaskQueueUseCases.fail]（分类复用既有 [AttemptErrorCategory]，有限重试）；
     * 执行边界发现"已请求取消" → [TaskQueueUseCases.convergeCancellation]（不强制杀线程）。
     *
     * BASE-1 预算（执行边界检查，不中断执行体）：条目带 [com.qianyan.model.taskqueue.TaskBudget] 时
     * 执行前计时；执行后超预算（elapsed > budgetMillis）视为**一次失败**，按 NON_RETRYABLE 处置
     * ⇒ 终态 FAILED、不无限重试（既有 `fail` 语义：NON_RETRYABLE 不进入重试排程）。
     * 边界优先级：取消 > 预算 > 完成（同一执行边界只落一个结果）。
     */
    fun runOnce(projectId: ProjectId): TaskQueueItem? {
        val item = queue.claimNext(workerId, projectId) ?: return null

        if (queue.isCancellationRequested(item.taskId)) {
            queue.convergeCancellation(item.taskId)
            return item
        }

        val executor = executors[item.kind]
        if (executor == null) {
            queue.fail(item.taskId, "无可用 TaskExecutor: kind=${item.kind}", AttemptErrorCategory.NON_RETRYABLE)
            return item
        }

        val startedAt: Instant = clock.now()
        try {
            executor.execute(item)
            if (queue.isCancellationRequested(item.taskId)) {
                queue.convergeCancellation(item.taskId)
                return item
            }
            if (isOverBudget(item, startedAt)) {
                queue.fail(item.taskId, budgetExhaustedMessage(item), AttemptErrorCategory.NON_RETRYABLE)
                return item
            }
            queue.complete(item.taskId)
        } catch (e: ApplicationException) {
            queue.fail(item.taskId, describe(e.error), classify(e.error))
        } catch (t: Throwable) {
            val mapped = errorMapper.map(t)
            queue.fail(item.taskId, describe(mapped.error), classify(mapped.error))
        }
        return item
    }

    /**
     * 有界执行（§27）：最多处理 [maxTasks] 个可领取任务后返回；无可领取条目即停，不忙等。
     *
     * BASE-1：[concurrency] = 1（默认）走**既有单步同步路径**（行为逐字不变）；
     * > 1 升级为**本地有界并发**（固定线程池，lane 数 = min(concurrency, maxTasks)，
     * in-flight（已领取未完成）≤ concurrency；单进程，无分布式锁 / 外部队列）。
     *
     * @return 本次处理过的条目（并发度 > 1 时顺序不保证；确定性由队列排序保证每个 Task 恰好执行一次）。
     */
    fun drain(projectId: ProjectId, maxTasks: Int = DEFAULT_MAX_TASKS_PER_DRAIN): List<TaskQueueItem> {
        require(maxTasks >= 1) { "maxTasks 必须 >= 1" }
        if (concurrency <= 1) {
            val processed = mutableListOf<TaskQueueItem>()
            while (processed.size < maxTasks) {
                val item = runOnce(projectId) ?: break
                processed += item
            }
            return processed
        }
        return drainBounded(projectId, maxTasks)
    }

    /**
     * BASE-1 有界并发 drain：固定 lane 线程（数量 = min(concurrency, maxTasks)）各自串行 runOnce，
     * 共享原子配额保证总领取量 ≤ maxTasks；in-flight（已领取未完成）≤ lane 数 ≤ concurrency；
     * 队列空即停（不忙等）。lane 级基础设施异常不吞：join 后由调用线程统一抛出。
     */
    private fun drainBounded(projectId: ProjectId, maxTasks: Int): List<TaskQueueItem> {
        val lanes = minOf(concurrency, maxTasks)
        val quota = AtomicInteger(maxTasks)
        val processed = Vector<TaskQueueItem>()
        val failures = Vector<Throwable>()
        val threads = (1..lanes).map { lane ->
            Thread({ runLane(projectId, quota, processed, failures) }, "qianyan-task-worker-$workerId-$lane")
        }
        threads.forEach { it.start() }
        threads.forEach { it.join() }
        failures.firstOrNull()?.let { throw it }
        return processed.toList()
    }

    /** 单 lane 主循环：原子预扣配额 → runOnce；无可领取条目即有界停（配额作废不补）。 */
    private fun runLane(
        projectId: ProjectId,
        quota: AtomicInteger,
        processed: Vector<TaskQueueItem>,
        failures: Vector<Throwable>,
    ) {
        try {
            while (true) {
                val current = quota.get()
                if (current <= 0) return
                if (!quota.compareAndSet(current, current - 1)) continue
                val item = runOnce(projectId) ?: return
                processed.add(item)
            }
        } catch (t: Throwable) {
            failures.add(t)
        }
    }

    /** BASE-1 · 预算边界判定：无预算恒 false；有预算按注入时钟量测 elapsed > budgetMillis。 */
    private fun isOverBudget(item: TaskQueueItem, startedAt: Instant): Boolean {
        val budget = item.budget ?: return false
        val elapsedMillis = clock.now().toEpochMilliseconds() - startedAt.toEpochMilliseconds()
        return elapsedMillis > budget.budgetMillis
    }

    /** 预算耗尽的可读失败文案（Task.error / lastError）。 */
    private fun budgetExhaustedMessage(item: TaskQueueItem): String =
        "预算耗尽: budgetMillis=${item.budget?.budgetMillis}（超预算按一次 NON_RETRYABLE 失败处置）"

    /**
     * 失败分类（**确定性**，复用既有 [AttemptErrorCategory]；不在本阶段新建失败分类体系，§16）。
     *
     * 与既有 WorkflowOrchestrator 的 classify 保持同一策略：Provider 不可用 = 可重试；
     * Provider 缺凭证 = 需人工；其余（含未知）= 不可重试（有界重试上限兜底，禁止无限 retry）。
     */
    private fun classify(error: ApplicationError): AttemptErrorCategory = when (error) {
        is ApplicationError.ProviderTimeout,
        is ApplicationError.ProviderRateLimited,
        is ApplicationError.ProviderUnavailable,
        -> AttemptErrorCategory.RETRYABLE
        // token 超限重试同一请求无意义；需用户缩短内容或换模型。
        is ApplicationError.ProviderTokenLimit -> AttemptErrorCategory.NON_RETRYABLE
        is ApplicationError.ProviderCredentialMissing,
        is ApplicationError.ProviderAuthFailed,
        -> AttemptErrorCategory.NEEDS_HUMAN
        else -> AttemptErrorCategory.NON_RETRYABLE
    }

    /** 把类型化错误渲染为 Task.error / 条目 lastError 的可读文案（分类仍以类型为准）。 */
    private fun describe(error: ApplicationError): String = when (error) {
        is ApplicationError.UnknownStorage ->
            "UnknownStorage: ${error.cause.message ?: error.cause::class.simpleName}"

        else -> error.toString()
    }

    companion object {
        /** 单次 drain 的默认上限（有界，不无限循环）。 */
        const val DEFAULT_MAX_TASKS_PER_DRAIN: Int = 16
    }
}