package com.qianyan.application.usecase.writing

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.qianyan.application.di.ApplicationContainer
import com.qianyan.application.error.ApplicationException
import com.qianyan.model.ChapterId
import com.qianyan.model.DraftId
import com.qianyan.model.NovelId
import com.qianyan.model.VariantScope
import com.qianyan.model.writing.Draft
import com.qianyan.model.writing.DraftFormat
import com.qianyan.model.writing.DraftStatus
import com.qianyan.provider.ChatMessage
import com.qianyan.provider.ChatRole
import com.qianyan.provider.FinishReason
import com.qianyan.provider.LLMGateway
import com.qianyan.provider.ProviderException
import com.qianyan.provider.ProviderResponse
import com.qianyan.provider.Usage
import com.qianyan.provider.impl.MockLLMGateway
import com.qianyan.storage.db.QianyanDbFactory
import com.qianyan.storage.db.QianyanDbHandle
import kotlinx.datetime.Clock
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.assertFailsWith

/**
 * M-26 · 修订链可观测性回归（WriterFacade.rewrite 的 AgentSession + Activity 发射）。
 *
 * M-18 S3 库证缺口：「让 Qianyan 修改」修订链执行窗口 Activity 0 行、ToolCallLog 无行，
 * 执行过程不可追溯。本单补既有 I4 Activity 语义发射点（复用 AgentSession + ActivityUseCases，
 * kind 沿用既有词汇 CRITIQUE / REVISION，与 WorkflowStep 相位同名；不造第二套日志）。
 *
 * 断言口径全部读真实 SQLite（file-backed，SQL 投影，照 TaskLifecycleOwnershipTest 先例）。
 */
class RevisionObservabilityTest {

    private data class SessionRow(val id: String, val status: String)
    private data class ActivityRow(val id: String, val sessionId: String, val kind: String, val status: String, val error: String?)

    private fun sessionRows(handle: QianyanDbHandle): List<SessionRow> {
        val connection = (handle.driver as JdbcSqliteDriver).getConnection()
        return connection.createStatement().use { st ->
            st.executeQuery("SELECT session_id, status FROM AgentSession ORDER BY created_at, rowid").use { rs ->
                buildList { while (rs.next()) add(SessionRow(rs.getString(1), rs.getString(2))) }
            }
        }
    }

