package com.qianyan.application.usecase.mcpclient

import com.qianyan.agent.tool.Tool
import com.qianyan.agent.tool.ToolContext
import com.qianyan.model.agent.ToolName
import com.qianyan.model.tool.ToolDefinition
import com.qianyan.model.tool.ToolParameterSpec
import com.qianyan.model.tool.ToolRequest
import com.qianyan.model.tool.ToolResult
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/**
 * MCP-CLI · 远端工具 → 既有 [Tool] 接口包装（BASE-MCP-CLI）。
 *
 * 注册机制纠偏：方案文档 agent-base-plan §四 MCP-CLI 行所写「ToolDescriptor 注册式接入」与实际
 * 不符（全仓无 ToolDescriptor 类型）；实际注册机制 = `com.qianyan.agent.tool.ToolRegistry.register(Tool)`。
 * 本单元按实际机制交付。
 *
 * 失败隔离：tools/call 的 isError / 协议错误 / 超时 / 进程死亡一律转 [ToolResult](success=false)
 * 可读错误，不抛异常、不中断主任务（DoD 核心判据）。
 */
class McpRemoteTool(
    private val client: McpStdioClient,
    private val descriptor: McpRemoteToolDescriptor,
    private val callTimeoutMillis: Long = McpStdioClient.DEFAULT_CALL_TIMEOUT_MILLIS,
) : Tool {

    override val definition: ToolDefinition = ToolDefinition(
        toolName = ToolName(descriptor.name),
        description = descriptor.description,
        parameters = parameterSpecs(descriptor.inputSchema),
    )

    override fun execute(request: ToolRequest, context: ToolContext): ToolResult = when (val outcome = client.call(descriptor.name, stringArgs(request))) {
        is McpRemoteCallOutcome.Success -> ToolResult(
            toolName = ToolName(descriptor.name),
            success = true,
            output = kotlinx.serialization.json.buildJsonObject {
                put("summary", outcome.text)
            },
        )

        is McpRemoteCallOutcome.ToolFailure -> ToolResult(
            toolName = ToolName(descriptor.name),
            success = false,
            error = outcome.text,
        )

        is McpRemoteCallOutcome.Failed -> ToolResult(
            toolName = ToolName(descriptor.name),
            success = false,
            error = "MCP 工具调用失败：${outcome.message}",
        )
    }

    /** 远端 arguments 只支持字符串值（与 :mcp-server 侧同一约束）；非字符串值转可读文本。 */
    private fun stringArgs(request: ToolRequest): Map<String, String> =
        request.arguments.entries.associate { (k, v) -> k to v.toString().trim('"') }

    companion object {
        /** inputSchema（JSON Schema）→ 参数声明（properties 键序 + required 集合）。 */
        fun parameterSpecs(inputSchema: JsonObject): List<ToolParameterSpec> = try {
            val properties = inputSchema["properties"] as? JsonObject ?: return emptyList()
            val required = (inputSchema["required"] as? kotlinx.serialization.json.JsonArray)
                ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                ?.toSet() ?: emptySet()
            properties.map { (name, schema) ->
                ToolParameterSpec(
                    name = name,
                    description = ((schema as? JsonObject)?.get("description") as? JsonPrimitive)?.contentOrNull ?: "",
                    required = name in required,
                )
            }
        } catch (_: Exception) {
            emptyList()
        }
    }
}
