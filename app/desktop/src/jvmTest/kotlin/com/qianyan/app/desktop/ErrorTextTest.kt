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

    // ---------- M-9-FIX：失败不得呈现为中止、原始报错不得直出 ----------

    private val legacyFailureSummary =
        "运行中止（EXECUTION_FAILED）：InvalidPlanningOutput(detail=Planner 输出无法解析: " +
            "illegal json or wrong field type: Unexpected EOF after parsing, but had \" instead " +
            "at path: \$ JSON input: {\"chapterPlan\":…})"

    @Test
    fun `legacy abort prefixed failure summary never reads as cancellation`() {
        val text = userFacingMessageText(legacyFailureSummary)
        assertFalse("中止" in text, "失败摘要不得呈现为中止：$text")
        listOf("InvalidPlanningOutput", "detail=", "JSON", "EXECUTION_FAILED").forEach {
            assertFalse(it.lowercase() in text.lowercase(), "不得泄露内部细节：$it in $text")
        }
        assertTrue("无法解析" in text, "必须保留可行动的原因：$text")
    }

    @Test
    fun `new failure summary translates to executable failure phrase in both entry points`() {
        val raw = "运行失败（PROJECT_NOT_FOUND）：Project 不存在"
        assertEquals("执行失败：Project 不存在", userFacingMessageText(raw))
        assertEquals("执行失败：Project 不存在", userFacingErrorText(raw))
        listOf("PROJECT_NOT_FOUND", "中止").forEach {
            assertFalse(it in userFacingMessageText(raw), "不得含 $it")
            assertFalse(it in (userFacingErrorText(raw) ?: ""), "不得含 $it")
        }
    }

    @Test
    fun `failure summary without detail falls back to generic retry sentence`() {
        val text = userFacingErrorText("运行失败（X）") ?: error("必须给出可读文案")
        assertEquals("任务未完成，请重试。", text)
        assertFalse("中止" in text, "无 detail 的失败不得呈现为中止")
    }

    @Test
    fun `error text entry point on legacy summary matches message text`() {
        assertEquals(
            userFacingMessageText(legacyFailureSummary),
            userFacingErrorText(legacyFailureSummary),
        )
    }

    @Test
    fun `chapter hint leak is translated in both entry points`() {
        val detail = "该任务类型需要 activeChapterId（I11 不自行创建章节）"

        assertEquals(
            "这个任务需要先选中一个章节。请在左侧选择章节后再试。",
            userFacingErrorText(detail),
        )
        val message = userFacingMessageText("执行失败：$detail")
        assertEquals("这个任务需要先选中一个章节。请在左侧选择章节后再试。", message)
        assertFalse("activeChapterId" in message, "消息入口不得泄露内部字段：$message")
    }

    @Test
    fun `cancelled session failure never leaks session id`() {
        val messageText = userFacingMessageText("运行失败（SESSION_CANCELLED）：AgentSession 已取消: abc123")
        val errorText = userFacingErrorText("执行失败：AgentSession 已取消: abc123")
            ?: error("必须给出可读文案")

        assertEquals("任务所属的会话已取消，请重新发起任务。", messageText)
        assertEquals("任务所属的会话已取消，请重新发起任务。", errorText)
        assertFalse("abc123" in messageText, "消息入口不得泄露会话内部 ID：$messageText")
        assertFalse("abc123" in errorText, "错误入口不得泄露会话内部 ID：$errorText")
    }

    @Test
    fun `only author cancellation path ever contains abort wording`() {
        val results = listOf(
            userFacingMessageText(legacyFailureSummary),
            userFacingMessageText("运行失败（PROJECT_NOT_FOUND）：Project 不存在"),
            userFacingErrorText(legacyFailureSummary) ?: "",
            userFacingErrorText("运行失败（X）") ?: "",
        )
        results.forEach { assertFalse("中止" in it, "失败路径不得出现中止：$it") }
        assertTrue(
            "中止" in userFacingMessageText("已由作者中止（runId=abc）"),
            "作者中止路径必须保留中止字样（唯一合法出现处）",
        )
    }

    // ---------- M-33：HTTP 状态码必须按词边界判定（UUID 内的 429 不得误判限流） ----------

    /** 49 号 O-2 实锤：InvalidContinuationSource 的 Draft UUID 含 …53142931…，裸子串会误命中 429。 */
    private val continuationSourceError =
        "InvalidContinuationSource(detail=continuation reference 指向 Draft(53142931-e93c-4e3b-9dc9-cd643ba24593)，" +
            "但 Chapter(cf070563-63e0-44f9-96b8-8d7c08a1c86e) 当前 Canonical carrier 是 " +
            "0c662ee3-ce2b-41fe-82dd-58f5dd592d83；禁止静默换源)"

    @Test
    fun `uuid containing 429 digit run is not translated to rate limit`() {
        val text = userFacingErrorText(continuationSourceError) ?: error("必须给出可读文案")
        assertFalse("调用太频繁" in text, "UUID 内的 429 不得触发限流文案：$text")
        assertFalse("429" in text, "文案不得回显原始状态码：$text")
    }

    @Test
    fun `real http 429 still maps to rate limit`() {
        listOf(
            "ProviderException: HTTP 429 Too Many Requests",
            "429",
            "status=429",
            "ProviderRateLimitExceeded",
        ).forEach { raw ->
            val text = userFacingErrorText(raw) ?: error("必须给出可读文案：$raw")
            assertTrue("调用太频繁" in text, "真 429 必须译限流句：$raw → $text")
        }
    }

    @Test
    fun `auth status codes keep word boundary semantics`() {
        listOf("ProviderAuthenticationFailed(401)", "HTTP 403 Forbidden").forEach { raw ->
            val text = userFacingErrorText(raw) ?: error("必须给出可读文案：$raw")
            assertTrue("API Key" in text, "真 401/403 必须译鉴权句：$raw → $text")
        }
        val longDigit = userFacingErrorText("Draft(54031) failed") ?: ""
        assertFalse("API Key" in longDigit, "长数字内的 403 不得误判鉴权：$longDigit")
    }
}
