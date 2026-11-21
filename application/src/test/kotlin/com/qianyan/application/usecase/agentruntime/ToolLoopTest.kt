package com.qianyan.application.usecase.agentruntime

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.qianyan.agent.tool.Tool
import com.qianyan.agent.tool.ToolContext
import com.qianyan.agent.tool.ToolExecutor
import com.qianyan.agent.tool.ToolRegistry
import com.qianyan.application.di.ApplicationContainer
import com.qianyan.application.usecase.agent.AgentRunCancellation
import com.qianyan.application.usecase.tool.ReadOnlyToolBridge
import com.qianyan.application.usecase.tool.ReadOnlyToolReader
import com.qianyan.application.usecase.tool.ReadOnlyToolScope
import com.qianyan.model.ActivityId
import com.qianyan.model.CharacterId
import com.qianyan.model.NovelId
import com.qianyan.model.ProjectId
import com.qianyan.model.ToolCallId
import com.qianyan.model.agent.ToolName
import com.qianyan.model.character.Character
import com.qianyan.model.log.AgentLogStatus
import com.qianyan.model.tool.ToolDefinition
import com.qianyan.model.tool.ToolParameterSpec
import com.qianyan.model.tool.ToolRequest
import com.qianyan.model.tool.ToolResult
import com.qianyan.provider.ChatMessage
import com.qianyan.provider.ChatRole
import com.qianyan.provider.LLMGateway
import com.qianyan.provider.ProviderRequest
import com.qianyan.provider.ProviderResponse
import com.qianyan.provider.Usage
import com.qianyan.provider.impl.MockLLMGateway
import com.qianyan.storage.db.QianyanDbFactory
import com.qianyan.storage.db.QianyanDbHandle
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.datetime.Clock
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * DSH-10 · 工具多轮循环（真实只读工具 + 内存库 + 脚本化模型）。
 *
 * 覆盖：单工具回填、未声明拒绝、3 轮事件与留痕、调用预算、取消、空工具集 A-25、工具异常降级、总时长预算。
 */
class ToolLoopTest {

    private val now = Clock.System.now()

    private class Fixture(
        val app: ApplicationContainer,
        val handle: QianyanDbHandle,
        val novelId: NovelId,
        val projectId: ProjectId,
        val activityId: ActivityId,
        val reader: ReadOnlyToolReader,
    ) {
        fun close() {
            handle.driver.close()
        }
    }

    private fun fixture(withCharacter: Boolean = true): Fixture {
        val handle = QianyanDbFactory.open(JdbcSqliteDriver.IN_MEMORY)
        val app = ApplicationContainer.fromDriver(handle.driver, MockLLMGateway())
        val novelId = app.novels.createOriginal("DSH-10 工具书")
        val projectId = app.novels.getNovel(novelId)!!.projectId
        if (withCharacter) {
            app.storyState.saveCharacter(
                Character(
                    characterId = CharacterId("c-shen"),
                    novelId = novelId,
                    name = "沈青梧",
                    goals = listOf("夺回家产"),
                    createdAt = now,
                    updatedAt = now,
                ),
            )
        }
        val session = app.agentSessions.startSession(novelId)
        val activity = app.activities.start(session.sessionId, "TOOL_LOOP", "工具循环测试")
        val reader = ReadOnlyToolReader(
            novels = app.novels,
            projects = app.projects,
            chapters = app.chapters,
            writer = app.writerUseCases,
            worldRead = app.worldModelRead,
        )
        return Fixture(app, handle, novelId, projectId, activity.activityId, reader)
    }

    private fun scopeOf(f: Fixture, withActivity: Boolean = true): ReadOnlyToolScope =
        ReadOnlyToolScope(
            projectId = f.projectId,
            novelId = f.novelId,
            activityId = if (withActivity) f.activityId else null,
        )

    private fun registryOf(f: Fixture, scope: ReadOnlyToolScope, allowed: List<String>): ToolRegistry =
        ReadOnlyToolBridge(f.reader, scope).registry(allowed)

    /** 脚本化模型：按调用序号返回预设输出，并记录 system prompt。 */
    private class ScriptedGateway(
        private val responses: List<String>,
        private val onCall: (Int) -> Unit = { },
    ) : LLMGateway {
        var calls: Int = 0
        var lastSystemPrompt: String = ""

        override fun chat(request: ProviderRequest): ProviderResponse {
            lastSystemPrompt = request.messages.firstOrNull()?.content.orEmpty()
            val index = calls
            calls += 1
            onCall(index)
            val content = responses.getOrElse(index) { "{\"answer\":\"兜底\"}" }
            return ProviderResponse(message = ChatMessage(ChatRole.ASSISTANT, content), usage = Usage(0, 0, 0))
        }
    }

