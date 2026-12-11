package com.qianyan.app.desktop

import com.qianyan.app.desktop.ui.hasInFlightWorkflow
import com.qianyan.app.desktop.ui.hasNonFinalTask
import com.qianyan.app.desktop.ui.hasRunningWork
import com.qianyan.app.desktop.ui.runningTaskText
import com.qianyan.app.desktop.ui.sessionProposalItems
import com.qianyan.app.desktop.ui.sessionProposalTag
import com.qianyan.app.desktop.ui.statusLabel
import com.qianyan.model.change.ChangeArtifactId
import com.qianyan.model.change.ChangeArtifactStatus
import com.qianyan.model.change.ChangeKind
import com.qianyan.model.workspace.InspectorChangeView
import kotlinx.datetime.Instant
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * M-27-28 · 状态投影回归（桌面层纯函数 + 接线守卫）。
 *
 * M-27：提案批准入库后，检查器「本会话提案」卡不得再显示「可确认 / 待处理」——
 * 提案生命周期挂提交事实（两个「本会话提案」区共用同一投影）。
 * M-28：非终态 Task（PLANNING/RUNNING，CONTINUE 链）存在时，状态段为运行态；
 * 不存在时既有「任务 完成」显示不变。
 */
class M2728UiProjectionTest {

    private fun change(id: String, status: ChangeArtifactStatus = ChangeArtifactStatus.READY) = InspectorChangeView(
        artifactId = ChangeArtifactId(id),
        kind = ChangeKind.ADDED,
        title = "新增 1 行",
        summary = "新增 1 行（基线无对应内容）",
        status = status,
        addedLines = 1,
        removedLines = 0,
        createdAt = Instant.parse("2026-01-01T00:00:00Z"),
        targetChapterId = null,
        validationPassed = true,
    )

    /* ---------------- M-27：提案生命周期投影 ---------------- */

    @Test
    fun `committed proposal is shown as submitted not confirmable`() {
        assertEquals("已提交", sessionProposalTag(ChangeArtifactStatus.READY, committed = true))
    }

    @Test
    fun `uncommitted proposal keeps existing status label`() {
        assertEquals(
            statusLabel(ChangeArtifactStatus.READY.name),
            sessionProposalTag(ChangeArtifactStatus.READY, committed = false),
        )
    }

    @Test
    fun `proposal list projection shares one lifecycle across sections`() {
        val items = sessionProposalItems(listOf(change("a"), change("b"))) { it.artifactId.value == "b" }
        assertEquals(2, items.size)
        assertEquals(statusLabel(ChangeArtifactStatus.READY.name), items[0].tag, "未入库提案保持原状态标签")
        assertEquals("已提交", items[1].tag, "入库提案必须标记「已提交」")
    }

    /* ---------------- M-28：运行态投影 ---------------- */

    @Test
    fun `non final task present projects running state over stale terminal task text`() {
        assertEquals("运行中", runningTaskText("完成", nonFinalTaskPresent = true))
        assertEquals("任务 运行中", statusTaskLabel(runningTaskText("完成", nonFinalTaskPresent = true), busy = false))
    }

    @Test
    fun `continue chain non final task is detected as running work`() {
        // CONTINUE 链：Workflow CREATED + Task PLANNING/RUNNING（M-18 真机形态）
        assertTrue(hasNonFinalTask(listOf("RUNNING")), "RUNNING Task 为非终态")
        assertTrue(hasNonFinalTask(listOf("PENDING", "PAUSED")), "PENDING / PAUSED 为非终态")
        assertTrue(hasInFlightWorkflow(listOf("CREATED")), "CONTINUE 链 Workflow CREATED 为在途")
        assertTrue(hasRunningWork(listOf("CREATED"), listOf("RUNNING"), postCommitPending = false))
    }

    /* ---------------- 护栏：既有显示不变 ---------------- */

    @Test
    fun `guard no non final task keeps existing task complete display`() {
        assertEquals("完成", runningTaskText("完成", nonFinalTaskPresent = false))
        assertEquals("任务 完成", statusTaskLabel(runningTaskText("完成", nonFinalTaskPresent = false), busy = false))
        assertNull(statusTaskLabel("空闲", busy = false))
    }

    @Test
    fun `guard busy chat driven running display unchanged`() {
        assertEquals("任务运行中", statusTaskLabel("空闲", busy = true))
    }

    @Test
    fun `guard in flight specific task text is not overridden`() {
        assertEquals("等待人工确认", runningTaskText("等待人工确认", nonFinalTaskPresent = true))
        assertEquals("任务 上一轮已拒绝", statusTaskLabel(runningTaskText("上一轮已拒绝", nonFinalTaskPresent = true), busy = false))
    }

    @Test
    fun `guard all terminal states means no running work`() {
        assertFalse(hasNonFinalTask(listOf("COMPLETED", "FAILED", "CANCELLED")))
        assertFalse(hasInFlightWorkflow(listOf("WAITING_HUMAN", "COMPLETED", "FAILED", "CANCELLED", "PAUSED")))
        assertFalse(hasRunningWork(emptyList(), emptyList(), postCommitPending = false))
    }

    /* ---------------- 接线守卫（源码断言，DesktopWriterTest 写法） ---------------- */

    @Test
    fun `workspace inspector reload is wired on gate refresh key`() {
        val source = File("src/jvmMain/kotlin/com/qianyan/app/desktop/Main.kt").readText()
        assertTrue(
            "LaunchedEffect(state.novel?.projectId, state.refreshKey, state.workspace.selection, state.gateRefreshKey)" in source,
            "M-27：Inspector 重读必须挂在 gateRefreshKey（批准/入库事件）上，否则提案卡与待审批卡陈旧",
        )
    }

    @Test
    fun `status bar still uses unified task label function`() {
        val source = File("src/jvmMain/kotlin/com/qianyan/app/desktop/Main.kt").readText()
        assertTrue("statusTaskLabel(s.task, state.busy)" in source, "StatusBar 必须调用统一的任务文案函数")
    }

    @Test
    fun `both session proposal sections share the lifecycle projection`() {
        val source = File("src/jvmMain/kotlin/com/qianyan/app/desktop/ui/workspace/ContextInspector.kt").readText()
        val count = Regex("sessionProposalItems\\(").findAll(source).count()
        assertTrue(count >= 2, "两个「本会话提案」区必须共用 sessionProposalItems 投影，实测调用 $count 处")
    }
}
