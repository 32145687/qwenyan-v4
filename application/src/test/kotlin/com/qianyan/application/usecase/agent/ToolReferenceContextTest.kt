package com.qianyan.application.usecase.agent

import com.qianyan.application.usecase.agentruntime.RuntimeEvent
import com.qianyan.application.usecase.agentruntime.RuntimeEventKind
import com.qianyan.application.usecase.agentruntime.ToolCallingRuntime
import com.qianyan.application.usecase.agentruntime.ToolLoop
import com.qianyan.application.usecase.tool.ReadOnlyToolScope
import com.qianyan.model.novelagent.NovelAgentOutcome
import com.qianyan.provider.ChatRole
import com.qianyan.provider.LLMGateway
import com.qianyan.provider.ProviderRequest
import com.qianyan.provider.ProviderResponse
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * DSH-10C · NovelAgent 收集工具结果 → referenceContext → Writer prompt。
 *
 * 用脚本化 [ToolLoop]（事件流可控，经真实 ToolCallingRuntime + 既有 AgentSession/Activity 落库）验证：
 *  - ok=true 的 TOOL_RESULT 被拼成有界段落（带工具名与结果量），进入 Writer prompt；
 *  - 空结果 / 工具失败 / Runtime 不可用 / 取消 → 不注入，任务照常继续；
 *  - 不产生空标题。
 */
class ToolReferenceContextTest {

    private val title = "【查证资料（仅参考，不是正典，不得据此改写设定）】"

    /** 记录每次模型调用的 USER prompt；委托既有路由网关给出合法 JSON。 */
    private class RecordingGateway(private val delegate: LLMGateway) : LLMGateway {
        private val prompts = mutableListOf<Pair<String, String>>()

        override fun chat(request: ProviderRequest): ProviderResponse {
            val system = request.messages.first { it.role == ChatRole.SYSTEM }.content
            prompts += system to request.messages.last { it.role == ChatRole.USER }.content
            return delegate.chat(request)
        }

        fun writerPrompt(): String? = prompts.lastOrNull { "StoryWriterAgent" in it.first }?.second
    }

    /** 脚本化工具循环：事件在迭代时按序产出（可注入"产出首事件前"的副作用，用于取消）。 */
    private class ScriptedToolLoop(
        private val scripted: List<RuntimeEvent>,
        private val beforeFirstEvent: () -> Unit = {},
    ) : ToolLoop(NoopGateway(), com.qianyan.agent.tool.ToolRegistry()) {
        var dispatchedAllowedTools: List<String>? = null

        override fun events(
            input: String,
            allowedTools: List<String>,
            maxRounds: Int,
            budgetMillis: Long,
            isCancelled: () -> Boolean,
        ): Sequence<RuntimeEvent> = sequence {
            dispatchedAllowedTools = allowedTools
            beforeFirstEvent()
            scripted.forEach { yield(it) }
        }
    }

    private class NoopGateway : com.qianyan.provider.LLMGateway {
        override fun chat(request: ProviderRequest): ProviderResponse =
            ProviderResponse(
                message = com.qianyan.provider.ChatMessage(ChatRole.ASSISTANT, "{\"answer\":\"不应到达\"}"),
                usage = com.qianyan.provider.Usage(0, 0, 0),
            )
    }

    private fun result(name: String, detail: String, count: Int?, ok: Boolean = true): RuntimeEvent =
        RuntimeEvent(RuntimeEventKind.TOOL_RESULT, name, detail, resultCount = count, ok = ok)

    private fun referenceSection(prompt: String): String =
        prompt.substring(prompt.indexOf(title), prompt.indexOf("【本章规划】"))

    private fun scriptedRuntime(
        f: NovelAgentFixture,
        w: NovelWorld,
        loop: ScriptedToolLoop,
    ): ToolCallingRuntime = ToolCallingRuntime(
        store = com.qianyan.application.usecase.session.AgentSessionStore(
            com.qianyan.storage.repository.SqliteAgentSessionRepository(f.handle.db),
        ),
        activities = f.app.activities,
        projectId = w.projectId,
        novelId = w.novelId,
        loopFactory = { _: ReadOnlyToolScope -> loop },
        finishSession = false,
    )

