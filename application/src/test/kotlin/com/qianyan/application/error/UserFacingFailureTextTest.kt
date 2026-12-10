package com.qianyan.application.error

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * M-25-FIX · 清洗函数单元测试（错误码优先 + detail 兜底 + 未知码原样）。
 *
 * 映射句一致性由 [focusSentenceMatchesDesktopErrorText] 钉住（与 desktop ErrorText.kt 同句逐字）。
 */
class UserFacingFailureTextTest {

    /** desktop ui/ErrorText.kt missing_focus 规则句（M-19 文案，逐字抄录自该文件）。 */
    private val desktopErrorTextSentence = "这个任务需要先选中一个章节。请在左侧选择章节后再试。"

    @Test
    fun `focus sentence matches desktop ErrorText exactly`() {
        assertEquals(desktopErrorTextSentence, UserFacingFailureText.FOCUS_CHAPTER_SENTENCE)
    }

    @Test
    fun `known code maps to focus sentence even with unrelated detail`() {
        assertEquals(
            desktopErrorTextSentence,
            userFacingFailureText("MISSING_FOCUS_CHAPTER", "任意 detail"),
        )
    }

    @Test
    fun `detail containing activeChapterId maps to focus sentence`() {
        assertEquals(
            desktopErrorTextSentence,
            userFacingFailureText(
                "EXECUTION_FAILED",
                "该任务类型需要 activeChapterId（I11 不自行创建章节）",
            ),
        )
    }

    @Test
    fun `detail containing lowercase activechapterid variant maps to focus sentence`() {
        assertEquals(
            desktopErrorTextSentence,
            userFacingFailureText("SOME_CODE", "该任务类型需要 activechapterid（不自行创建章节）"),
        )
    }

    @Test
    fun `unknown code keeps original detail unchanged`() {
        assertEquals(
            "Project 不存在: p-missing",
            userFacingFailureText("PROJECT_NOT_FOUND", "Project 不存在: p-missing"),
        )
    }

    @Test
    fun `empty code with plain detail keeps original`() {
        assertEquals(
            "InvalidPlanningOutput(at offset 3)",
            userFacingFailureText("", "InvalidPlanningOutput(at offset 3)"),
        )
    }
}
