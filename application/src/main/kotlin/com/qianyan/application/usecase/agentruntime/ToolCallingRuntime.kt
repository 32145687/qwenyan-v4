package com.qianyan.application.usecase.agentruntime

import com.qianyan.application.usecase.log.ActivityUseCases
import com.qianyan.application.usecase.session.AgentSessionStore
import com.qianyan.model.ActivityId
import com.qianyan.model.AgentSessionId
import com.qianyan.model.NovelId
import com.qianyan.model.ProjectId
import com.qianyan.model.log.AgentLogStatus
import com.qianyan.model.session.AgentSessionStatus
import com.qianyan.application.usecase.tool.ReadOnlyToolScope
import kotlinx.datetime.Clock
import kotlinx.datetime.Instant

/**
 * DSH-10 · 真实工具调用 Runtime（BASE-4 起为**具体类**，不再实现外部运行时契约接口——
 * NovelAgent 直接持有/驱动本类）：Session（既有 AgentSession）→ Activity → 工具循环 → 事件映射。
 *
 * 组合关系（全部复用既有件）：
 *  - [AgentSessionStore]：会话身份与 CREATED/ACTIVE/终态（既有 AgentSession 表）；
 *  - [ActivityUseCases]：每次 dispatch 建一条 Activity 作为 ToolCallLog 锚；
 *  - [ToolLoop]：模型多轮 + 预算 + 取消；
 *  - [EventBus]：运行时事件发布出口（订阅方 = [RuntimeEventMapper] → 既有 Activity / ToolCallLog）；
 *    [mapper] 保留为直连回退（未接事件出口的装配/测试）。
 *
 * 缝隙坍缩（BASE-4）：原 RuntimeSession 间接层折入 [dispatch]（workflowRef 直传），
 * 原 RuntimeHandle 接口折入 [ToolRunHandle] 具体类；编排逻辑逐字保留。
 */
class ToolCallingRuntime(
    private val store: AgentSessionStore,
    private val activities: ActivityUseCases,
    private val projectId: ProjectId,
    private val novelId: NovelId,
    private val loopFactory: (ReadOnlyToolScope) -> ToolLoop,
    private val mapper: RuntimeEventMapper? = null,
    /** BASE-3：非空时全部事件经事件出口发布（容器注入单例 bus）；为空时回退 [mapper] 直连。 */
    private val events: EventBus? = null,
    /**
     * 是否由本 Runtime 收口会话终态。
     *
     * DSH-10B：接入 NovelAgent 时传 false——会话归编排层所有，工具阶段只收口自己的 Activity，
     * 不得提前把 ACTIVE 会话置为 COMPLETED。
     */
    private val finishSession: Boolean = true,
    private val now: () -> Instant = { Instant.fromEpochMilliseconds(Clock.System.now().toEpochMilliseconds()) },
) {

    /**
     * 派发一次工具运行（原 RuntimeSession.dispatch 的直驱形态；workflowRef 语义不变）。
     *
     * @param workflowRef 不透明引用（空串 = 不绑定 Workflow 引用 → 复用编排层当前 ACTIVE 会话）。
     */
    fun dispatch(task: RuntimeTask, workflowRef: String = ""): ToolRunHandle {
        val session = store.openOrCreate(projectId, novelId, workflowRef.ifBlank { null }, now())
        store.activate(session.sessionId, now())
        val activity = activities.start(
            session.sessionId,
            ACTIVITY_KIND,
            task.input.take(ACTIVITY_SUMMARY_MAX),
        )
        val scope = ReadOnlyToolScope(
            projectId = projectId,
            novelId = novelId,
            activityId = activity.activityId,
        )
        return ToolRunHandle(session.sessionId, activity.activityId, loopFactory(scope), task)
    }

    /** 一次运行的事件句柄（原 RuntimeHandle 接口的具体化：拉取事件 + 取消）。 */
    inner class ToolRunHandle(
        private val sessionId: AgentSessionId,
        private val activityId: ActivityId,
        private val loop: ToolLoop,
        private val task: RuntimeTask,
    ) {

        @Volatile
        private var cancelled: Boolean = false

        /** 请求取消；幂等。 */
        fun cancel() {
            if (cancelled) return
            cancelled = true
            if (finishSession) store.finish(sessionId, AgentSessionStatus.CANCELLED, now())
        }

        /** 事件流（同步拉取；取消后以 CANCELLED 结束，之后无事件）。 */
        fun events(): Sequence<RuntimeEvent> = sequence {
            var seq = 0
            var last: RuntimeEvent? = null
            val source = loop.events(
                input = task.input,
                allowedTools = task.allowedTools,
                maxRounds = task.maxRounds,
                budgetMillis = task.budgetMillis,
                isCancelled = { cancelled },
            )
            for (event in source) {
                last = event
                val at = now()
                if (events != null) {
                    events.publish(RuntimeEventEmission(sessionId, projectId, sessionId.value, seq++, event, at))
                } else {
                    mapper?.map(sessionId, projectId, sessionId.value, seq++, event, at)
                }
                yield(event)
            }

            val terminal = when (last?.kind) {
                RuntimeEventKind.FAILED -> AgentSessionStatus.FAILED
                RuntimeEventKind.CANCELLED -> AgentSessionStatus.CANCELLED
                else -> AgentSessionStatus.COMPLETED
            }
            if (finishSession) {
                store.finish(sessionId, terminal, now())
            }
            runCatching {
                when (terminal) {
                    AgentSessionStatus.FAILED -> activities.fail(activityId, last?.detailSummary ?: "工具循环失败")
                    AgentSessionStatus.CANCELLED -> activities.cancel(activityId)
                    else -> activities.complete(activityId, last?.detailSummary)
                }
            }.onFailure {
                System.err.println("工具循环: Activity 收口失败（不阻断）: ${it.message}")
            }
        }
    }

    private companion object {
        const val ACTIVITY_KIND = "AGENT_TOOL_CALL"
        const val ACTIVITY_SUMMARY_MAX = 80
    }
}
