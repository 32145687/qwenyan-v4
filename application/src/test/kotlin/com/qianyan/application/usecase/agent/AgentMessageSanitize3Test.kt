package com.qianyan.application.usecase.agent

import com.qianyan.application.di.ApplicationContainer
import com.qianyan.application.usecase.commit.CommitUseCases
import com.qianyan.model.ProjectId
import com.qianyan.model.change.ChangeArtifactId
import com.qianyan.model.commit.CommitApproval
import com.qianyan.model.novelagent.NovelAgentErrorCodes
import com.qianyan.model.novelagent.NovelAgentOutcome
import com.qianyan.model.session.ConversationRole
import com.qianyan.model.workingdraft.WorkingDraftId
import com.qianyan.model.workflow.WorkflowHumanGateId
import com.qianyan.storage.repository.CommitHistoryRepository
import com.qianyan.storage.repository.SqliteCommitHistoryRepository
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * M-25-FIX-3 · 落库文案清洗收尾回归（三处 Throwable-catch summary 拼装点）。
 *
 * M-25-FIX / M-25-FIX-2 已清洗 RunAbort 链与 8 处残余拼装点；本单覆盖 Throwable-catch 分支
 * （:542 续跑失败 / :686 桥接重试失败 / :799 刷新审批状态失败）的 `mapped.error` 原样拼进
 * 落库 summary 问题。命中形态：mapped.error 含 activeChapterId（keyword RuntimeException
 * 经 ErrorMapper 包装为 UnknownStorage(cause)，toString 保留原消息）。
 * 护栏：failure = NovelAgentFailure(...) 行与 throw 传播原文保留。
 */
class AgentMessageSanitize3Test {

    private val focusSentence = "这个任务需要先选中一个章节。请在左侧选择章节后再试。"

    /** M-18 泄露行同形文案（keyword 命中形态）。 */
    private val keywordMessage = "该任务类型需要 activeChapterId（I11 不自行创建章节）"

    /** 历史仓储替身：getByArtifact 抛带关键词的原始 RuntimeException（照 CommitTransactionTest 先例）。 */
    private class KeywordThrowingHistory(
        private val delegate: CommitHistoryRepository,
        private val message: String,
    ) : CommitHistoryRepository by delegate {
        override fun getByArtifact(artifactId: ChangeArtifactId): com.qianyan.model.commit.CommitHistoryEntry? =
            throw IllegalStateException(message)
    }

    /** 网关替身：章节进度查询抛带关键词的原始 RuntimeException（桥接 / 刷新观察路径）。 */
    private class KeywordThrowingGateway(
        private val delegate: com.qianyan.application.usecase.workflow.ChapterWorkflowGateway,
        private val message: String,
    ) : com.qianyan.application.usecase.workflow.ChapterWorkflowGateway by delegate {
        override fun getChapterProgress(chapterId: com.qianyan.model.ChapterId):
            com.qianyan.application.usecase.workflow.ChapterWorkflowProgress = throw IllegalStateException(message)
    }

    /** 按需替换 commits / workflowGateway 的 NovelAgent 组装（照 AgentContextPackPipelineTest.agentOf 先例）。 */
    private fun agentOf(
        app: ApplicationContainer,
        commits: com.qianyan.application.usecase.commit.CommitUseCases = app.commits,
        workflowGateway: com.qianyan.application.usecase.workflow.ChapterWorkflowGateway? = app.workflowFacade,
    ): NovelAgent = NovelAgent(
        projects = app.projects,
        chapters = app.chapters,
        sessions = app.agentSessions,
        activities = app.activities,
        toolCallLogs = app.toolCallLogs,
        skillRegistry = app.skillRegistry,
        contextEngine = app.contextEngine,
        productTools = app.productTools,
        workingDrafts = app.workingDrafts,
        changes = app.changes,
        commits = commits,
        actionPolicy = app.actionPolicy,
        planner = app.planner,
        writer = app.writer,
        critic = app.critic,
        rewriter = app.rewriter,
        characterConsistency = app.characterConsistency,
        characterConsistencyAgent = app.characterConsistencyAgent,
        planningContexts = app.planningContextAssembly,
        continuationResolver = app.continuationResolver,
        canonicalRead = app.canonicalRead,
        reader = app.writerUseCases,
        workflowGateway = workflowGateway,
        errorMapper = app.errorMapper,
    )

    private fun throwingCommits(f: NovelAgentFixture, message: String): CommitUseCases = CommitUseCases(
        projects = f.app.projects,
        chapters = f.app.chapters,
        workingDrafts = f.app.workingDrafts,
        changes = f.app.changes,
        drafts = f.app.writerUseCases,
        history = KeywordThrowingHistory(SqliteCommitHistoryRepository(f.handle.db), message),
        workflows = f.app.workflows,
        actionPolicy = f.app.actionPolicy,
        worldModelUpdate = f.app.worldModelUpdate,
        errorMapper = f.app.errorMapper,
    )

    /** 按 desktop 落库契约（Common.kt:720/737）落库后读回断言。 */
    private fun assertStoredContentClean(f: NovelAgentFixture, w: NovelWorld, summary: String) {
        f.app.conversations.append(w.projectId, w.novelId, ConversationRole.ASSISTANT, summary)
        val stored = assertNotNull(f.app.conversations.listByNovel(w.novelId).lastOrNull())
        assertEquals(summary, stored.content, "落库 content 必须与 summary 原样一致")
        assertFalse("activechapterid" in stored.content.lowercase(), "落库 content 不得含 activeChapterId：${stored.content}")
        assertFalse("I11" in stored.content, "落库 content 不得含 I11：${stored.content}")
        assertTrue(stored.content.contains(focusSentence), "落库 content 必须含章节句：${stored.content}")
    }

