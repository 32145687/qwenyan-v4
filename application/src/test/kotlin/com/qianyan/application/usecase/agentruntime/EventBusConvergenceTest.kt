package com.qianyan.application.usecase.agentruntime

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.qianyan.agent.tool.ToolError
import com.qianyan.agent.tool.ToolException
import com.qianyan.application.di.ApplicationContainer
import com.qianyan.application.error.ErrorMapper
import com.qianyan.application.usecase.log.ActivityUseCases
import com.qianyan.application.usecase.session.AgentSessionStore
import com.qianyan.application.usecase.tool.ReadOnlyToolBridge
import com.qianyan.application.usecase.tool.ReadOnlyToolReader
import com.qianyan.model.CharacterId
import com.qianyan.model.AgentSessionId
import com.qianyan.model.ProjectId
import com.qianyan.model.ToolCallId
import com.qianyan.model.agent.ToolName
import com.qianyan.model.character.Character
import com.qianyan.model.log.AgentLogStatus
import com.qianyan.model.tool.ToolRequest
import com.qianyan.provider.ChatMessage
import com.qianyan.provider.ChatRole
import com.qianyan.provider.LLMGateway
import com.qianyan.provider.ProviderRequest
import com.qianyan.provider.ProviderResponse
import com.qianyan.provider.Usage
import com.qianyan.provider.impl.MockLLMGateway
import com.qianyan.storage.db.QianyanDbFactory
import com.qianyan.storage.db.QianyanDbHandle
import com.qianyan.storage.repository.SqliteActivityRepository
import com.qianyan.storage.repository.SqliteAgentSessionRepository
import com.qianyan.storage.repository.SqliteToolCallLogRepository
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.datetime.Clock
import kotlinx.datetime.Instant
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * BASE-3 · T-EVT-BUS 事件收敛测试。
 *
 * 覆盖：① EventBus 发布/订阅（负载、顺序、订阅方异常隔离）；② 单调用单行（CALL 建行 → RESULT 回写同一行）；
 * ③ ProductToolService 收敛后留痕行数 = 调用次数（成功/失败/异常三态）；④ 并发两 session 归属隔离；
 * ⑤ 执行过程面板投影（listByActivity / listBySession）回归。
 */
class EventBusConvergenceTest {

    private val at = Instant.fromEpochMilliseconds(1_700_000_000_000)

    private class ScriptedGateway(private val responses: List<String>) : LLMGateway {
        private var index = 0
        override fun chat(request: ProviderRequest): ProviderResponse {
            val content = responses[index.coerceAtMost(responses.lastIndex)]
            index += 1
            return ProviderResponse(message = ChatMessage(ChatRole.ASSISTANT, content), usage = Usage(0, 0, 0))
        }
    }

    private fun openDb(): QianyanDbHandle = QianyanDbFactory.open(JdbcSqliteDriver.IN_MEMORY)

    private fun mapper(h: QianyanDbHandle): RuntimeEventMapper =
        RuntimeEventMapper(SqliteActivityRepository(h.db), SqliteToolCallLogRepository(h.db))

    // ---------- ① EventBus 基本语义 ----------

    @Test
    fun `event bus delivers full payloads in publish order and isolates subscriber exceptions`() {
        val bus = EventBus()
        val first = mutableListOf<EventBusEvent>()
        val second = mutableListOf<EventBusEvent>()
        bus.subscribe { first += it }
        bus.subscribe { throw IllegalStateException("boom") }
        bus.subscribe { second += it }

        val events: List<EventBusEvent> = (0 until 5).map { i ->
            RuntimeEventEmission(
                sessionId = com.qianyan.model.AgentSessionId("s-order"),
                projectId = com.qianyan.model.ProjectId("p-order"),
                runId = "run-order",
                seq = i,
                event = RuntimeEvent(RuntimeEventKind.PHASE_START, "n$i", "事件 $i"),
                at = at,
            )
        }
        events.forEach(bus::publish)

        assertEquals(events, first, "订阅方按发布顺序收到完整负载")
        assertEquals(events, second, "异常订阅方不阻断后续订阅方")
        assertEquals(5, second.size)
    }

