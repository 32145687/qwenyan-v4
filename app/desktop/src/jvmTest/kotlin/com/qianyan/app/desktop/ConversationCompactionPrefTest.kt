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

    /**
     * 接线守卫（M-12 随迁，意图保真）：设置「对话」分组必须有压缩开关；
     * 写容器与落盘两语句随「唯一写入口」迁至 Common.kt 的 updateConversationCompaction 函数体
     * （意图①即时生效 / 意图②唯一写入口不变，且更强：SettingsWindow 的 onChange 只经该入口）。
     */
    @Test
    fun `settings conversation group wires the compaction switch`() {
        val settings = java.io.File("src/jvmMain/kotlin/com/qianyan/app/desktop/ui/settings/SettingsWindow.kt").readText()
        assertTrue("\"长对话压缩\"" in settings, "对话分组必须出现压缩开关行")
        // 意图①（随迁）：写入容器压缩器（即时生效）——语句出现在 Common.kt 的唯一写入口函数体内
        val common = java.io.File("src/jvmMain/kotlin/com/qianyan/app/desktop/ui/Common.kt").readText()
        assertTrue(
            "fun updateConversationCompaction(value: Boolean)" in common,
            "唯一写入口函数必须声明在 DesktopAppState（Common.kt）",
        )
        assertTrue(
            "container.conversationCompactor.enabled = value" in common,
            "开关必须写入容器压缩器（即时生效）——随迁至 updateConversationCompaction 函数体",
        )
        // 意图②（随迁且更强）：落盘语句在同一函数体内，且 SettingsWindow 的 onChange 只经唯一写入口
        assertTrue(
            "graph.writeConversationCompaction(value)" in common,
            "开关必须经唯一写入口落盘——随迁至 updateConversationCompaction 函数体",
        )
        assertTrue(
            "state.updateConversationCompaction(it)" in settings,
            "SettingsWindow 开关 onChange 只经 state.updateConversationCompaction 这一个入口",
        )
        val prefs = java.io.File("src/jvmMain/kotlin/com/qianyan/app/desktop/di/DesktopUiPreferences.kt").readText()
        assertTrue("\"conversation_compaction\"" in prefs, "偏好键 = conversation_compaction")
        val graph = java.io.File("src/jvmMain/kotlin/com/qianyan/app/desktop/di/DesktopGraph.kt").readText()
        assertTrue("conversationCompactor.enabled = readConversationCompaction()" in graph, "容器消费偏好（启动时应用）")
    }
}
