package com.qianyan.mcpserver

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/** MCP 工具描述（协议核心不含小说类型）。 */
data class McpToolDescriptor(
    val name: String,
    val description: String,
    val inputSchema: JsonObject,
)

/** tools/call 的三态结果：成功 / 工具业务失败（isError=true）/ 参数非法（JSON-RPC -32602）。 */
sealed interface McpToolCallResult {
    data class Success(val text: String) : McpToolCallResult
    data class ToolFailure(val text: String) : McpToolCallResult
    data class InvalidParams(val message: String) : McpToolCallResult
}

/**
 * 手写 JSON-RPC 2.0 / MCP 协议核心（单进程 stdio，一行请求 → 一行响应或 null）。
 *
 * 职责仅协议层：initialize / ping / tools/list / tools/call；工具执行经 [callTool] 注入。
 * 通知（notifications 前缀）不响应。错误码：-32700 / -32600 / -32601 / -32602 / -32603 / -32002。
 */
class McpProtocol(
    private val tools: List<McpToolDescriptor>,
    private val callTool: (name: String, arguments: Map<String, String>) -> McpToolCallResult,
) {

    private var initialized: Boolean = false

    fun handleLine(line: String): String? {
        val trimmed = line.trim()
        if (trimmed.isEmpty()) return null
        val element = try {
            Json.parseToJsonElement(trimmed)
        } catch (e: Exception) {
            return errorResponse(JsonNull, PARSE_ERROR, "Parse error")
        }
        if (element is JsonArray) {
            return errorResponse(JsonNull, INVALID_REQUEST, "Batch requests are not supported")
        }
        if (element !is JsonObject) {
            return errorResponse(JsonNull, INVALID_REQUEST, "Invalid Request")
        }
        val id = element["id"]
        val hasId = element.containsKey("id")
        val method = (element["method"] as? JsonPrimitive)?.contentOrNull
        val version = (element["jsonrpc"] as? JsonPrimitive)?.contentOrNull
        if (version != "2.0" || method == null) {
            if (method?.startsWith("notifications/") == true) return null
            return errorResponse(id ?: JsonNull, INVALID_REQUEST, "Invalid Request")
        }
        if (method.startsWith("notifications/")) return null
        // JSON-RPC 通知（请求无 id）：不响应
        if (!hasId) return null
        return try {
            dispatch(id ?: JsonNull, method, element["params"])
        } catch (e: Exception) {
            errorResponse(id ?: JsonNull, INTERNAL_ERROR, e.message ?: "Internal error")
        }
    }

    private fun dispatch(id: JsonElement, method: String, params: JsonElement?): String = when (method) {
        "initialize" -> {
            initialized = true
            successResponse(id, initializeResult(params))
        }

        "ping" -> successResponse(id, buildJsonObject {})

        "tools/list" ->
            if (!initialized) errorResponse(id, NOT_INITIALIZED, "Server not initialized")
            else successResponse(id, toolsListResult())

        "tools/call" ->
            if (!initialized) errorResponse(id, NOT_INITIALIZED, "Server not initialized")
            else toolsCall(id, params)

        else -> errorResponse(id, METHOD_NOT_FOUND, "Method not found: $method")
    }

    private fun initializeResult(params: JsonElement?): JsonObject {
        val requested = ((params as? JsonObject)?.get("protocolVersion") as? JsonPrimitive)?.contentOrNull
        val negotiated = if (requested in SUPPORTED_PROTOCOL_VERSIONS) requested!! else DEFAULT_PROTOCOL_VERSION
        return buildJsonObject {
            put("protocolVersion", negotiated)
            putJsonObject("capabilities") {
                putJsonObject("tools") { put("listChanged", false) }
            }
            putJsonObject("serverInfo") {
                put("name", SERVER_NAME)
                put("version", SERVER_VERSION)
            }
        }
    }

    private fun toolsListResult(): JsonObject = buildJsonObject {
        putJsonArray("tools") {
            tools.forEach { tool ->
                addJsonObject {
                    put("name", tool.name)
                    put("description", tool.description)
                    put("inputSchema", tool.inputSchema)
                }
            }
        }
    }

    private fun toolsCall(id: JsonElement, params: JsonElement?): String {
        val paramsObject = params as? JsonObject
            ?: return errorResponse(id, INVALID_PARAMS, "params 必须是对象")
        val name = (paramsObject["name"] as? JsonPrimitive)?.contentOrNull
            ?: return errorResponse(id, INVALID_PARAMS, "缺少工具名")
        if (tools.none { it.name == name }) {
            return errorResponse(id, INVALID_PARAMS, "未知工具: $name")
        }
        val argumentsElement = paramsObject["arguments"]
        val argumentsObject = when (argumentsElement) {
            null, JsonNull -> JsonObject(emptyMap())
            is JsonObject -> argumentsElement
            else -> return errorResponse(id, INVALID_PARAMS, "arguments 必须是对象")
        }
        val arguments = mutableMapOf<String, String>()
        for ((key, value) in argumentsObject) {
            val primitive = value as? JsonPrimitive
                ?: return errorResponse(id, INVALID_PARAMS, "参数 $key 必须是字符串")
            arguments[key] = primitive.content
        }
        return when (val outcome = callTool(name, arguments)) {
            is McpToolCallResult.Success -> successResponse(id, callResult(outcome.text, isError = false))
            is McpToolCallResult.ToolFailure -> successResponse(id, callResult(outcome.text, isError = true))
            is McpToolCallResult.InvalidParams -> errorResponse(id, INVALID_PARAMS, outcome.message)
        }
    }

    private fun callResult(text: String, isError: Boolean): JsonObject = buildJsonObject {
        putJsonArray("content") {
            addJsonObject {
                put("type", "text")
                put("text", text)
            }
        }
        put("isError", isError)
    }

    private fun successResponse(id: JsonElement, result: JsonObject): String = buildJsonObject {
        put("jsonrpc", "2.0")
        put("id", id)
        put("result", result)
    }.toString()

    private fun errorResponse(id: JsonElement, code: Int, message: String): String = buildJsonObject {
        put("jsonrpc", "2.0")
        put("id", id)
        putJsonObject("error") {
            put("code", code)
            put("message", message)
        }
    }.toString()

    private fun kotlinx.serialization.json.JsonArrayBuilder.addJsonObject(block: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit) {
        add(kotlinx.serialization.json.buildJsonObject(block))
    }

    companion object {
        const val SERVER_NAME: String = "qianyan-mcp"
        const val SERVER_VERSION: String = "0.1.0-poc"
        const val DEFAULT_PROTOCOL_VERSION: String = "2024-11-05"
        val SUPPORTED_PROTOCOL_VERSIONS: Set<String> = setOf("2024-11-05", "2025-03-26", "2025-06-18")

        const val PARSE_ERROR: Int = -32700
        const val INVALID_REQUEST: Int = -32600
        const val METHOD_NOT_FOUND: Int = -32601
        const val INVALID_PARAMS: Int = -32602
        const val INTERNAL_ERROR: Int = -32603
        const val NOT_INITIALIZED: Int = -32002
    }
}