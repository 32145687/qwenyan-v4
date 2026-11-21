package com.qianyan.application.usecase.agentruntime

import com.qianyan.agent.runtime.AgentResponseParser
import com.qianyan.agent.runtime.AgentStep
import com.qianyan.agent.tool.ToolContext
import com.qianyan.agent.tool.ToolRegistry
import com.qianyan.model.agent.ToolName
import com.qianyan.model.tool.ToolDefinition
import com.qianyan.model.tool.ToolRequest
import com.qianyan.model.tool.ToolResult
import com.qianyan.provider.ChatMessage
import com.qianyan.provider.ChatRole
import com.qianyan.provider.LLMGateway
import com.qianyan.provider.ModelProfile
import com.qianyan.provider.ProviderRequest
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/**
 * DSH-10 · 工具多轮循环（LLM → Tool → 结果回填 → LLM → …）。
 *
 * 与既有 [com.qianyan.agent.runtime.AgentRuntime] 同一 JSON 协议（[AgentResponseParser]），
 * 工具经既有 [ToolExecutor] / `ToolRegistry`（由 ReadOnlyToolBridge 按 allowedTools 交集注册）。
 *
 * 硬预算：
 *  - 轮次 ≤ [MAX_ROUNDS]（默认 6，超出按 6 截断）；
 *  - 单任务工具调用 ≤ [MAX_TOOL_CALLS]（第 7 次请求直接 FAILED，不执行）；
 *  - 单次工具执行 [toolTimeoutMillis]（默认 20s）；
 *  - [budgetMillis] > 0 时按总时长检查，超限 FAILED。
 *
 * 中止：每轮模型调用前、每次工具执行前检查 `isCancelled`；取消后立即以 CANCELLED 结束，不再调用。
 * 降级：工具异常 / 超时 → 事件 `ok=false` + 观察回填，任务继续；只有预算耗尽才终止。
 * DSH-10D 提前收敛（不静默：以 PHASE_END 摘要说明原因，不伪造候选）：
 *  - 空结果短路：某轮所有结果均为 `ok=true` 且 0 条 → 立即结束，不再发起下一轮模型调用；
 *  - 重复调用去重：同一 `(toolName, args)` 本任务内只执行一次，重复请求复用上次观察，
 *    **不产生第二次 TOOL_CALL / TOOL_RESULT**（因此只留一行 ToolCallLog）；
 *  - 连续无进展：相邻两轮结果集（工具 + 参数 + 条数）完全相同 → 提前结束。
 * A-25：allowedTools 与注册工具交集为空 → 系统提示不广播 tool 协议与工具清单。
 * 所有事件摘要 ≤80 字（[RuntimeEvent.summarize]），工具结果本身由 DSH-09R 限额保证有界。
 */