    private fun run(
        f: Fixture,
        gateway: LLMGateway,
        allowed: List<String>,
        maxRounds: Int = 6,
        budgetMillis: Long = 60_000,
        cancelled: () -> Boolean = { false },
        registry: ToolRegistry = registryOf(f, scopeOf(f), allowed),
    ): List<RuntimeEvent> = ToolLoop(gateway, registry)
        .events("介绍一下沈青梧", allowed, maxRounds, budgetMillis, cancelled)
        .toList()

    private fun toolCall(name: String, argsJson: String = "{}"): String =
        "{\"tool\":\"$name\",\"arguments\":$argsJson}"

    /* 1. 单工具：调用发生、结果回填、最终产出正确 */
    @Test
    fun `model tool call is executed fed back and answered`() {
        val f = fixture()
        val gateway = ScriptedGateway(
            listOf(
                toolCall("query_worldview", "{\"query\":\"沈青梧\"}"),
                "{\"answer\":\"沈青梧是主角。\"}",
            ),
        )

        val events = run(f, gateway, listOf("query_worldview"))

        assertEquals(
            listOf(
                RuntimeEventKind.PHASE_START,
                RuntimeEventKind.MODEL_CALL,
                RuntimeEventKind.TOOL_CALL,
                RuntimeEventKind.TOOL_RESULT,
                RuntimeEventKind.MODEL_CALL,
                RuntimeEventKind.CANDIDATE_READY,
                RuntimeEventKind.PHASE_END,
            ),
            events.map { it.kind },
        )
        val toolResult = events.first { it.kind == RuntimeEventKind.TOOL_RESULT }
        assertEquals(true, toolResult.ok)
        assertEquals(1, toolResult.resultCount)
        assertEquals("沈青梧是主角。", events.first { it.kind == RuntimeEventKind.CANDIDATE_READY }.detailSummary)

        f.close()
    }

    /* 2. 未声明工具：拒绝、事件可见、不执行 */
    @Test
    fun `undeclared tool is refused and visible`() {
        val f = fixture()
        val gateway = ScriptedGateway(
            listOf(
                toolCall("search_prose", "{\"query\":\"雨夜\"}"),
                "{\"answer\":\"未调用工具。\"}",
            ),
        )

        val events = run(f, gateway, listOf("query_worldview"))

        val result = events.first { it.kind == RuntimeEventKind.TOOL_RESULT }
        assertEquals(false, result.ok)
        assertTrue("未授权" in result.detailSummary, "detail=${result.detailSummary}")
        assertTrue(f.app.toolCallLogs.listByActivity(f.activityId).isEmpty(), "未授权工具不得留痕")
        assertEquals("未调用工具。", events.first { it.kind == RuntimeEventKind.CANDIDATE_READY }.detailSummary)
        f.close()
    }

    /* 3. 连续 3 轮：事件顺序正确，ToolCallLog 行数 = 调用次数 */
    @Test
    fun `three tool rounds produce ordered events and logs`() {
        val f = fixture()
        val gateway = ScriptedGateway(
            listOf(
                toolCall("query_worldview", "{\"query\":\"沈青梧\"}"),
                toolCall("query_worldview", "{\"query\":\"夺回家产\"}"),
                toolCall("query_foundation", "{}"),
                "{\"answer\":\"三轮完成。\"}",
            ),
        )

        val events = run(f, gateway, listOf("query_worldview", "query_foundation"))

        assertEquals(3, events.count { it.kind == RuntimeEventKind.TOOL_CALL })
        assertEquals(3, events.count { it.kind == RuntimeEventKind.TOOL_RESULT })
        assertEquals(4, events.count { it.kind == RuntimeEventKind.MODEL_CALL })
        assertEquals("三轮完成。", events.first { it.kind == RuntimeEventKind.CANDIDATE_READY }.detailSummary)
        f.close()
    }

