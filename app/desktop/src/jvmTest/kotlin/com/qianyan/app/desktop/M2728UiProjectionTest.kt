package com.qianyan.app.desktop

import com.qianyan.app.desktop.ui.hasInFlightSession
import com.qianyan.app.desktop.ui.hasRunningActivity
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
    fun `continue chain signals are detected as running work`() {
        // M-28-FIX-2：判定源换 M-26 族观测信号——进行态会话 / 运行中活动即为在途
        assertTrue(hasInFlightSession(listOf("ACTIVE")), "ACTIVE 会话为在途")
        assertTrue(hasInFlightSession(listOf("CREATED")), "CREATED 会话为在途（两步法第一步）")
        assertTrue(hasRunningActivity(listOf("RUNNING")), "RUNNING 活动为在途")
        assertTrue(hasRunningWork(listOf("ACTIVE"), emptyList(), postCommitPending = false))
        assertTrue(hasRunningWork(emptyList(), listOf("RUNNING"), postCommitPending = false))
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
        assertFalse(hasInFlightSession(listOf("COMPLETED", "FAILED", "CANCELLED", "PAUSED")))
        assertFalse(hasRunningActivity(listOf("COMPLETED", "FAILED", "CANCELLED")))
        assertFalse(hasRunningWork(listOf("COMPLETED"), listOf("COMPLETED"), postCommitPending = false))
    }

    /* ---------------- M-28-FIX-2：判定源换「进行态会话 / 运行中活动」 ---------------- */

    /**
     * 44 号 O-1 症状①（常驻误报）：历史遗留的非终态 Workflow / Step 不得让状态栏常驻「任务 运行中」。
     * 新判定源不再接收 Workflow/Step 状态（结构性免疫）；此处给「无会话 / 无活动 / 无后台收尾」⇒ false。
     */
    @Test
    fun `zombie legacy workflow steps do not keep status running`() {
        assertFalse(
            hasRunningWork(emptyList(), emptyList(), postCommitPending = false),
            "仅历史遗留非终态 Workflow/Step（无进行态会话 / 运行中活动 / 后台收尾）不得判为运行中",
        )
    }

    /** 44 号 O-1 症状②（终态不回落）：链收敛后会话/活动均为终态 ⇒ 必须回落为 false。 */
    @Test
    fun `terminal chain falls back to idle`() {
        assertFalse(
            hasRunningWork(
                listOf("COMPLETED", "CANCELLED"),
                listOf("COMPLETED", "FAILED"),
                postCommitPending = false,
            ),
            "链收敛（会话/活动终态、无后台收尾）必须回落为不显示运行中",
        )
    }

    /** 护栏：后台收尾链（postCommitPending）口径不变，仍判运行中。 */
    @Test
    fun `guard post commit pending still counts as running`() {
        assertTrue(hasRunningWork(emptyList(), emptyList(), postCommitPending = true))
    }

    /** 接线守卫：detectRunningWork 必须只经会话/活动信号（Workflow/Step 相位源已移除）。 */
    @Test
    fun `status running source uses session and activity signals`() {
        val source = File("src/jvmMain/kotlin/com/qianyan/app/desktop/ui/Common.kt").readText()
        val body = source.substringAfter("internal fun detectRunningWork")
            .substringBefore("状态 → 用户语言标签")
        assertTrue("sessionsOfProject" in body, "M-28-FIX-2：状态栏运行态必须经进行态会话查询")
        assertTrue("activities.listByProject" in body, "M-28-FIX-2：状态栏运行态必须经运行中活动查询")
        assertTrue("postCommitState" in body, "后台收尾链口径必须保留")
        assertFalse(
            "getChapterProgress" in body,
            "M-28-FIX-2：Workflow/Step 相位源必须从运行态判定中移除（历史僵尸 Step 免疫）",
        )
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

    /* ---------------- M-32：运行态重算必须随创作页任务链触发 ---------------- */

    /**
     * 49 号 S3 FAIL 的根因守卫：runningWorkPresent 的重算 LaunchedEffect 若不含创作页任务链 busy，
     * 链进行中不会重算 ⇒ 状态栏永远不会出现「任务 运行中」。
     */
    @Test
    fun `status running recompute is triggered by agent task chain`() {
        val source = File("src/jvmMain/kotlin/com/qianyan/app/desktop/Main.kt").readText()
        val effect = source.substringAfter("LaunchedEffect(state.novel?.novelId")
            .substringBefore("state.runningWorkPresent")
        assertTrue(
            "state.busy" in effect,
            "M-32：runningWorkPresent 重算键必须包含创作页任务链（state.busy），" +
                "否则链进行中状态栏不重算、永不显示「任务 运行中」；实测键 = $effect",
        )
    }

    /** 显示护栏（M-32 判定点 a/b 的投影侧）：运行中 ⇒ 合入「运行中」；终态 ⇒ 回落原文案。 */
    @Test
    fun `running work shows running text then falls back to completed`() {
        assertEquals("运行中", runningTaskText("完成", true), "链进行中必须显示「运行中」")
        assertEquals("完成", runningTaskText("完成", false), "链结束后必须回落为「完成」")
    }
}
