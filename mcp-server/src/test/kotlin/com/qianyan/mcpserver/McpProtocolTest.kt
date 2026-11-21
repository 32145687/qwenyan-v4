package com.qianyan.mcpserver

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** MCP 协议核心：initialize / ping / 错误码 / 未初始化门禁。 */
class McpProtocolTest {

    private fun stub() = McpProtocol(
        tools = emptyList(),
        callTool = { _, _ -> McpToolCallResult.ToolFailure("stub") },
    )

    private val initLine =
        """{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-03-26"}}"""

    @Test
    fun `initialize negotiates supported version and returns server info`() {
        val response = parseResponse(assertNotNull(stub().handleLine(initLine)))
        assertEquals("2.0", response.getValue("jsonrpc").jsonPrimitive.content)
        assertEquals(1, response.getValue("id").jsonPrimitive.content.toInt())
        val result = response.result()
        assertEquals("2025-03-26", result.getValue("protocolVersion").jsonPrimitive.content)
        val toolsCapability = result.getValue("capabilities").jsonObject.getValue("tools").jsonObject
        assertEquals(false, toolsCapability.getValue("listChanged").jsonPrimitive.boolean)
        val serverInfo = result.getValue("serverInfo").jsonObject
        assertEquals("qianyan-mcp", serverInfo.getValue("name").jsonPrimitive.content)
        assertEquals("0.1.0-poc", serverInfo.getValue("version").jsonPrimitive.content)
    }

    @Test
    fun `unsupported protocol version falls back to 2024-11-05`() {
        val line =
            """{"jsonrpc":"2.0","id":7,"method":"initialize","params":{"protocolVersion":"1999-01-01"}}"""
        val response = parseResponse(assertNotNull(stub().handleLine(line)))
        assertEquals("2024-11-05", response.result().getValue("protocolVersion").jsonPrimitive.content)
    }

    @Test
    fun `ping is available without initialize`() {
        val response = parseResponse(
            assertNotNull(stub().handleLine("""{"jsonrpc":"2.0","id":2,"method":"ping"}""")),
        )
        assertEquals(2, response.getValue("id").jsonPrimitive.content.toInt())
        assertTrue(response.result().isEmpty())
    }

    @Test
    fun `tools require initialize`() {
        val response = parseResponse(
            assertNotNull(stub().handleLine("""{"jsonrpc":"2.0","id":3,"method":"tools/list"}""")),
        )
        assertEquals(-32002, response.errorCode())
    }

    @Test
    fun `malformed unknown and batch requests return spec errors without breaking loop`() {
        val protocol = stub()
        assertNotNull(protocol.handleLine(initLine))

        val malformed = parseResponse(assertNotNull(protocol.handleLine("""{"jsonrpc":""")))
        assertEquals(-32700, malformed.errorCode())
        assertEquals(JsonNull, malformed["id"])

        val unknown = parseResponse(
            assertNotNull(protocol.handleLine("""{"jsonrpc":"2.0","id":4,"method":"no/such"}""")),
        )
        assertEquals(-32601, unknown.errorCode())

        val batch = parseResponse(assertNotNull(protocol.handleLine("""[{"jsonrpc":"2.0","id":5,"method":"ping"}]""")))
        assertEquals(-32600, batch.errorCode())

        // 循环状态未被破坏：后续请求仍正常
        val ping = parseResponse(assertNotNull(protocol.handleLine("""{"jsonrpc":"2.0","id":6,"method":"ping"}""")))
        assertEquals(6, ping.getValue("id").jsonPrimitive.content.toInt())
        assertTrue(ping.result().isEmpty())
    }

    @Test
    fun `id is echoed as string number or null and idless requests are notifications`() {
        val protocol = stub()
        assertNotNull(protocol.handleLine(initLine))

        val stringId = parseResponse(
            assertNotNull(protocol.handleLine("""{"jsonrpc":"2.0","id":"abc","method":"ping"}""")),
        )
        assertEquals("abc", stringId.getValue("id").jsonPrimitive.content)

        val numberId = parseResponse(
            assertNotNull(protocol.handleLine("""{"jsonrpc":"2.0","id":42,"method":"ping"}""")),
        )
        assertEquals(42, numberId.getValue("id").jsonPrimitive.content.toInt())

        val nullId = parseResponse(
            assertNotNull(protocol.handleLine("""{"jsonrpc":"2.0","id":null,"method":"ping"}""")),
        )
        assertEquals(JsonNull, nullId["id"])

        // 无 id（通知）→ 不响应
        assertEquals(null, protocol.handleLine("""{"jsonrpc":"2.0","method":"ping"}"""))
    }

    @Test
    fun `unknown tool name maps to invalid params without touching handler state`() {
        val protocol = McpProtocol(
            tools = listOf(McpToolDescriptor("query_worldview", "d", Json.parseToJsonElement("""{"type":"object"}""").jsonObject)),
            callTool = { name, _ ->
                if (name == "query_worldview") McpToolCallResult.Success("ok")
                else McpToolCallResult.InvalidParams("未知工具: $name")
            },
        )
        assertNotNull(protocol.handleLine(initLine))
        val response = parseResponse(
            assertNotNull(
                protocol.handleLine(
                    """{"jsonrpc":"2.0","id":8,"method":"tools/call","params":{"name":"save_chapter","arguments":{"novelId":"n"}}}""",
                ),
            ),
        )
        assertEquals(-32602, response.errorCode())
    }
}