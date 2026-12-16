package com.qianyan.app.desktop

import com.qianyan.app.desktop.ui.pages.authorCandidateConfirmable
import com.qianyan.app.desktop.ui.pages.authorCandidateRejectable
import com.qianyan.app.desktop.ui.pages.dnaRebuildBlockReason
import com.qianyan.application.di.ApplicationContainer
import com.qianyan.engine.txt.TxtSource
import com.qianyan.model.AuthorCoreCandidateId
import com.qianyan.model.AuthorEvidenceId
import com.qianyan.model.NovelId
import com.qianyan.model.TxtDocumentId
import com.qianyan.model.author.AuthorCoreCandidate
import com.qianyan.model.author.AuthorCoreScope
import com.qianyan.model.author.AuthorCoreStatus
import com.qianyan.model.author.AuthorEvidenceType
import com.qianyan.provider.ChatMessage
import com.qianyan.provider.ChatRole
import com.qianyan.provider.FinishReason
import com.qianyan.provider.ProviderResponse
import com.qianyan.provider.Usage
import com.qianyan.provider.impl.MockLLMGateway
import java.nio.charset.StandardCharsets
import kotlinx.datetime.Clock
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * M-37 · 作者智能页写入口接线（P2）· 桌面侧可执行契约。
 *
 * 覆盖两块：
 *  1) 按钮门控的**纯判定**（页内 helper，与后端门槛同口径）：候选确认/拒绝是否可点、DNA 重建是否可点；
 *  2) 「作者智能」页实际调用的 Gateway 链路（真实 SQLite + 真实容器）：
 *     confirmCoreCandidate ⇒ STABLE + 旧 Core SUPERSEDED；rejectCoreCandidate ⇒ REVOKED；
 *     authorDnaGateway.analyze ⇒ 新 Version + Feature 行。
 *
 * 说明：第 2 组断言的是**既有 Application 语义**（M-37 之前即成立），作为 UI 接线的前置契约回归；
 * 本单新增行为的红证据来自第 1 组（页内判定 helper 在实现前不存在），以及真机 GUI 取证。
 */
class AuthorPageWiringTest {

    private fun candidate(
        count: Int,
        status: AuthorCoreStatus = AuthorCoreStatus.CANDIDATE,
    ): AuthorCoreCandidate {
        val now = Clock.System.now()
        return AuthorCoreCandidate(
            candidateId = AuthorCoreCandidateId("c-m37-$count-${status.name}"),
            patternKey = "core:foundation",
            scope = AuthorCoreScope.NOVEL,
            novelId = NovelId("n-m37"),
            statement = "作者在长期创作中有持续而稳定的故事创作决策倾向",
            observationCount = count,
            recency = now,
            status = status,
            createdAt = now,
            updatedAt = now,
        )
    }

    private fun answer(json: String): ProviderResponse = ProviderResponse(
        message = ChatMessage(ChatRole.ASSISTANT, json),
        usage = Usage(1, 1, 2),
        finishReason = FinishReason.STOP,
    )

    private val dnaJson =
        "{\"features\":[" +
            "{\"dimension\":\"DIALOGUE\",\"featureKey\":\"dialogue.density\",\"value\":\"high\"," +
            "\"statement\":\"对话占比较高\",\"confidence\":0.8}," +
            "{\"dimension\":\"SENTENCE\",\"featureKey\":\"sentence.rhythm\",\"value\":\"short\"," +
            "\"statement\":\"短句为主\",\"confidence\":0.5}" +
            "]}"

    private fun app(): ApplicationContainer =
        ApplicationContainer.open(analysisGateway = MockLLMGateway { answer(dnaJson) })

    private fun seedEvidence(app: ApplicationContainer, ids: List<String>) {
        val novelId = NovelId("n-m37")
        ids.forEach { id ->
            app.authorCoreUseCases.recordCoreEvidence(
                type = AuthorEvidenceType.ADOPT,
                scope = AuthorCoreScope.NOVEL,
                novelId = novelId,
                provenanceNovelId = novelId,
                evidenceId = AuthorEvidenceId(id),
            )
        }
    }

    /* ---------- 1) 按钮门控判定（本单新增行为） ---------- */

    @Test
    fun `confirm action is offered only after the min observation threshold`() {
        assertFalse(authorCandidateConfirmable(candidate(1)), "1 次观测不足以形成长期 Core，确认不得可点")
        assertTrue(authorCandidateConfirmable(candidate(2)), "达到 min-observation(2) 后确认可点")
        assertTrue(authorCandidateConfirmable(candidate(5)), "继续累积观测仍可确认")
        assertFalse(
            authorCandidateConfirmable(candidate(5, AuthorCoreStatus.REVOKED)),
            "已 REVOKED 的候选不得再提供确认",
        )
        assertFalse(
            authorCandidateConfirmable(candidate(5, AuthorCoreStatus.STABLE)),
            "已晋升 STABLE 的候选不得重复确认",
        )
    }