    private fun activityRows(handle: QianyanDbHandle): List<ActivityRow> {
        val connection = (handle.driver as JdbcSqliteDriver).getConnection()
        return connection.createStatement().use { st ->
            st.executeQuery("SELECT activity_id, session_id, kind, status, error FROM Activity ORDER BY started_at, rowid").use { rs ->
                buildList {
                    while (rs.next()) {
                        add(ActivityRow(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5)))
                    }
                }
            }
        }
    }

    /** file-backed 容器（同 URL 可二次打开做 SQL 投影），结束后删除临时库（照 TaskLifecycleOwnershipTest 先例）。 */
    private fun withEnv(gateway: LLMGateway, block: (ApplicationContainer, QianyanDbHandle) -> Unit) {
        val tmp = Files.createTempFile("qianyan-m26", ".db")
        val handle = QianyanDbFactory.open("jdbc:sqlite:$tmp")
        try {
            block(ApplicationContainer.fromDriver(handle.driver, analysisGateway = gateway), handle)
        } finally {
            runCatching { (handle.driver as JdbcSqliteDriver).getConnection().close() }
            Files.deleteIfExists(tmp)
        }
    }

    private data class Seeded(val novelId: NovelId, val chapterId: ChapterId)

    private fun seed(app: ApplicationContainer): Seeded {
        val novelId = app.novels.createOriginal(title = "M-26 修订观测")
        app.projects.openProject(novelId)
        val chapter = app.chapters.createNextChapter(title = "第一章", novelId = novelId)
        val now = Clock.System.now()
        app.draftRepository.save(
            Draft(
                draftId = DraftId("m26-base"),
                novelId = novelId, variantId = null, scope = VariantScope.ORIGINAL,
                chapterId = chapter.chapterId,
                content = "原正文",
                format = DraftFormat.CONTROLLED_MARKDOWN,
                status = DraftStatus.DRAFTING,
                createdAt = now, updatedAt = now,
            ),
        )
        return Seeded(novelId, chapter.chapterId)
    }

    private fun answer(body: String): ProviderResponse = ProviderResponse(
        message = ChatMessage(ChatRole.ASSISTANT, buildJsonObject { put("answer", body) }.toString()),
        usage = Usage(1, 1, 2),
        finishReason = FinishReason.STOP,
    )

    private fun okGateway(): MockLLMGateway = MockLLMGateway { req ->
        val system = req.messages.first { it.role == ChatRole.SYSTEM }.content
        when {
            "StoryWriterAgent" in system -> answer("""{"content":"AI 生成正文"}""")
            "StoryRevisionAgent" in system -> answer("""{"content":"AI 修订正文"}""")
            "StoryCriticAgent" in system -> answer("""{"passed":true}""")
            else -> answer("""{"chapterGoal":"推进主线"}""")
        }
    }

    /** 评审抛错（keyword 命中形态，M-18 泄露行同形文案——校验 Activity.error 经 userFacingFailureText 清洗）。 */
    private fun criticKeywordFailsGateway(): MockLLMGateway = MockLLMGateway { req ->
        val system = req.messages.first { it.role == ChatRole.SYSTEM }.content
        if ("StoryCriticAgent" in system) {
            throw ProviderException.Timeout("该任务类型需要 activeChapterId（I11 不自行创建章节）")
        }
        when {
            "StoryWriterAgent" in system -> answer("""{"content":"AI 生成正文"}""")
            "StoryRevisionAgent" in system -> answer("""{"content":"AI 修订正文"}""")
            else -> answer("""{"chapterGoal":"推进主线"}""")
        }
    }

    /** 修订抛错（同 keyword 命中形态）。 */
    private fun revisionKeywordFailsGateway(): MockLLMGateway = MockLLMGateway { req ->
        val system = req.messages.first { it.role == ChatRole.SYSTEM }.content
        if ("StoryRevisionAgent" in system) {
            throw ProviderException.Timeout("该任务类型需要 activeChapterId（I11 不自行创建章节）")
        }
        when {
            "StoryWriterAgent" in system -> answer("""{"content":"AI 生成正文"}""")
            "StoryCriticAgent" in system -> answer("""{"passed":true}""")
            else -> answer("""{"chapterGoal":"推进主线"}""")
        }
    }

    /* a. 成功路径：AgentSession 1 + Activity CRITIQUE/REVISION 各一（COMPLETED）+ 会话 COMPLETED */
    @Test
    fun `rewrite emits session and activities for critique and revision`() {
        withEnv(okGateway()) { app, handle ->
            val seeded = seed(app)

            app.writerGateway.rewrite(seeded.novelId, null, seeded.chapterId)

            val sessions = sessionRows(handle)
            assertEquals(1, sessions.size, "一次修订链应产生 1 个 AgentSession，实测 $sessions")
            assertEquals("COMPLETED", sessions.single().status, "成功路径会话必须收敛 COMPLETED")
            val activities = activityRows(handle)
            assertTrue(activities.size >= 2, "修订链 Activity 至少 CRITIQUE / REVISION 各一，实测 $activities")
            val byKind = activities.associateBy { it.kind }
            val critique = byKind["CRITIQUE"] ?: error("缺少 kind=CRITIQUE 的 Activity：$activities")
            val revision = byKind["REVISION"] ?: error("缺少 kind=REVISION 的 Activity：$activities")
            assertEquals("COMPLETED", critique.status, "CRITIQUE Activity 必须 COMPLETED")
            assertEquals("COMPLETED", revision.status, "REVISION Activity 必须 COMPLETED")
            listOf(critique, revision).forEach {
                assertEquals(sessions.single().id, it.sessionId, "Activity 必须归属本次修订链会话")
                assertTrue(it.error == null, "成功路径 Activity 不应有 error：$it")
            }
        }
    }

    /* b1. 失败路径（评审抛错）：CRITIQUE Activity fail（error 经 userFacingFailureText 清洗）+ 会话 fail + 原异常仍 throw */
    @Test
    fun `critique failure fails activity with sanitized error and fails session`() {
        withEnv(criticKeywordFailsGateway()) { app, handle ->
            val seeded = seed(app)

            val ex = assertFailsWith<ApplicationException> {
                app.writerGateway.rewrite(seeded.novelId, null, seeded.chapterId)
            }
            // 护栏：原异常仍 throw，诊断原文保留（keyword 不丢）
            assertTrue(
                ex.message.orEmpty().contains("activeChapterId") || ex.toString().contains("activeChapterId"),
                "原异常必须原样上抛且诊断原文保留：$ex",
            )

            val sessions = sessionRows(handle)
            assertEquals(1, sessions.size, "失败路径同样只产生 1 个 AgentSession")
            assertEquals("FAILED", sessions.single().status, "失败路径会话必须收敛 FAILED")
            val activities = activityRows(handle)
            val critique = activities.firstOrNull { it.kind == "CRITIQUE" } ?: error("缺少 CRITIQUE Activity：$activities")
            assertEquals("FAILED", critique.status, "评审抛错时 CRITIQUE Activity 必须 fail")
            val error = critique.error.orEmpty()
            assertTrue(error.contains("这个任务需要先选中一个章节。请在左侧选择章节后再试。"), "Activity.error 必须经清洗给章节句：$error")
            assertFalse("activechapterid" in error.lowercase(), "Activity.error 不得含 activeChapterId：$error")
            assertFalse("I11" in error, "Activity.error 不得含 I11：$error")
        }
    }

    /* b2. 失败路径（修订抛错）：REVISION Activity fail + 会话 fail + 原异常仍 throw */
    @Test
    fun `revision failure fails activity with sanitized error and fails session`() {
        withEnv(revisionKeywordFailsGateway()) { app, handle ->
            val seeded = seed(app)

            val ex = assertFailsWith<ApplicationException> {
                app.writerGateway.rewrite(seeded.novelId, null, seeded.chapterId)
            }
            assertTrue(
                ex.message.orEmpty().contains("activeChapterId") || ex.toString().contains("activeChapterId"),
                "原异常必须原样上抛且诊断原文保留：$ex",
            )

            val sessions = sessionRows(handle)
            assertEquals("FAILED", sessions.single().status, "失败路径会话必须收敛 FAILED")
            val activities = activityRows(handle)
            val critique = activities.firstOrNull { it.kind == "CRITIQUE" }
            assertEquals("COMPLETED", critique?.status, "评审成功时 CRITIQUE Activity 应 COMPLETED：$activities")
            val revision = activities.firstOrNull { it.kind == "REVISION" } ?: error("缺少 REVISION Activity：$activities")
            assertEquals("FAILED", revision.status, "修订抛错时 REVISION Activity 必须 fail")
            val error = revision.error.orEmpty()
            assertTrue(error.contains("这个任务需要先选中一个章节。请在左侧选择章节后再试。"), "Activity.error 必须经清洗给章节句：$error")
            assertFalse("activechapterid" in error.lowercase(), "Activity.error 不得含 activeChapterId：$error")
        }
    }
}
