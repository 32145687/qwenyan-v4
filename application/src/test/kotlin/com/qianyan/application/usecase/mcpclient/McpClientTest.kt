package com.qianyan.application.usecase.mcpclient

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.qianyan.agent.tool.ToolContext
import com.qianyan.agent.tool.ToolRegistry
import com.qianyan.application.di.ApplicationContainer
import com.qianyan.model.CharacterId
import com.qianyan.model.character.Character
import com.qianyan.model.tool.ToolRequest
import com.qianyan.provider.ChatMessage
import com.qianyan.provider.ChatRole
import com.qianyan.provider.LLMGateway
import com.qianyan.provider.ProviderRequest
import com.qianyan.provider.ProviderResponse
import com.qianyan.provider.Usage
import com.qianyan.provider.impl.MockLLMGateway
import com.qianyan.storage.db.QianyanDbFactory
import kotlinx.datetime.Clock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * BASE-MCP-CLI · MCP 客户端测试（内存流假件驱动，不依赖 :mcp-server 模块、不启动真实子进程）。
 *
 * 覆盖：协议握手与三态（成功 / isError / -32602）、远端工具包装与注册、白名单正反向
 * （含 FORBIDDEN_PREFIXES）、server 级失败隔离（不可用 / 超时 / 崩溃）、与既有四件只读工具共存。
 */
class McpClientTest {

    // ---------- 假件：内存流 MCP server 响应器 ----------

    /** 内存流 McpProcess：client 写入 → 响应器脚本应答；destroy = 进程死亡（EOF）。 */
    private class FakeMcpProcess(
        private val responder: (line: String) -> String?,
    ) : McpProcess {
        private val inbox = LinkedBlockingQueue<String>()
        private val outbox = LinkedBlockingQueue<String>()
        @Volatile private var destroyed = false

        private val worker = Thread({
            try {
                while (!destroyed) {
                    val line = inbox.poll(2, TimeUnit.SECONDS) ?: continue
                    responder(line)?.let { outbox.put(it) }
                }
            } catch (_: Exception) {
                // 假件线程退出 = 服务端崩溃
            }
        }, "fake-mcp-server").apply { isDaemon = true; start() }

        override fun writeLine(line: String) {
            if (destroyed) throw IllegalStateException("process destroyed")
            inbox.put(line)
        }

        /** 阻塞直至有响应；2s 无响应或进程死亡 → null（= EOF 语义）。 */
        override fun readLine(): String? {
            if (destroyed) return null
            return try {
                outbox.poll(2, TimeUnit.SECONDS)
            } catch (_: InterruptedException) {
                null
            }
        }

        override fun isAlive(): Boolean = !destroyed

        override fun destroy() {
            destroyed = true
            worker.interrupt()
        }
    }

    private class RecordingFactory(private val make: (McpServerSpec) -> McpProcess) : McpProcessFactory {
        val started = mutableListOf<McpServerSpec>()
        val envSeen = mutableListOf<Map<String, String>>()
        override fun start(spec: McpServerSpec, resolvedEnv: Map<String, String>): McpProcess {
            started += spec
            envSeen += resolvedEnv
            return make(spec)
        }
    }

    private fun response(id: JsonElement, body: JsonObject, kind: String = "result"): String = buildJsonObject {
        put("jsonrpc", "2.0")
        put("id", id)
        if (kind == "result") put("result", body) else put("error", body)
    }.toString()

    private fun callBody(text: String, isError: Boolean): JsonObject = buildJsonObject {
        putJsonArray("content") {
            add(buildJsonObject { put("type", "text"); put("text", text) })
        }
        put("isError", isError)
    }

    private fun errorBody(code: Int, message: String): JsonObject = buildJsonObject {
        put("code", code)
        put("message", message)
    }

