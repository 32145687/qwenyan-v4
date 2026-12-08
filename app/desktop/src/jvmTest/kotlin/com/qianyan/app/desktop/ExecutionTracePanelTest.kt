package com.qianyan.app.desktop

import com.qianyan.app.desktop.adapter.FileProviderCredentialStore
import com.qianyan.app.desktop.di.DesktopGraph
import com.qianyan.app.desktop.ui.DesktopAppState
import com.qianyan.app.desktop.ui.truncateTraceSummary
import com.qianyan.provider.impl.transport.JdkLlmHttpClient
import com.qianyan.provider.impl.transport.LlmHttpClient
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/**
 * DSH-08B · 执行过程面板测试。
 *
 * 覆盖：run 结束后从既有 Activity 表加载执行过程（行数 / 相位种类 / 摘要截断）；
 * 开关默认开 + 落盘恢复；重开状态仍可从库回看（重启不丢）；源码守卫（设置「对话」组、
 * 面板接线、不复活「界面」页）。
 */
class ExecutionTracePanelTest {

    private fun graphAt(dir: Path = Files.createTempDirectory("qianyan-execution-trace")): DesktopGraph {
        val ctor = DesktopGraph::class.java.getDeclaredConstructor(
            Path::class.java,
            FileProviderCredentialStore::class.java,
            LlmHttpClient::class.java,
        )
        ctor.isAccessible = true
        return ctor.newInstance(dir, FileProviderCredentialStore(dir), JdkLlmHttpClient())
    }

    private fun waitUntil(timeoutMs: Long = 30_000, cond: () -> Boolean): Unit = runBlocking {
        withTimeout(timeoutMs) {
            while (!cond()) {
                withContext(Dispatchers.IO) { delay(50) }
            }
        }
    }

    private fun openWork(state: DesktopAppState, novelId: com.qianyan.model.NovelId) {
        com.qianyan.app.desktop.ui.openNovel(state, novelId)
        waitUntil { state.novel != null }
    }

    @Test
    fun `execution trace loads after a run with phases and bounded summaries`() {
        val graph = graphAt()
        val state = DesktopAppState(graph)
        val novelId = state.container.novels.createOriginal("DSH-08B 探针")
        openWork(state, novelId)

        assertTrue(state.launchAgentTask("继续写第一章"), "任务放行（冷启动已解锁）")
        waitUntil { !state.busy }
        waitUntil { state.lastExecutionTrace.isNotEmpty() }

        val trace = state.lastExecutionTrace
        assertTrue(trace.any { it.kind == "INTENT" }, "执行过程必须包含 INTENT 相位行")
        assertTrue(trace.all { it.summary.length <= 40 }, "摘要必须 ≤40 字（截断生效）")
        assertTrue(
            trace.all { it.status in setOf("COMPLETED", "FAILED", "RUNNING", "CANCELLED") },
            "状态取值合法",
        )

        // 回看：重开状态仍可从库加载（重启不丢；行数一致）
        val sid = state.lastTraceSessionId
        val fresh = DesktopAppState(graph)
        fresh.loadExecutionTrace(sid)
        waitUntil { fresh.lastExecutionTrace.isNotEmpty() }
        assertEquals(trace.size, fresh.lastExecutionTrace.size, "重开状态从库回看行数一致")
    }

    @Test
    fun `show execution trace defaults on and persists across graphs`() {
        val dir = Files.createTempDirectory("qianyan-execution-trace-pref")
        val graph1 = graphAt(dir)
        val state1 = DesktopAppState(graph1)
        assertTrue(state1.showExecutionTrace, "默认开")

        state1.updateShowExecutionTrace(false)
        assertEquals(false, graph1.readShowExecutionTrace(), "落盘")

        val graph2 = graphAt(dir)
        val state2 = DesktopAppState(graph2)
        assertEquals(false, state2.showExecutionTrace, "重启后恢复关闭态")
    }

    @Test
    fun `trace summary truncates at forty chars`() {
        val forty = "一".repeat(40)
        assertEquals(forty, truncateTraceSummary(forty), "40 字不截断")
        val truncated = truncateTraceSummary("一".repeat(41))
        assertEquals(40, truncated.length, "41 字 → 39 字 + …")
        assertTrue(truncated.endsWith("…"))
    }

    @Test
    fun `settings conversation group and panel wiring exist`() {
        val settings = File(
            "src/jvmMain/kotlin/com/qianyan/app/desktop/ui/settings/SettingsWindow.kt",
        ).readText()
        val page = File("src/jvmMain/kotlin/com/qianyan/app/desktop/ui/pages/AgentPage.kt").readText()
        val common = File("src/jvmMain/kotlin/com/qianyan/app/desktop/ui/Common.kt").readText()

        assertTrue("\"conversation\", \"对话设置\"" in settings, "设置必须有「对话」组且条目名为「对话设置」")
        assertTrue("ConversationSettings(state)" in settings, "分区必须渲染对话设置")
        assertTrue("updateShowExecutionTrace" in settings, "开关必须经唯一写入口落盘")
        assertTrue("ExecutionTracePanel(state)" in page, "创作页必须挂执行过程面板")
        assertTrue("state.showExecutionTrace && state.lastExecutionTrace.isNotEmpty()" in page, "面板必须受开关控制")
        assertTrue("loadExecutionTrace(result.sessionId?.value)" in common, "run 终态后必须加载执行过程")
        assertTrue("LayoutSettings" !in settings, "不得复活已移除的设置「界面」页")
    }
}
