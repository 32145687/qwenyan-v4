package com.qianyan.app.desktop

import com.qianyan.app.desktop.ui.write.WriterTaskStatus
import com.qianyan.app.desktop.ui.write.WriterUiState
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * M-10（M-8-10-FIX）：已完成章节的操作栏。
 *
 * 已完成章上「继续写」是亮着但无效的主按钮（advance 对 COMPLETED 直接返回）；
 * 改为：已完成分支放既有的「续篇 · 从本章续写下一章」，未完成态逐字不变。
 */
class WriterCompletedChapterActionsTest {

    private val code: String by lazy {
        Files.readString(Path.of("src/jvmMain/kotlin/com/qianyan/app/desktop/ui/pages/WritePage.kt"))
    }

    /* 派生属性真值表：只有 COMPLETED 为 true；未加载为 false。 */
    @Test
    fun `chapter completed truth table`() {
        assertTrue(WriterUiState(taskStatus = WriterTaskStatus.COMPLETED, isLoaded = true).chapterCompleted)
        listOf(
            WriterTaskStatus.IDLE,
            WriterTaskStatus.PLANNING,
            WriterTaskStatus.WRITING,
            WriterTaskStatus.CRITIQUE,
            WriterTaskStatus.REVISION,
            WriterTaskStatus.WAITING_CONFIRMATION,
            WriterTaskStatus.UPDATING_STORY,
            WriterTaskStatus.FAILED,
        ).forEach { status ->
            assertFalse(
                WriterUiState(taskStatus = status, isLoaded = true).chapterCompleted,
                "$status 不得被视为已完成",
            )
        }
        assertFalse(
            WriterUiState(taskStatus = WriterTaskStatus.COMPLETED, isLoaded = false).chapterCompleted,
            "未加载时不得视为已完成",
        )
    }

    /* 源码守卫：未完成态的「继续写」原行保留；已完成分支用 onContinueNext 且不含「继续写」。 */
    @Test
    fun `completed branch uses continue next and unfinished branch keeps continue writing`() {
        assertTrue(
            "ActionButton(\"继续写\", ActionLevel.PRIMARY, ui.canGenerate, onContinue)" in code,
            "未完成态的「继续写」必须原样保留（只移动位置/加分支，不改语义）",
        )

        val completedBranch = code.substringAfter("if (ui.chapterCompleted) {").substringBefore("} else {")
        assertTrue("onContinueNext" in completedBranch, "已完成分支必须使用续篇回调 onContinueNext：$completedBranch")
        assertTrue("续篇 · 从本章续写下一章" in completedBranch, "已完成分支必须呈现续篇主操作")
        assertFalse(
            "继续写" in completedBranch,
            "已完成分支不得再出现「继续写」：$completedBranch",
        )
    }
}