    /** 极简 MCP server 响应器脚本（与 :mcp-server McpProtocol 同语义）。 */
    private fun scriptedResponder(
        tools: List<Pair<String, String>>,
        callOutcome: (name: String) -> JsonObject?,
    ): (String) -> String? {
        fun respond(line: String): String? {
            val req = runCatching { Json.parseToJsonElement(line).jsonObject }.getOrNull() ?: return null
            val id = req["id"] ?: JsonPrimitive(0)
            return when (req["method"]?.jsonPrimitive?.contentOrNull) {
                "initialize" -> response(id, buildJsonObject {
                    put("protocolVersion", "2024-11-05")
                    putJsonObject("capabilities") { putJsonObject("tools") { put("listChanged", false) } }
                })
                "tools/list" -> response(id, buildJsonObject {
                    putJsonArray("tools") {
                        tools.forEach { (name, desc) ->
                            add(buildJsonObject {
                                put("name", name)
                                put("description", desc)
                                put("inputSchema", buildJsonObject {
                                    put("type", "object")
                                    putJsonObject("properties") {
                                        putJsonObject("query") { put("type", "string"); put("description", "检索词") }
                                    }
                                    putJsonArray("required") { add(JsonPrimitive("query")) }
                                })
                            })
                        }
                    }
                })
                "tools/call" -> {
                    val name = req["params"]?.jsonObject?.get("name")?.jsonPrimitive?.contentOrNull ?: ""
                    val outcome = callOutcome(name)
                    if (outcome == null) {
                        response(id, errorBody(-32602, "未知工具: $name"), "error")
                    } else {
                        response(id, outcome)
                    }
                }
                else -> null
            }
        }
        return ::respond
    }

    private fun newClient(
        responder: (String) -> String?,
        callTimeoutMillis: Long = McpStdioClient.DEFAULT_CALL_TIMEOUT_MILLIS,
    ): McpStdioClient = McpStdioClient(FakeMcpProcess(responder), callTimeoutMillis = callTimeoutMillis)

    // ---------- ① 协议握手 + 发现 + 三态调用 ----------

    @Test
    fun `client completes initialize tools list and three outcome calls`() {
        val responder = scriptedResponder(
            tools = listOf("query_docs" to "查询文档"),
        ) { name ->
            when (name) {
                "query_docs" -> callBody("命中 3 条文档", isError = false)
                "failing_tool" -> callBody("上游超时", isError = true)
                else -> null
            }
        }
        val client = newClient(responder)

        assertTrue(client.initialize(), "initialize 握手应成功")
        val tools = client.listTools()
        assertTrue(tools != null && tools.size == 1, "tools/list 应发现 1 件工具")
        assertEquals("query_docs", tools!![0].name)

        assertEquals(
            "命中 3 条文档",
            (client.call("query_docs", mapOf("query" to "千言")) as McpRemoteCallOutcome.Success).text,
            "成功态：content[0].text",
        )
        val business = client.call("failing_tool", mapOf("query" to "x"))
        assertTrue(
            business is McpRemoteCallOutcome.ToolFailure && business.text == "上游超时",
            "业务失败态：远端 isError=true → ToolFailure",
        )
        val protocolError = client.call("unknown_tool", mapOf())
        assertTrue(
            protocolError is McpRemoteCallOutcome.Failed && "-32602" in protocolError.message,
            "协议错误态：-32602 → Failed（可读原因）",
        )
        client.close()
    }

    // ---------- ② 远端工具包装为既有 Tool 并注册可调用 ----------

