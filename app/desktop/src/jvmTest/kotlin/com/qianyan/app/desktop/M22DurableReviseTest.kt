package com.qianyan.app.desktop

import com.qianyan.app.desktop.ui.durableReviseEntryVisible
import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * M-22 · 重启形态修订恢复入口投影回归。
 *
 * M-22：「继续推进修订（REVISION）」入口的可见性改按 durable 相位判定（重启后无需重发任务即可续推）；
 * 现状（红）：AgentResultCard 以 lastAgentResult 为门，重启后直接 return 不可见。
 */
class M22DurableReviseTest {

    @Test
    fun `restart form with revising chapter shows durable revise entry`() {
        assertTrue(
            durableReviseEntryVisible(lastAgentResultPresent = false, durablePhase = "REVISING"),
            "重启形态（无内存任务结果）+ durable 相位 REVISING 必须给出恢复入口",
        )
    }

    @Test
    fun `guard in memory result keeps existing task card behavior`() {
        // 有内存任务结果时走既有 AgentResultCard，不由 durable 入口重复渲染
        assertFalse(durableReviseEntryVisible(lastAgentResultPresent = true, durablePhase = "REVISING"))
    }

    @Test
    fun `guard non revising chapters show no durable entry`() {
        assertFalse(durableReviseEntryVisible(lastAgentResultPresent = false, durablePhase = "WRITING"))
        assertFalse(durableReviseEntryVisible(lastAgentResultPresent = false, durablePhase = "WAITING_CONFIRMATION"))
        assertFalse(durableReviseEntryVisible(lastAgentResultPresent = false, durablePhase = "COMPLETED"))
    }

    @Test
    fun `guard phase query failure degrades to hidden`() {
        // getChapterProgress 查询失败 runCatching 降级 → phase=null → 不显示
        assertFalse(durableReviseEntryVisible(lastAgentResultPresent = false, durablePhase = null))
    }

    @Test
    fun `agent page wires durable projection and reuses resume action`() {
        val source = File("src/jvmMain/kotlin/com/qianyan/app/desktop/ui/pages/AgentPage.kt").readText()
        assertTrue("durableReviseEntryVisible" in source, "M-22：恢复入口可见性必须接 durable 投影函数")
        assertTrue("workflowFacade.resume" in source, "M-22：入口动作必须沿用既有 workflowFacade.resume")
        assertTrue("继续推进修订（REVISION）" in source, "既有按钮字面必须保留")
    }
}
