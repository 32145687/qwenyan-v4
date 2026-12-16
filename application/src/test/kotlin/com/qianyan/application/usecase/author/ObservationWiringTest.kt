package com.qianyan.application.usecase.author

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.qianyan.application.di.ApplicationContainer
import com.qianyan.model.ChapterId
import com.qianyan.model.DraftId
import com.qianyan.model.NovelId
import com.qianyan.model.VariantScope
import com.qianyan.model.workflow.WorkflowKind
import com.qianyan.model.writing.Draft
import com.qianyan.model.writing.DraftFormat
import com.qianyan.model.writing.DraftStatus
import com.qianyan.provider.ChatMessage
import com.qianyan.provider.ChatRole
import com.qianyan.provider.FinishReason
import com.qianyan.provider.LLMGateway
import com.qianyan.provider.ProviderResponse
import com.qianyan.provider.Usage
import com.qianyan.provider.impl.MockLLMGateway
import com.qianyan.storage.db.QianyanDbFactory
import com.qianyan.storage.db.QianyanDbHandle
import kotlinx.datetime.Clock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * M-36 · P1 决策观测接线回归：门决策（批准 / 拒绝 / 修改链决议）→ AuthorObservation →
 * Evidence → CoreCandidate（recordCoreEvidence 链）。
 *
 * 断言口径全部读真实 SQLite（file-backed，SQL 投影，照 ChapterWorkflowObservabilityTest 先例）。
 * 采集为 best-effort（fail-open）：采集失败不得影响已成立的决策。
 */
class ObservationWiringTest {

    private data class ObservationRow(
        val id: String,
        val scope: String,
        val decisionType: String,
        val novelId: String?,
        val source: String,
        val metadata: String,
    )

    private fun connection(handle: QianyanDbHandle) = (handle.driver as JdbcSqliteDriver).getConnection()

    private fun observations(handle: QianyanDbHandle): List<ObservationRow> {
        connection(handle).createStatement().use { st ->
            st.executeQuery(
                "SELECT observation_id, scope, decision_type, novel_id, source, metadata " +
                    "FROM AuthorObservation ORDER BY created_at, rowid",
            ).use { rs ->
                return buildList {
                    while (rs.next()) {
                        add(
                            ObservationRow(
                                id = rs.getString(1),
                                scope = rs.getString(2),
                                decisionType = rs.getString(3),
                                novelId = rs.getString(4),
                                source = rs.getString(5),
                                metadata = rs.getString(6),
                            ),
                        )
                    }
                }
            }
        }
    }

    private fun countOf(handle: QianyanDbHandle, table: String): Int {
        connection(handle).createStatement().use { st ->
            st.executeQuery("SELECT COUNT(*) FROM $table").use { rs ->
                rs.next()
                return rs.getInt(1)
            }
        }
    }

    /**
     * recordCoreEvidence 链的可观测产物 = `AuthorCoreEvidenceLink.evidence_id`（Evidence 入链）。
     * 说明：`AuthorEvidence` 表由 AuthorPreferenceUseCases 写入；ObservationCollector 派生证据走的是
     * recordCoreEvidence（聚合 + 入链，不写该表），故此处以入链行作为"Evidence 派生"的事实源。
     */
    private fun evidenceIds(handle: QianyanDbHandle): List<String> {
        connection(handle).createStatement().use { st ->
            st.executeQuery("SELECT evidence_id FROM AuthorCoreEvidenceLink ORDER BY created_at, rowid").use { rs ->
                return buildList { while (rs.next()) add(rs.getString(1)) }
            }
        }
    }