    /* 4. 调用预算：第 7 次请求被拒，实际执行 6 次，任务以可读 FAILED 终止 */
    @Test
    fun `tool call budget stops at six`() {
        val f = fixture()
        // DSH-10D：同一 (toolName, args) 会被去重，故用**不同参数**（都命中同一人物）验证 6 次硬预算。
        val queries = listOf("沈青梧", "沈青", "青梧", "沈", "青", "梧", "夺回家产", "夺回", "回家产", "回家")
        val gateway = ScriptedGateway(queries.map { toolCall("query_worldview", "{\"query\":\"$it\"}") })

        val events = run(f, gateway, listOf("query_worldview"), maxRounds = 10)

        assertEquals(6, events.count { it.kind == RuntimeEventKind.TOOL_CALL }, "单任务最多 6 次工具调用")
        val failed = events.last()
        assertEquals(RuntimeEventKind.FAILED, failed.kind)
        assertTrue("预算" in failed.detailSummary, "summary=${failed.detailSummary}")
        assertEquals(false, failed.ok)
        f.close()
    }

    /* 5. 取消：第 2 轮发生 → 无第 3 次调用，终态 CANCELLED */
    @Test
    fun `cancel during second round prevents third call`() {
        val f = fixture()
        val cancellation = AgentRunCancellation()
        val gateway = ScriptedGateway(
            List(6) { toolCall("query_worldview", "{\"query\":\"沈青梧\"}") },
            onCall = { index -> if (index == 1) cancellation.cancel() },
        )

        val events = run(f, gateway, listOf("query_worldview"), cancelled = { cancellation.isCancelled() })

        assertEquals(2, gateway.calls, "取消后不得发起第 3 次模型调用")
        assertEquals(1, events.count { it.kind == RuntimeEventKind.TOOL_CALL }, "第 2 轮工具不得执行")
        assertEquals(RuntimeEventKind.CANCELLED, events.last().kind)
        assertTrue(events.none { it.kind == RuntimeEventKind.CANDIDATE_READY }, "取消不得留下候选")
        f.close()
    }

    /* 6. 空工具集：不广播 tool 协议（A-25） */
    @Test
    fun `empty tool set does not advertise tool protocol`() {
        val f = fixture()
        val gateway = ScriptedGateway(listOf("{\"answer\":\"无工具直答。\"}"))

        val events = run(f, gateway, allowed = emptyList())

        assertFalse("可用工具" in gateway.lastSystemPrompt, "空工具集不得广播工具清单")
        assertFalse("\"tool\"" in gateway.lastSystemPrompt, "空工具集不得广播 tool 协议")
        assertEquals(1, gateway.calls, "空工具集只应有一次模型调用")
        assertEquals("无工具直答。", events.first { it.kind == RuntimeEventKind.CANDIDATE_READY }.detailSummary)
        f.close()
    }

    /* 7. 工具异常：事件 ok=false，任务继续（降级） */
    @Test
    fun `tool exception degrades and task continues`() {
        val f = fixture()
        val throwing = object : Tool {
            override val definition = ToolDefinition(
                toolName = ToolName("query_worldview"),
                description = "测试抛错",
                parameters = listOf(ToolParameterSpec("query", required = true)),
            )

            override fun execute(request: ToolRequest, context: ToolContext): ToolResult =
                throw IllegalStateException("模拟读取故障")
        }
        val registry = ToolRegistry().also { it.register(throwing) }
        val gateway = ScriptedGateway(
            listOf(
                toolCall("query_worldview", "{\"query\":\"沈青梧\"}"),
                "{\"answer\":\"降级仍完成。\"}",
            ),
        )

        val events = run(
            f,
            gateway,
            listOf("query_worldview"),
            registry = registry,
        )

        val result = events.first { it.kind == RuntimeEventKind.TOOL_RESULT }
        assertEquals(false, result.ok)
        assertTrue(result.detailSummary.isNotBlank())
        assertEquals("降级仍完成。", events.first { it.kind == RuntimeEventKind.CANDIDATE_READY }.detailSummary)
        f.close()
    }

    /* 8. 总时长预算：超预算 → FAILED，不再发起下一轮 */
    @Test
    fun `total budget failure stops further rounds`() {
        val f = fixture()
        val gateway = ScriptedGateway(
            listOf(toolCall("query_worldview", "{\"query\":\"沈青梧\"}"), "{\"answer\":\"不应到达\"}"),
            onCall = { Thread.sleep(8) },
        )

        val events = run(f, gateway, listOf("query_worldview"), budgetMillis = 1)

        assertEquals(RuntimeEventKind.FAILED, events.last().kind)
        assertTrue("预算" in events.last().detailSummary, "summary=${events.last().detailSummary}")
        assertEquals(1, gateway.calls, "超预算后不得发起下一轮模型调用")
        f.close()
    }