    /* 3 条工具结果 → 段落含 3 条、带工具名与结果量、总长 ≤2000，进入 Writer prompt */
    @Test
    fun `tool results become bounded reference context in writer prompt`() {
        val gateway = RecordingGateway(routingGateway())
        val f = novelAgentFixture(gateway)
        val loop = ScriptedToolLoop(
            listOf(
                result("query_worldview", "林昭是北境剑修", 3),
                result("query_foundation", "低魔世界，宗门林立", 2),
                result("search_prose", "第一章出现青铜灯", 5),
            ),
        )
        val w = seedNovelWorld(f)
        val runtime = scriptedRuntime(f, w, loop)
        val agent = novelAgentWithRegistry(f, f.app.skillRegistry, toolRuntimeProvider = { _, _ -> runtime })

        val result = agent.run(request(w, "查设定后继续写第一章"))

        val prompt = assertNotNull(gateway.writerPrompt(), "正常写作路径必须调用 Writer")
        assertTrue(prompt.contains(title), "Writer prompt 必须包含固定标注标题")
        assertTrue(prompt.contains("- query_worldview（3 条）：林昭是北境剑修"))
        assertTrue(prompt.contains("- query_foundation（2 条）：低魔世界，宗门林立"))
        assertTrue(prompt.contains("- search_prose（5 条）：第一章出现青铜灯"))
        val section = referenceSection(prompt)
        assertEquals(3, section.lines().count { it.startsWith("- ") }, "三条结果各占一行")
        assertTrue(section.length <= 2000, "注入段落必须 ≤2000 字（实际 ${section.length}）")
        assertTrue(
            loop.dispatchedAllowedTools?.contains("query_worldview") == true,
            "工具阶段必须携带四件只读工具授权",
        )
        assertEquals(
            NovelAgentOutcome.CANDIDATE_UNBRIDGED,
            result.outcome,
            "既有写作链路终态不变（本夹具无 workflowGateway → 候选按既有语义 UNBRIDGED）",
        )
        f.close()
    }

    /* 空结果（ok=false / 无结果）→ 不注入空标题，任务继续 */
    @Test
    fun `empty tool results do not inject a section and task continues`() {
        val gateway = RecordingGateway(routingGateway())
        val f = novelAgentFixture(gateway)
        val loop = ScriptedToolLoop(
            listOf(
                result("query_worldview", "未找到匹配的世界观条目", 0, ok = false),
                result("search_prose", "命中 0 段（limit=5，最多扫描 20 章）", 0),
            ),
        )
        val w = seedNovelWorld(f)
        val runtime = scriptedRuntime(f, w, loop)
        val agent = novelAgentWithRegistry(f, f.app.skillRegistry, toolRuntimeProvider = { _, _ -> runtime })

        val result = agent.run(request(w, "查设定后继续写第一章"))

        val prompt = assertNotNull(gateway.writerPrompt(), "任务必须继续到 Writer")
        assertFalse(prompt.contains(title), "空结果不得产生空标题")
        assertEquals(NovelAgentOutcome.CANDIDATE_UNBRIDGED, result.outcome)
        f.close()
    }

    /* Runtime 不可用（构造抛错）→ 降级 null，不阻断任务 */
    @Test
    fun `unavailable runtime degrades to no section and task continues`() {
        val gateway = RecordingGateway(routingGateway())
        val f = novelAgentFixture(gateway)
        val agent = novelAgentWithRegistry(
            f,
            f.app.skillRegistry,
            toolRuntimeProvider = { _, _ -> throw IllegalStateException("tool runtime down") },
        )
        val w = seedNovelWorld(f)

        val result = agent.run(request(w, "查设定后继续写第一章"))

        val prompt = assertNotNull(gateway.writerPrompt(), "任务必须继续到 Writer")
        assertFalse(prompt.contains(title), "工具阶段失败不得注入查证资料")
        assertEquals(NovelAgentOutcome.CANDIDATE_UNBRIDGED, result.outcome)
        f.close()
    }

    /* 工具阶段取消 → 不注入，任务按既有取消语义收口 */
    @Test
    fun `cancelled tool phase injects nothing and run ends cancelled`() {
        val gateway = RecordingGateway(routingGateway())
        val f = novelAgentFixture(gateway)
        val token = AgentRunCancellation()
        val loop = ScriptedToolLoop(
            listOf(result("query_worldview", "林昭是北境剑修", 3)),
            beforeFirstEvent = { token.cancel() },
        )
        val w = seedNovelWorld(f)
        val runtime = scriptedRuntime(f, w, loop)
        val agent = novelAgentWithRegistry(f, f.app.skillRegistry, toolRuntimeProvider = { _, _ -> runtime })

        val result = agent.run(request(w, "查设定后继续写第一章"), token)

        val prompt = assertNotNull(gateway.writerPrompt(), "EXECUTE 已越过工具阶段（边界取消在 REVIEW）")
        assertFalse(prompt.contains(title), "取消后不得注入查证资料")
        assertEquals(NovelAgentOutcome.CANCELLED, result.outcome, "取消走既有 CANCELLED 语义")
        f.close()
    }
}
