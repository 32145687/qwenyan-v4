package com.qianyan.application.usecase.agentruntime

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.qianyan.application.di.ApplicationContainer
import com.qianyan.application.error.ErrorMapper
import com.qianyan.application.usecase.log.ActivityUseCases
import com.qianyan.application.usecase.session.AgentSessionStore
import com.qianyan.application.usecase.tool.ReadOnlyToolBridge
import com.qianyan.application.usecase.tool.ReadOnlyToolReader
import com.qianyan.model.CharacterId
import com.qianyan.model.character.Character
import com.qianyan.model.log.AgentLogStatus
import com.qianyan.provider.ChatMessage
import com.qianyan.provider.ChatRole
import com.qianyan.provider.LLMGateway
import com.qianyan.provider.ProviderRequest
import com.qianyan.provider.ProviderResponse
import com.qianyan.provider.Usage
import com.qianyan.provider.impl.MockLLMGateway
import com.qianyan.storage.db.QianyanDbFactory
import com.qianyan.storage.repository.SqliteActivityRepository
import com.qianyan.storage.repository.SqliteAgentSessionRepository
import com.qianyan.storage.repository.SqliteToolCallLogRepository
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.datetime.Clock

/**
 * DSH-10 · 生产装配冒烟：ToolCallingRuntime = 既有 AgentSession + Activity + 工具循环 + 事件映射。
 *
 * 验证：模型经真实 Runtime 调工具 → ToolCallLog 落库 → 事件映射 → 会话 COMPLETED；
 * 以及容器默认关闭时 `toolRuntime` 返回 null（既有行为零变化）。
 */
class ToolCallingRuntimeTest {

    private class ScriptedGateway(private val responses: List<String>) : LLMGateway {
        private var index = 0
        override fun chat(request: ProviderRequest): ProviderResponse {
            val content = responses[index.coerceAtMost(responses.lastIndex)]
            index += 1
            return ProviderResponse(message = ChatMessage(ChatRole.ASSISTANT, content), usage = Usage(0, 0, 0))
        }
    }

    @Test
    fun `runtime executes tools logs calls and completes session`() {
        val handle = QianyanDbFactory.open(JdbcSqliteDriver.IN_MEMORY)
        val app = ApplicationContainer.fromDriver(handle.driver, MockLLMGateway())
        val novelId = app.novels.createOriginal("DSH-10 运行时书")
        val projectId = app.novels.getNovel(novelId)!!.projectId
        app.storyState.saveCharacter(
            Character(
                characterId = CharacterId("c-rt"),
                novelId = novelId,
                name = "沈青梧",
                createdAt = Clock.System.now(),
                updatedAt = Clock.System.now(),
            ),
        )

        val sessionsRepo = SqliteAgentSessionRepository(handle.db)
        val activitiesRepo = SqliteActivityRepository(handle.db)
        val toolLogsRepo = SqliteToolCallLogRepository(handle.db)
        val activities = ActivityUseCases(sessionsRepo, activitiesRepo, ErrorMapper)
        val reader = ReadOnlyToolReader(
            novels = app.novels,
            projects = app.projects,
            chapters = app.chapters,
            writer = app.writerUseCases,
            worldRead = app.worldModelRead,
        )
        val gateway = ScriptedGateway(
            listOf(
                "{\"tool\":\"query_worldview\",\"arguments\":{\"query\":\"沈青梧\"}}",
                "{\"answer\":\"沈青梧已登记。\"}",
            ),
        )
        val runtime = ToolCallingRuntime(
            store = AgentSessionStore(sessionsRepo),
            activities = activities,
            projectId = projectId,
            novelId = novelId,
            loopFactory = { scope ->
                ToolLoop(gateway, ReadOnlyToolBridge(reader, scope).registry(listOf("query_worldview")))
            },
            mapper = RuntimeEventMapper(activitiesRepo, toolLogsRepo),
        )

        val task = RuntimeTask(
            input = "介绍沈青梧",
            allowedTools = listOf("query_worldview"),
            maxRounds = 6,
            budgetMillis = 60_000,
        )
        val events = runtime.dispatch(task, workflowRef = "wf-rt").events().toList()

        assertEquals(RuntimeEventKind.CANDIDATE_READY, events[events.size - 2].kind)
        assertEquals(RuntimeEventKind.PHASE_END, events.last().kind)
        val rows = toolLogsRepo.listByProject(projectId)
            .filter { it.toolName.value == "query_worldview" }
        assertEquals(1, rows.size, "O-118：一次工具调用 = 恰好 1 行 ToolCallLog")
        assertEquals(AgentLogStatus.COMPLETED, rows.single().status)
        assertNull(sessionsRepo.findResumableByProject(projectId), "会话应已进入终态 COMPLETED")
        handle.driver.close()
    }

    @Test
    fun `container exposes tool runtime by default`() {
        val handle = QianyanDbFactory.open(JdbcSqliteDriver.IN_MEMORY)
        val app = ApplicationContainer.fromDriver(handle.driver, MockLLMGateway())
        val novelId = app.novels.createOriginal("默认开启书")
        val projectId = app.novels.getNovel(novelId)!!.projectId

        assertTrue(app.toolRuntime(projectId, novelId) != null, "DSH-10B：默认启用")
        handle.driver.close()
    }
}
