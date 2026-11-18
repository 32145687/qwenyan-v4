package com.qianyan.app.desktop

import com.qianyan.app.desktop.ui.write.WriterController
import com.qianyan.app.desktop.ui.write.WriterFailureAction
import com.qianyan.application.error.ApplicationError
import com.qianyan.application.error.ApplicationException
import com.qianyan.application.usecase.workflow.ChapterPhase
import com.qianyan.application.usecase.workflow.ChapterWorkflowGateway
import com.qianyan.application.usecase.workflow.ChapterWorkflowProgress
import com.qianyan.application.usecase.writing.WriterChapterContext
import com.qianyan.application.usecase.writing.WriterGateway
import com.qianyan.model.ChapterId
import com.qianyan.model.DraftId
import com.qianyan.model.NovelId
import com.qianyan.model.VariantId
import com.qianyan.model.VariantScope
import com.qianyan.model.story.Chapter
import com.qianyan.model.workingdraft.WorkingDraftId
import com.qianyan.model.writing.Draft
import com.qianyan.model.writing.DraftStatus
import com.qianyan.model.workflow.WorkflowKind
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.datetime.Clock

/**
 * DSH-07R · 创作页流式增量（候选区显示缓冲）。
 *
 *  - 3 段增量依次进入 [com.qianyan.app.desktop.ui.write.WriterUiState.streamingPreview]；
 *  - 正常结束清空，正文 [com.qianyan.app.desktop.ui.write.WriterUiState.draftContent] 不变；
 *  - 断流保留已收文本 + 失败条「生成中断，已保留 N 字」+ 重试动作；
 *  - 写页源码守卫：增量只渲染在候选区、带光标，编辑器绑定不变。
 */
class DesktopWriterStreamingTest {

    private val novelId = NovelId("novel-dsh07r")
    private val chapterId = ChapterId("chapter-dsh07r")

    private fun chapter() = Chapter(
        chapterId = chapterId,
        novelId = novelId,
        title = "第 1 章 · 流式验证",
        order = 1,
        createdAt = Clock.System.now(),
    )

    private fun controller(gateway: WriterGateway, workflow: ChapterWorkflowGateway): WriterController =
        WriterController(
            novelId = novelId,
            chapter = chapter(),
            gateway = gateway,
            workflow = workflow,
            scope = CoroutineScope(Dispatchers.Default),
            ioDispatcher = Dispatchers.Default,
        )

    private fun awaitUntil(what: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 5_000
        while (!condition()) {
            if (System.currentTimeMillis() > deadline) fail("等待超时：$what")
            Thread.sleep(10)
        }
    }

    @Test
    fun `streaming preview updates across deltas then clears on success`() {
        val gateway = StreamingGateway(Mode.SUCCESS)
        val controller = controller(gateway, StubWorkflow(ChapterPhase.NOT_STARTED))
        controller.load()
        awaitUntil("加载完成") { controller.uiState.value.isLoaded }

        controller.continueWriting()
        assertTrue(gateway.deltasSent.await(5, TimeUnit.SECONDS), "假网关必须发出 3 段增量")
        awaitUntil("三段增量累积") {
            controller.uiState.value.streamingPreview == "第一段第二段第三段"
        }

        gateway.release.countDown()
        awaitUntil("生成结束") { !controller.uiState.value.isGenerating }

        assertNull(controller.uiState.value.streamingPreview, "终态必须清空增量缓冲")
        assertEquals("原文", controller.uiState.value.draftContent, "正文缓冲不得被增量改写")
        assertEquals(0, gateway.saveCalls, "增量不得触发任何保存")
    }

    @Test
    fun `interrupted stream keeps received text and exposes retry`() {
        val gateway = StreamingGateway(Mode.INTERRUPT)
        val controller = controller(gateway, StubWorkflow(ChapterPhase.NOT_STARTED))
        controller.load()
        awaitUntil("加载完成") { controller.uiState.value.isLoaded }

        controller.continueWriting()
        assertTrue(gateway.deltasSent.await(5, TimeUnit.SECONDS))
        awaitUntil("三段增量累积") {
            controller.uiState.value.streamingPreview == "第一段第二段第三段"
        }

        gateway.release.countDown()
        awaitUntil("生成失败收敛") { !controller.uiState.value.isGenerating }

        val state = controller.uiState.value
        assertEquals("第一段第二段第三段", state.streamingPreview, "断流必须保留已收文本")
        val failure = assertNotNull(state.failure, "断流必须出现失败条")
        assertTrue(failure.startsWith("生成中断，已保留 9 字"), "失败条必须写明保留字数：$failure")
        assertEquals(WriterFailureAction.CONTINUE_WRITING, state.failureAction, "重试必须回到原动作")
        assertEquals("原文", state.draftContent, "断流不得改正文")
        assertEquals(0, gateway.saveCalls, "断流不得产生保存")
    }

