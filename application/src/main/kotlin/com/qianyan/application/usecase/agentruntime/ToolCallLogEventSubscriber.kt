package com.qianyan.application.usecase.agentruntime

import com.qianyan.application.usecase.log.ToolCallLogUseCases
import com.qianyan.model.ToolCallId
import java.util.concurrent.ConcurrentHashMap

/**
 * BASE-3 · Product Tool 调用生命周期 → 既有 ToolCallLog 的订阅方。
 *
 * 一次调用恰好一行：ToolCallStarted 建行（RUNNING），ToolCallFinished 回写同一行（COMPLETED/FAILED），
 * 行 id 由 [ToolCallLogUseCases.start] 生成后按 callToken 持有；不同调用（含并发）按 token 隔离。
 */
class ToolCallLogEventSubscriber(
    private val toolCallLogs: ToolCallLogUseCases,
) : EventBusSubscriber {

    private val pending = ConcurrentHashMap<String, ToolCallId>()

    override fun onEvent(event: EventBusEvent) {
        when (event) {
            is ToolCallStarted -> {
                val log = toolCallLogs.start(event.activityId, event.toolName, event.inputSummary)
                pending[event.callToken] = log.toolCallId
            }

            is ToolCallFinished -> {
                val toolCallId = pending.remove(event.callToken) ?: return
                if (event.ok) {
                    toolCallLogs.succeed(toolCallId, event.outputSummary)
                } else {
                    toolCallLogs.fail(toolCallId, event.error ?: "工具执行失败")
                }
            }

            else -> Unit
        }
    }
}
