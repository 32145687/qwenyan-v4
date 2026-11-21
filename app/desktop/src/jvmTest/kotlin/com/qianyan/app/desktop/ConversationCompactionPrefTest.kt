package com.qianyan.app.desktop

import com.qianyan.app.desktop.di.DesktopUiPreferences
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * BASE-CMP-1 · 桌面开关持久化 + 设置页接线守卫。
 *
 * 覆盖：conversation_compaction 默认关（缺键 = false）、写入/读回、
 * SettingsWindow「对话」分组开关接线源码守卫（照 DSH-08B show_execution_trace 先例）。
 */
class ConversationCompactionPrefTest {

    @Test
    fun `conversation compaction defaults off and persists roundtrip`() {
        val file = Files.createTempDirectory("qianyan-cmp-pref").resolve("ui-preferences.properties")
        val prefs = DesktopUiPreferences(file)

        assertEquals(false, prefs.readConversationCompaction(), "缺键 = 默认关（既有行为逐字不变）")

        assertTrue(prefs.writeConversationCompaction(true), "写入成功")
        assertEquals(true, prefs.readConversationCompaction(), "读回一致")

        assertTrue(prefs.writeConversationCompaction(false), "回写关闭")
        assertEquals(false, prefs.readConversationCompaction(), "读回一致")
    }

    /** 接线守卫：设置「对话」分组必须有压缩开关（照 show_execution_trace 先例，最小接线）。 */
    @Test
    fun `settings conversation group wires the compaction switch`() {
        val settings = java.io.File("src/jvmMain/kotlin/com/qianyan/app/desktop/ui/settings/SettingsWindow.kt").readText()
        assertTrue("\"长对话压缩\"" in settings, "对话分组必须出现压缩开关行")
        assertTrue(
            "state.container.conversationCompactor.enabled = value" in settings,
            "开关必须写入容器压缩器（即时生效）",
        )
        assertTrue(
            "state.graph.writeConversationCompaction(value)" in settings,
            "开关必须经唯一写入口落盘",
        )
        val prefs = java.io.File("src/jvmMain/kotlin/com/qianyan/app/desktop/di/DesktopUiPreferences.kt").readText()
        assertTrue("\"conversation_compaction\"" in prefs, "偏好键 = conversation_compaction")
        val graph = java.io.File("src/jvmMain/kotlin/com/qianyan/app/desktop/di/DesktopGraph.kt").readText()
        assertTrue("conversationCompactor.enabled = readConversationCompaction()" in graph, "容器消费偏好（启动时应用）")
    }
}