    // ---------- ② 单调用单行（运行时路径经事件出口） ----------

    @Test
    fun `runtime tool call through event bus keeps exactly one tool call log row`() {
        val handle = openDb()
        val app = ApplicationContainer.fromDriver(handle.driver, MockLLMGateway())
        val novelId = app.novels.createOriginal("BASE-3 单行书")
        val projectId = app.novels.getNovel(novelId)!!.projectId
        app.storyState.saveCharacter(
            Character(
                characterId = CharacterId("c-evt"),
                novelId = novelId,
                name = "沈青梧",
                createdAt = Clock.System.now(),
                updatedAt = Clock.System.now(),
            ),
        )

        val sessionsRepo = SqliteAgentSessionRepository(handle.db)
        val activitiesRepo = SqliteActivityRepository(handle.db)
        val toolLogsRepo = SqliteToolCallLogRepository(handle.db)
        val bus = EventBus()
        bus.subscribe(mapper(handle))

        val reader = ReadOnlyToolReader(
            novels = app.novels,
            projects = app.projects,
            chapters = app.chapters,
            writer = app.writerUseCases,
            worldRead = app.worldModelRead,
        )
        val runtime = ToolCallingRuntime(
            store = AgentSessionStore(sessionsRepo),
            activities = ActivityUseCases(sessionsRepo, activitiesRepo, ErrorMapper),
            projectId = projectId,
            novelId = novelId,
            loopFactory = { scope ->
                ToolLoop(
                    ScriptedGateway(
                        listOf(
                            "{\"tool\":\"query_worldview\",\"arguments\":{\"query\":\"沈青梧\"}}",
                            "{\"answer\":\"沈青梧已登记。\"}",
                        ),
                    ),
                    ReadOnlyToolBridge(reader, scope).registry(listOf("query_worldview")),
                )
            },
            events = bus,
        )

        runtime.dispatch(
            RuntimeTask(
                input = "介绍沈青梧",
                allowedTools = listOf("query_worldview"),
                maxRounds = 6,
                budgetMillis = 60_000,
            ),
        ).events().toList()

        val activities = activitiesRepo.listByProject(projectId)
        val callAnchor = activities.single { it.kind == "TOOL_CALL" }
        val resultAnchor = activities.single { it.kind == "TOOL_RESULT" }
        val rows = toolLogsRepo.listByProject(projectId).filter { it.toolName.value == "query_worldview" }

        assertEquals(1, rows.size, "一次调用 = 恰好 1 行 ToolCallLog")
        val row = rows.single()
        assertEquals(callAnchor.activityId.value, row.toolCallId.value, "CALL 建行后行 id 不变")
        assertEquals(AgentLogStatus.COMPLETED, row.status, "RESULT 回写同一行")
        assertEquals(1, toolLogsRepo.listBySession(callAnchor.sessionId).size, "会话投影仍只 1 行")
        assertNull(
            toolLogsRepo.get(ToolCallId(resultAnchor.activityId.value)),
            "RESULT 不得新建第二行",
        )
        handle.driver.close()
    }

    // ---------- ②b 并发会话的运行时事件交错：pending 不串 ----------

