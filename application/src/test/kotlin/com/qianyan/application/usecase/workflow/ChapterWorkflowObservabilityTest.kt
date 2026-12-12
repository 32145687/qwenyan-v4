package com.qianyan.application.usecase.workflow

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.qianyan.application.di.ApplicationContainer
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
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * M-26C · ChapterWorkflowFacade **同步 runForward 驱动入口**可观测性回归。
 *
 * M-26 / M-26B 修的是 WriterFacade 的「继续写 / 修订」链；本单元补 Facade 自身的四个推进入口
 * （advance / resume / approve / continueToNextChapter）——它们直调 `orchestrator.runForward`，
 * 此前无 AgentSession / Activity 发射，UI「活动」页看不到一次推进会做了什么。
 *
 * kind 口径（本族特别说明，见派单 §1）：一次 runForward 可跨 CONFIRMATION→UPDATING_STORY→COMPLETED，
 * 无单一 WorkflowStep 相位可同名 ⇒ kind 用**入口方法语义词** ADVANCE / RESUME / APPROVE / CONTINUE_TO_NEXT，
 * 推进结果相位记入 summary（照 M-26B）。
 *
 * 断言口径全部读真实 SQLite（file-backed，SQL 投影，照 WriteObservabilityTest 先例）。
 */
class ChapterWorkflowObservabilityTest {

