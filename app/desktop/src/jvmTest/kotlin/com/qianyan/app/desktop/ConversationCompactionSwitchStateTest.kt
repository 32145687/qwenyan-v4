package com.qianyan.app.desktop

import com.qianyan.app.desktop.adapter.FileProviderCredentialStore
import com.qianyan.app.desktop.di.DesktopGraph
import com.qianyan.app.desktop.ui.DesktopAppState
import com.qianyan.provider.impl.transport.JdkLlmHttpClient
import com.qianyan.provider.impl.transport.LlmHttpClient
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * M-12-FIX · 压缩开关状态单源化（显示值 = 容器生效值 = 落盘值 恒一致）。
 *
 * 缺陷（M-13 S3 真机）：开关 checked 绑的是 ConversationCompactor.enabled（@Volatile 普通属性，
 * 非 Compose 可观察状态）——点击后属性与文件都变但不触发重组，视觉停在旧值。
 * 本测试锁四条：a 默认一致 / b 切换即时一致 / c 落盘恢复 / d 源码守卫（绑定可观察状态 + 唯一写入口）。
 * 夹具照 ExecutionTracePanelTest：临时目录 + 反射构造 DesktopGraph + DesktopAppState。
 */
class ConversationCompactionSwitchStateTest {

    private fun graphAt(dir: Path): DesktopGraph {
        val ctor = DesktopGraph::class.java.getDeclaredConstructor(
            Path::class.java,
            FileProviderCredentialStore::class.java,
            LlmHttpClient::class.java,
        )
        ctor.isAccessible = true
        return ctor.newInstance(dir, FileProviderCredentialStore(dir), JdkLlmHttpClient())
    }

    // ---------- a) 默认一致 ----------

    @Test
    fun `default state container and persisted value all off`() {
        val dir = Files.createTempDirectory("qianyan-m12-default")
        val graph = graphAt(dir)
        val state = DesktopAppState(graph)

        assertFalse(state.conversationCompaction, "新建 state 的压缩开关状态默认 false")
        assertFalse(
            state.container.conversationCompactor.enabled,
            "显示值必须等于容器生效值（默认关）",
        )
        assertFalse(
            graph.readConversationCompaction(),
            "显示值必须等于落盘值（缺键 = false）",
        )
    }

    // ---------- b) 切换即时一致（唯一写入口） ----------

    @Test
    fun `single write entry keeps display container and disk in sync on every toggle`() {
        val dir = Files.createTempDirectory("qianyan-m12-toggle")
        val graph = graphAt(dir)
        val state = DesktopAppState(graph)

        state.updateConversationCompaction(true)
        assertTrue(state.conversationCompaction, "切 true 后显示值 = true（可观察状态即时更新）")
        assertTrue(
            state.container.conversationCompactor.enabled,
            "切 true 后容器即时生效（三处同时为 true）",
        )
        assertTrue(graph.readConversationCompaction(), "切 true 后落盘值 = true")

        state.updateConversationCompaction(false)
        assertFalse(state.conversationCompaction, "切 false 后显示值 = false")
        assertFalse(
            state.container.conversationCompactor.enabled,
            "切 false 后容器即时生效（三处同时为 false）",
        )
        assertFalse(graph.readConversationCompaction(), "切 false 后落盘值 = false")
    }

    // ---------- c) 落盘恢复（同目录重建） ----------

    @Test
    fun `persisted value is restored into a fresh graph and state`() {
        val dir = Files.createTempDirectory("qianyan-m12-restore")
        val graph1 = graphAt(dir)
        val state1 = DesktopAppState(graph1)
        state1.updateConversationCompaction(true)

        // 同一目录重建 = 重启模拟
        val graph2 = graphAt(dir)
        val state2 = DesktopAppState(graph2)
        assertTrue(state2.conversationCompaction, "重建后新 state 初值恢复为 true（读落盘值）")
        assertTrue(
            state2.container.conversationCompactor.enabled,
            "重建后新容器 conversationCompactor.enabled = true（DesktopGraph 消费偏好）",
        )
    }

    // ---------- d) 源码守卫（绑定可观察状态 + 唯一写入口） ----------

    @Test
    fun `settings window binds observable state and routes through the single write entry`() {
        val settings = File(
            "src/jvmMain/kotlin/com/qianyan/app/desktop/ui/settings/SettingsWindow.kt",
        ).readText()
        assertTrue(
            "SettingsSwitch(state.conversationCompaction)" in settings,
            "压缩开关第一实参必须绑定 state 上的可观察状态（触发重组），不得绑 compactor.enabled",
        )
        assertFalse(
            "SettingsSwitch(compactor.enabled)" in settings,
            "禁止把非可观察的 ConversationCompactor.enabled 直接绑给开关（缺陷根因）",
        )
        assertTrue(
            "state.updateConversationCompaction(it)" in settings,
            "开关 onChange 只能经 state 的唯一写入口",
        )
        val common = File(
            "src/jvmMain/kotlin/com/qianyan/app/desktop/ui/Common.kt",
        ).readText()
        assertTrue(
            "fun updateConversationCompaction(value: Boolean)" in common,
            "DesktopAppState 必须声明唯一写入口函数",
        )
        assertTrue(
            "graph.writeConversationCompaction(value)" in common,
            "唯一写入口函数体内必须落盘（经 graph）",
        )
    }
}