    @Test
    fun `interleaved events from two sessions close their own tool call rows`() {
        val handle = openDb()
        val projectId = ProjectId("p-interleave")
        handle.driver.execute(
            null,
            "INSERT INTO Novel(novel_id, project_id, title, source, genre, synopsis, scope, status, created_at, updated_at) " +
                "VALUES ('n-interleave', '${projectId.value}', '书', 'ORIGINAL_NOVEL', '[]', '', 'ORIGINAL', 'DRAFT', 1, 1)",
            0,
        )
        val sessionA = AgentSessionId("s-interleave-a")
        val sessionB = AgentSessionId("s-interleave-b")
        listOf(sessionA, sessionB).forEach { session ->
            handle.driver.execute(
                null,
                "INSERT INTO AgentSession(session_id, project_id, novel_id, status, created_at, updated_at) " +
                    "VALUES ('${session.value}', '${projectId.value}', 'n-interleave', 'ACTIVE', 1, 1)",
                0,
            )
        }

        val bus = EventBus()
        bus.subscribe(mapper(handle))
        fun publish(session: AgentSessionId, seq: Int, event: RuntimeEvent) {
            bus.publish(RuntimeEventEmission(session, projectId, session.value, seq, event, at))
        }

        // 交错顺序：A CALL → B CALL → A RESULT → B RESULT（旧单槽 pending 会串到对方行）
        publish(sessionA, 0, RuntimeEvent(RuntimeEventKind.TOOL_CALL, "tool.same", "A 调用", resultCount = 1))
        publish(sessionB, 0, RuntimeEvent(RuntimeEventKind.TOOL_CALL, "tool.same", "B 调用", resultCount = 1))
        publish(sessionA, 1, RuntimeEvent(RuntimeEventKind.TOOL_RESULT, "tool.same", "A 完成", resultCount = 1, ok = true))
        publish(sessionB, 1, RuntimeEvent(RuntimeEventKind.TOOL_RESULT, "tool.same", "B 完成", resultCount = 1, ok = true))

        val rows = SqliteToolCallLogRepository(handle.db).listByProject(projectId)
        assertEquals(2, rows.size, "两 session 各恰好 1 行、不重不丢")
        val rowA = rows.single { it.sessionId == sessionA }
        val rowB = rows.single { it.sessionId == sessionB }
        assertEquals(AgentLogStatus.COMPLETED, rowA.status)
        assertEquals(AgentLogStatus.COMPLETED, rowB.status)
        assertEquals("A 完成（1 条）", rowA.outputSummary, "A 的结果只回写 A 的行")
        assertEquals("B 完成（1 条）", rowB.outputSummary, "B 的结果只回写 B 的行")
        handle.driver.close()
    }

    // ---------- ③ ProductToolService 收敛后：行数 = 调用次数（三态） ----------

    @Test
    fun `product tool service records one row per call across success failure and exception`() {
        val handle = openDb()
        val app = ApplicationContainer.fromDriver(handle.driver, MockLLMGateway())
        val novelId = app.novels.createOriginal("BASE-3 三态书")
        val session = app.agentSessions.startSession(novelId)
        val activityId = app.activities.start(session.sessionId, "BASE3_TEST").activityId

        val ok = app.productTools.invoke(
            activityId,
            ToolRequest(ToolName("get_novel"), buildJsonObject { put("novelId", novelId.value) }),
        )
        assertTrue(ok.success)

        val businessFailure = app.productTools.invoke(
            activityId,
            ToolRequest(ToolName("get_novel"), buildJsonObject { put("novelId", "n-ghost") }),
        )
        assertTrue(!businessFailure.success)

        val ex = assertFailsWith<ToolException> {
            app.productTools.invoke(activityId, ToolRequest(ToolName("get_chapter")))
        }
        assertTrue(ex.error is ToolError.InvalidToolRequest)

        val logs = app.toolCallLogs.listByActivity(activityId)
        assertEquals(3, logs.size, "成功 + 业务失败 + 异常各恰好 1 行")
        assertEquals(1, logs.count { it.status == AgentLogStatus.COMPLETED })
        assertEquals(2, logs.count { it.status == AgentLogStatus.FAILED })
        assertTrue(logs.single { it.status == AgentLogStatus.COMPLETED }.outputSummary != null)
        assertTrue(logs.any { (it.error ?: "").startsWith("NOT_FOUND") }, "业务失败原因保留")
        assertTrue(logs.any { (it.error ?: "").startsWith("INVALID_INPUT") }, "异常原因保留")
        handle.driver.close()
    }