    @Test
    fun `reject action is offered only while the candidate is pending`() {
        assertTrue(authorCandidateRejectable(candidate(1)), "待确认候选可拒绝（不要求观测门槛）")
        assertFalse(authorCandidateRejectable(candidate(2, AuthorCoreStatus.STABLE)), "已晋升的候选不得拒绝")
        assertFalse(authorCandidateRejectable(candidate(2, AuthorCoreStatus.REVOKED)), "已拒绝的候选不得重复拒绝")
    }

    @Test
    fun `dna rebuild is blocked without txt sources`() {
        assertNotNull(dnaRebuildBlockReason(0), "没有 TXT 素材时重建必须给出阻断原因")
        assertNull(dnaRebuildBlockReason(1), "有 1 份素材即可重建")
        assertNull(dnaRebuildBlockReason(3), "多份素材可重建")
    }

    /* ---------- 2) 页内实际调用的 Gateway 链路（前置契约回归） ---------- */

    @Test
    fun `confirm via gateway promotes core to stable and supersedes the previous`() {
        val app = app()
        seedEvidence(app, listOf("m37-e1", "m37-e2"))
        val firstCandidate = app.authorCoreGateway.viewCandidates().single()
        assertEquals(2, firstCandidate.observationCount, "两次观测后候选应达到确认门槛")

        val core1 = app.authorCoreGateway.confirmCoreCandidate(firstCandidate.candidateId)
        assertEquals(AuthorCoreStatus.STABLE, core1.status, "确认后必须晋升 STABLE")
        assertEquals(
            1,
            app.authorCoreRepository.listCores(AuthorCoreScope.NOVEL).count { it.status == AuthorCoreStatus.STABLE },
            "首次确认后应恰有 1 条 STABLE Core",
        )

        // 新证据让候选重新成为 CANDIDATE（observationCount 累积），再次确认 ⇒ 旧 Core SUPERSEDED
        seedEvidence(app, listOf("m37-e3", "m37-e4"))
        val againCandidate = app.authorCoreGateway.viewCandidates().single()
        assertEquals(4, againCandidate.observationCount, "观测数应累积到 4")
        val core2 = app.authorCoreGateway.confirmCoreCandidate(againCandidate.candidateId)
        assertEquals(AuthorCoreStatus.STABLE, core2.status)
        assertTrue(core2.version > core1.version, "再次确认应产生更高版本")

        val cores = app.authorCoreRepository.listCores(AuthorCoreScope.NOVEL)
        assertEquals(2, cores.size, "旧 STABLE 必须保留（不删除），实测 $cores")
        assertEquals(1, cores.count { it.status == AuthorCoreStatus.STABLE })
        assertEquals(1, cores.count { it.status == AuthorCoreStatus.SUPERSEDED })
    }

    @Test
    fun `reject via gateway revokes the candidate`() {
        val app = app()
        seedEvidence(app, listOf("m37-r1", "m37-r2"))
        val target = app.authorCoreGateway.viewCandidates().single()

        app.authorCoreGateway.rejectCoreCandidate(target.candidateId)

        assertEquals(
            AuthorCoreStatus.REVOKED,
            app.authorCoreRepository.getAuthorCoreCandidate(target.candidateId)?.status,
            "拒绝后候选必须置 REVOKED",
        )
        assertTrue(app.authorCoreGateway.viewCandidates().isEmpty(), "REVOKED 候选不再出现在待确认列表")
        assertTrue(app.authorCoreRepository.listCores(AuthorCoreScope.NOVEL).isEmpty(), "拒绝不得产生长期 Core")
    }

    @Test
    fun `dna analyze via gateway writes a new version with feature rows`() {
        val app = app()
        val imported = app.txts.importTxtAsOriginal(
            TxtSource("第一章\n\n对话一。\n\n对话二。".toByteArray(StandardCharsets.UTF_8), "probe.txt"),
            title = "M-37 样本",
        )
        val authorId = app.authorIntelligenceGateway.getOrCreateAuthorProfile().profileId

        val dna = app.authorDnaGateway.analyze(authorId, listOf(TxtDocumentId(imported.documentId.value)))

        assertTrue(dna.features.isNotEmpty(), "重建应产出 DNA 候选特征")
        val versions = app.authorDnaRepository.listAuthorDnaVersions(authorId)
        assertEquals(1, versions.size, "重建应写入 1 个新 version")
        assertEquals(
            dna.features.size,
            app.authorDnaRepository.listAuthorDnaFeatures(versions.single().versionId).size,
            "version 下应有与返回一致的 Feature 行",
        )
    }
}