    private fun withEnv(gateway: LLMGateway, block: (ApplicationContainer, QianyanDbHandle) -> Unit) {
        val tmp = Files.createTempFile("qianyan-m36", ".db")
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
        val novelId = app.novels.createOriginal(title = "M-36 决策观测")
        app.projects.openProject(novelId)
        val chapter = app.chapters.createNextChapter(title = "第一章", novelId = novelId)
        val now = Clock.System.now()
        app.draftRepository.save(
            Draft(
                draftId = DraftId("m36-base"),
                novelId = novelId, variantId = null, scope = VariantScope.ORIGINAL,
                chapterId = chapter.chapterId,
                content = "原始第一行\n原始第二行",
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
            "StoryWriterAgent" in system -> answer("""{"content":"AI 生成正文\n第二行新内容"}""")
            "StoryCriticAgent" in system -> answer("""{"passed":true}""")
            "KnowledgeUpdateAgent" in system -> answer("""{"changes":[]}""")
            "WorldModelUpdateAgent" in system -> answer("""{"facts":[]}""")
            else -> answer("""{"chapterGoal":"推进主线"}""")
        }
    }

    private fun meta(row: ObservationRow): Map<String, String> =
        Json.parseToJsonElement(row.metadata).jsonObject.mapValues { it.value.jsonPrimitive.content }

    /* a. 批准 ⇒ 一条 ADOPT 观测（USER_DECISION） + Evidence 派生 + CoreCandidate 聚合 */
    @Test
    fun `approve decision records adopt observation and derives evidence`() {
        withEnv(okGateway()) { app, handle ->
            val seeded = seed(app)
            app.workflowFacade.startChapter(seeded.novelId, null, seeded.chapterId)
            app.workflowFacade.advance(seeded.chapterId)
            assertEquals(0, countOf(handle, "AuthorObservation"), "前置：推进阶段不得产生决策观测")

            app.workflowFacade.approve(seeded.chapterId)

            val rows = observations(handle)
            assertEquals(1, rows.size, "一次批准应落 1 条 AuthorObservation，实测 $rows")
            val row = rows.single()
            assertEquals("ADOPT", row.decisionType, "批准的决策语义应为 ADOPT")
            assertEquals("USER_DECISION", row.source, "来源应为 USER_DECISION")
            assertEquals("NOVEL", row.scope, "章节决策属 NOVEL scope")
            assertEquals(seeded.novelId.value, row.novelId, "novelId 必须归属本书")
            assertEquals(1, evidenceIds(handle).size, "必须派生 1 条同语义 Evidence 入链")
            assertTrue(
                evidenceIds(handle).single().endsWith("-adopt-0"),
                "Evidence ID 由 observationId 确定性派生（obs-<id>-0），实测 ${evidenceIds(handle)}",
            )
            assertTrue(countOf(handle, "AuthorCoreCandidate") >= 1, "Evidence 必须聚合出 CoreCandidate")
        }
    }

    /* b. 拒绝 ⇒ REJECT 观测（同链路） */
    @Test
    fun `reject decision records reject observation`() {
        withEnv(okGateway()) { app, handle ->
            val seeded = seed(app)
            app.workflowFacade.startChapter(seeded.novelId, null, seeded.chapterId)
            app.workflowFacade.advance(seeded.chapterId)

            app.workflowFacade.reject(seeded.chapterId)

            val rows = observations(handle)
            assertEquals(1, rows.size, "一次拒绝应落 1 条观测，实测 $rows")
            assertEquals("REJECT", rows.single().decisionType, "拒绝的决策语义应为 REJECT")
            assertEquals(1, evidenceIds(handle).size, "必须派生 1 条 REJECT Evidence 入链")
            assertTrue(
                evidenceIds(handle).single().endsWith("-reject-0"),
                "Evidence ID 应携带拒绝语义，实测 ${evidenceIds(handle)}",
            )
        }
    }

    /* c. 修改链决议 ⇒ metadata 标 rewrite 来源（与普通生成链区分） */
    @Test
    fun `rewrite chain decision marks chain metadata as REWRITE`() {
        withEnv(okGateway()) { app, handle ->
            val seeded = seed(app)
            app.workflowFacade.startChapter(
                seeded.novelId, null, seeded.chapterId, WorkflowKind.REWRITE_CHAPTER,
            )
            app.workflowFacade.advance(seeded.chapterId)

            app.workflowFacade.approve(seeded.chapterId)

            val row = observations(handle).single()
            assertEquals("REWRITE", meta(row)["chain"], "修改链决议必须在 metadata 标注 chain=REWRITE")
        }
    }

    /* d. 批准快路径（approveDecision，不经 runForward）同样采集 */
    @Test
    fun `fast approve path also records observation`() {
        withEnv(okGateway()) { app, handle ->
            val seeded = seed(app)
            app.workflowFacade.startChapter(seeded.novelId, null, seeded.chapterId)
            app.workflowFacade.advance(seeded.chapterId)

            app.workflowFacade.approveDecision(seeded.chapterId)

            val rows = observations(handle)
            assertEquals(1, rows.size, "快路径批准也必须落 1 条观测，实测 $rows")
            assertEquals("ADOPT", rows.single().decisionType)
            assertEquals("GENERATE", meta(rows.single())["chain"], "生成链决议 chain=GENERATE")
        }
    }

    /* e. metadata 最小集：章节 / 会话 / 候选标识 / diff 统计（取到时必须存在） */
    @Test
    fun `observation metadata carries ids and diff stats`() {
        withEnv(okGateway()) { app, handle ->
            val seeded = seed(app)
            app.workflowFacade.startChapter(seeded.novelId, null, seeded.chapterId)
            app.workflowFacade.advance(seeded.chapterId)

            app.workflowFacade.approve(seeded.chapterId)

            val m = meta(observations(handle).single())
            assertEquals(seeded.novelId.value, m["novelId"], "metadata 必须含 novelId")
            assertEquals(seeded.chapterId.value, m["chapterId"], "metadata 必须含 chapterId")
            assertNotNull(m["gateId"], "metadata 应记录决议闸门 ID")
            assertNotNull(m["sessionId"], "approve 观测窗口有驱动会话，应记录 sessionId")
            assertNotNull(m["workingDraftId"], "批准时工作产物仍在，应记录候选标识")
            assertNotNull(m["diffAddedLines"], "应记录 diff 新增行数")
            assertNotNull(m["diffRemovedLines"], "应记录 diff 删除行数")
            // 不携带正文：metadata 只允许归属/统计信息
            assertTrue(
                m.values.none { it.contains("AI 生成正文") },
                "Observation 不得携带正文内容，实测 metadata=$m",
            )
        }
    }

    /* f. fail-open：采集链路故障（表缺失）不得阻塞已成立的决策 */
    @Test
    fun `observation failure does not block decision`() {
        withEnv(okGateway()) { app, handle ->
            val seeded = seed(app)
            app.workflowFacade.startChapter(seeded.novelId, null, seeded.chapterId)
            app.workflowFacade.advance(seeded.chapterId)
            connection(handle).createStatement().use { it.executeUpdate("DROP TABLE AuthorObservation") }

            val progress = app.workflowFacade.approve(seeded.chapterId)

            assertTrue(
                progress.phase.name != "FAILED",
                "采集失败不得使批准失败，实际相位=${progress.phase}",
            )
            assertEquals(0, countOf(handle, "AuthorCoreEvidenceLink"), "采集失败时不应派生任何 Evidence")
        }
    }
}
