package com.qianyan.storage.repository

import com.qianyan.model.AgentSessionId
import com.qianyan.model.ProjectId
import com.qianyan.model.session.AgentSession
import com.qianyan.model.session.AgentSessionStatus
import com.qianyan.storage.db.QianyanDb
import kotlinx.datetime.Instant

/** [AgentSessionRepository] 的 SQLDelight + SQLite 实现（I3）。 */
class SqliteAgentSessionRepository(
    private val db: QianyanDb,
) : AgentSessionRepository {

    override fun save(session: AgentSession) {
        val row = StorageMappers.domainAgentSession(session)
        db.agentSessionQueries.upsertAgentSession(
            session_id = row.session_id,
            project_id = row.project_id,
            novel_id = row.novel_id,
            workflow_id = row.workflow_id,
            task_id = row.task_id,
            status = row.status,
            created_at = row.created_at,
            updated_at = row.updated_at,
            last_activity_at = row.last_activity_at,
        )
    }

    override fun get(sessionId: AgentSessionId): AgentSession? =
        db.agentSessionQueries.getAgentSession(sessionId.value).executeAsOneOrNull()
            ?.let { StorageMappers.dbAgentSession(it) }

    override fun listByProject(projectId: ProjectId): List<AgentSession> =
        db.agentSessionQueries.listAgentSessionsByProject(projectId.value).executeAsList()
            .map { StorageMappers.dbAgentSession(it) }

    override fun findResumableByProject(projectId: ProjectId): AgentSession? =
        db.agentSessionQueries.findResumableSessionByProject(projectId.value).executeAsOneOrNull()
            ?.let { StorageMappers.dbAgentSession(it) }

    // M-22-23 · 启动清扫只读查询（零 schema；照 SqliteTaskRepository.findNonTerminalTasks 先例）。
    override fun findSweepableSessions(createdBefore: Instant): List<AgentSession> =
        db.agentSessionQueries.findSweepableSessionsBefore(
            state_a = AgentSessionStatus.ACTIVE.name,
            state_b = AgentSessionStatus.CREATED.name,
            created_before = createdBefore.toEpochMilliseconds(),
        ).executeAsList().map { StorageMappers.dbAgentSession(it) }
}