    private data class SessionRow(val id: String, val status: String)
    private data class ActivityRow(
        val id: String,
        val sessionId: String,
        val kind: String,
        val status: String,
        val error: String?,
        val summary: String?,
    )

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
            st.executeQuery(
                "SELECT activity_id, session_id, kind, status, error, summary FROM Activity ORDER BY started_at, rowid",
            ).use { rs ->
                buildList {
                    while (rs.next()) {
                        add(
                            ActivityRow(
                                id = rs.getString(1),
                                sessionId = rs.getString(2),
                                kind = rs.getString(3),
                                status = rs.getString(4),
                                error = rs.getString(5),
                                summary = rs.getString(6),
                            ),
                        )
                    }
                }
            }
        }
    }

    private fun withEnv(gateway: LLMGateway, block: (ApplicationContainer, QianyanDbHandle) -> Unit) {
        val tmp = Files.createTempFile("qianyan-m26c", ".db")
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
        val novelId = app.novels.createOriginal(title = "M-26C 驱动观测")
        app.projects.openProject(novelId)
        val chapter = app.chapters.createNextChapter(title = "第一章", novelId = novelId)
        val now = Clock.System.now()
        app.draftRepository.save(
            Draft(
                draftId = DraftId("m26c-base"),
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
            "KnowledgeUpdateAgent" in system -> answer("""{"changes":[]}""")
            "WorldModelUpdateAgent" in system -> answer("""{"facts":[]}""")
            else -> answer("""{"chapterGoal":"推进主线"}""")
        }
    }

    /** 写作腿抛错（M-18 同形文案）——验 Activity.error 清洗 + 诊断原文留在相位投影。 */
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

    /* a. advance：一次调用 = 1 会话（COMPLETED）+ 1 活动（ADVANCE / COMPLETED / summary 含结果相位） */
    @Test
    fun `advance emits ADVANCE session and activity`() {
        withEnv(okGateway()) { app, handle ->
            val seeded = seed(app)
            // 建骨架：startChapter 不驱动 LLM，不落观测（护栏，见 f 例）
            app.workflowFacade.startChapter(seeded.novelId, null, seeded.chapterId)
            assertEquals(0, sessionRows(handle).size, "startChapter 仅建骨架，不得产生会话")
            assertEquals(0, activityRows(handle).size, "startChapter 仅建骨架，不得产生活动")

            val progress = app.workflowFacade.advance(seeded.chapterId)

            val sessions = sessionRows(handle)
            assertEquals(1, sessions.size, "一次 advance 应产生 1 个 AgentSession，实测 $sessions")
            assertEquals("COMPLETED", sessions.single().status, "成功路径会话必须收敛 COMPLETED")

            val activities = activityRows(handle)
            assertEquals(1, activities.size, "一次 advance 应产生 1 条 Activity，实测 $activities")
            val activity = activities.single()
            assertEquals("ADVANCE", activity.kind, "kind 必须为入口语义词 ADVANCE")
            assertEquals("COMPLETED", activity.status, "成功路径活动必须 COMPLETED")
            assertEquals(sessions.single().id, activity.sessionId, "活动必须归属本次推进会话")
            assertTrue(
                activity.summary.orEmpty().contains(progress.phase.name),
                "summary 必须含推进结果相位 ${progress.phase.name}，实际=${activity.summary}",
            )
        }
    }

    /* b. resume：kind = RESUME（M-22「继续推进修订」入口即此链） */
    @Test
    fun `resume emits RESUME session and activity`() {
        withEnv(okGateway()) { app, handle ->
            val seeded = seed(app)
            app.workflowFacade.startChapter(seeded.novelId, null, seeded.chapterId)

            val progress = app.workflowFacade.resume(seeded.chapterId)

            val sessions = sessionRows(handle)
            assertEquals(1, sessions.size, "一次 resume 应产生 1 个 AgentSession")
            assertEquals("COMPLETED", sessions.single().status)
            val activities = activityRows(handle)
            assertEquals(1, activities.size, "一次 resume 应产生 1 条 Activity")
            assertEquals("RESUME", activities.single().kind)
            assertEquals("COMPLETED", activities.single().status)
            assertTrue(
                activities.single().summary.orEmpty().contains(progress.phase.name),
                "summary 必须含推进结果相位，实际=${activities.single().summary}",
            )
        }
    }

    /* c. approve：主分支（approveGate + runForward）一个观测窗口，kind = APPROVE */
    @Test
    fun `approve emits APPROVE session and activity`() {
        withEnv(okGateway()) { app, handle ->
            val seeded = seed(app)
            app.workflowFacade.startChapter(seeded.novelId, null, seeded.chapterId)
            val advanced = app.workflowFacade.advance(seeded.chapterId)
            assertEquals(
                ChapterPhase.WAITING_CONFIRMATION, advanced.phase,
                "前置：advance 应停在人工确认，实际 ${advanced.phase}",
            )
            val before = sessionRows(handle).size

            app.workflowFacade.approve(seeded.chapterId)

            val sessions = sessionRows(handle)
            assertEquals(before + 1, sessions.size, "approve 应新增 1 个 AgentSession")
            val activities = activityRows(handle)
            val approveActivities = activities.filter { it.kind == "APPROVE" }
            assertEquals(1, approveActivities.size, "approve 应产生 1 条 APPROVE 活动，实测 $activities")
            val approveActivity = approveActivities.single()
            assertEquals("COMPLETED", approveActivity.status, "approve 成功路径活动必须 COMPLETED")
            assertEquals(sessions.last().id, approveActivity.sessionId, "活动必须归属本次批准会话")
            assertTrue(approveActivity.summary.orEmpty().isNotBlank(), "summary 必须含推进结果相位")
        }
    }

    /* d. 失败路径（吸收式）：FAILED 相位 → Activity fail（清洗）+ 会话 fail；诊断原文留在相位投影 */
    @Test
    fun `advance failure fails activity with sanitized error and fails session`() {
        withEnv(writerKeywordFailsGateway()) { app, handle ->
            val seeded = seed(app)
            app.workflowFacade.startChapter(seeded.novelId, null, seeded.chapterId)

            val progress = app.workflowFacade.advance(seeded.chapterId)

            assertEquals(ChapterPhase.FAILED, progress.phase, "驱动失败应以 FAILED 相位投影呈现：$progress")
            assertTrue(
                progress.failureMessage.orEmpty().contains("activeChapterId"),
                "诊断原文必须保留于相位投影：${progress.failureMessage}",
            )
            val sessions = sessionRows(handle)
            assertEquals(1, sessions.size, "失败路径同样只产生 1 个 AgentSession")
            assertEquals("FAILED", sessions.single().status, "失败路径会话必须收敛 FAILED")
            val failed = activityRows(handle).filter { it.status == "FAILED" }
            assertTrue(failed.isNotEmpty(), "驱动失败时对应活动必须 fail")
            failed.forEach {
                val error = it.error.orEmpty()
                assertTrue(
                    error.contains("这个任务需要先选中一个章节。请在左侧选择章节后再试。"),
                    "Activity.error 必须经清洗给章节句：$error",
                )
                assertFalse("activechapterid" in error.lowercase(), "Activity.error 不得含 activeChapterId：$error")
                assertFalse("I11" in error, "Activity.error 不得含 I11：$error")
            }
        }
    }

    /* e. 失败路径（抛错式）：approve 无待确认闸门 → 先收敛观测再 throw 原文 */
    @Test
    fun `approve throw path converges observation before rethrow`() {
        withEnv(okGateway()) { app, handle ->
            val seeded = seed(app)
            app.workflowFacade.startChapter(seeded.novelId, null, seeded.chapterId)

            val error = assertFailsWith<com.qianyan.application.error.ApplicationException> {
                app.workflowFacade.approve(seeded.chapterId)
            }
            assertTrue(
                "无待确认闸门" in (error.message ?: ""),
                "必须 throw 原文（诊断保留），实际=${error.message}",
            )
            val sessions = sessionRows(handle)
            assertEquals(1, sessions.size, "抛错路径也要留观测会话")
            assertEquals("FAILED", sessions.single().status, "抛错路径会话必须收敛 FAILED")
            val activities = activityRows(handle)
            assertEquals(1, activities.size, "抛错路径留 1 条活动")
            assertEquals("FAILED", activities.single().status, "抛错路径活动必须 FAILED")
            assertEquals("APPROVE", activities.single().kind)
        }
    }

    /* f. 护栏：只读投影 / 无 LLM 入口 / 后台收尾投递 / 骨架续篇 均零会话零活动 */
    @Test
    fun `guard read only and skeleton entry points emit nothing`() {
        withEnv(okGateway()) { app, handle ->
            val seeded = seed(app)
            app.workflowFacade.startChapter(seeded.novelId, null, seeded.chapterId)

            app.workflowFacade.getChapterProgress(seeded.chapterId)
            app.workflowFacade.workingCandidatePreview(seeded.chapterId)
            runCatching { app.workflowFacade.abandonRound(seeded.chapterId) }
            app.workflowFacade.ensurePostCommitJob(seeded.chapterId)
            // 续篇：源章未 COMPLETED ⇒ 抛错；本入口只建 Workflow 骨架、不驱动 LLM（实测，见报告申报）
            runCatching { app.workflowFacade.continueToNextChapter(seeded.chapterId) }

            assertEquals(0, sessionRows(handle).size, "护栏入口不得产生会话")
            assertEquals(0, activityRows(handle).size, "护栏入口不得产生活动")
        }
    }

    /* g. M-26D 显式契约：advanceQuiet 直调零发射（上游已自包窗口时使用，替换调用栈嗅探式抑制） */
    @Test
    fun `advanceQuiet drives workflow without emitting observation`() {
        withEnv(okGateway()) { app, handle ->
            val seeded = seed(app)
            app.workflowFacade.startChapter(seeded.novelId, null, seeded.chapterId)

            val progress = app.workflowFacade.advanceQuiet(seeded.chapterId)

            assertTrue(
                progress.phase != ChapterPhase.NOT_STARTED,
                "advanceQuiet 必须真的推进 workflow（不是空实现），实际 ${progress.phase}",
            )
            assertEquals(0, sessionRows(handle).size, "advanceQuiet 不得产生会话")
            assertEquals(0, activityRows(handle).size, "advanceQuiet 不得产生活动")
        }
    }
}
