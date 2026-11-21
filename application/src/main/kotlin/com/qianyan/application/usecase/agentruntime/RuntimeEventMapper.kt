package com.qianyan.application.usecase.agentruntime

import com.qianyan.model.ActivityId
import com.qianyan.model.AgentSessionId
import com.qianyan.model.ProjectId
import com.qianyan.model.ToolCallId
import com.qianyan.model.agent.ToolName
import com.qianyan.model.log.Activity
import com.qianyan.model.log.AgentLogStatus
import com.qianyan.model.log.ToolCallLog
import com.qianyan.storage.repository.ActivityRepository
import com.qianyan.storage.repository.ToolCallLogRepository
import kotlinx.datetime.Instant

/**
 * DSH-08 · RuntimeEvent → **既有** Activity / ToolCallLog 映射（零新表、零新事实源）。
 *
 * 幂等：两表均无 eventId 列 → 行主键由 **(runId, seq) 确定性生成**
 * （activity_id / tool_call_id = `agent-{runId}-{seq}`，工具事件加锚后缀），INSERT OR REPLACE
 * → 同键重复映射不产生第二行（在报告说明）。
 * 失败不阻断：单事件映射异常 runCatching + 一行 stderr，任务继续。
 *
 * BASE-3：本类改为 [EventBus] 订阅方——运行时发布 [RuntimeEventEmission]，本类消费并映射；
 * 映射逻辑逐字不变，未收尾 TOOL_CALL 的 pending 表按 (sessionId, runId, toolName) 隔离（并发两任务不串）。
 *
 * 映射表：
 *  - PHASE_START/END、SKILL_SELECTED、MODEL_CALL、CANDIDATE_READY、GATE_WAIT、CANCELLED、FAILED
 *      → Activity（kind = 事件 kind 名；ok→COMPLETED/FAILED、CANCELLED→CANCELLED、null→RUNNING）；
 *  - TOOL_CALL → Activity 锚（kind=TOOL_CALL）+ ToolCallLog（tool_name=事件名、input_summary=detail、RUNNING）；
 *  - TOOL_RESULT → Activity 锚 + ToolCallLog（output_summary=detail+结果量、ok→状态）；
 *  - 终态事件 completed_at = at；进行中为 null。本单元不改任务状态（终态由既有调用方处理）。
 */