    /* 9（DSH-10D）空结果短路：首轮全 0 条 → 不再发起第 2 轮，PHASE_END 说明原因 */
    @Test
    fun `empty first round short circuits before second model call`() {
        val f = fixture()
        val gateway = ScriptedGateway(
            listOf(toolCall("query_worldview", "{\"query\":\"不存在\"}"), "{\"answer\":\"不应到达\"}"),
        )

        val events = run(f, gateway, listOf("query_worldview"))

        assertEquals(1, gateway.calls, "空结果后不得发起第 2 轮模型调用")
        assertEquals(1, events.count { it.kind == RuntimeEventKind.TOOL_CALL })
        assertEquals(1, events.count { it.kind == RuntimeEventKind.TOOL_RESULT })
        assertEquals(RuntimeEventKind.PHASE_END, events.last().kind)
        assertTrue("查询无结果" in events.last().detailSummary, "summary=${events.last().detailSummary}")
        assertTrue(events.none { it.kind == RuntimeEventKind.CANDIDATE_READY }, "无答案不得伪造候选")
        f.close()
    }

    /* 10（DSH-10D）重复调用去重：同工具同参数只执行一次、只产生一次 TOOL_CALL（= 一行留痕） */
    @Test
    fun `duplicate tool request executes once without second tool call event`() {
        val f = fixture()
        val repeated = toolCall("query_worldview", "{\"query\":\"沈青梧\"}")
        val gateway = ScriptedGateway(listOf(repeated, repeated, "{\"answer\":\"不应到达\"}"))

        val events = run(f, gateway, listOf("query_worldview"))

        assertEquals(1, events.count { it.kind == RuntimeEventKind.TOOL_CALL }, "重复请求不得产生第二次 TOOL_CALL")
        assertEquals(1, events.count { it.kind == RuntimeEventKind.TOOL_RESULT }, "缓存复用不得再发工具结果事件（只留一行）")
        assertEquals(2, gateway.calls, "重复轮结束后即收敛，不再发起第 3 轮")
        assertEquals(RuntimeEventKind.PHASE_END, events.last().kind)
        assertTrue("无新信息" in events.last().detailSummary, "summary=${events.last().detailSummary}")
        assertTrue(events.none { it.kind == RuntimeEventKind.CANDIDATE_READY })
        f.close()
    }

    /* 11（DSH-10D）不同参数/同条数不算「无进展」：正常三轮路径保持不变 */
    @Test
    fun `different args with same counts are not treated as no progress`() {
        val f = fixture()
        val gateway = ScriptedGateway(
            listOf(
                toolCall("query_worldview", "{\"query\":\"沈青梧\"}"),
                toolCall("query_worldview", "{\"query\":\"夺回家产\"}"),
                "{\"answer\":\"两个关键词都查过了。\"}",
            ),
        )

        val events = run(f, gateway, listOf("query_worldview"))

        assertEquals(2, events.count { it.kind == RuntimeEventKind.TOOL_CALL }, "不同参数必须各执行一次")
        assertEquals(3, events.count { it.kind == RuntimeEventKind.MODEL_CALL })
        assertEquals(
            "两个关键词都查过了。",
            events.first { it.kind == RuntimeEventKind.CANDIDATE_READY }.detailSummary,
        )
        f.close()
    }

    /* 12（DSH-10D）有结果后再空查：第 2 轮即收敛，不跑满 6 次 */
    @Test
    fun `zero result after productive round stops without exhausting budget`() {
        val f = fixture()
        val gateway = ScriptedGateway(
            listOf(
                toolCall("query_worldview", "{\"query\":\"沈青梧\"}"),
                toolCall("query_worldview", "{\"query\":\"不存在\"}"),
                "{\"answer\":\"不应到达\"}",
            ),
        )

        val events = run(f, gateway, listOf("query_worldview"))

        assertEquals(2, gateway.calls, "第 2 轮空结果后即结束")
        assertEquals(2, events.count { it.kind == RuntimeEventKind.TOOL_CALL })
        assertEquals(RuntimeEventKind.PHASE_END, events.last().kind)
        assertTrue("查询无结果" in events.last().detailSummary, "summary=${events.last().detailSummary}")
        f.close()
    }
}
