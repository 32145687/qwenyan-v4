package com.qianyan.application.usecase.dsh

import com.qianyan.application.usecase.log.ActivityUseCases
import com.qianyan.application.usecase.session.DshSessionStore
import com.qianyan.model.ActivityId
import com.qianyan.model.AgentSessionId
import com.qianyan.model.NovelId
import com.qianyan.model.ProjectId
import com.qianyan.model.log.AgentLogStatus
import com.qianyan.model.session.AgentSessionStatus
import com.qianyan.application.usecase.tool.DshToolScope
import kotlinx.datetime.Clock
import kotlinx.datetime.Instant

/**
 * DSH-10 · 真实工具调用 Runtime：Session（既有 AgentSession）→ Activity → 工具循环 → 事件映射。
 *
 * 组合关系（全部复用既有件）：
 *  - [DshSessionStore]：会话身份与 CREATED/ACTIVE/终态（既有 AgentSession 表）；
 *  - [ActivityUseCases]：每次 dispatch 建一条 Activity 作为 ToolCallLog 锚；
 *  - [DshToolLoop]：模型多轮 + 预算 + 取消；
 *  - [RuntimeEventMapper]：事件 → 既有 Activity / ToolCallLog（可空 = 只回事件）。
 *
 * 与 [com.qianyan.application.usecase.session.AgentSessionDshRuntime] 的区别：后者事件源可注入
 * （DSH-05 契约骨架），本类是生产装配的真实执行器。
 */
class DshToolCallingRuntime(
    private val store: DshSessionStore,
    private val activities: ActivityUseCases,
    private val projectId: ProjectId,
    private val novelId: NovelId,
    private val loopFactory: (DshToolScope) -> DshToolLoop,
    private val mapper: RuntimeEventMapper? = null,
    /**
     * 是否由本 Runtime 收口会话终态。
     *
     * DSH-10B：接入 NovelAgent 时传 false——会话归编排层所有，工具阶段只收口自己的 Activity，
     * 不得提前把 ACTIVE 会话置为 COMPLETED。
     */
    private val finishSession: Boolean = true,
    private val now: () -> Instant = { Instant.fromEpochMilliseconds(Clock.System.now().toEpochMilliseconds()) },
) : DshRuntime {

    override fun openSession(workflowRef: String): RuntimeSession = Session(workflowRef)

    private inner class Session(private val ref: String) : RuntimeSession {
        private val workflowRef: String? = ref.ifBlank { null }

        override val sessionId: String = store
            .openOrCreate(projectId, novelId, workflowRef, now())
            .sessionId.value

        override fun dispatch(task: RuntimeTask): RuntimeHandle {
            val session = store.openOrCreate(projectId, novelId, workflowRef, now())
            store.activate(session.sessionId, now())
            val activity = activities.start(
                session.sessionId,
                ACTIVITY_KIND,
                task.input.take(ACTIVITY_SUMMARY_MAX),
            )
            val scope = DshToolScope(
                projectId = projectId,
                novelId = novelId,
                activityId = activity.activityId,
            )
            return Handle(session.sessionId, activity.activityId, loopFactory(scope), task)
        }
    }

    private inner class Handle(
        private val sessionId: AgentSessionId,
        private val activityId: ActivityId,
        private val loop: DshToolLoop,
        private val task: RuntimeTask,
    ) : RuntimeHandle {

        @Volatile
        private var cancelled: Boolean = false

        override fun cancel() {
            if (cancelled) return
            cancelled = true
            if (finishSession) store.finish(sessionId, AgentSessionStatus.CANCELLED, now())
        }

        override fun events(): Sequence<RuntimeEvent> = sequence {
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
                mapper?.map(sessionId, projectId, sessionId.value, seq++, event, now())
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
                    AgentSessionStatus.FAILED -> activities.fail(activityId, last?.detailSummary ?: "DSH 工具循环失败")
                    AgentSessionStatus.CANCELLED -> activities.cancel(activityId)
                    else -> activities.complete(activityId, last?.detailSummary)
                }
            }.onFailure {
                System.err.println("DSH-10: Activity 收口失败（不阻断）: ${it.message}")
            }
        }
    }

    private companion object {
        const val ACTIVITY_KIND = "DSH_TOOL_CALL"
        const val ACTIVITY_SUMMARY_MAX = 80
    }
}
