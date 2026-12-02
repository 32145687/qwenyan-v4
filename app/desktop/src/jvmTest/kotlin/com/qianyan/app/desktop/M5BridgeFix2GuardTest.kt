package com.qianyan.app.desktop

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * BASE-M-5 二发桌面守卫（源码级）：R2 恢复入口改线 + R3 未提交候选呈现接线。
 *
 * 真机故障（M-1 二次执行）：REVISION 在途时「重试接入审批」必拒（proposeRewrite 遇在途步骤
 * → InvalidOperation），且候选正文（WorkingDraft 未提交）在正文页不可见。本守卫钉死两条修复
 * 的接线不回归。
 */
class M5BridgeFix2GuardTest {

    private val agentPage =
        File("src/jvmMain/kotlin/com/qianyan/app/desktop/ui/pages/AgentPage.kt").readText()
    private val writePage =
        File("src/jvmMain/kotlin/com/qianyan/app/desktop/ui/pages/WritePage.kt").readText()
    private val writer =
        File("src/jvmMain/kotlin/com/qianyan/app/desktop/ui/write/WriterController.kt").readText()
    private val uiState =
        File("src/jvmMain/kotlin/com/qianyan/app/desktop/ui/write/WriterUiState.kt").readText()

    @Test
    fun `unbridged revision pending state resumes workflow instead of retrying bridge`() {
        assertTrue(
            "ChapterPhase.REVISING" in agentPage,
            "UNBRIDGED 分支必须以 durable 工作流进度投影（REVISING）判定恢复入口",
        )
        assertTrue(
            "workflowFacade.resume(taskChapterId)" in agentPage,
            "REVISING 态必须改调 workflowFacade.resume（runForward 驱动 REVISION 收敛）",
        )
        assertTrue(
            "继续推进修订（REVISION）" in agentPage,
            "REVISING 态必须呈现明确的恢复入口文案",
        )
        // 分支顺序守卫：resume 分支必须在 retryAgentBridge 之前判定（否则在途步骤仍走必拒路径）
        val resumeAt = agentPage.indexOf("workflowFacade.resume(taskChapterId)")
        val retryAt = agentPage.indexOf("state.retryAgentBridge()")
        assertTrue(resumeAt > 0 && retryAt > resumeAt, "resume 分支必须先于 retryAgentBridge 判定")
    }

    @Test
    fun `uncommitted working candidate is surfaced on the write page`() {
        assertTrue(
            "workingCandidatePreview" in uiState,
            "WriterUiState 必须携带未提交候选预览字段（与 streamingPreview 语义分离）",
        )
        assertTrue(
            "workingCandidatePreview = workflow.workingCandidatePreview(chapterId)" in writer,
            "WriterController 必须从 facade 取未提交候选预览（读路径接线）",
        )
        assertTrue(
            "workingCandidatePreview = loaded.workingCandidatePreview" in writer,
            "WriterController 必须把预览复制进 UI 状态（applyContext 接线）",
        )
        assertTrue("未提交候选 · 预览" in writePage, "正文页必须呈现未提交候选预览块")
        assertTrue(
            "候选完整内容以正式审批为准" in writePage,
            "预览块必须标注「以正式审批为准」，不得伪装为已提交正文",
        )
        assertTrue(
            "ui.streamingPreview == null && !ui.waitingForUser" in writePage,
            "预览块只在无流式、非人工门时呈现（避免与正式审批界面竞争）",
        )
    }
}