    @Test
    fun `write page renders streaming preview in candidate area only`() {
        val page = File("src/jvmMain/kotlin/com/qianyan/app/desktop/ui/pages/WritePage.kt")
        assertTrue(page.isFile, "找不到桌面正文页源码：$page")
        val code = page.readText()

        assertTrue("streamingPreview" in code, "候选区必须读取 streamingPreview")
        assertTrue("▍" in code, "增量文本必须带光标")
        assertTrue("AI 正在生成" in code, "增量区必须有明确标题（尚未写入正文）")
        assertTrue(
            "value = ui.draftContent" in code,
            "正文编辑器仍绑定 draftContent：增量只进候选区，不改编辑器",
        )
    }

    private enum class Mode { SUCCESS, INTERRUPT }

    private class StreamingGateway(private val mode: Mode) : WriterGateway {
        val deltasSent = CountDownLatch(1)
        val release = CountDownLatch(1)
        var saveCalls = 0

        override fun loadContext(
            novelId: NovelId,
            variantId: VariantId?,
            chapterId: ChapterId,
        ): WriterChapterContext = WriterChapterContext(
            novelId = novelId,
            novelTitle = "DSH-07R 测试作品",
            chapterId = chapterId,
            chapterTitle = "第 1 章 · 流式验证",
            draft = existingDraft(novelId, chapterId),
            phase = ChapterPhase.NOT_STARTED,
            waitingForUser = false,
        )

        override fun saveContent(draftId: DraftId, content: String): Draft {
            saveCalls += 1
            error("流式显示不得保存正文")
        }

        override fun saveFirstDraft(chapterId: ChapterId, content: String): Draft {
            saveCalls += 1
            error("流式显示不得保存首稿")
        }

        override fun continueWriting(
            novelId: NovelId,
            variantId: VariantId?,
            chapterId: ChapterId,
        ): ChapterWorkflowProgress = continueWriting(novelId, variantId, chapterId, null)

        override fun continueWriting(
            novelId: NovelId,
            variantId: VariantId?,
            chapterId: ChapterId,
            onDelta: ((String) -> Unit)?,
        ): ChapterWorkflowProgress {
            onDelta?.invoke("第一段")
            onDelta?.invoke("第二段")
            onDelta?.invoke("第三段")
            deltasSent.countDown()
            release.await()
            if (mode == Mode.INTERRUPT) {
                throw ApplicationException(ApplicationError.ProviderUnavailable("连接中断"))
            }
            return progress(ChapterPhase.WAITING_CONFIRMATION)
        }

        override fun rewrite(novelId: NovelId, variantId: VariantId?, chapterId: ChapterId): ChapterWorkflowProgress =
            error("本测试不触发改写")

        override fun rejectGate(chapterId: ChapterId): ChapterWorkflowProgress = error("本测试不触发拒绝")

        private fun existingDraft(novelId: NovelId, chapterId: ChapterId): Draft {
            val now = Clock.System.now()
            return Draft(
                draftId = DraftId("draft-dsh07r"),
                novelId = novelId,
                variantId = null,
                scope = VariantScope.ORIGINAL,
                chapterId = chapterId,
                planId = null,
                previousDraftId = null,
                content = "原文",
                format = null,
                status = DraftStatus.WRITTEN,
                createdAt = now,
                updatedAt = now,
            )
        }

        private fun progress(phase: ChapterPhase) = ChapterWorkflowProgress(
            chapterId = ChapterId("chapter-dsh07r"),
            novelId = NovelId("novel-dsh07r"),
            variantId = null,
            phase = phase,
            waitingForUser = phase == ChapterPhase.WAITING_CONFIRMATION,
            revisionCount = 0,
            draftId = null,
        )
    }

    private class StubWorkflow(private val phase: ChapterPhase) : ChapterWorkflowGateway {
        override fun startChapter(
            novelId: NovelId,
            variantId: VariantId?,
            chapterId: ChapterId,
            kind: WorkflowKind,
        ): ChapterWorkflowProgress = error("startChapter 不应被调用")

        override fun advance(chapterId: ChapterId): ChapterWorkflowProgress = error("advance 不应被调用")
        override fun resume(chapterId: ChapterId): ChapterWorkflowProgress = error("resume 不应被调用")

        override fun getChapterProgress(chapterId: ChapterId): ChapterWorkflowProgress = ChapterWorkflowProgress(
            chapterId = chapterId,
            novelId = NovelId("novel-dsh07r"),
            variantId = null,
            phase = phase,
            waitingForUser = phase == ChapterPhase.WAITING_CONFIRMATION,
            revisionCount = 0,
            draftId = null,
        )

        override fun approve(chapterId: ChapterId): ChapterWorkflowProgress = error("approve 不应被调用")
        override fun reject(chapterId: ChapterId): ChapterWorkflowProgress = error("reject 不应被调用")
        override fun proposeRewrite(chapterId: ChapterId, workingDraftId: WorkingDraftId): ChapterWorkflowProgress =
            error("proposeRewrite 不应被调用")

        override fun abandonRound(chapterId: ChapterId): ChapterWorkflowProgress = error("abandonRound 不应被调用")
        override fun continueToNextChapter(chapterId: ChapterId): ChapterWorkflowProgress =
            error("continueToNextChapter 不应被调用")
    }
}