class RuntimeEventMapper(
    private val activities: ActivityRepository,
    private val toolCallLogs: ToolCallLogRepository,
) : EventBusSubscriber {

    /** O-118：尚未收尾的 TOOL_CALL（(sessionId, runId, toolName) → ToolCallId），用于把结果回写到同一行。 */
    private val pendingToolCalls: MutableMap<String, ToolCallId> = HashMap()

    /** BASE-3：订阅 [RuntimeEventEmission]，调用形态由直调 map() 改为经事件出口。 */
    override fun onEvent(event: EventBusEvent) {
        if (event is RuntimeEventEmission) {
            map(event.sessionId, event.projectId, event.runId, event.seq, event.event, event.at)
        }
    }

    /** 映射一条事件；异常吞掉并打一行 stderr（不阻断运行）。 */
    @Synchronized
    fun map(sessionId: AgentSessionId, projectId: ProjectId, runId: String, seq: Int, event: RuntimeEvent, at: Instant) {
        runCatching {
            mapEvent(sessionId, projectId, runId, seq, event, at)
        }.onFailure {
            System.err.println("事件映射失败（不阻断）: ${it.message}")
        }
    }

    private fun mapEvent(
        sessionId: AgentSessionId,
        projectId: ProjectId,
        runId: String,
        seq: Int,
        event: RuntimeEvent,
        at: Instant,
    ) {
        val rowKey = "agent-$runId-$seq"
        val status = statusOf(event)
        val errorText = if (event.ok == false) event.detailSummary else null

        if (event.kind == RuntimeEventKind.TOOL_CALL) {
            val anchor = Activity(
                activityId = ActivityId(rowKey),
                sessionId = sessionId,
                projectId = projectId,
                kind = event.kind.name,
                status = status,
                startedAt = at,
                completedAt = completedAtOf(status, at),
                summary = event.detailSummary,
                error = errorText,
            )
            activities.save(anchor)
            toolCallLogs.save(
                ToolCallLog(
                    toolCallId = ToolCallId(rowKey),
                    activityId = anchor.activityId,
                    sessionId = sessionId,
                    projectId = projectId,
                    toolName = ToolName(event.name),
                    status = AgentLogStatus.RUNNING,
                    startedAt = at,
                    inputSummary = event.detailSummary,
                ),
            )
            pendingToolCalls[pendingKey(sessionId, runId, event.name)] = ToolCallId(rowKey)
            return
        }

        if (event.kind == RuntimeEventKind.TOOL_RESULT) {
            // O-118（DSH-10B）：一次工具调用只保留 1 行 ToolCallLog——
            // TOOL_CALL 建行（RUNNING），TOOL_RESULT 回写同一行（COMPLETED/FAILED），不再新建。
            val anchor = Activity(
                activityId = ActivityId(rowKey),
                sessionId = sessionId,
                projectId = projectId,
                kind = event.kind.name,
                status = status,
                startedAt = at,
                completedAt = completedAtOf(status, at),
                summary = event.detailSummary,
                error = errorText,
            )
            activities.save(anchor)
            val pending = pendingToolCalls.remove(pendingKey(sessionId, runId, event.name))
                ?.let { toolCallLogs.get(it) }
                ?.takeIf { it.status == AgentLogStatus.RUNNING }
            if (pending != null) {
                toolCallLogs.save(
                    pending.copy(
                        status = status,
                        completedAt = completedAtOf(status, at),
                        outputSummary = outputSummaryOf(event),
                        error = errorText,
                    ),
                )
            } else {
                // 找不到 TOOL_CALL 行（如映射中途重启）：按失败观察补一行，仍保持「一次结果最多一行」。
                toolCallLogs.save(
                    ToolCallLog(
                        toolCallId = ToolCallId(rowKey),
                        activityId = anchor.activityId,
                        sessionId = sessionId,
                        projectId = projectId,
                        toolName = ToolName(event.name),
                        status = status,
                        startedAt = at,
                        completedAt = completedAtOf(status, at),
                        outputSummary = outputSummaryOf(event),
                        error = errorText,
                    ),
                )
            }
            return
        }

        activities.save(
            Activity(
                activityId = ActivityId(rowKey),
                sessionId = sessionId,
                projectId = projectId,
                kind = event.kind.name,
                status = status,
                startedAt = at,
                completedAt = completedAtOf(status, at),
                summary = event.detailSummary,
                error = errorText,
            ),
        )
    }

    /** 事件 → 日志状态：CANCELLED 事件→CANCELLED；ok→COMPLETED/FAILED；无结果→RUNNING（如 GATE_WAIT）。 */
    private fun statusOf(event: RuntimeEvent): AgentLogStatus = when {
        event.kind == RuntimeEventKind.CANCELLED -> AgentLogStatus.CANCELLED
        event.ok == true -> AgentLogStatus.COMPLETED
        event.ok == false -> AgentLogStatus.FAILED
        else -> AgentLogStatus.RUNNING
    }

    private fun completedAtOf(status: AgentLogStatus, at: Instant): Instant? =
        if (status.isTerminal) at else null

    /** 结果量 + 耗时并入输出摘要（ToolCallLog 无这两列——并入口径在报告说明）。 */
    private fun outputSummaryOf(event: RuntimeEvent): String = buildString {
        append(event.detailSummary)
        event.resultCount?.let { append("（").append(it).append(" 条）") }
        event.durationMillis?.let { append(" · ").append(it).append("ms") }
    }

    private fun pendingKey(sessionId: AgentSessionId, runId: String, toolName: String): String =
        "${sessionId.value}\u0000$runId\u0000$toolName"
}
