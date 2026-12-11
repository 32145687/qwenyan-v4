package com.qianyan.application.usecase.agent

import com.qianyan.model.AgentSessionId
import com.qianyan.model.ChapterId
import com.qianyan.model.commit.CommitApproval
import com.qianyan.model.novelagent.NovelAgentErrorCodes
import com.qianyan.model.novelagent.NovelAgentOutcome
import com.qianyan.model.session.ConversationRole
import com.qianyan.model.workflow.WorkflowHumanGateId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * M-25-FIX-2 · 落库文案清洗扩大覆盖回归（残余 summary / reason 拼装点）。
 *
 * M-25-FIX 已清洗 :440/:451 与 step() 三处；本单覆盖残余拼装点（续跑中止 / 拒绝流程中止 /
 * 桥接重试与候选失效 / 刷新审批状态 / 桥接 reason 链路）。命中形态
 * （detail 含 activeChapterId 或 code=MISSING_FOCUS_CHAPTER）→ 落库 summary 不含内部词、含章节句；
 * 护栏：失败传播的 detail 原文保留。
 */
class AgentMessageSanitize2Test {

    private val focusSentence = "这个任务需要先选中一个章节。请在左侧选择章节后再试。"

    /** 按 desktop 落库契约（Common.kt:720/737：text = result.summary 原样 append）落库后读回断言。 */
    private fun assertStoredContentClean(f: NovelAgentFixture, w: NovelWorld, summary: String) {
        f.app.conversations.append(w.projectId, w.novelId, ConversationRole.ASSISTANT, summary)
        val stored = assertNotNull(f.app.conversations.listByNovel(w.novelId).lastOrNull())
        assertEquals(summary, stored.content, "落库 content 必须与 summary 原样一致")
        assertFalse(
            "activechapterid" in stored.content.lowercase(),
            "落库 content 不得含 activeChapterId：${stored.content}",
        )
        assertFalse("I11" in stored.content, "落库 content 不得含 I11：${stored.content}")
        assertTrue(stored.content.contains(focusSentence), "落库 content 必须含章节句：${stored.content}")
    }

    private fun assertSummaryClean(summary: String) {
        assertFalse("activechapterid" in summary.lowercase(), "summary 不得含 activeChapterId：$summary")
        assertFalse("I11" in summary, "summary 不得含 I11：$summary")
        assertTrue(summary.contains(focusSentence), "summary 必须含章节句：$summary")
    }

    /**
     * 桥接 reason 链路（bridgeToWorkflow :1552 e.detail → BridgeResult.reason → 桥接失败 summary；
     * run 路径 :404 与显式重试 :654 为同一 reason 链）。命中形态：焦点章节缺失 →
     * requireFocusChapter 的 RunAbort detail 含 activeChapterId。
     */
    @Test
    fun `bridge failure reason summary carries no internal words`() {
        val f = novelAgentFixture()
        try {
            val w = seedNovelWorld(f)
            val waiting = f.app.novelAgent.run(request(w, "继续写第一章"))
            val artifactId = assertNotNull(waiting.artifactId)

            val result = f.app.novelAgent.bridgeCandidate(
                request(w, "重试桥接", sessionId = waiting.sessionId, activeChapterId = null),
                artifactId,
            )

            assertEquals(NovelAgentOutcome.CANDIDATE_UNBRIDGED, result.outcome)
            assertEquals(NovelAgentErrorCodes.BRIDGE_FAILED, result.failure?.code)
            assertSummaryClean(result.summary)
            assertStoredContentClean(f, w, result.summary)
            // 护栏：失败传播的 reason / detail 原文保留
            val detail = assertNotNull(result.failure?.detail)
            assertTrue(detail.contains("activeChapterId"), "failure.detail 必须保留诊断原文：$detail")
        } finally {
            f.close()
        }
    }

    /**
     * 续跑中止 summary（:531「续跑中止（CODE）：detail」）。命中形态：候选会话归属不一致的
     * RunAbort detail 含 activeChapterId（请求会话 ID 命中兜底关键词）。
     */
    @Test
    fun `resume abort summary carries no internal words`() {
        val f = novelAgentFixture()
        try {
            val w = seedNovelWorld(f)
            val waiting = f.app.novelAgent.run(request(w, "继续写第一章"))
            val artifactId = assertNotNull(waiting.artifactId)
            val gateId = pendingGateId(f, w.chapterId)

            val result = f.app.novelAgent.resume(
                request(w, "继续写第一章", sessionId = AgentSessionId("s-activeChapterId-mismatch")),
                artifactId,
                CommitApproval(gateId),
            )

            assertEquals(NovelAgentOutcome.FAILED, result.outcome)
            assertEquals(NovelAgentErrorCodes.CANDIDATE_SESSION_MISMATCH, result.failure?.code)
            assertSummaryClean(result.summary)
            assertStoredContentClean(f, w, result.summary)
            // 护栏：failure.detail 原文保留（含 activeChapterId 字样不丢）
            val detail = assertNotNull(result.failure?.detail)
            assertTrue(detail.contains("activeChapterId"), "failure.detail 必须保留诊断原文：$detail")
        } finally {
            f.close()
        }
    }

    /** 未知码 / 未命中关键词：summary 原样（不建大翻译体系，与 M-25-FIX 同口径回归）。 */
    @Test
    fun `resume abort summary keeps original text for unknown code`() {
        val f = novelAgentFixture()
        try {
            val w = seedNovelWorld(f)
            val waiting = f.app.novelAgent.run(request(w, "继续写第一章"))
            val result = f.app.novelAgent.resume(
                request(w, "继续写第一章", sessionId = null),
                assertNotNull(waiting.artifactId),
                CommitApproval(WorkflowHumanGateId("gate-x")),
            )

            assertEquals(NovelAgentOutcome.FAILED, result.outcome)
            assertEquals(NovelAgentErrorCodes.SESSION_REQUIRED, result.failure?.code)
            assertEquals(
                "续跑中止（SESSION_REQUIRED）：resume 必须携带候选所属的原 sessionId（D3）；禁止隐式新建会话操作旧候选",
                result.summary,
                "未知码 summary 必须原样",
            )
        } finally {
            f.close()
        }
    }

    /** 护栏：reject 流程中止 summary 同口径（命中形态 → 章节句；detail 原文保留）。 */
    @Test
    fun `reject abort summary carries no internal words`() {
        val f = novelAgentFixture()
        try {
            val w = seedNovelWorld(f)
            val waiting = f.app.novelAgent.run(request(w, "继续写第一章"))
            val result = f.app.novelAgent.reject(
                request(w, "继续写第一章", sessionId = AgentSessionId("s-activeChapterId-mismatch")),
                assertNotNull(waiting.artifactId),
            )

            assertEquals(NovelAgentOutcome.FAILED, result.outcome)
            assertEquals(NovelAgentErrorCodes.CANDIDATE_SESSION_MISMATCH, result.failure?.code)
            assertSummaryClean(result.summary)
            val detail = assertNotNull(result.failure?.detail)
            assertTrue(detail.contains("activeChapterId"), "failure.detail 必须保留诊断原文：$detail")
        } finally {
            f.close()
        }
    }

    private fun pendingGateId(f: NovelAgentFixture, chapterId: ChapterId): WorkflowHumanGateId =
        assertNotNull(
            assertNotNull(f.app.workflowRepository.getWorkflowByActiveChapter(chapterId)).pendingGateId,
        )
}
