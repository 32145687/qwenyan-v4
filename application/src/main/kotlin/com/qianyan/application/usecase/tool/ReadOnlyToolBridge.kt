package com.qianyan.application.usecase.tool

import com.qianyan.agent.tool.Tool
import com.qianyan.agent.tool.ToolContext
import com.qianyan.agent.tool.ToolRegistry
import com.qianyan.model.agent.ToolName
import com.qianyan.model.tool.ToolDefinition
import com.qianyan.model.tool.ToolParameterSpec
import com.qianyan.model.tool.ToolRequest
import com.qianyan.model.tool.ToolResult
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/**
 * DSH-10 · 四件只读工具 → 既有 Agent 工具链（[ToolRegistry] / [Tool]）的桥。
 *
 * 形态与 [AgentToolBridge] 一致：同名同 definition 包装，执行转调 [ReadOnlyToolReader]。
 * **严格按 allowed 交集注册**：空集 → 空注册表（配合 A-25：不广播 tool 协议）。
 * 权限（ActionPolicy）与留痕（ToolCallLog）由 [ReadOnlyToolReader.execute] 内部完成。
 */
class ReadOnlyToolBridge(
    private val reader: ReadOnlyToolReader,
    private val scope: ReadOnlyToolScope,
) {

    /** 按 allowed ∩ 四件白名单构建注册表（顺序稳定：按名称排序）。 */
    fun registry(allowed: List<String>): ToolRegistry {
        val chosen = READ_ONLY_TOOL_NAMES.intersect(allowed.toSet()).sorted()
        val registry = ToolRegistry()
        chosen.forEach { name -> registry.register(Adapter(name)) }
        return registry
    }

    private inner class Adapter(private val name: String) : Tool {

        override val definition: ToolDefinition = DEFINITIONS.getValue(name)

        override fun execute(request: ToolRequest, context: ToolContext): ToolResult {
            val args = request.arguments.mapValues { (_, value) ->
                (value as? JsonPrimitive)?.contentOrNull ?: value.toString()
            }
            val result = reader.execute(name, args, scope)
            val base = result.content
                ?.let { runCatching { Json.parseToJsonElement(it).jsonObject }.getOrNull() }
                ?: JsonObject(emptyMap())
            val output = buildJsonObject {
                base.forEach { (key, value) -> put(key, value) }
                put("summary", result.summary)
            }
            return ToolResult(
                toolName = ToolName(name),
                success = result.ok,
                output = output,
                error = if (result.ok) null else result.summary,
            )
        }
    }

    companion object {
        /** 四件只读工具名（与 DSH-09 契约一致）。 */
        val READ_ONLY_TOOL_NAMES: Set<String> = setOf(
            "query_worldview",
            "query_foundation",
            "search_prose",
            "assemble_fields",
        )

        private fun param(name: String, description: String, required: Boolean = false) =
            ToolParameterSpec(name = name, description = description, required = required)

        private val DEFINITIONS: Map<String, ToolDefinition> = mapOf(
            "query_worldview" to ToolDefinition(
                toolName = ToolName("query_worldview"),
                description = "检索世界观（人物/规则/伏笔/事件/记忆），返回有界摘要",
                parameters = listOf(param("query", "检索词", required = true)),
            ),
            "query_foundation" to ToolDefinition(
                toolName = ToolName("query_foundation"),
                description = "读取基础设定（题材/梗概/人物卡/大纲）",
                parameters = listOf(param("kind", "人物|设定|大纲，可空")),
            ),
            "search_prose" to ToolDefinition(
                toolName = ToolName("search_prose"),
                description = "在当前作品已写正文中检索片段（最多 20 章）",
                parameters = listOf(
                    param("query", "检索词", required = true),
                    param("limit", "命中上限，默认 5"),
                ),
            ),
            "assemble_fields" to ToolDefinition(
                toolName = ToolName("assemble_fields"),
                description = "按字段拼装上下文（≤2000 字，超限注明已截断）",
                parameters = listOf(param("fields", "逗号分隔字段名", required = true)),
            ),
        )
    }
}
