package com.qianyan.application.usecase.mcpclient

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** tools/call 的三态结果（与 :mcp-server McpProtocol.McpToolCallResult 对称）。 */
sealed interface McpRemoteCallOutcome {
    /** 成功：content[0].text。 */
    data class Success(val text: String) : McpRemoteCallOutcome

    /** 工具业务失败：远端返回 isError=true。 */
    data class ToolFailure(val text: String) : McpRemoteCallOutcome

    /** 调用链失败：协议错误 / 超时 / 进程死亡（可读原因；调用方按工具级失败处理）。 */
    data class Failed(val message: String) : McpRemoteCallOutcome
}

/** 远端工具描述（tools/list 的 tools[] 条目）。 */
data class McpRemoteToolDescriptor(
    val name: String,
    val description: String,
    val inputSchema: JsonObject,
)

/**
 * MCP-CLI · stdio 子进程客户端（一行 JSON-RPC 请求 → 一行响应；协议语义与 :mcp-server
 * McpProtocol 对称：initialize / tools/list / tools/call；错误码同表）。
 *
 * 有界生命周期：握手 / 发现 / 调用均带超时上限；读响应由后台线程泵入队列，
 * [poll] 超时即按失败处置，不无限等待。协议失败 / 超时 / 进程死亡一律转可读失败结果，
 * 不向调用方抛异常（失败隔离，主任务继续）。
 */
class McpStdioClient(
    private val process: McpProcess,
    private val handshakeTimeoutMillis: Long = DEFAULT_HANDSHAKE_TIMEOUT_MILLIS,
    private val callTimeoutMillis: Long = DEFAULT_CALL_TIMEOUT_MILLIS,
) {

    private val running = AtomicBoolean(true)
    private val responses = LinkedBlockingQueue<String>()
    private var nextId = 1
    private var initialized = false

    private val readerThread = Thread({
        try {
            while (running.get()) {
                val line = process.readLine() ?: break
                responses.put(line)
            }
        } catch (_: Exception) {
            // 流读失败：视为 EOF，等待中的调用按超时/失败处置
        } finally {
            running.set(false)
        }
    }, "mcp-client-reader").apply { isDaemon = true; start() }

    /**
     * initialize 握手（发送 clientInfo + protocolVersion，校验响应无 error）。
     * 成功 = true；协议错误 / 超时 / 进程死亡 = false。
     */
    @Synchronized
    fun initialize(): Boolean {
        if (initialized) return true
        val response = request("initialize", buildJsonObject {
            put("protocolVersion", PROTOCOL_VERSION)
            putJsonObject("capabilities") { putJsonObject("tools") { put("listChanged", false) } }
            putJsonObject("clientInfo") { put("name", CLIENT_NAME); put("version", CLIENT_VERSION) }
        }, handshakeTimeoutMillis) ?: return false
        initialized = response["error"] == null
        return initialized
    }

    /** tools/list 发现远端工具；失败（未握手 / 协议错误 / 超时 / 进程死亡）返回 null。 */
    @Synchronized
    fun listTools(): List<McpRemoteToolDescriptor>? {
        if (!initialized) return null
        val response = request("tools/list", buildJsonObject { }, handshakeTimeoutMillis) ?: return null
        val result = response["result"] as? JsonObject ?: return null
        val tools = result["tools"] as? kotlinx.serialization.json.JsonArray ?: return null
        return tools.mapNotNull { element ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            val name = (obj["name"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
            McpRemoteToolDescriptor(
                name = name,
                description = (obj["description"] as? JsonPrimitive)?.contentOrNull ?: "",
                inputSchema = obj["inputSchema"] as? JsonObject ?: JsonObject(emptyMap()),
            )
        }
    }

    /** tools/call 调用；三态结果，永不抛异常。 */
    @Synchronized
    fun call(name: String, arguments: Map<String, String>): McpRemoteCallOutcome {
        if (!initialized) return McpRemoteCallOutcome.Failed("MCP server 未完成 initialize 握手")
        val argumentsJson = buildJsonObject { arguments.forEach { (k, v) -> put(k, v) } }
        val response = try {
            request(
                "tools/call",
                buildJsonObject {
                    put("name", name)
                    put("arguments", argumentsJson)
                },
                callTimeoutMillis,
            )
        } catch (e: Exception) {
            return McpRemoteCallOutcome.Failed("MCP 进程写失败（进程可能已崩溃）: ${e.message ?: e::class.simpleName}")
        } ?: return McpRemoteCallOutcome.Failed("MCP 调用超时（${callTimeoutMillis}ms）或进程已退出: $name")

        val error = response["error"] as? JsonObject
        if (error != null) {
            val code = (error["code"] as? JsonPrimitive)?.contentOrNull ?: error["code"].toString()
            val message = (error["message"] as? JsonPrimitive)?.contentOrNull ?: "未知协议错误"
            return McpRemoteCallOutcome.Failed("MCP 协议错误 [$code]: $message")
        }
        val result = response["result"] as? JsonObject
            ?: return McpRemoteCallOutcome.Failed("MCP 响应缺少 result: $name")
        val isError = (result["isError"] as? JsonPrimitive)?.contentOrNull == "true"
        val text = (result["content"] as? kotlinx.serialization.json.JsonArray)
            ?.firstOrNull()
            ?.let { (it as? JsonObject)?.get("text") as? JsonPrimitive }
            ?.contentOrNull
            ?: ""
        return if (isError) McpRemoteCallOutcome.ToolFailure(text) else McpRemoteCallOutcome.Success(text)
    }

    /** 销毁子进程并停泵（幂等）。 */
    fun close() {
        if (running.getAndSet(false)) {
            runCatching { process.destroy() }
        }
    }

    /** 发送请求并拉取同 id 响应；超时 / EOF / 协议坏行返回 null。 */
    private fun request(method: String, params: JsonObject, timeoutMillis: Long): JsonObject? {
        if (!running.get()) return null
        val id = sendRequest(method, params)
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis)
        try {
            while (true) {
                val remaining = deadline - System.nanoTime()
                if (remaining <= 0) return null
                val line = responses.poll(remaining, TimeUnit.NANOSECONDS) ?: return null
                val element = runCatching { Json.parseToJsonElement(line) }.getOrNull() as? JsonObject
                    ?: continue // 非对象行（日志噪声）：跳过继续等
                val responseId = element["id"]
                if (responseId != null && responseId.toString() == JsonPrimitive(id).toString()) {
                    return element
                }
                // id 不匹配（噪声/通知）：丢弃继续等
            }
        } catch (_: InterruptedException) {
            return null
        }
    }

    private fun sendRequest(method: String, params: JsonObject): Int {
        val id = nextId++
        process.writeLine(
            kotlinx.serialization.json.buildJsonObject {
                put("jsonrpc", "2.0")
                put("id", id)
                put("method", method)
                put("params", params)
            }.toString(),
        )
        return id
    }

    companion object {
        const val DEFAULT_HANDSHAKE_TIMEOUT_MILLIS: Long = 10_000L
        const val DEFAULT_CALL_TIMEOUT_MILLIS: Long = 30_000L
        const val CLIENT_NAME: String = "qianyan-mcp-client"
        const val CLIENT_VERSION: String = "0.1.0"
        const val PROTOCOL_VERSION: String = "2024-11-05"
    }
}
