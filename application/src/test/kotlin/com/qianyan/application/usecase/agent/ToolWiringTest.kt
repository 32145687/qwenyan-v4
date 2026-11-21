package com.qianyan.application.usecase.agent

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.qianyan.agent.agents.CoreSkills
import com.qianyan.application.di.ApplicationContainer
import com.qianyan.model.CharacterId
import com.qianyan.model.action.AgentActionKind
import com.qianyan.model.character.Character
import com.qianyan.model.log.AgentLogStatus
import com.qianyan.provider.ChatMessage
import com.qianyan.provider.ChatRole
import com.qianyan.provider.FinishReason
import com.qianyan.provider.LLMGateway
import com.qianyan.provider.ProviderRequest
import com.qianyan.provider.ProviderResponse
import com.qianyan.provider.Usage
import com.qianyan.provider.impl.MockLLMGateway
import com.qianyan.storage.db.QianyanDbFactory
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.datetime.Clock

/**
 * DSH-10B · 生产接线验收（writing 路径真实触发工具阶段）。
 *
 *  - CoreSkills.WRITING 声明四件只读工具，且 SkillExecutionGuard 不再判为「未注册工具」；
 *  - 需要查设定的写作任务 → NovelAgent 经 toolRuntime.dispatch 真跑一轮工具调用；
 *  - 一次调用 = 恰好 1 行 ToolCallLog（O-118），同会话 Activity 可见（面板数据源）。
 */
class ToolWiringTest {

    @Test
    fun `writing skill declares four read only tools and passes contract guard`() {
        val handle = QianyanDbFactory.open(JdbcSqliteDriver.IN_MEMORY)
        val app = ApplicationContainer.fromDriver(handle.driver, MockLLMGateway())
        try {
            val names = CoreSkills.WRITING.allowedTools.map { it.value }
            listOf("query_worldview", "query_foundation", "search_prose", "assemble_fields").forEach {
                assertTrue(it in names, "WRITING 必须声明 $it：$names")
            }
            assertTrue(AgentActionKind.READ in CoreSkills.WRITING.expectedActions)
            assertTrue(AgentActionKind.SEARCH in CoreSkills.WRITING.expectedActions)

            val guard = SkillExecutionGuard(app.productTools, app.actionPolicy, app.contextEngine)
            val unregistered = guard.violations(CoreSkills.WRITING, null)
                .filter { "未注册工具" in it }
            assertTrue(unregistered.isEmpty(), "只读工具不得被判未注册：$unregistered")
        } finally {
            handle.driver.close()
        }
    }

    @Test
    fun `writing run dispatches tool phase and persists exactly one row`() {
        val f = novelAgentFixture(readOnlyAwareGateway())
        try {
            val world = seedNovelWorld(f)
            f.app.storyState.saveCharacter(
                Character(
                    characterId = CharacterId("c-wire"),
                    novelId = world.novelId,
                    name = "沈青梧",
                    goals = listOf("夺回家产"),
                    createdAt = Clock.System.now(),
                    updatedAt = Clock.System.now(),
                ),
            )

            val result = f.app.novelAgent.run(
                request(world, "查设定后继续写第一章", preferredSkillId = CoreSkills.WRITING.skillId),
            )

            val rows = f.app.toolCallLogs.listByProject(world.projectId)
                .filter { it.toolName.value == "query_worldview" }
            assertEquals(1, rows.size, "O-118：一次工具调用 = 恰好 1 行 ToolCallLog")
            assertEquals(AgentLogStatus.COMPLETED, rows.single().status)
            assertTrue(
                rows.single().outputSummary?.contains("ms") == true,
                "输出摘要应包含耗时：${rows.single().outputSummary}",
            )

            val sessionActivities = result.sessionId
                ?.let { f.app.activities.listBySession(it) }
                .orEmpty()
            assertTrue(
                sessionActivities.any { it.kind == "TOOL_CALL" },
                "面板数据源（同会话 Activity）必须出现 TOOL_CALL",
            )
            assertTrue(
                sessionActivities.any { it.kind == "TOOL_RESULT" },
                "面板数据源（同会话 Activity）必须出现 TOOL_RESULT",
            )
        } finally {
            f.close()
        }
    }

    /** 在既有路由网关前增加只读工具分支：首轮请求工具，次轮给答案。 */
    private fun readOnlyAwareGateway(): LLMGateway {
        val base = routingGateway()
        val readOnlyCalls = AtomicInteger()
        return object : LLMGateway {
            override fun chat(request: ProviderRequest): ProviderResponse {
                val system = request.messages.firstOrNull { it.role == ChatRole.SYSTEM }?.content.orEmpty()
                if ("写作查证助手" in system) {
                    val body = if (readOnlyCalls.getAndIncrement() == 0) {
                        """{"tool":"query_worldview","arguments":{"query":"沈"}}"""
                    } else {
                        """{"answer":"已查证：沈青梧是主角。"}"""
                    }
                    return ProviderResponse(
                        message = ChatMessage(ChatRole.ASSISTANT, body),
                        usage = Usage(0, 0, 0),
                        finishReason = FinishReason.STOP,
                    )
                }
                return base.chat(request)
            }
        }
    }
}
