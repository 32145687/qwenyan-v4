package com.qianyan.app.desktop

import com.qianyan.app.desktop.ui.userFacingErrorText
import com.qianyan.app.desktop.ui.userFacingMessageText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 作者界面不展示内部异常类名 / JSON 细节 / runId。 */
class ErrorTextTest {

    @Test
    fun `planner parse failure becomes actionable Chinese without internals`() {
        val raw = "InvalidPlanningOutput(detail=Planner 输出无法解析: illegal json or wrong field type: Unexpected ...)"
        val text = userFacingErrorText(raw) ?: error("必须给出可读文案")
        assertTrue("无法解析" in text, "必须说明格式问题：$text")
        listOf("InvalidPlanningOutput", "json", "Unexpected", "detail=").forEach {
            assertFalse(it.lowercase() in text.lowercase(), "不得泄露内部细节：$it in $text")
        }
    }

    @Test
    fun `missing focus chapter and provider errors map to readable hints`() {
        assertTrue("章节" in (userFacingErrorText("MISSING_FOCUS_CHAPTER") ?: ""))
        assertTrue("API Key" in (userFacingErrorText("ProviderAuthenticationFailed(401)") ?: ""))
        assertTrue("超时" in (userFacingErrorText("ProviderException: timeout") ?: ""))
    }

    @Test
    fun `unknown technical text falls back to a generic sentence`() {
        assertEquals("执行失败，请重试。", userFacingErrorText("NullPointerException at Foo.kt:42"))
    }

    @Test
    fun `already human readable error keeps its reason`() {
        assertEquals("执行失败：磁盘空间不足", userFacingErrorText("磁盘空间不足"))
    }

    @Test
    fun `assistant cancellation message drops run id`() {
        assertEquals(
            "已由作者中止本次任务。",
            userFacingMessageText("已由作者中止（runId=c7a313eb-79c0-471d-ae05-a63f1e11afdb）"),
        )
    }
}