    @Test
    fun `remote tool wraps into tool interface and registers in tool registry`() {
        val responder = scriptedResponder(listOf("query_docs" to "查询文档")) {
            callBody("文档内容：……", isError = false)
        }
        val client = newClient(responder)
        client.initialize()
        val descriptor = client.listTools()!!.single()

        val tool = McpRemoteTool(client, descriptor)
        val registry = ToolRegistry().also { it.register(tool) }
        val found = registry.find(com.qianyan.model.agent.ToolName("query_docs")) ?: fail("应可注册可查找")
        assertEquals("查询文档", found.definition.description)
        assertTrue(found.definition.parameters.single().required, "inputSchema.required → 参数必填声明")

        val result = found.execute(
            ToolRequest(tool.definition.toolName, buildJsonObject { put("query", "千言") }),
            ToolContext(),
        )
        assertTrue(result.success, "调用应成功")
        assertEquals("文档内容：……", result.output["summary"]?.jsonPrimitive?.contentOrNull)
        client.close()
    }

    // ---------- ③④ 白名单正反向 ----------

    @Test
    fun `whitelist admits only configured tools and rejects forbidden prefixes`() {
        val spec = McpServerSpec(
            name = "docs",
            command = "fake",
            allowed = listOf("query_docs", "save_stuff"),
        )
        val factory = RecordingFactory {
            FakeMcpProcess(
                scriptedResponder(
                    listOf("query_docs" to "查询文档", "save_stuff" to "写文档", "search_web" to "外网检索"),
                ) { callBody("ok", false) },
            )
        }
        val set1 = McpToolSet(McpClientConfig(listOf(spec)), processFactory = factory)
        val names = set1.tools.map { it.definition.toolName.value }
        assertTrue("query_docs" in names, "白名单内工具可注册")
        assertTrue("save_stuff" !in names, "命中 FORBIDDEN_PREFIXES（save 前缀）必须拒绝")
        assertTrue("search_web" !in names, "白名单外工具不可注册")
        val rejected = McpToolWhitelist.rejected(
            listOf(
                McpRemoteToolDescriptor("query_docs", "", buildJsonObject { }),
                McpRemoteToolDescriptor("save_stuff", "", buildJsonObject { }),
                McpRemoteToolDescriptor("search_web", "", buildJsonObject { }),
            ),
            spec.allowed,
        ).toMap()
        assertEquals("命中禁写前缀", rejected["save_stuff"], "反向拒绝原因可读")
        assertEquals("不在配置白名单", rejected["search_web"])
    }

    // ---------- ⑤ 失败隔离：不可用 / 超时 / 崩溃 ----------

    @Test
    fun `server unavailable contributes nothing and throws nothing`() {
        val factory = RecordingFactory { error("命令不存在") }
        val set1 = McpToolSet(
            McpClientConfig(listOf(McpServerSpec(name = "ghost", command = "no_such_cmd", allowed = listOf("x")))),
            processFactory = factory,
        )
        assertTrue(set1.tools.isEmpty(), "server 不可用 → 空贡献（不抛异常）")
        assertTrue(set1.failures.containsKey("ghost"), "失败原因可读可审计")
    }

    @Test
    fun `call timeout isolates as failure result`() {
        // responder 对 tools/call 不应答（挂起）→ 调用超时 → Failed（不抛、不中断）
        val responder = scriptedResponder(listOf("hang_tool" to "挂起工具")) { name ->
            if (name == "hang_tool") null else callBody("ok", false) // null = 不应答
        }
        val client = newClient(responder, callTimeoutMillis = 300)
        assertTrue(client.initialize())
        assertTrue(client.listTools() != null)
        val outcome = client.call("hang_tool", mapOf("query" to "x"))
        assertTrue(outcome is McpRemoteCallOutcome.Failed, "挂起 → 超时失败（实际 $outcome）")
        client.close()
    }

    @Test
    fun `process crash mid call isolates as failure result`() {
        val fake = FakeMcpProcess(scriptedResponder(listOf("query_docs" to "查询文档")) {
            callBody("ok", false)
        })
        val client = McpStdioClient(fake, callTimeoutMillis = 2_000)
        assertTrue(client.initialize())
        // 模拟崩溃：销毁进程 → 事件流 EOF
        fake.destroy()
        val outcome = client.call("query_docs", mapOf("query" to "x"))
        assertTrue(
            outcome is McpRemoteCallOutcome.Failed,
            "进程崩溃 → 调用链失败（不抛异常；实际 $outcome）",
        )
    }

