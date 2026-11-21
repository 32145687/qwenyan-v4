package com.qianyan.mcpserver

import com.qianyan.application.di.ApplicationContainer
import com.qianyan.application.usecase.tool.ReadOnlyToolBridge
import com.qianyan.application.usecase.tool.ReadOnlyToolCatalog
import com.qianyan.application.usecase.tool.ReadOnlyToolReader
import com.qianyan.application.usecase.tool.ReadOnlyToolScope
import com.qianyan.application.usecase.tool.ReadOnlyToolSpec
import com.qianyan.model.NovelId
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * Qianyan 只读适配边界：四件冻结工具（D-B 2026-11-17）→ MCP tools。
 *
 * 只有本文件允许出现小说领域类型（NovelId / ReadOnlyToolScope / NovelUseCases）。
 * 调用只走 ReadOnlyToolReader.execute(scope.activityId = null)：不建 AgentSession / Activity / ToolCallLog，
 * 不调用 ProductToolService.invoke，不读写 LLM。
 */
class QianyanReadOnlyTools(private val container: ApplicationContainer) {

    val descriptors: List<McpToolDescriptor> = buildDescriptors()

    fun call(name: String, arguments: Map<String, String>): McpToolCallResult {
        if (name !in ReadOnlyToolBridge.READ_ONLY_TOOL_NAMES) {
            return McpToolCallResult.InvalidParams("未知工具: $name")
        }
        val novelIdText = arguments["novelId"]?.takeIf { it.isNotBlank() }
            ?: return McpToolCallResult.InvalidParams("缺少必填参数: novelId")
        val novel = container.novels.getNovel(NovelId(novelIdText))
            ?: return McpToolCallResult.InvalidParams("作品不存在: $novelIdText")

        val scope = ReadOnlyToolScope(
            projectId = novel.projectId,
            novelId = novel.novelId,
            activityId = null,
        )
        val reader = ReadOnlyToolReader(
            novels = container.novels,
            projects = container.projects,
            chapters = container.chapters,
            writer = container.writerUseCases,
            worldRead = container.worldModelRead,
        )
        val result = reader.execute(name, arguments - "novelId", scope)
        return if (result.ok) {
            McpToolCallResult.Success(result.content?.let { "${result.summary}\n$it" } ?: result.summary)
        } else {
            McpToolCallResult.ToolFailure(result.summary)
        }
    }

    private fun buildDescriptors(): List<McpToolDescriptor> {
        val specs = ReadOnlyToolCatalog.specs
            .filter { it.name in ReadOnlyToolBridge.READ_ONLY_TOOL_NAMES }
            .sortedBy { it.name }
        check(specs.size == ReadOnlyToolBridge.READ_ONLY_TOOL_NAMES.size) {
            "四件只读工具定义缺失：期望 ${ReadOnlyToolBridge.READ_ONLY_TOOL_NAMES.size}，实际 ${specs.size}"
        }
        return specs.map { spec ->
            McpToolDescriptor(
                name = spec.name,
                description = spec.description,
                inputSchema = schemaOf(spec),
            )
        }
    }

    private fun schemaOf(spec: ReadOnlyToolSpec): JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject("novelId") {
                put("type", "string")
                put("description", "作品 ID（必填；projectId 由服务端从 novel.projectId 派生）")
            }
            spec.params.forEach { param ->
                putJsonObject(param.name) {
                    put("type", "string")
                    put("description", param.description)
                }
            }
        }
        putJsonArray("required") {
            add(JsonPrimitive("novelId"))
            spec.params.filter { it.required }.forEach { add(JsonPrimitive(it.name)) }
        }
        put("additionalProperties", false)
    }
}