    // ---------- ④ 并发两 session 隔离 ----------

    @Test
    fun `concurrent calls from two sessions keep attribution without loss or duplication`() {
        val handle = openDb()
        val app = ApplicationContainer.fromDriver(handle.driver, MockLLMGateway())
        val callsPerSession = 8

        val novelA = app.novels.createOriginal("并发 A")
        val novelB = app.novels.createOriginal("并发 B")
        val sessionA = app.agentSessions.startSession(novelA)
        val sessionB = app.agentSessions.startSession(novelB)
        val activityA = app.activities.start(sessionA.sessionId, "BASE3_CONC_A").activityId
        val activityB = app.activities.start(sessionB.sessionId, "BASE3_CONC_B").activityId
        val service = app.productTools

        val start = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(2)
        try {
            val futures = listOf(
                pool.submit<Unit> {
                    start.await()
                    repeat(callsPerSession) {
                        service.invoke(
                            activityA,
                            ToolRequest(ToolName("get_novel"), buildJsonObject { put("novelId", novelA.value) }),
                        )
                    }
                },
                pool.submit<Unit> {
                    start.await()
                    repeat(callsPerSession) {
                        service.invoke(
                            activityB,
                            ToolRequest(ToolName("get_novel"), buildJsonObject { put("novelId", novelB.value) }),
                        )
                    }
                },
            )
            start.countDown()
            futures.forEach { it.get(30, TimeUnit.SECONDS) }
        } finally {
            pool.shutdownNow()
        }

        val logsA = app.toolCallLogs.listByActivity(activityA)
        val logsB = app.toolCallLogs.listByActivity(activityB)
        assertEquals(callsPerSession, logsA.size, "A 组不丢不重")
        assertEquals(callsPerSession, logsB.size, "B 组不丢不重")
        assertEquals(2 * callsPerSession, (logsA + logsB).map { it.toolCallId }.distinct().size, "无重复行")
        assertTrue(logsA.all { it.sessionId == sessionA.sessionId }, "A 组归属不串")
        assertTrue(logsB.all { it.sessionId == sessionB.sessionId }, "B 组归属不串")
        assertTrue((logsA + logsB).all { it.status == AgentLogStatus.COMPLETED })
        assertEquals(callsPerSession, app.toolCallLogs.listBySession(sessionA.sessionId).size)
        assertEquals(callsPerSession, app.toolCallLogs.listBySession(sessionB.sessionId).size)
        handle.driver.close()
    }

    // ---------- ⑤ 执行过程面板投影回归 ----------

    @Test
    fun `panel projections stay correct after convergence`() {
        val handle = openDb()
        val app = ApplicationContainer.fromDriver(handle.driver, MockLLMGateway())
        val novelId = app.novels.createOriginal("面板书")
        val otherNovel = app.novels.createOriginal("面板杂书")
        val session = app.agentSessions.startSession(novelId)
        val activityId = app.activities.start(session.sessionId, "BASE3_PANEL").activityId
        val emptyActivity = app.activities.start(session.sessionId, "BASE3_PANEL_EMPTY").activityId

        app.productTools.invoke(
            activityId,
            ToolRequest(ToolName("get_novel"), buildJsonObject { put("novelId", novelId.value) }),
        )
        app.productTools.invoke(
            activityId,
            ToolRequest(ToolName("get_novel"), buildJsonObject { put("novelId", otherNovel.value) }),
        )

        val byActivity = app.toolCallLogs.listByActivity(activityId)
        assertEquals(2, byActivity.size)
        assertTrue(byActivity.all { it.activityId.value == activityId.value })
        assertEquals(2, app.toolCallLogs.listBySession(session.sessionId).size)
        assertEquals(0, app.toolCallLogs.listByActivity(emptyActivity).size, "空 Activity 不串数据")
        handle.driver.close()
    }
}