open class ToolLoop(
    private val gateway: LLMGateway,
    private val registry: ToolRegistry,
    private val model: ModelProfile = ModelProfile.MOCK,
    private val toolTimeoutMillis: Long = DEFAULT_TOOL_TIMEOUT_MILLIS,
) {

    /**
     * 执行一次带工具的推理循环（惰性事件流：每次拉取推进实际执行）。
     *
     * BASE-4：`open` 仅为本包外测试提供脚本化事件流注入口（原契约假件的等价覆盖路径）；
     * 生产行为逐字不变。
     *
     * @param allowedTools 本次运行授权的工具名（与注册表再取交集）。
     * @param maxRounds 最大模型轮次（默认 6；上限 6）。
     * @param budgetMillis 总时长预算；≤0 = 不限制。
     * @param isCancelled 每轮开始 / 每次工具执行前的协作式取消检查。
     */
    open fun events(
        input: String,
        allowedTools: List<String>,
        maxRounds: Int = MAX_ROUNDS,
        budgetMillis: Long = 0L,
        isCancelled: () -> Boolean = { false },
    ): Sequence<RuntimeEvent> = sequence {
        val startedAt = System.nanoTime()
        val allowed = allowedTools.toSet()
        val tools = registry.all()
            .map { it.definition }
            .filter { allowed.contains(it.toolName.value) }
            .sortedBy { it.toolName.value }
        val rounds = maxRounds.coerceIn(1, MAX_ROUNDS)
        var executedCalls = 0
        /** DSH-10D：本任务内已执行结果缓存（key = toolName|规范化 args）。 */
        val executed = mutableMapOf<String, ExecutedTool>()
        /** DSH-10D：上一轮的「结果集签名」（工具 + 参数 + 条数）。 */
        var previousRoundSignature: String? = null
        val messages = mutableListOf(
            ChatMessage(ChatRole.SYSTEM, systemPrompt(tools)),
            ChatMessage(ChatRole.USER, input),
        )

        yield(event(RuntimeEventKind.PHASE_START, "tool-loop", "工具循环开始"))

        for (round in 1..rounds) {
            if (isCancelled()) {
                yield(cancelled())
                return@sequence
            }
            if (budgetMillis > 0 && elapsedMillis(startedAt) > budgetMillis) {
                yield(failed("任务超出时间预算（${budgetMillis}ms）"))
                return@sequence
            }

            val modelStart = System.nanoTime()
            val response = try {
                gateway.chat(
                    ProviderRequest(model = model, messages = messages, temperature = 0.0),
                )
            } catch (e: Exception) {
                yield(failed("模型调用失败：${e.message ?: e::class.simpleName}"))
                return@sequence
            }
            yield(
                event(
                    RuntimeEventKind.MODEL_CALL,
                    "model",
                    "第 $round 轮模型调用",
                    durationMillis = elapsedMillis(modelStart),
                ),
            )

            /** DSH-10D：本轮真实产生/复用的工具结果（用于空结果与无进展判定）。 */
            val roundResults = mutableListOf<ExecutedTool>()

            when (val step = AgentResponseParser.parse(response.message.content)) {
                is AgentStep.Final -> {
                    yield(
                        event(
                            RuntimeEventKind.CANDIDATE_READY,
                            "answer",
                            step.answer,
                            ok = true,
                        ),
                    )
                    yield(event(RuntimeEventKind.PHASE_END, "tool-loop", "工具循环结束", ok = true))
                    return@sequence
                }

                is AgentStep.Tool -> {
                    if (isCancelled()) {
                        yield(cancelled())
                        return@sequence
                    }
                    val name = step.request.toolName.value
                    val declared = tools.any { it.toolName.value == name }
                    if (!declared) {
                        val detail = "工具未授权或未声明：$name"
                        yield(
                            event(
                                RuntimeEventKind.TOOL_RESULT,
                                name,
                                detail,
                                durationMillis = 0,
                                ok = false,
                            ),
                        )
                        messages += ChatMessage(ChatRole.ASSISTANT, response.message.content)
                        messages += ChatMessage(ChatRole.USER, observation(name, false, detail))
                    } else if (executedCalls >= MAX_TOOL_CALLS) {
                        yield(failed("工具调用超出预算（单任务最多 $MAX_TOOL_CALLS 次）：$name 未执行"))
                        return@sequence
                    } else {
                        val argsKey = canonicalArgs(step.request)
                        val cacheKey = "$name|$argsKey"
                        val previous = executed[cacheKey]
                        if (previous != null) {
                            // DSH-10D：重复调用只复用上次观察——不发 TOOL_CALL / TOOL_RESULT（不写第二条留痕）。
                            roundResults += previous
                            messages += ChatMessage(ChatRole.ASSISTANT, response.message.content)
                            messages += ChatMessage(
                                ChatRole.USER,
                                observation(name, previous.ok, rendered(previous.result, previous.detail)),
                            )
                        } else {
                            yield(
                                event(
                                    RuntimeEventKind.TOOL_CALL,
                                    name,
                                    argumentsSummary(step.request),
                                ),
                            )
                            executedCalls += 1
                            val toolStart = System.nanoTime()
                            val outcome = runCatching { executeWithTimeout(step.request) }
                            val result = outcome.getOrNull()
                            val ok = result?.success == true
                            val detail = when {
                                outcome.isFailure ->
                                    "工具执行失败：${outcome.exceptionOrNull()?.message ?: "未知异常"}"
                                ok -> summaryOf(result) ?: "工具返回成功"
                                else -> result?.error ?: "工具返回失败"
                            }
                            val done = ExecutedTool(
                                name = name,
                                argsKey = argsKey,
                                ok = ok,
                                count = resultCountOf(result),
                                detail = detail,
                                result = result,
                            )
                            executed[cacheKey] = done
                            roundResults += done
                            yield(
                                event(
                                    RuntimeEventKind.TOOL_RESULT,
                                    name,
                                    detail,
                                    resultCount = done.count,
                                    durationMillis = elapsedMillis(toolStart),
                                    ok = ok,
                                ),
                            )
                            messages += ChatMessage(ChatRole.ASSISTANT, response.message.content)
                            messages += ChatMessage(ChatRole.USER, observation(name, ok, rendered(result, detail)))
                        }
                    }
                }
            }

            // DSH-10D：轮末提前收敛——必须有可读事件说明原因（不伪造候选）。
            if (roundResults.isNotEmpty()) {
                if (roundResults.all { it.ok && it.count == 0 }) {
                    yield(event(RuntimeEventKind.PHASE_END, "tool-loop", EMPTY_RESULT_SUMMARY, ok = true))
                    return@sequence
                }
                val signature = roundResults.joinToString(";") { "${it.name}|${it.argsKey}|${it.count}" }
                if (signature == previousRoundSignature) {
                    yield(event(RuntimeEventKind.PHASE_END, "tool-loop", NO_PROGRESS_SUMMARY, ok = true))
                    return@sequence
                }
                previousRoundSignature = signature
            }
        }

        // 轮次耗尽仍无产出：若工具调用也已耗尽预算，给出预算口径的可读摘要。
        yield(
            if (executedCalls >= MAX_TOOL_CALLS) {
                failed("工具调用超出预算（单任务最多 $MAX_TOOL_CALLS 次），未产出最终答案")
            } else {
                failed("达到最大轮次（$rounds）仍未产出")
            },
        )
    }

    /** 单次工具执行 + 超时保护；超时 / 异常交给调用方转失败观察。 */
    private fun executeWithTimeout(request: ToolRequest): ToolResult {
        val tool = registry.find(request.toolName)
            ?: throw IllegalStateException("工具未注册：${request.toolName.value}")
        if (toolTimeoutMillis <= 0) return tool.execute(request, ToolContext())
        val executor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "tool-call").apply { isDaemon = true }
        }
        try {
            val future = executor.submit<ToolResult> { tool.execute(request, ToolContext()) }
            return future.get(toolTimeoutMillis, TimeUnit.MILLISECONDS)
        } catch (e: TimeoutException) {
            throw IllegalStateException("工具执行超时（${toolTimeoutMillis}ms）", e)
        } finally {
            executor.shutdownNow()
        }
    }

    /** 系统提示：只有真实注册（allowed ∩ 可用）非空时才广播 tool 协议（A-25）。 */
    private fun systemPrompt(tools: List<ToolDefinition>): String = buildString {
        appendLine("你是写作查证助手。请严格按以下 JSON 协议单步作答：")
        if (tools.isNotEmpty()) {
            appendLine("- 需要调用工具时返回 {\"tool\":\"<名称>\",\"arguments\":{...}}")
        }
        appendLine("- 已得到答案时返回 {\"answer\":\"<正文>\"}")
        if (tools.isNotEmpty()) {
            appendLine("可用工具：")
            tools.forEach { tool ->
                val params = tool.parameters.joinToString { it.name + if (it.required) "*" else "" }
                appendLine("  - ${tool.toolName.value}: ${tool.description}（参数: $params）")
            }
        }
    }.trimEnd()

    private fun argumentsSummary(request: ToolRequest): String =
        request.arguments.entries.joinToString(", ") { (key, value) -> "$key=$value" }

    /** DSH-10D：参数规范化（键排序）——同一工具同一参数的不同键序视为同一次调用。 */
    private fun canonicalArgs(request: ToolRequest): String =
        request.arguments.entries.sortedBy { it.key }.joinToString(",") { (key, value) -> "$key=$value" }

    /** DSH-10D：一次已执行（或复用缓存）的工具结果，供去重与轮末收敛判定。 */
    private data class ExecutedTool(
        val name: String,
        val argsKey: String,
        val ok: Boolean,
        val count: Int?,
        val detail: String,
        val result: ToolResult?,
    )

    private fun summaryOf(result: ToolResult?): String? =
        (result?.output?.get("summary") as? JsonPrimitive)?.contentOrNull

    private fun resultCountOf(result: ToolResult?): Int? =
        (result?.output?.get("count") as? JsonPrimitive)?.intOrNull

    /** 渲染给模型的工具观察（有界：输出 JSON 仅保留 ≤4000 字）。 */
    private fun rendered(result: ToolResult?, detail: String): String {
        val payload = buildJsonObject {
            put("success", result?.success == true)
            if (result?.success == true) {
                put("output", result.output)
            } else {
                put("error", detail)
            }
        }.toString()
        return payload.take(MAX_OBSERVATION_CHARS)
    }

    private fun observation(name: String, ok: Boolean, payload: String): String {
        val json = buildJsonObject {
            put("tool", name)
            put("success", ok)
            put("result", payload)
        }.toString()
        return "ToolResult: " + json.take(MAX_OBSERVATION_CHARS)
    }

    private fun event(
        kind: RuntimeEventKind,
        name: String,
        detail: String,
        resultCount: Int? = null,
        durationMillis: Long? = null,
        ok: Boolean? = null,
    ): RuntimeEvent = RuntimeEvent(
        kind = kind,
        name = name,
        detailSummary = RuntimeEvent.summarize(detail),
        resultCount = resultCount,
        durationMillis = durationMillis,
        ok = ok,
    )

    private fun failed(summary: String): RuntimeEvent =
        event(RuntimeEventKind.FAILED, "tool-loop", summary, ok = false)

    private fun cancelled(): RuntimeEvent =
        event(RuntimeEventKind.CANCELLED, "tool-loop", "任务已取消", ok = false)

    private fun elapsedMillis(startNanos: Long): Long = (System.nanoTime() - startNanos) / 1_000_000

    companion object {
        /** 单任务工具调用硬上限。 */
        const val MAX_TOOL_CALLS: Int = 6

        /** 默认最大模型轮次（与工具上限一致）。 */
        const val MAX_ROUNDS: Int = 6

        /** 单次工具执行超时。 */
        const val DEFAULT_TOOL_TIMEOUT_MILLIS: Long = 20_000

        private const val MAX_OBSERVATION_CHARS = 4_000

        /** DSH-10D：某一轮所有结果均为 ok=true 且 0 条 → 提前结束的可读原因。 */
        private const val EMPTY_RESULT_SUMMARY = "查询无结果，提前结束（未产出答案）"

        /** DSH-10D：相邻两轮结果集完全相同 → 提前结束的可读原因。 */
        private const val NO_PROGRESS_SUMMARY = "连续两轮无新信息，提前结束（未产出答案）"
    }
}