    // ---------- ⑦ 缺省配置零行为（容器级） ----------

    @Test
    fun `container with default empty mcp config exposes no tools`() {
        val handle = QianyanDbFactory.open(JdbcSqliteDriver.IN_MEMORY)
        val app = ApplicationContainer.fromDriver(handle.driver, MockLLMGateway())
        assertTrue(app.mcpServers.isEmpty, "缺省 = 空配置")
        assertTrue(app.mcpTools.isEmpty(), "空配置 = 不启动任何子进程、零工具注册")
        handle.driver.close()
    }

    // ---------- ⑥ 生态共存：MCP 工具与四件只读工具同 registry ----------

    @Test
    fun `mcp tool coexists with read only tools in one registry and loop`() {
        val handle = QianyanDbFactory.open(JdbcSqliteDriver.IN_MEMORY)
        val app = ApplicationContainer.fromDriver(handle.driver, MockLLMGateway())
        val novelId = app.novels.createOriginal("共存书")
        val projectId = app.novels.getNovel(novelId)!!.projectId
        app.storyState.saveCharacter(
            Character(
                characterId = CharacterId("c-mcp"),
                novelId = novelId,
                name = "沈青梧",
                createdAt = Clock.System.now(),
                updatedAt = Clock.System.now(),
            ),
        )

        val responder = scriptedResponder(listOf("query_docs" to "查询文档")) {
            callBody("外部文档：千言已发布", isError = false)
        }
        val client = newClient(responder)
        client.initialize()
        val descriptor = client.listTools()!!.single()

        val reader = com.qianyan.application.usecase.tool.ReadOnlyToolReader(
            novels = app.novels, projects = app.projects, chapters = app.chapters,
            writer = app.writerUseCases, worldRead = app.worldModelRead,
        )
        val scope = com.qianyan.application.usecase.tool.ReadOnlyToolScope(projectId = projectId, novelId = novelId)
        val registry = com.qianyan.application.usecase.tool.ReadOnlyToolBridge(reader, scope)
            .registry(com.qianyan.application.usecase.tool.ReadOnlyToolBridge.READ_ONLY_TOOL_NAMES.toList())
        registry.register(McpRemoteTool(client, descriptor))
        assertEquals(5, registry.size(), "四件只读工具 + 1 件 MCP 工具共存")

        // ScriptedGateway：先调 MCP 工具，再给答案（allowedTools 同时含只读与 MCP 名 → 交集语义不变）
        val responses = listOf(
            "{\"tool\":\"query_docs\",\"arguments\":{\"query\":\"千言\"}}",
            "{\"answer\":\"完成。\"}",
        )
        var index = 0
        val gateway = object : LLMGateway {
            override fun chat(request: ProviderRequest): ProviderResponse {
                val body = responses[index.coerceAtMost(responses.lastIndex)]
                index += 1
                return ProviderResponse(message = ChatMessage(ChatRole.ASSISTANT, body), usage = Usage(0, 0, 0))
            }
        }
        val events = com.qianyan.application.usecase.agentruntime.ToolLoop(gateway, registry)
            .events("查外部文档并回答", listOf("query_docs", "query_worldview"))
            .toList()

        val toolResult = events.first {
            it.kind == com.qianyan.application.usecase.agentruntime.RuntimeEventKind.TOOL_RESULT
        }
        assertTrue(toolResult.ok == true && toolResult.name == "query_docs", "MCP 工具经循环被真实调用")
        assertEquals(
            "完成。",
            events.first { it.kind == com.qianyan.application.usecase.agentruntime.RuntimeEventKind.CANDIDATE_READY }.detailSummary,
        )
        client.close()
        handle.driver.close()
    }
}
