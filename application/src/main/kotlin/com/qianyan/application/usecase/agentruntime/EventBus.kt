package com.qianyan.application.usecase.agentruntime

import com.qianyan.model.ActivityId
import com.qianyan.model.AgentSessionId
import com.qianyan.model.ProjectId
import com.qianyan.model.agent.ToolName
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.datetime.Instant

/**
 * BASE-3 · 应用层事件出口（单进程内存、同步有序、线程安全）。
 *
 * 两条工具路径都经此出口留痕：
 *  - Agent 工具运行时事件 → [RuntimeEventEmission]（订阅方 = [RuntimeEventMapper]）；
 *  - Product Tool 调用生命周期 → [ToolCallStarted] / [ToolCallFinished]（订阅方 = [ToolCallLogEventSubscriber]）。
 *
 * 语义：发布同步派发给全部订阅方；单订阅方异常 runCatching 吞掉并打一行 stderr，不阻断发布方
 * （与 [RuntimeEventMapper.map] 既有先例一致）。实现不引入外部进程 / 消息中间件。
 */
sealed interface EventBusEvent

/** 运行时事件发布（携带作用域锚与幂等键 runId/seq，供 [RuntimeEventMapper] 映射既有 Activity/ToolCallLog）。 */
data class RuntimeEventEmission(
    val sessionId: AgentSessionId,
    val projectId: ProjectId,
    val runId: String,
    val seq: Int,
    val event: RuntimeEvent,
    val at: Instant,
) : EventBusEvent

/** Product Tool 调用开始（callToken 用于把结束事件对回同一行 ToolCallLog）。 */
data class ToolCallStarted(
    val activityId: ActivityId,
    val callToken: String,
    val toolName: ToolName,
    val inputSummary: String?,
) : EventBusEvent

/** Product Tool 调用结束：ok=true → COMPLETED；ok=false → FAILED（error 为失败原因）。 */
data class ToolCallFinished(
    val callToken: String,
    val toolName: ToolName,
    val ok: Boolean,
    val outputSummary: String? = null,
    val error: String? = null,
) : EventBusEvent

fun interface EventBusSubscriber {
    fun onEvent(event: EventBusEvent)
}

class EventBus {

    private val lock = Any()
    private val subscribers = CopyOnWriteArrayList<EventBusSubscriber>()

    fun subscribe(subscriber: EventBusSubscriber): EventBusSubscriber {
        subscribers += subscriber
        return subscriber
    }

    fun unsubscribe(subscriber: EventBusSubscriber) {
        subscribers -= subscriber
    }

    /** 同步派发；全局串行保证「发布顺序 = 投递顺序」。 */
    fun publish(event: EventBusEvent) {
        synchronized(lock) {
            for (subscriber in subscribers) {
                runCatching { subscriber.onEvent(event) }.onFailure {
                    System.err.println("BASE-3: 事件订阅方异常（不阻断）: ${it.message}")
                }
            }
        }
    }
}
