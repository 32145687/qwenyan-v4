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
 * M-26B · 创作链入口可观测性回归（WriterFacade.continueWriting 的 AgentSession + Activity 发射）。
 *
 * M-26 读码申报的同族缺口：「继续写 / 续篇」链直调 workflow.startChapter / workflow.advance，
 * 无 AgentSession / Activity 发射。照 M-26 修法补既有 I4 语义发射点（kind 沿用既有词汇
 * PLANNING / WRITING，与 WorkflowStep 相位同名；推进结果相位记入 summary）。
 *
 * 断言口径全部读真实 SQLite（file-backed，SQL 投影，照 RevisionObservabilityTest 先例）。
 */
class WriteObservabilityTest {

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
            st.executeQuery("SELECT activity_id, session_id, kind, status, error, summary FROM Activity ORDER BY started_at, rowid").use { rs ->
                buildList {
                    while (rs.next()) {
                        add(ActivityRow(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5)))
                    }
                }
            }
        }
    }

    /** 活动 summary 投影（推进结果相位断言用）。 */
    private fun activitySummaries(handle: QianyanDbHandle): List<Pair<String, String>> {
        val connection = (handle.driver as JdbcSqliteDriver).getConnection()
        return connection.createStatement().use { st ->
            st.executeQuery("SELECT kind, summary FROM Activity ORDER BY started_at, rowid").use { rs ->
                buildList { while (rs.next()) add(rs.getString(1) to (rs.getString(2) ?: "")) }
            }
        }
    }

    private fun withEnv(gateway: LLMGateway, block: (ApplicationContainer, QianyanDbHandle) -> Unit) {
        val tmp = Files.createTempFile("qianyan-m26b", ".db")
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
        val novelId = app.novels.createOriginal(title = "M-26B 创作观测")
        app.projects.openProject(novelId)
        val chapter = app.chapters.createNextChapter(title = "第一章", novelId = novelId)
        val now = Clock.System.now()
        app.draftRepository.save(
            Draft(
                draftId = DraftId("m26b-base"),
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
            "StoryCriticAgent" in system -> answer("""{"passed":true}""")
            else -> answer("""{"chapterGoal":"推进主线"}""")
        }
    }

    /** 创作驱动抛错（M-18 同形 keyword 文案——校验 Activity.error 清洗 + 诊断原文 throw）。 */
    private fun writerKeywordFailsGateway(): MockLLMGateway = MockLLMGateway { req ->
        val system = req.messages.first { it.role == ChatRole.SYSTEM }.content
        if ("StoryWriterAgent" in system) {
            throw ProviderException.Timeout("该任务类型需要 activeChapterId（I11 不自行创建章节）")
        }
        when {
            "StoryCriticAgent" in system -> answer("""{"passed":true}""")
            else -> answer("""{"chapterGoal":"推进主线"}""")
        }
    }

    /* a. 成功路径：NOT_STARTED 章 = PLANNING + WRITING 两条；已启动章 = WRITING 一条；会话 COMPLETED */
    @Test
    fun `continue writing emits session and driver activities`() {
        withEnv(okGateway()) { app, handle ->
            val seeded = seed(app)

            // 第一轮：NOT_STARTED 章 → startChapter（PLANNING）+ advance（WRITING）
            app.writerGateway.continueWriting(seeded.novelId, null, seeded.chapterId)

            val sessions = sessionRows(handle)
            assertEquals(1, sessions.size, "一次创作链应产生 1 个 AgentSession，实测 $sessions")
            assertEquals("COMPLETED", sessions.single().status, "成功路径会话必须收敛 COMPLETED")
            var activities = activityRows(handle)
            val firstKinds = activities.map { it.kind }
            assertTrue("PLANNING" in firstKinds, "NOT_STARTED 章必须有 PLANNING 活动：$firstKinds")
            assertTrue("WRITING" in firstKinds, "推进必须有 WRITING 活动：$firstKinds")
            activities.forEach {
                assertEquals("COMPLETED", it.status, "成功路径活动必须 COMPLETED：$it")
                assertEquals(sessions.single().id, it.sessionId, "活动必须归属本次创作链会话：$it")
            }

            // 第二轮：已启动章（首轮已建 Workflow + Step，相位不再 NOT_STARTED）→ 只有 WRITING 一条
            // （附观察项：facade.startChapter 仅建骨架不建 Step，投影仍 NOT_STARTED，continueWriting
            // 会再调 startChapter（幂等无害）；故已启动态以自然双调用构造）
            app.writerGateway.continueWriting(seeded.novelId, null, seeded.chapterId)

            activities = activityRows(handle)
            val secondWindow = activities.drop(2)
            assertEquals(
                listOf("WRITING"),
                secondWindow.map { it.kind },
                "已启动章应只有 WRITING 一条活动：$secondWindow",
            )
            val summaries = activitySummaries(handle)
            val writingSummary = summaries.last { it.first == "WRITING" }.second
            assertTrue(writingSummary.isNotBlank(), "推进结果相位必须记入 summary：$writingSummary")
        }
    }

    /* b. 失败路径（驱动抛错/吸收失败）：对应 Activity fail（清洗）+ 会话 fail；抛错场景原异常 throw，
       吸收场景（runForward 既有语义：LLM 链失败以 FAILED 相位投影呈现、不抛错）以相位断言诊断原文保留 */
    @Test
    fun `driver failure fails activity with sanitized error and fails session`() {
        withEnv(writerKeywordFailsGateway()) { app, handle ->
            val seeded = seed(app)

            // 既有 Workflow 语义（零改动）：runForward 吸收 LLM 链失败，continueWriting 不抛错、
            // 以 FAILED 相位投影呈现；诊断原文保留于 progress.failureMessage。
            val progress = app.writerGateway.continueWriting(seeded.novelId, null, seeded.chapterId)
            assertEquals(
                com.qianyan.application.usecase.workflow.ChapterPhase.FAILED,
                progress.phase,
                "驱动失败应以 FAILED 相位投影呈现：$progress",
            )
            assertTrue(
                progress.failureMessage.orEmpty().contains("activeChapterId"),
                "诊断原文必须保留于相位投影：${progress.failureMessage}",
            )

            val sessions = sessionRows(handle)
            assertEquals(1, sessions.size, "失败路径同样只产生 1 个 AgentSession")
            assertEquals("FAILED", sessions.single().status, "失败路径会话必须收敛 FAILED")
            val activities = activityRows(handle)
            val failed = activities.filter { it.status == "FAILED" }
            assertTrue(failed.isNotEmpty(), "驱动失败时对应活动必须 fail：$activities")
            failed.forEach {
                val error = it.error.orEmpty()
                assertTrue(error.contains("这个任务需要先选中一个章节。请在左侧选择章节后再试。"), "Activity.error 必须经清洗给章节句：$error")
                assertFalse("activechapterid" in error.lowercase(), "Activity.error 不得含 activeChapterId：$error")
                assertFalse("I11" in error, "Activity.error 不得含 I11：$error")
            }
        }
    }

    /* c. 护栏：无 LLM 路径（saveFirstDraft / rejectGate）不落会话与活动 */
    @Test
    fun `guard non llm entry points emit nothing`() {
        withEnv(okGateway()) { app, handle ->
            val seeded = seed(app)

            app.writerGateway.saveFirstDraft(seeded.chapterId, "手写初稿")
            runCatching { app.writerGateway.rejectGate(seeded.chapterId) }

            assertEquals(0, sessionRows(handle).size, "无 LLM 路径不得产生会话")
            assertEquals(0, activityRows(handle).size, "无 LLM 路径不得产生活动")
        }
    }
}
