package com.qianyan.application.usecase.agent

import com.qianyan.model.novelagent.NovelAgentErrorCodes
import com.qianyan.model.novelagent.NovelAgentRequest
import com.qianyan.model.session.ConversationRole
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * M-25-FIX · 落库文案写入侧清洗回归。
 *
 * M-18 对账事实：M-19-FIX 只清洗了 UI 显示面，落库文案仍是旧形态——
 * AgentConversationMessage.content 与 Activity.error 仍存
 * 「该任务类型需要 activeChapterId（I11 不自行创建章节）」原文。
 *
 * 本用例锁写入侧三件事：
 *  a. 失败摘要（desktop 原样落库的文本，Common.kt:720 `text = result.summary` →
 *     :737 `conversations.append(...)` 契约）不含 activeChapterId / I11、含章节句；
 *  b. 同一失败的 EXECUTE Activity.error 同断言；
 *  c. 护栏：NovelAgentFailure.detail 仍为原文——清洗不丢诊断。
 */
class AgentMessageSanitizeTest {

    private val focusSentence = "这个任务需要先选中一个章节。请在左侧选择章节后再试。"

    @Test
    fun `missing focus chapter failure summary and persisted content carry no internal words`() {
        val f = novelAgentFixture()
        try {
            val w = seedNovelWorld(f)
            val result = f.app.novelAgent.run(request(w, "写第一章正文", activeChapterId = null))

            assertEquals(NovelAgentErrorCodes.MISSING_FOCUS_CHAPTER, result.failure?.code)

            // a-1：summary（落库 content 的来源文本）不含内部词、含章节句
            val summary = result.summary
            assertFalse(
                "activechapterid" in summary.lowercase(),
                "summary 不得含 activeChapterId：$summary",
            )
            assertFalse("I11" in summary, "summary 不得含 I11：$summary")
            assertTrue(summary.contains(focusSentence), "summary 必须含章节句：$summary")

            // a-2：落库断言——按 desktop 落库契约（Common.kt:720/737：text = result.summary 原样 append）
            //     写入真实内存 SQLite 后读回，断言持久化行
            val novelId = w.novelId
            f.app.conversations.append(w.projectId, novelId, ConversationRole.ASSISTANT, summary)
            val stored = assertNotNull(f.app.conversations.listByNovel(novelId).lastOrNull())
            assertEquals(summary, stored.content, "落库 content 必须与 summary 原样一致")
            assertFalse(
                "activechapterid" in stored.content.lowercase(),
                "落库 content 不得含 activeChapterId：${stored.content}",
            )
            assertFalse("I11" in stored.content, "落库 content 不得含 I11：${stored.content}")
            assertTrue(stored.content.contains(focusSentence), "落库 content 必须含章节句：${stored.content}")
        } finally {
            f.close()
        }
    }

    @Test
    fun `missing focus chapter failure activity error carries no internal words`() {
        val f = novelAgentFixture()
        try {
            val w = seedNovelWorld(f)
            val result = f.app.novelAgent.run(request(w, "写第一章正文", activeChapterId = null))
            val sessionId = assertNotNull(result.sessionId, "缺焦点章节失败应已有会话（M-18 真机形态）")

            val failed = f.app.activities.listBySession(sessionId).filter { it.error != null }
            assertTrue(failed.isNotEmpty(), "失败路径应留下带 error 的 Activity")
            for (act in failed) {
                val error = assertNotNull(act.error)
                assertFalse(
                    "activechapterid" in error.lowercase(),
                    "Activity.error 不得含 activeChapterId：$error",
                )
                assertFalse("I11" in error, "Activity.error 不得含 I11：$error")
                assertTrue(error.contains(focusSentence), "Activity.error 必须含章节句：$error")
            }
        } finally {
            f.close()
        }
    }

    @Test
    fun `guard novel agent failure detail keeps raw diagnostics`() {
        val f = novelAgentFixture()
        try {
            val w = seedNovelWorld(f)
            val result = f.app.novelAgent.run(request(w, "写第一章正文", activeChapterId = null))

            // c：清洗只作用于用户可见 summary / error 文案，诊断原文保留不动
            val detail = assertNotNull(result.failure?.detail)
            assertTrue(
                detail.contains("activeChapterId"),
                "NovelAgentFailure.detail 必须保留诊断原文：$detail",
            )
        } finally {
            f.close()
        }
    }

    @Test
    fun `unknown code failure summary keeps original text unchanged`() {
        val f = novelAgentFixture()
        try {
            seedNovelWorld(f)
            val result = f.app.novelAgent.run(
                NovelAgentRequest(
                    projectId = com.qianyan.model.ProjectId("p-missing"),
                    userIntent = "继续写第一章",
                    activeChapterId = null,
                ),
            )
            assertEquals(NovelAgentErrorCodes.PROJECT_NOT_FOUND, result.failure?.code)
            // e：未知码保持现状原样（不建大翻译体系）
            assertEquals(
                "运行失败（PROJECT_NOT_FOUND）：Project 不存在: p-missing",
                result.summary,
                "未知码 summary 必须原样",
            )
        } finally {
            f.close()
        }
    }
}