    private fun assertSummaryClean(summary: String) {
        assertFalse("activechapterid" in summary.lowercase(), "summary 不得含 activeChapterId：$summary")
        assertFalse("I11" in summary, "summary 不得含 I11：$summary")
        assertTrue(summary.contains(focusSentence), "summary 必须含章节句：$summary")
    }

    @Test
    fun `resume throwable summary carries no internal words`() {
        val f = novelAgentFixture()
        try {
            val w = seedNovelWorld(f)
            val waiting = f.app.novelAgent.run(request(w, "继续写第一章"))
            val artifactId = assertNotNull(waiting.artifactId)
            val gateId = pendingGateId(f, w.chapterId)

            val agent = agentOf(f.app, commits = throwingCommits(f, keywordMessage))
            val result = agent.resume(
                request(w, "继续写第一章", sessionId = waiting.sessionId),
                artifactId,
                CommitApproval(gateId),
            )

            assertEquals(NovelAgentOutcome.FAILED, result.outcome)
            assertEquals(NovelAgentErrorCodes.EXECUTION_FAILED, result.failure?.code)
            assertTrue(result.summary.startsWith("续跑失败："), "拼装骨架前缀必须逐字不变：${result.summary}")
            assertSummaryClean(result.summary)
            assertStoredContentClean(f, w, result.summary)
            // 护栏：failure 行不动，诊断原文保留（含 activeChapterId 字样）
            val detail = assertNotNull(result.failure?.detail)
            assertTrue(detail.contains("activeChapterId"), "failure.detail 必须保留诊断原文：$detail")
        } finally {
            f.close()
        }
    }

    @Test
    fun `bridge retry throwable summary carries no internal words`() {
        val f = novelAgentFixture()
        try {
            val w = seedNovelWorld(f)
            val waiting = f.app.novelAgent.run(request(w, "继续写第一章"))
            val artifactId = assertNotNull(waiting.artifactId)

            val agent = agentOf(f.app, workflowGateway = KeywordThrowingGateway(f.app.workflowFacade, keywordMessage))
            val result = agent.bridgeCandidate(
                request(w, "重试桥接", sessionId = waiting.sessionId),
                artifactId,
            )

            assertEquals(NovelAgentOutcome.FAILED, result.outcome)
            assertEquals(NovelAgentErrorCodes.EXECUTION_FAILED, result.failure?.code)
            assertTrue(result.summary.startsWith("桥接重试失败："), "拼装骨架前缀必须逐字不变：${result.summary}")
            assertSummaryClean(result.summary)
            assertStoredContentClean(f, w, result.summary)
            val detail = assertNotNull(result.failure?.detail)
            assertTrue(detail.contains("activeChapterId"), "failure.detail 必须保留诊断原文：$detail")
        } finally {
            f.close()
        }
    }

    @Test
    fun `refresh throwable summary carries no internal words`() {
        val f = novelAgentFixture()
        try {
            val w = seedNovelWorld(f)
            val waiting = f.app.novelAgent.run(request(w, "继续写第一章"))
            val artifactId = assertNotNull(waiting.artifactId)

            val agent = agentOf(f.app, workflowGateway = KeywordThrowingGateway(f.app.workflowFacade, keywordMessage))
            val result = agent.refreshCandidate(
                request(w, "刷新状态", sessionId = waiting.sessionId),
                artifactId,
            )

            assertEquals(NovelAgentOutcome.FAILED, result.outcome)
            assertEquals(NovelAgentErrorCodes.EXECUTION_FAILED, result.failure?.code)
            assertTrue(result.summary.startsWith("刷新审批状态失败："), "拼装骨架前缀必须逐字不变：${result.summary}")
            assertSummaryClean(result.summary)
            assertStoredContentClean(f, w, result.summary)
            val detail = assertNotNull(result.failure?.detail)
            assertTrue(detail.contains("activeChapterId"), "failure.detail 必须保留诊断原文：$detail")
        } finally {
            f.close()
        }
    }

    /** 未知消息原样（不建大翻译体系，与 M-25-FIX 同口径回归）。 */
    @Test
    fun `unknown throwable message keeps original wording`() {
        val f = novelAgentFixture()
        try {
            val w = seedNovelWorld(f)
            val waiting = f.app.novelAgent.run(request(w, "继续写第一章"))
            val artifactId = assertNotNull(waiting.artifactId)
            val gateId = pendingGateId(f, w.chapterId)

            val agent = agentOf(f.app, commits = throwingCommits(f, "history unavailable"))
            val result = agent.resume(
                request(w, "继续写第一章", sessionId = waiting.sessionId),
                artifactId,
                CommitApproval(gateId),
            )

            assertEquals(NovelAgentOutcome.FAILED, result.outcome)
            assertTrue(
                result.summary.startsWith("续跑失败：") && "history unavailable" in result.summary,
                "未知消息 summary 必须原样：${result.summary}",
            )
            assertFalse(focusSentence in result.summary, "未知消息不得映射章节句：${result.summary}")
        } finally {
            f.close()
        }
    }

    private fun pendingGateId(f: NovelAgentFixture, chapterId: com.qianyan.model.ChapterId): WorkflowHumanGateId =
        assertNotNull(
            assertNotNull(f.app.workflowRepository.getWorkflowByActiveChapter(chapterId)).pendingGateId,
        )
}
