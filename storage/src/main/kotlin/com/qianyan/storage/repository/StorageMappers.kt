package com.qianyan.storage.repository

import com.qianyan.model.BaseNovelId
import com.qianyan.model.CheckpointId
import com.qianyan.model.DraftId
import com.qianyan.model.MemoryEntryId
import com.qianyan.model.NovelId
import com.qianyan.model.OverrideId
import com.qianyan.model.ProjectId
import com.qianyan.model.ProjectSource
import com.qianyan.model.ProjectStatus
import com.qianyan.model.TaskId
import com.qianyan.model.TextBlockId
import com.qianyan.model.TxtChapterId
import com.qianyan.model.TxtDocumentId
import com.qianyan.model.UserId
import com.qianyan.model.VariantId
import com.qianyan.model.VariantScope
import com.qianyan.model.VocabularyCandidateId
import com.qianyan.model.VocabularyEntryId
import com.qianyan.model.VocabularyId
import com.qianyan.model.VocabularyRuleId
import com.qianyan.model.CharacterId
import com.qianyan.model.EventId
import com.qianyan.model.KnowledgeId
import com.qianyan.model.LocationId
import com.qianyan.model.StateSource
import com.qianyan.model.ForeshadowingId
import com.qianyan.model.GenreId
import com.qianyan.model.NarrativeDeltaId
import com.qianyan.model.NarrativeStateId
import com.qianyan.model.PacingProfile
import com.qianyan.model.RevealId
import com.qianyan.model.StoryConflictId
import com.qianyan.model.StateId
import com.qianyan.model.TimelineEntryId
import com.qianyan.model.WorldId
import com.qianyan.model.WorldRuleId
import com.qianyan.model.character.Character as DomainCharacter
import com.qianyan.model.character.CharacterState as DomainCharacterState
import com.qianyan.model.character.EmotionalState
import com.qianyan.model.character.AbilitySnapshot
import com.qianyan.model.character.RelationshipSnapshot
import com.qianyan.model.character.PhysicalState
import com.qianyan.model.character.SnapshotType
import com.qianyan.model.knowledge.Evidence
import com.qianyan.model.knowledge.FactLevel
import com.qianyan.model.story.Foreshadow as DomainForeshadow
import com.qianyan.model.timeline.Event as DomainEvent
import com.qianyan.model.timeline.EventParticipant
import com.qianyan.model.timeline.EventStatus
import com.qianyan.model.timeline.EventType
import com.qianyan.model.timeline.TimelineEntry as DomainTimelineEntry
import com.qianyan.model.timeline.TimelinePosition
import com.qianyan.model.world.WorldRule as DomainWorldRule
import com.qianyan.model.lcl.CharacterStage
import com.qianyan.model.lcl.ForeshadowPressure
import com.qianyan.model.lcl.NarrativeDelta as DomainNarrativeDelta
import com.qianyan.model.lcl.NarrativeState as DomainNarrativeState
import com.qianyan.model.lcl.NarrativeStateFold
import com.qianyan.model.lcl.OpenThread
import com.qianyan.model.lcl.RelationshipDelta
import com.qianyan.model.foundation.FoundationOverride as DomainFoundationOverride
import com.qianyan.model.foundation.NarrativeProfile
import com.qianyan.model.foundation.StoryDirection
import com.qianyan.model.foundation.StoryFoundation as DomainStoryFoundation
import com.qianyan.model.foundation.WritingPolicy
import com.qianyan.model.AuthorPreferenceId
import com.qianyan.model.AuthorEvidenceId
import com.qianyan.model.AuthorDnaFeatureId
import com.qianyan.model.AuthorDnaSourceId
import com.qianyan.model.AuthorDnaVersionId
import com.qianyan.model.AuthorProfileId
import com.qianyan.model.AuthorCoreId
import com.qianyan.model.AuthorCoreCandidateId
import com.qianyan.model.AuthorCorePatternId
import com.qianyan.model.AuthorCoreEvidenceLinkId
import com.qianyan.model.AuthorObservationId
import com.qianyan.model.author.AuthorCore as DomainAuthorCore
import com.qianyan.model.author.AuthorCoreCandidate as DomainAuthorCoreCandidate
import com.qianyan.model.author.AuthorCoreEvidenceLink as DomainAuthorCoreEvidenceLink
import com.qianyan.model.author.AuthorCorePattern as DomainAuthorCorePattern
import com.qianyan.model.author.AuthorCoreScope
import com.qianyan.model.author.AuthorCoreStatus
import com.qianyan.model.author.AuthorEvidence as DomainAuthorEvidence
import com.qianyan.model.author.AuthorEvidenceType
import com.qianyan.model.author.AuthorObservation as DomainAuthorObservation
import com.qianyan.model.author.AuthorObservationSource
import com.qianyan.model.author.AuthorPreference as DomainAuthorPreference
import com.qianyan.model.author.AuthorDnaDimension
import com.qianyan.model.author.AuthorDnaFeature as DomainAuthorDnaFeature
import com.qianyan.model.author.AuthorDnaFeatureStatus
import com.qianyan.model.author.AuthorDnaSource as DomainAuthorDnaSource
import com.qianyan.model.author.AuthorDnaSourceRef
import com.qianyan.model.author.AuthorDnaVersion as DomainAuthorDnaVersion
import com.qianyan.model.author.AuthorDnaVersionStatus
import com.qianyan.model.author.AuthorProfile as DomainAuthorProfile
import com.qianyan.model.author.Confidence
import com.qianyan.model.author.PreferenceDimension
import com.qianyan.model.author.PreferenceOrigin
import com.qianyan.model.author.PreferenceScope
import com.qianyan.model.core.EntityOverride
import com.qianyan.model.core.Novel as DomainNovel
import com.qianyan.model.core.NovelVariant as DomainNovelVariant
import com.qianyan.model.core.OverrideOperation
import com.qianyan.model.core.OverridableKind
import com.qianyan.model.core.VariantBlueprint
import com.qianyan.model.core.VariantScopeSpec
import com.qianyan.model.core.VariantStatus
import com.qianyan.model.memory.MemoryEntry as DomainMemoryEntry
import com.qianyan.model.memory.MemoryLayer
import com.qianyan.model.task.Checkpoint as DomainCheckpoint
import com.qianyan.model.task.Task as DomainTask
import com.qianyan.model.task.TaskStatus
import com.qianyan.model.task.TaskType
import com.qianyan.model.txt.SourceLocation
import com.qianyan.model.txt.TextBlock as DomainTextBlock
import com.qianyan.model.txt.TxtChapter as DomainTxtChapter
import com.qianyan.model.txt.TxtDocument as DomainTxtDocument
import com.qianyan.model.txt.TxtEncoding
import com.qianyan.model.txt.TxtParseStatus
import com.qianyan.model.vocabulary.Vocabulary as DomainVocabulary
import com.qianyan.model.vocabulary.VocabularyCandidate as DomainVocabularyCandidate
import com.qianyan.model.vocabulary.VocabularyCandidateSource
import com.qianyan.model.vocabulary.VocabularyCandidateStatus
import com.qianyan.model.vocabulary.VocabularyEntry as DomainVocabularyEntry
import com.qianyan.model.vocabulary.VocabularyEntryStatus
import com.qianyan.model.vocabulary.VocabularyEntryType
import com.qianyan.model.vocabulary.VocabularyRule as DomainVocabularyRule
import com.qianyan.model.vocabulary.VocabularyScopeLevel
import com.qianyan.model.story.Chapter as DomainChapter
import com.qianyan.model.story.ForeshadowLifecycleRules
import com.qianyan.model.story.ForeshadowLifecycleState
import com.qianyan.model.story.Reveal as DomainReveal
import com.qianyan.model.writing.Draft as DomainDraft
import com.qianyan.model.writing.DraftStatus
import com.qianyan.model.reading.ReadingProgress as DomainReadingProgress
import com.qianyan.model.project.ProjectState as DomainProjectState
import com.qianyan.storage.db.ProjectState as DbProjectState
import com.qianyan.model.session.AgentSession as DomainAgentSession
import com.qianyan.model.session.AgentSessionStatus
import com.qianyan.storage.db.AgentSession as DbAgentSession
import com.qianyan.storage.db.AgentConversationMessage as DbConversationMessage
import com.qianyan.model.log.Activity as DomainActivity
import com.qianyan.model.log.AgentLogStatus
import com.qianyan.model.log.ToolCallLog as DomainToolCallLog
import com.qianyan.storage.db.Activity as DbActivity
import com.qianyan.storage.db.ToolCallLog as DbToolCallLog
import com.qianyan.storage.db.Chapter as DbChapter
import com.qianyan.storage.db.Checkpoint as DbCheckpoint
import com.qianyan.storage.db.ChapterDraft as DbChapterDraft
import com.qianyan.storage.db.Character as DbCharacter
import com.qianyan.storage.db.CharacterState as DbCharacterState
import com.qianyan.storage.db.Event as DbEvent
import com.qianyan.storage.db.Foreshadow as DbForeshadow
import com.qianyan.storage.db.TimelineEntry as DbTimelineEntry
import com.qianyan.storage.db.WorldRule as DbWorldRule
import com.qianyan.storage.db.NarrativeDelta as DbNarrativeDelta
import com.qianyan.storage.db.NarrativeState as DbNarrativeState
import com.qianyan.storage.db.Reveal as DbReveal
import com.qianyan.storage.db.StoryFoundation as DbStoryFoundation
import com.qianyan.storage.db.FoundationOverride as DbFoundationOverride
import com.qianyan.storage.db.AuthorEvidence as DbAuthorEvidence
import com.qianyan.storage.db.AuthorCore as DbAuthorCore
import com.qianyan.storage.db.AuthorCoreCandidate as DbAuthorCoreCandidate
import com.qianyan.storage.db.AuthorCoreEvidenceLink as DbAuthorCoreEvidenceLink
import com.qianyan.storage.db.AuthorCorePattern as DbAuthorCorePattern
import com.qianyan.storage.db.AuthorPreference as DbAuthorPreference
import com.qianyan.storage.db.AuthorProfile as DbAuthorProfile
import com.qianyan.storage.db.AuthorObservation as DbAuthorObservation
import com.qianyan.storage.db.AuthorDnaVersion as DbAuthorDnaVersion
import com.qianyan.storage.db.AuthorDnaFeature as DbAuthorDnaFeature
import com.qianyan.storage.db.AuthorDnaSource as DbAuthorDnaSource
import com.qianyan.model.commit.CommitHistoryEntry as DomainCommitHistoryEntry
import com.qianyan.storage.db.CommitHistory as DbCommitHistory
import com.qianyan.storage.db.ReadingProgress as DbReadingProgress
import com.qianyan.storage.db.EntityOverride as DbEntityOverride
import com.qianyan.storage.db.MemoryEntry as DbMemoryEntry
import com.qianyan.storage.db.Novel as DbNovel
import com.qianyan.storage.db.NovelVariant as DbNovelVariant
import com.qianyan.storage.db.Task as DbTask
import com.qianyan.storage.db.TaskQueueItem as DbTaskQueueItem
import com.qianyan.storage.db.TextBlock as DbTextBlock
import com.qianyan.storage.db.TxtChapter as DbTxtChapter
import com.qianyan.storage.db.TxtDocument as DbTxtDocument
import com.qianyan.storage.db.Vocabulary as DbVocabulary
import com.qianyan.storage.db.VocabularyCandidate as DbVocabularyCandidate
import com.qianyan.storage.db.VocabularyEntry as DbVocabularyEntry
import com.qianyan.storage.db.VocabularyRule as DbVocabularyRule
import com.qianyan.storage.QianyanJson
import kotlinx.datetime.Instant
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/**
 * 领域模型 <-> SQLDelight 生成 DTO 的双向映射（Repository 边界）。
 * - ID：DB 存 TEXT（全局唯一 UUID 字符串），边界恢复强类型 ID（P2.3）。
 * - 时间：DB 存 epoch 毫秒（INTEGER），边界恢复 kotlinx.datetime.Instant。
 * - 枚举：DB 存枚举名（TEXT）。
 * - 结构化字段：一律走 kotlinx.serialization JSON，禁用 Map<String, Any>（P2.5）。
 */
internal object StorageMappers {

    private val json get() = QianyanJson.json

    /* ---- AgentConversationMessage（DSH-1 对话记忆） ---- */

    fun dbConversationMessage(m: com.qianyan.model.session.ConversationMessage): DbConversationMessage =
        DbConversationMessage(
            message_id = m.messageId,
            project_id = m.projectId.value,
            novel_id = m.novelId.value,
            role = m.role.name,
            content = m.content,
            created_at = m.createdAt.toEpochMillis(),
        )

    fun domainConversationMessage(row: DbConversationMessage): com.qianyan.model.session.ConversationMessage =
        com.qianyan.model.session.ConversationMessage(
            messageId = row.message_id,
            projectId = com.qianyan.model.ProjectId(row.project_id),
            novelId = NovelId(row.novel_id),
            role = com.qianyan.model.session.ConversationRole.valueOf(row.role),
            content = row.content,
            createdAt = epochMillisToInstant(row.created_at),
        )

    /* ---- 时间转换（不使用可能不可见的扩展函数，改用属性运算） ---- */
    private fun Instant.toEpochMillis(): Long = epochSeconds * 1000 + nanosecondsOfSecond / 1_000_000

    private fun epochMillisToInstant(value: Long): Instant =
        Instant.fromEpochSeconds(value / 1000, ((value % 1000) * 1_000_000).toInt())

    /* ---------------- Novel ---------------- */

    fun domainNovel(novel: DomainNovel): DbNovel = DbNovel(
        novel_id = novel.novelId.value,
        project_id = novel.projectId.value,
        title = novel.title,
        source = novel.source.name,
        genre = json.encodeToString(ListSerializer(String.serializer()), novel.genre),
        synopsis = novel.synopsis,
        scope = novel.scope.name,
        status = novel.status.name,
        created_at = novel.createdAt.toEpochMillis(),
        updated_at = novel.updatedAt.toEpochMillis(),
    )

    fun dbNovel(row: DbNovel): DomainNovel = DomainNovel(
        novelId = NovelId(row.novel_id),
        projectId = ProjectId(row.project_id),
        title = row.title,
        source = ProjectSource.valueOf(row.source),
        genre = json.decodeFromString(ListSerializer(String.serializer()), row.genre),
        synopsis = row.synopsis,
        scope = VariantScope.valueOf(row.scope),
        status = ProjectStatus.valueOf(row.status),
        createdAt = epochMillisToInstant(row.created_at),
        updatedAt = epochMillisToInstant(row.updated_at),
    )

    /* ---------------- NovelVariant ---------------- */

    fun domainVariant(v: DomainNovelVariant): DbNovelVariant = DbNovelVariant(
        variant_id = v.variantId.value,
        novel_id = v.novelId.value,
        base_novel_id = v.baseNovelId.value,
        project_id = v.projectId.value,
        name = v.name,
        status = v.status.name,
        blueprint = v.blueprint?.let { json.encodeToString(VariantBlueprint.serializer(), it) },
        scope_spec = v.scopeSpec?.let { json.encodeToString(VariantScopeSpec.serializer(), it) },
        created_at = v.createdAt.toEpochMillis(),
        updated_at = v.updatedAt.toEpochMillis(),
    )

    fun dbVariant(row: DbNovelVariant): DomainNovelVariant = DomainNovelVariant(
        variantId = VariantId(row.variant_id),
        novelId = NovelId(row.novel_id),
        baseNovelId = BaseNovelId(row.base_novel_id),
        projectId = ProjectId(row.project_id),
        name = row.name,
        status = VariantStatus.valueOf(row.status),
        blueprint = row.blueprint?.let { json.decodeFromString(VariantBlueprint.serializer(), it) },
        scopeSpec = row.scope_spec?.let { json.decodeFromString(VariantScopeSpec.serializer(), it) },
        createdAt = epochMillisToInstant(row.created_at),
        updatedAt = epochMillisToInstant(row.updated_at),
    )

    /* ---------------- EntityOverride ---------------- */

    fun domainOverride(o: EntityOverride): DbEntityOverride = DbEntityOverride(
        override_id = o.overrideId.value,
        variant_id = o.variantId.value,
        target_kind = o.targetKind.name,
        target_id = o.targetId,
        operation = o.operation.name,
        replaced_value = o.replacedValue?.let { json.encodeToString(JsonElement.serializer(), it) },
        note = o.note,
    )

    fun dbOverride(row: DbEntityOverride): EntityOverride = EntityOverride(
        overrideId = OverrideId(row.override_id),
        variantId = VariantId(row.variant_id),
        targetKind = OverridableKind.valueOf(row.target_kind),
        targetId = row.target_id,
        operation = OverrideOperation.valueOf(row.operation),
        replacedValue = row.replaced_value?.let { json.decodeFromString(JsonElement.serializer(), it) },
        note = row.note,
    )

    /* ---------------- Memory ---------------- */

    fun domainMemory(m: DomainMemoryEntry): DbMemoryEntry = DbMemoryEntry(
        memory_id = m.id.value,
        novel_id = m.novelId.value,
        variant_id = m.variantId?.value,
        scope = m.scope.name,
        layer = m.layer.name,
        content = m.content,
        target = m.target,
        effective = m.effective,
        source = m.source,
        created_by = m.createdBy?.value,
        created_at = m.createdAt.toEpochMillis(),
        updated_at = m.updatedAt.toEpochMillis(),
    )

    fun dbMemory(row: DbMemoryEntry): DomainMemoryEntry = DomainMemoryEntry(
        id = MemoryEntryId(row.memory_id),
        novelId = NovelId(row.novel_id),
        variantId = row.variant_id?.let { VariantId(it) },
        scope = VariantScope.valueOf(row.scope),
        layer = MemoryLayer.valueOf(row.layer),
        content = row.content,
        target = row.target ?: "",
        effective = row.effective,
        source = row.source,
        createdBy = row.created_by?.let { UserId(it) },
        createdAt = epochMillisToInstant(row.created_at),
        updatedAt = epochMillisToInstant(row.updated_at),
    )

    /* ---------------- Vocabulary ---------------- */

    fun domainVocabulary(v: DomainVocabulary): DbVocabulary = DbVocabulary(
        vocabulary_id = v.vocabularyId.value,
        novel_id = v.novelId?.value,
        variant_id = v.variantId?.value,
        scope_level = v.scopeLevel.name,
        name = v.name,
    )

    fun dbVocabulary(row: DbVocabulary): DomainVocabulary = DomainVocabulary(
        vocabularyId = VocabularyId(row.vocabulary_id),
        novelId = row.novel_id?.let { NovelId(it) },
        variantId = row.variant_id?.let { VariantId(it) },
        scopeLevel = VocabularyScopeLevel.valueOf(row.scope_level),
        name = row.name,
    )

    fun domainVocabularyEntry(e: DomainVocabularyEntry): DbVocabularyEntry = DbVocabularyEntry(
        entry_id = e.entryId.value,
        vocabulary_id = e.vocabularyId.value,
        novel_id = e.novelId?.value,
        variant_id = e.variantId?.value,
        scope_level = e.scopeLevel.name,
        canonical = e.canonical,
        aliases = json.encodeToString(ListSerializer(String.serializer()), e.aliases),
        type = e.type.name,
        replacement = e.replacement,
        status = e.status.name,
    )

    fun dbVocabularyEntry(row: DbVocabularyEntry): DomainVocabularyEntry = DomainVocabularyEntry(
        entryId = VocabularyEntryId(row.entry_id),
        vocabularyId = VocabularyId(row.vocabulary_id),
        novelId = row.novel_id?.let { NovelId(it) },
        variantId = row.variant_id?.let { VariantId(it) },
        scopeLevel = VocabularyScopeLevel.valueOf(row.scope_level),
        canonical = row.canonical,
        aliases = json.decodeFromString(ListSerializer(String.serializer()), row.aliases),
        type = VocabularyEntryType.valueOf(row.type),
        replacement = row.replacement,
        status = VocabularyEntryStatus.valueOf(row.status),
    )

    fun domainVocabularyRule(r: DomainVocabularyRule): DbVocabularyRule = DbVocabularyRule(
        rule_id = r.ruleId.value,
        vocabulary_id = r.vocabularyId.value,
        novel_id = r.novelId?.value,
        variant_id = r.variantId?.value,
        scope_level = r.scopeLevel.name,
        vocab_from = r.from,
        vocab_to = r.to,
        enabled = r.enabled,
        deterministic_only = r.deterministicOnly,
    )

    fun dbVocabularyRule(row: DbVocabularyRule): DomainVocabularyRule = DomainVocabularyRule(
        ruleId = VocabularyRuleId(row.rule_id),
        vocabularyId = VocabularyId(row.vocabulary_id),
        novelId = row.novel_id?.let { NovelId(it) },
        variantId = row.variant_id?.let { VariantId(it) },
        scopeLevel = VocabularyScopeLevel.valueOf(row.scope_level),
        from = row.vocab_from,
        to = row.vocab_to,
        enabled = row.enabled,
        deterministicOnly = row.deterministic_only,
    )

    fun domainVocabularyCandidate(c: DomainVocabularyCandidate): DbVocabularyCandidate = DbVocabularyCandidate(
        candidate_id = c.candidateId.value,
        vocabulary_id = c.vocabularyId.value,
        novel_id = c.novelId?.value,
        variant_id = c.variantId?.value,
        scope_level = c.scopeLevel.name,
        suggested = json.encodeToString(DomainVocabularyEntry.serializer(), c.suggested),
        source = c.source.name,
        status = c.status.name,
        created_at = c.createdAt.toEpochMillis(),
    )

    /** P20-P1：把候选的 suggested 词条编码为 JSON（与 domainVocabularyCandidate 一致）。 */
    fun suggestedJson(entry: DomainVocabularyEntry): String =
        json.encodeToString(DomainVocabularyEntry.serializer(), entry)

    fun dbVocabularyCandidate(row: DbVocabularyCandidate): DomainVocabularyCandidate = DomainVocabularyCandidate(
        candidateId = VocabularyCandidateId(row.candidate_id),
        vocabularyId = VocabularyId(row.vocabulary_id),
        novelId = row.novel_id?.let { NovelId(it) },
        variantId = row.variant_id?.let { VariantId(it) },
        scopeLevel = VocabularyScopeLevel.valueOf(row.scope_level),
        suggested = json.decodeFromString(DomainVocabularyEntry.serializer(), row.suggested),
        source = VocabularyCandidateSource.valueOf(row.source),
        status = VocabularyCandidateStatus.valueOf(row.status),
        createdAt = epochMillisToInstant(row.created_at),
    )

    /* ---------------- TXT Pipeline ---------------- */

    fun domainTxtDocument(d: DomainTxtDocument): DbTxtDocument = DbTxtDocument(
        document_id = d.documentId.value,
        novel_id = d.novelId?.value,
        source_name = d.sourceName,
        title = d.title,
        encoding = d.encoding.name,
        had_bom = d.hadBom,
        byte_count = d.byteCount,
        char_count = d.charCount.toLong(),
        original_text = d.originalText,
        normalized_text = d.normalizedText,
        content_hash = d.contentHash,
        rule_version = d.ruleVersion,
        status = d.status.name,
        created_at = d.createdAt.toEpochMillis(),
    )

    fun dbTxtDocument(row: DbTxtDocument): DomainTxtDocument = DomainTxtDocument(
        documentId = TxtDocumentId(row.document_id),
        novelId = row.novel_id?.let { NovelId(it) },
        sourceName = row.source_name,
        title = row.title,
        encoding = TxtEncoding.valueOf(row.encoding),
        hadBom = row.had_bom,
        byteCount = row.byte_count,
        charCount = row.char_count.toInt(),
        originalText = row.original_text,
        normalizedText = row.normalized_text,
        contentHash = row.content_hash,
        ruleVersion = row.rule_version,
        status = TxtParseStatus.valueOf(row.status),
        createdAt = epochMillisToInstant(row.created_at),
    )

    fun domainTxtChapter(c: DomainTxtChapter): DbTxtChapter = DbTxtChapter(
        chapter_id = c.chapterId.value,
        document_id = c.documentId.value,
        novel_id = c.novelId?.value,
        ordinal = c.ordinal.toLong(),
        title = c.title,
        source_start = c.sourceLocation.startOffset.toLong(),
        source_end = c.sourceLocation.endOffset.toLong(),
        first_block_ordinal = c.firstBlockOrdinal.toLong(),
        block_count = c.blockCount.toLong(),
    )

    fun dbTxtChapter(row: DbTxtChapter): DomainTxtChapter = DomainTxtChapter(
        chapterId = TxtChapterId(row.chapter_id),
        documentId = TxtDocumentId(row.document_id),
        novelId = row.novel_id?.let { NovelId(it) },
        ordinal = row.ordinal.toInt(),
        title = row.title,
        sourceLocation = SourceLocation(row.source_start.toInt(), row.source_end.toInt()),
        firstBlockOrdinal = row.first_block_ordinal.toInt(),
        blockCount = row.block_count.toInt(),
    )

    fun domainTextBlock(b: DomainTextBlock): DbTextBlock = DbTextBlock(
        block_id = b.blockId.value,
        chapter_id = b.chapterId.value,
        document_id = b.documentId.value,
        novel_id = b.novelId?.value,
        ordinal = b.ordinal.toLong(),
        text = b.text,
        source_start = b.sourceLocation.startOffset.toLong(),
        source_end = b.sourceLocation.endOffset.toLong(),
    )

    fun dbTextBlock(row: DbTextBlock): DomainTextBlock = DomainTextBlock(
        blockId = TextBlockId(row.block_id),
        chapterId = TxtChapterId(row.chapter_id),
        documentId = TxtDocumentId(row.document_id),
        novelId = row.novel_id?.let { NovelId(it) },
        ordinal = row.ordinal.toInt(),
        text = row.text,
        sourceLocation = SourceLocation(row.source_start.toInt(), row.source_end.toInt()),
    )

    /* ---------------- Task / Checkpoint ---------------- */

    fun domainTask(t: DomainTask): DbTask = DbTask(
        task_id = t.taskId.value,
        type = t.type.name,
        status = t.status.name,
        progress = t.progress.toDouble(),
        revision_count = t.revisionCount.toLong(),
        error = t.error,
        created_at = t.createdAt.toEpochMillis(),
        updated_at = t.updatedAt.toEpochMillis(),
    )

    /**
     * @param latestCheckpoint Task.checkpoint（最近检查点）为领域侧的派生视图，
     * 由仓储在读取时以 Checkpoint 表的最新 revision 填充，Task 表不冗余存储。
     */
    fun dbTask(row: DbTask, latestCheckpoint: DomainCheckpoint? = null): DomainTask = DomainTask(
        taskId = TaskId(row.task_id),
        type = TaskType.valueOf(row.type),
        status = TaskStatus.valueOf(row.status),
        progress = row.progress.toFloat(),
        checkpoint = latestCheckpoint,
        revisionCount = row.revision_count.toInt(),
        error = row.error,
        createdAt = epochMillisToInstant(row.created_at),
        updatedAt = epochMillisToInstant(row.updated_at),
    )

    fun domainCheckpoint(c: DomainCheckpoint): DbCheckpoint = DbCheckpoint(
        checkpoint_id = c.checkpointId.value,
        task_id = c.taskId.value,
        revision = c.revision.toLong(),
        stage = c.stage,
        snapshot = c.snapshot?.let { json.encodeToString(JsonObject.serializer(), it) },
        created_at = c.createdAt.toEpochMillis(),
    )

    fun dbCheckpoint(row: DbCheckpoint): DomainCheckpoint = DomainCheckpoint(
        checkpointId = CheckpointId(row.checkpoint_id),
        taskId = TaskId(row.task_id),
        revision = row.revision.toInt(),
        stage = row.stage,
        snapshot = row.snapshot?.let { json.decodeFromString(JsonObject.serializer(), it) },
        createdAt = epochMillisToInstant(row.created_at),
    )

    /* ---------------- Draft (P11.3) ---------------- */

    fun domainDraft(d: DomainDraft): DbChapterDraft = DbChapterDraft(
        draft_id = d.draftId.value,
        novel_id = d.novelId.value,
        variant_id = d.variantId?.value,
        scope = d.scope.name,
        chapter_id = d.chapterId?.value,
        chapter_plan_id = d.planId?.value,
        previous_draft_id = d.previousDraftId?.value,
        content = d.content,
        format = d.format,
        status = d.status.name,
        source_model = d.sourceModel,
        created_at = d.createdAt.toEpochMillis(),
        updated_at = d.updatedAt.toEpochMillis(),
    )

    fun dbDraft(row: DbChapterDraft): DomainDraft = DomainDraft(
        draftId = DraftId(row.draft_id),
        novelId = NovelId(row.novel_id),
        variantId = row.variant_id?.let { VariantId(it) },
        scope = VariantScope.valueOf(row.scope),
        chapterId = row.chapter_id?.let { com.qianyan.model.ChapterId(it) },
        planId = row.chapter_plan_id?.let { com.qianyan.model.ChapterPlanId(it) },
        previousDraftId = row.previous_draft_id?.let { DraftId(it) },
        content = row.content,
        format = row.format,
        status = DraftStatus.valueOf(row.status),
        sourceModel = row.source_model,
        createdAt = epochMillisToInstant(row.created_at),
        updatedAt = epochMillisToInstant(row.updated_at),
    )

    /* ---------------- Chapter (P12.0 / P0-4) ---------------- */

    fun domainChapter(c: DomainChapter): DbChapter = DbChapter(
        chapter_id = c.chapterId.value,
        novel_id = c.novelId.value,
        variant_id = c.variantId?.value,
        scope = c.scope.name,
        order_no = c.order.toLong(),
        title = c.title,
        status = c.status.name,
        created_at = c.createdAt.toEpochMillis(),
        updated_at = c.updatedAt.toEpochMillis(),
    )

    fun dbChapter(row: DbChapter): DomainChapter = DomainChapter(
        chapterId = com.qianyan.model.ChapterId(row.chapter_id),
        novelId = NovelId(row.novel_id),
        variantId = row.variant_id?.let { VariantId(it) },
        scope = VariantScope.valueOf(row.scope),
        title = row.title,
        order = row.order_no.toInt(),
        status = com.qianyan.model.story.ChapterStatus.valueOf(row.status),
        createdAt = epochMillisToInstant(row.created_at),
        updatedAt = epochMillisToInstant(row.updated_at),
    )

    /* ---------------- Story State (P12.1.1) ---------------- */

    fun domainCharacter(c: DomainCharacter): DbCharacter = DbCharacter(
        character_id = c.characterId.value,
        novel_id = c.novelId.value,
        variant_id = c.variantId?.value,
        scope = c.scope.name,
        name = c.name,
        personality = json.encodeToString(ListSerializer(String.serializer()), c.personality),
        goals = json.encodeToString(ListSerializer(String.serializer()), c.goals),
        fears = json.encodeToString(ListSerializer(String.serializer()), c.fears),
        description = c.description,
        created_at = c.createdAt.toEpochMillis(),
        updated_at = c.updatedAt.toEpochMillis(),
    )

    fun dbCharacter(row: DbCharacter): DomainCharacter = DomainCharacter(
        characterId = CharacterId(row.character_id),
        novelId = NovelId(row.novel_id),
        variantId = row.variant_id?.let { VariantId(it) },
        scope = VariantScope.valueOf(row.scope),
        name = row.name,
        personality = json.decodeFromString(ListSerializer(String.serializer()), row.personality),
        goals = json.decodeFromString(ListSerializer(String.serializer()), row.goals),
        fears = json.decodeFromString(ListSerializer(String.serializer()), row.fears),
        description = row.description,
        createdAt = epochMillisToInstant(row.created_at),
        updatedAt = epochMillisToInstant(row.updated_at),
    )

    fun domainCharacterState(s: DomainCharacterState): DbCharacterState = DbCharacterState(
        state_id = s.id.value,
        character_id = s.characterId.value,
        novel_id = s.novelId.value,
        variant_id = s.variantId?.value,
        scope = s.scope.name,
        chapter_id = s.chapterId?.value,
        timeline_position = s.timelinePosition?.let { json.encodeToString(TimelinePosition.serializer(), it) },
        snapshot_type = s.snapshotType.name,
        physical = json.encodeToString(PhysicalState.serializer(), s.physicalState),
        emotional = json.encodeToString(EmotionalState.serializer(), s.emotionalState),
        current_goal = s.currentGoal,
        location = s.location?.value,
        current_motivation = s.currentMotivation,
        relationships = json.encodeToString(ListSerializer(RelationshipSnapshot.serializer()), s.relationships),
        known_facts = json.encodeToString(ListSerializer(KnowledgeId.serializer()), s.knownFacts),
        unknown_facts = json.encodeToString(ListSerializer(KnowledgeId.serializer()), s.unknownFacts),
        abilities = json.encodeToString(ListSerializer(AbilitySnapshot.serializer()), s.abilities),
        source = s.source.name,
        created_at = s.createdAt.toEpochMillis(),
    )

    fun dbCharacterState(row: DbCharacterState): DomainCharacterState = DomainCharacterState(
        id = StateId(row.state_id),
        characterId = CharacterId(row.character_id),
        novelId = NovelId(row.novel_id),
        variantId = row.variant_id?.let { VariantId(it) },
        scope = VariantScope.valueOf(row.scope),
        chapterId = row.chapter_id?.let { com.qianyan.model.ChapterId(it) },
        timelinePosition = row.timeline_position?.let { json.decodeFromString(TimelinePosition.serializer(), it) },
        snapshotType = SnapshotType.valueOf(row.snapshot_type),
        physicalState = json.decodeFromString(PhysicalState.serializer(), row.physical),
        emotionalState = json.decodeFromString(EmotionalState.serializer(), row.emotional),
        currentGoal = row.current_goal,
        location = row.location?.let { LocationId(it) },
        currentMotivation = row.current_motivation,
        relationships = json.decodeFromString(ListSerializer(RelationshipSnapshot.serializer()), row.relationships),
        knownFacts = json.decodeFromString(ListSerializer(KnowledgeId.serializer()), row.known_facts),
        unknownFacts = json.decodeFromString(ListSerializer(KnowledgeId.serializer()), row.unknown_facts),
        abilities = json.decodeFromString(ListSerializer(AbilitySnapshot.serializer()), row.abilities),
        source = StateSource.valueOf(row.source),
        createdAt = epochMillisToInstant(row.created_at),
    )

    fun domainWorldRule(w: DomainWorldRule): DbWorldRule = DbWorldRule(
        rule_id = w.ruleId.value,
        world_id = w.worldId.value,
        novel_id = w.novelId.value,
        variant_id = w.variantId?.value,
        scope = w.scope.name,
        content = w.content,
        category = w.category,
    )

    fun dbWorldRule(row: DbWorldRule): DomainWorldRule = DomainWorldRule(
        ruleId = WorldRuleId(row.rule_id),
        worldId = WorldId(row.world_id),
        novelId = NovelId(row.novel_id),
        variantId = row.variant_id?.let { VariantId(it) },
        scope = VariantScope.valueOf(row.scope),
        content = row.content,
        category = row.category,
    )

    fun domainEvent(e: DomainEvent): DbEvent = DbEvent(
        event_id = e.id.value,
        novel_id = e.novelId.value,
        variant_id = e.variantId?.value,
        scope = e.scope.name,
        name = e.name,
        description = e.description,
        type = e.type.name,
        importance = e.importance.toLong(),
        when_json = e.`when`?.let { json.encodeToString(TimelinePosition.serializer(), it) },
        who = json.encodeToString(ListSerializer(CharacterId.serializer()), e.who),
        what = e.what,
        where_json = json.encodeToString(ListSerializer(LocationId.serializer()), e.where),
        cause = json.encodeToString(ListSerializer(EventId.serializer()), e.cause),
        consequence = json.encodeToString(ListSerializer(EventId.serializer()), e.consequence),
        participants = json.encodeToString(ListSerializer(EventParticipant.serializer()), e.participants),
        evidence = json.encodeToString(ListSerializer(Evidence.serializer()), e.evidence),
        fact_level = e.factLevel.name,
        chapter_id = e.chapterId?.value,
        status = e.status.name,
        created_at = e.createdAt.toEpochMillis(),
    )

    fun dbEvent(row: DbEvent): DomainEvent = DomainEvent(
        id = EventId(row.event_id),
        novelId = NovelId(row.novel_id),
        variantId = row.variant_id?.let { VariantId(it) },
        scope = VariantScope.valueOf(row.scope),
        name = row.name,
        description = row.description,
        type = EventType.valueOf(row.type),
        importance = row.importance.toInt(),
        `when` = row.when_json?.let { json.decodeFromString(TimelinePosition.serializer(), it) },
        who = json.decodeFromString(ListSerializer(CharacterId.serializer()), row.who),
        what = row.what,
        where = json.decodeFromString(ListSerializer(LocationId.serializer()), row.where_json),
        cause = json.decodeFromString(ListSerializer(EventId.serializer()), row.cause),
        consequence = json.decodeFromString(ListSerializer(EventId.serializer()), row.consequence),
        participants = json.decodeFromString(ListSerializer(EventParticipant.serializer()), row.participants),
        evidence = json.decodeFromString(ListSerializer(Evidence.serializer()), row.evidence),
        factLevel = FactLevel.valueOf(row.fact_level),
        chapterId = row.chapter_id?.let { com.qianyan.model.ChapterId(it) },
        status = EventStatus.valueOf(row.status),
        createdAt = epochMillisToInstant(row.created_at),
    )

    fun domainTimelineEntry(t: DomainTimelineEntry): DbTimelineEntry = DbTimelineEntry(
        timeline_id = t.id.value,
        novel_id = t.novelId.value,
        variant_id = t.variantId?.value,
        scope = t.scope.name,
        position = json.encodeToString(TimelinePosition.serializer(), t.position),
        event_id = t.eventId?.value,
        description = t.description,
        chapter_id = t.chapterId?.value,
    )

    fun dbTimelineEntry(row: DbTimelineEntry): DomainTimelineEntry = DomainTimelineEntry(
        id = TimelineEntryId(row.timeline_id),
        novelId = NovelId(row.novel_id),
        variantId = row.variant_id?.let { VariantId(it) },
        scope = VariantScope.valueOf(row.scope),
        position = json.decodeFromString(TimelinePosition.serializer(), row.position),
        eventId = row.event_id?.let { EventId(it) },
        description = row.description,
        chapterId = row.chapter_id?.let { com.qianyan.model.ChapterId(it) },
    )

    fun domainForeshadow(f: DomainForeshadow): DbForeshadow = DbForeshadow(
        foreshadow_id = f.foreshadowId.value,
        novel_id = f.novelId.value,
        variant_id = f.variantId?.value,
        scope = f.scope.name,
        chapter_id = f.chapterId?.value,
        content = f.content,
        resolved = ForeshadowLifecycleRules.resolvedOf(f.state),
        state = f.state.name,
        updated_at = f.updatedAt.toEpochMillis(),
        last_transition_reason = f.lastTransitionReason,
        payoff_chapter_id = f.payoffChapterId?.value,
        created_at = f.createdAt.toEpochMillis(),
    )

    fun dbForeshadow(row: DbForeshadow): DomainForeshadow = DomainForeshadow(
        foreshadowId = ForeshadowingId(row.foreshadow_id),
        novelId = NovelId(row.novel_id),
        variantId = row.variant_id?.let { VariantId(it) },
        scope = VariantScope.valueOf(row.scope),
        chapterId = row.chapter_id?.let { com.qianyan.model.ChapterId(it) },
        content = row.content,
        state = ForeshadowLifecycleState.valueOf(row.state),
        updatedAt = epochMillisToInstant(row.updated_at),
        lastTransitionReason = row.last_transition_reason,
        payoffChapterId = row.payoff_chapter_id?.let { com.qianyan.model.ChapterId(it) },
        createdAt = epochMillisToInstant(row.created_at),
    )

    /* ---------------- Reveal (P13 LCL-D) ---------------- */

    fun domainReveal(r: DomainReveal): DbReveal = DbReveal(
        reveal_id = r.revealId.value,
        novel_id = r.novelId.value,
        variant_id = r.variantId?.value,
        scope = r.scope.name,
        chapter_id = r.chapterId?.value,
        information_id = r.informationId,
        occurred_at = r.occurredAt.toEpochMillis(),
        reason = r.reason,
        created_at = r.createdAt.toEpochMillis(),
    )

    fun dbReveal(row: DbReveal): DomainReveal = DomainReveal(
        revealId = RevealId(row.reveal_id),
        novelId = NovelId(row.novel_id),
        variantId = row.variant_id?.let { VariantId(it) },
        scope = VariantScope.valueOf(row.scope),
        chapterId = row.chapter_id?.let { com.qianyan.model.ChapterId(it) },
        informationId = row.information_id,
        occurredAt = epochMillisToInstant(row.occurred_at),
        reason = row.reason,
        createdAt = epochMillisToInstant(row.created_at),
    )

    /* ---------------- LCL-A Narrative State (P13) ---------------- */

    private fun characterStageMapJson(s: Map<CharacterId, CharacterStage>): String =
        json.encodeToString(MapSerializer(CharacterId.serializer(), CharacterStage.serializer()), s)

    private fun characterStageMap(value: String): Map<CharacterId, CharacterStage> =
        json.decodeFromString(MapSerializer(CharacterId.serializer(), CharacterStage.serializer()), value)

    fun dbNarrativeState(s: DomainNarrativeState): DbNarrativeState = DbNarrativeState(
        narrative_state_id = s.id.value,
        novel_id = s.novelId.value,
        variant_id = s.variantId?.value,
        scope = s.scope.name,
        version = s.version,
        main_goal = s.mainGoal,
        current_conflict = s.currentConflict?.value,
        open_threads = json.encodeToString(ListSerializer(OpenThread.serializer()), s.openThreads),
        character_stages = characterStageMapJson(s.characterStages),
        relationship_deltas = json.encodeToString(ListSerializer(RelationshipDelta.serializer()), s.relationshipDeltas),
        foreshadow_pressures = json.encodeToString(ListSerializer(ForeshadowPressure.serializer()), s.foreshadowPressures),
        current_pacing = s.currentPacing?.let { json.encodeToString(PacingProfile.serializer(), it) },
        last_chapter_delta = s.lastChapterDelta,
        updated_at = s.updatedAt.toEpochMillis(),
    )

    fun dbNarrativeState(row: DbNarrativeState): DomainNarrativeState = DomainNarrativeState(
        id = NarrativeStateId(row.narrative_state_id),
        novelId = NovelId(row.novel_id),
        variantId = row.variant_id?.let { VariantId(it) },
        scope = VariantScope.valueOf(row.scope),
        version = row.version,
        mainGoal = row.main_goal,
        currentConflict = row.current_conflict?.let { StoryConflictId(it) },
        openThreads = json.decodeFromString(ListSerializer(OpenThread.serializer()), row.open_threads),
        characterStages = characterStageMap(row.character_stages),
        relationshipDeltas = json.decodeFromString(ListSerializer(RelationshipDelta.serializer()), row.relationship_deltas),
        foreshadowPressures = json.decodeFromString(ListSerializer(ForeshadowPressure.serializer()), row.foreshadow_pressures),
        currentPacing = row.current_pacing?.let { json.decodeFromString(PacingProfile.serializer(), it) },
        lastChapterDelta = row.last_chapter_delta,
        updatedAt = epochMillisToInstant(row.updated_at),
    )

    fun dbNarrativeDelta(d: DomainNarrativeDelta): DbNarrativeDelta = DbNarrativeDelta(
        delta_id = d.deltaId.value,
        narrative_state_id = NarrativeStateFold.ledgerId(d.novelId, d.variantId).value,
        novel_id = d.novelId.value,
        variant_id = d.variantId?.value,
        scope = d.scope.name,
        chapter_id = d.chapterId?.value,
        main_goal = d.mainGoal,
        current_conflict = d.currentConflict?.value,
        open_threads = json.encodeToString(ListSerializer(OpenThread.serializer()), d.openThreads),
        character_stages = characterStageMapJson(d.characterStages),
        relationship_deltas = json.encodeToString(ListSerializer(RelationshipDelta.serializer()), d.relationshipDeltas),
        foreshadow_pressures = json.encodeToString(ListSerializer(ForeshadowPressure.serializer()), d.foreshadowPressures),
        current_pacing = d.pacing?.let { json.encodeToString(PacingProfile.serializer(), it) },
        summary = d.summary,
        created_at = d.createdAt.toEpochMillis(),
    )

    fun dbNarrativeDelta(row: DbNarrativeDelta): DomainNarrativeDelta = DomainNarrativeDelta(
        deltaId = NarrativeDeltaId(row.delta_id),
        novelId = NovelId(row.novel_id),
        variantId = row.variant_id?.let { VariantId(it) },
        scope = VariantScope.valueOf(row.scope),
        chapterId = row.chapter_id?.let { com.qianyan.model.ChapterId(it) },
        mainGoal = row.main_goal,
        currentConflict = row.current_conflict?.let { StoryConflictId(it) },
        openThreads = json.decodeFromString(ListSerializer(OpenThread.serializer()), row.open_threads),
        characterStages = characterStageMap(row.character_stages),
        relationshipDeltas = json.decodeFromString(ListSerializer(RelationshipDelta.serializer()), row.relationship_deltas),
        foreshadowPressures = json.decodeFromString(ListSerializer(ForeshadowPressure.serializer()), row.foreshadow_pressures),
        pacing = row.current_pacing?.let { json.decodeFromString(PacingProfile.serializer(), it) },
        summary = row.summary,
        createdAt = epochMillisToInstant(row.created_at),
    )

    /* ---------------- StoryFoundation (P14-F.2) ---------------- */

    fun domainStoryFoundation(f: DomainStoryFoundation): DbStoryFoundation = DbStoryFoundation(
        novel_id = f.novelId.value,
        base_novel_id = f.baseNovelId.value,
        scope = f.scope.name,
        version = f.version,
        genre = json.encodeToString(ListSerializer(GenreId.serializer()), f.genre),
        direction = json.encodeToString(StoryDirection.serializer(), f.direction),
        audience = json.encodeToString(NarrativeProfile.serializer(), f.audience),
        policy = json.encodeToString(WritingPolicy.serializer(), f.policy),
        created_at = f.createdAt.toEpochMillis(),
        updated_at = f.updatedAt.toEpochMillis(),
    )

    fun dbStoryFoundation(row: DbStoryFoundation): DomainStoryFoundation = DomainStoryFoundation(
        novelId = NovelId(row.novel_id),
        baseNovelId = BaseNovelId(row.base_novel_id),
        scope = VariantScope.valueOf(row.scope),
        version = row.version,
        genre = json.decodeFromString(ListSerializer(GenreId.serializer()), row.genre),
        direction = json.decodeFromString(StoryDirection.serializer(), row.direction),
        audience = json.decodeFromString(NarrativeProfile.serializer(), row.audience),
        policy = json.decodeFromString(WritingPolicy.serializer(), row.policy),
        createdAt = epochMillisToInstant(row.created_at),
        updatedAt = epochMillisToInstant(row.updated_at),
    )

    fun domainFoundationOverride(o: DomainFoundationOverride): DbFoundationOverride = DbFoundationOverride(
        variant_id = o.variantId.value,
        genre = o.genre?.let { json.encodeToString(ListSerializer(GenreId.serializer()), it) },
        direction = o.direction?.let { json.encodeToString(StoryDirection.serializer(), it) },
        audience = o.audience?.let { json.encodeToString(NarrativeProfile.serializer(), it) },
        policy = o.policy?.let { json.encodeToString(WritingPolicy.serializer(), it) },
        updated_at = o.updatedAt.toEpochMillis(),
    )

    fun dbFoundationOverride(row: DbFoundationOverride): DomainFoundationOverride = DomainFoundationOverride(
        variantId = VariantId(row.variant_id),
        genre = row.genre?.let { json.decodeFromString(ListSerializer(GenreId.serializer()), it) },
        direction = row.direction?.let { json.decodeFromString(StoryDirection.serializer(), it) },
        audience = row.audience?.let { json.decodeFromString(NarrativeProfile.serializer(), it) },
        policy = row.policy?.let { json.decodeFromString(WritingPolicy.serializer(), it) },
        updatedAt = epochMillisToInstant(row.updated_at),
    )

    /* ---------------- Author Intelligence (P16 AIL-1) ---------------- */

    fun domainAuthorProfile(p: DomainAuthorProfile): DbAuthorProfile = DbAuthorProfile(
        profile_id = p.profileId.value,
        display_name = p.displayName,
        created_at = p.createdAt.toEpochMillis(),
        updated_at = p.updatedAt.toEpochMillis(),
    )

    fun dbAuthorProfile(row: DbAuthorProfile): DomainAuthorProfile = DomainAuthorProfile(
        profileId = AuthorProfileId(row.profile_id),
        displayName = row.display_name,
        createdAt = epochMillisToInstant(row.created_at),
        updatedAt = epochMillisToInstant(row.updated_at),
    )

    fun domainAuthorPreference(p: DomainAuthorPreference): DbAuthorPreference = DbAuthorPreference(
        preference_id = p.preferenceId.value,
        scope = p.scope.name,
        novel_id = p.novelId?.value,
        dimension = p.dimension.name,
        statement = p.statement,
        origin = p.origin.name,
        confidence = p.confidence.value,
        confirmed = p.confirmed,
        revocable = p.revocable,
        paused = p.paused,
        obtained_at = p.obtainedAt.toEpochMillis(),
        expiry = p.expiry?.toEpochMillis(),
        created_at = p.createdAt.toEpochMillis(),
        updated_at = p.updatedAt.toEpochMillis(),
    )

    fun dbAuthorPreference(row: DbAuthorPreference): DomainAuthorPreference = DomainAuthorPreference(
        preferenceId = AuthorPreferenceId(row.preference_id),
        scope = PreferenceScope.valueOf(row.scope),
        novelId = row.novel_id?.let { NovelId(it) },
        dimension = PreferenceDimension.valueOf(row.dimension),
        statement = row.statement,
        origin = PreferenceOrigin.valueOf(row.origin),
        confidence = Confidence(row.confidence),
        confirmed = row.confirmed,
        revocable = row.revocable,
        paused = row.paused,
        obtainedAt = epochMillisToInstant(row.obtained_at),
        expiry = row.expiry?.let { epochMillisToInstant(it) },
        createdAt = epochMillisToInstant(row.created_at),
        updatedAt = epochMillisToInstant(row.updated_at),
    )

    fun domainAuthorEvidence(e: DomainAuthorEvidence): DbAuthorEvidence = DbAuthorEvidence(
        evidence_id = e.evidenceId.value,
        novel_id = e.novelId.value,
        type = e.type.name,
        detail = e.detail,
        source = e.source,
        observed_at = e.observedAt.toEpochMillis(),
    )

    fun dbAuthorEvidence(row: DbAuthorEvidence): DomainAuthorEvidence = DomainAuthorEvidence(
        evidenceId = AuthorEvidenceId(row.evidence_id),
        novelId = NovelId(row.novel_id),
        type = AuthorEvidenceType.valueOf(row.type),
        detail = row.detail,
        source = row.source,
        observedAt = epochMillisToInstant(row.observed_at),
    )

    /* ---------------- Author Core (P17) ---------------- */

    fun domainAuthorCore(c: DomainAuthorCore): DbAuthorCore = DbAuthorCore(
        core_id = c.coreId.value,
        version = c.version,
        scope = c.scope.name,
        novel_id = c.novelId?.value,
        status = c.status.name,
        confirmed = c.confirmed,
        confidence = c.confidence.value,
        core_pattern_key = c.corePatternKey,
        pattern_id = c.patternId?.value,
        created_at = c.createdAt.toEpochMillis(),
        updated_at = c.updatedAt.toEpochMillis(),
        superseded_by = c.supersededBy?.value,
        revoked_at = c.revokedAt?.toEpochMillis(),
    )

    fun dbAuthorCore(row: DbAuthorCore): DomainAuthorCore = DomainAuthorCore(
        coreId = AuthorCoreId(row.core_id),
        version = row.version,
        scope = AuthorCoreScope.valueOf(row.scope),
        novelId = row.novel_id?.let { NovelId(it) },
        status = AuthorCoreStatus.valueOf(row.status),
        confirmed = row.confirmed,
        confidence = Confidence(row.confidence),
        corePatternKey = row.core_pattern_key,
        patternId = row.pattern_id?.let { AuthorCorePatternId(it) },
        createdAt = epochMillisToInstant(row.created_at),
        updatedAt = epochMillisToInstant(row.updated_at),
        supersededBy = row.superseded_by?.let { AuthorCoreId(it) },
        revokedAt = row.revoked_at?.let { epochMillisToInstant(it) },
    )

    fun domainAuthorCorePattern(p: DomainAuthorCorePattern): DbAuthorCorePattern = DbAuthorCorePattern(
        pattern_id = p.patternId.value,
        pattern_key = p.patternKey,
        statement = p.statement,
        condition = p.condition,
        direction = p.direction,
        scope = p.scope.name,
        novel_id = p.novelId?.value,
        version = p.version,
        confidence = p.confidence.value,
        status = p.status.name,
        evidence_refs = json.encodeToString(ListSerializer(AuthorEvidenceId.serializer()), p.evidenceRefs),
        created_at = p.createdAt.toEpochMillis(),
        updated_at = p.updatedAt.toEpochMillis(),
    )

    fun dbAuthorCorePattern(row: DbAuthorCorePattern): DomainAuthorCorePattern = DomainAuthorCorePattern(
        patternId = AuthorCorePatternId(row.pattern_id),
        patternKey = row.pattern_key,
        statement = row.statement,
        condition = row.condition,
        direction = row.direction,
        scope = AuthorCoreScope.valueOf(row.scope),
        novelId = row.novel_id?.let { NovelId(it) },
        version = row.version,
        confidence = Confidence(row.confidence),
        status = AuthorCoreStatus.valueOf(row.status),
        evidenceRefs = json.decodeFromString(ListSerializer(AuthorEvidenceId.serializer()), row.evidence_refs),
        createdAt = epochMillisToInstant(row.created_at),
        updatedAt = epochMillisToInstant(row.updated_at),
    )

    fun domainAuthorCoreCandidate(c: DomainAuthorCoreCandidate): DbAuthorCoreCandidate = DbAuthorCoreCandidate(
        candidate_id = c.candidateId.value,
        pattern_key = c.patternKey,
        scope = c.scope.name,
        novel_id = c.novelId?.value,
        statement = c.statement,
        condition = c.condition,
        positive_evidence = c.positiveEvidence.toLong(),
        negative_evidence = c.negativeEvidence.toLong(),
        observation_count = c.observationCount.toLong(),
        weighted_score = c.weightedScore,
        consistency = c.consistency,
        recency = c.recency.toEpochMillis(),
        contradiction_count = c.contradictionCount.toLong(),
        confidence = c.confidence.value,
        status = c.status.name,
        created_at = c.createdAt.toEpochMillis(),
        updated_at = c.updatedAt.toEpochMillis(),
    )

    fun dbAuthorCoreCandidate(row: DbAuthorCoreCandidate): DomainAuthorCoreCandidate = DomainAuthorCoreCandidate(
        candidateId = AuthorCoreCandidateId(row.candidate_id),
        patternKey = row.pattern_key,
        scope = AuthorCoreScope.valueOf(row.scope),
        novelId = row.novel_id?.let { NovelId(it) },
        statement = row.statement,
        condition = row.condition,
        positiveEvidence = row.positive_evidence.toInt(),
        negativeEvidence = row.negative_evidence.toInt(),
        observationCount = row.observation_count.toInt(),
        weightedScore = row.weighted_score,
        consistency = row.consistency,
        recency = epochMillisToInstant(row.recency),
        contradictionCount = row.contradiction_count.toInt(),
        confidence = Confidence(row.confidence),
        status = AuthorCoreStatus.valueOf(row.status),
        createdAt = epochMillisToInstant(row.created_at),
        updatedAt = epochMillisToInstant(row.updated_at),
    )

    fun domainAuthorCoreEvidenceLink(l: DomainAuthorCoreEvidenceLink): DbAuthorCoreEvidenceLink = DbAuthorCoreEvidenceLink(
        link_id = l.linkId.value,
        core_pattern_key = l.corePatternKey,
        evidence_id = l.evidenceId.value,
        provenance_novel_id = l.provenanceNovelId?.value,
        created_at = l.createdAt.toEpochMillis(),
    )

    fun dbAuthorCoreEvidenceLink(row: DbAuthorCoreEvidenceLink): DomainAuthorCoreEvidenceLink = DomainAuthorCoreEvidenceLink(
        linkId = AuthorCoreEvidenceLinkId(row.link_id),
        corePatternKey = row.core_pattern_key,
        evidenceId = AuthorEvidenceId(row.evidence_id),
        provenanceNovelId = row.provenance_novel_id?.let { NovelId(it) },
        createdAt = epochMillisToInstant(row.created_at),
    )

    /* ---------------- AuthorObservation（P18-A） ---------------- */

    private val stringMapSerializer = MapSerializer(String.serializer(), String.serializer())

    fun domainAuthorObservation(o: DomainAuthorObservation): DbAuthorObservation = DbAuthorObservation(
        observation_id = o.observationId.value,
        scope = o.scope.name,
        decision_type = o.decisionType.name,
        novel_id = o.novelId?.value,
        source = o.source.name,
        metadata = json.encodeToString(stringMapSerializer, o.metadata),
        occurred_at = o.occurredAt.toEpochMillis(),
        created_at = o.createdAt.toEpochMillis(),
    )

    fun dbAuthorObservation(row: DbAuthorObservation): DomainAuthorObservation = DomainAuthorObservation(
        observationId = AuthorObservationId(row.observation_id),
        scope = AuthorCoreScope.valueOf(row.scope),
        decisionType = AuthorEvidenceType.valueOf(row.decision_type),
        novelId = row.novel_id?.let { NovelId(it) },
        source = AuthorObservationSource.valueOf(row.source),
        metadata = json.decodeFromString(stringMapSerializer, row.metadata),
        occurredAt = epochMillisToInstant(row.occurred_at),
        createdAt = epochMillisToInstant(row.created_at),
    )

    /* ---------------- Author DNA（P18-C） ---------------- */

    private val dnaSourceRefSerializer = ListSerializer(AuthorDnaSourceRef.serializer())

    fun domainAuthorDnaVersion(v: DomainAuthorDnaVersion): DbAuthorDnaVersion = DbAuthorDnaVersion(
        dna_id = v.versionId.value,
        author_id = v.authorId.value,
        version = v.version,
        status = v.status.name,
        rule_version = v.ruleVersion,
        created_at = v.createdAt.toEpochMillis(),
        updated_at = v.updatedAt.toEpochMillis(),
    )

    fun dbAuthorDnaVersion(row: DbAuthorDnaVersion): DomainAuthorDnaVersion = DomainAuthorDnaVersion(
        versionId = AuthorDnaVersionId(row.dna_id),
        authorId = AuthorProfileId(row.author_id),
        version = row.version,
        status = AuthorDnaVersionStatus.valueOf(row.status),
        ruleVersion = row.rule_version,
        createdAt = epochMillisToInstant(row.created_at),
        updatedAt = epochMillisToInstant(row.updated_at),
    )

    fun domainAuthorDnaFeature(f: DomainAuthorDnaFeature): DbAuthorDnaFeature = DbAuthorDnaFeature(
        feature_id = f.featureId.value,
        dna_id = f.versionId.value,
        author_id = f.authorId.value,
        dimension = f.dimension.name,
        feature_key = f.featureKey,
        value_text = f.value,
        statement = f.statement,
        confidence = f.confidence.value,
        status = f.status.name,
        source_refs = json.encodeToString(dnaSourceRefSerializer, f.sourceRefs),
        created_at = f.createdAt.toEpochMillis(),
        updated_at = f.updatedAt.toEpochMillis(),
    )

    fun dbAuthorDnaFeature(row: DbAuthorDnaFeature): DomainAuthorDnaFeature = DomainAuthorDnaFeature(
        featureId = AuthorDnaFeatureId(row.feature_id),
        versionId = AuthorDnaVersionId(row.dna_id),
        authorId = AuthorProfileId(row.author_id),
        dimension = AuthorDnaDimension.valueOf(row.dimension),
        featureKey = row.feature_key,
        value = row.value_text,
        statement = row.statement,
        confidence = Confidence(row.confidence),
        status = AuthorDnaFeatureStatus.valueOf(row.status),
        sourceRefs = json.decodeFromString(dnaSourceRefSerializer, row.source_refs),
        createdAt = epochMillisToInstant(row.created_at),
        updatedAt = epochMillisToInstant(row.updated_at),
    )

    fun domainAuthorDnaSource(s: DomainAuthorDnaSource): DbAuthorDnaSource = DbAuthorDnaSource(
        source_id = s.sourceId.value,
        author_id = s.authorId.value,
        txt_document_id = s.txtDocumentId.value,
        source_novel_id = s.sourceNovelId?.value,
        content_hash = s.contentHash,
        created_at = s.createdAt.toEpochMillis(),
        updated_at = s.updatedAt.toEpochMillis(),
    )

    fun dbAuthorDnaSource(row: DbAuthorDnaSource): DomainAuthorDnaSource = DomainAuthorDnaSource(
        sourceId = AuthorDnaSourceId(row.source_id),
        authorId = AuthorProfileId(row.author_id),
        txtDocumentId = TxtDocumentId(row.txt_document_id),
        sourceNovelId = row.source_novel_id?.let { NovelId(it) },
        contentHash = row.content_hash,
        createdAt = epochMillisToInstant(row.created_at),
        updatedAt = epochMillisToInstant(row.updated_at),
    )

    /* ---------------- ReadingProgress（P20-P4 · FD-9） ---------------- */

    fun domainReadingProgress(p: DomainReadingProgress): DbReadingProgress = DbReadingProgress(
        chapter_id = p.chapterId.value,
        novel_id = p.novelId.value,
        position = p.position.toLong(),
        updated_at = p.updatedAt.toEpochMillis(),
    )

    fun dbReadingProgress(row: DbReadingProgress): DomainReadingProgress = DomainReadingProgress(
        novelId = NovelId(row.novel_id),
        chapterId = com.qianyan.model.ChapterId(row.chapter_id),
        position = row.position.toInt(),
        updatedAt = epochMillisToInstant(row.updated_at),
    )

    /* ---- I1 · ProjectState（IDE/Agent 运行态；只含引用，不含小说事实） ---- */

    fun domainProjectState(s: DomainProjectState): DbProjectState = DbProjectState(
        project_id = s.projectId.value,
        novel_id = s.novelId.value,
        active_variant_id = s.activeVariantId?.value,
        active_chapter_id = s.activeChapterId?.value,
        active_task_id = s.activeTaskId?.value,
        updated_at = s.updatedAt.toEpochMillis(),
    )

    fun dbProjectState(row: DbProjectState): DomainProjectState = DomainProjectState(
        projectId = com.qianyan.model.ProjectId(row.project_id),
        novelId = NovelId(row.novel_id),
        activeVariantId = row.active_variant_id?.let { com.qianyan.model.VariantId(it) },
        activeChapterId = row.active_chapter_id?.let { com.qianyan.model.ChapterId(it) },
        activeTaskId = row.active_task_id?.let { com.qianyan.model.TaskId(it) },
        updatedAt = epochMillisToInstant(row.updated_at),
    )

    /* ---- I3 · AgentSession（会话身份 + Project 归属 + Workflow/Task 引用；不含小说事实） ---- */

    fun domainAgentSession(s: DomainAgentSession): DbAgentSession = DbAgentSession(
        session_id = s.sessionId.value,
        project_id = s.projectId.value,
        novel_id = s.novelId.value,
        workflow_id = s.workflowId?.value,
        task_id = s.taskId?.value,
        status = s.status.name,
        created_at = s.createdAt.toEpochMillis(),
        updated_at = s.updatedAt.toEpochMillis(),
        last_activity_at = s.lastActivityAt?.toEpochMillis(),
    )

    fun dbAgentSession(row: DbAgentSession): DomainAgentSession = DomainAgentSession(
        sessionId = com.qianyan.model.AgentSessionId(row.session_id),
        projectId = com.qianyan.model.ProjectId(row.project_id),
        novelId = NovelId(row.novel_id),
        workflowId = row.workflow_id?.let { com.qianyan.model.workflow.WorkflowId(it) },
        taskId = row.task_id?.let { com.qianyan.model.TaskId(it) },
        status = AgentSessionStatus.valueOf(row.status),
        createdAt = epochMillisToInstant(row.created_at),
        updatedAt = epochMillisToInstant(row.updated_at),
        lastActivityAt = row.last_activity_at?.let { epochMillisToInstant(it) },
    )

    /* ---- I4 · Activity / ToolCallLog（已发生行为的事实记录；不含业务状态与小说事实） ---- */

    fun domainActivity(a: DomainActivity): DbActivity = DbActivity(
        activity_id = a.activityId.value,
        session_id = a.sessionId.value,
        project_id = a.projectId.value,
        kind = a.kind,
        status = a.status.name,
        started_at = a.startedAt.toEpochMillis(),
        completed_at = a.completedAt?.toEpochMillis(),
        summary = a.summary,
        error = a.error,
    )

    fun dbActivity(row: DbActivity): DomainActivity = DomainActivity(
        activityId = com.qianyan.model.ActivityId(row.activity_id),
        sessionId = com.qianyan.model.AgentSessionId(row.session_id),
        projectId = com.qianyan.model.ProjectId(row.project_id),
        kind = row.kind,
        status = AgentLogStatus.valueOf(row.status),
        startedAt = epochMillisToInstant(row.started_at),
        completedAt = row.completed_at?.let { epochMillisToInstant(it) },
        summary = row.summary,
        error = row.error,
    )

    fun domainToolCallLog(c: DomainToolCallLog): DbToolCallLog = DbToolCallLog(
        tool_call_id = c.toolCallId.value,
        activity_id = c.activityId.value,
        session_id = c.sessionId.value,
        project_id = c.projectId.value,
        tool_name = c.toolName.value,
        status = c.status.name,
        started_at = c.startedAt.toEpochMillis(),
        completed_at = c.completedAt?.toEpochMillis(),
        input_summary = c.inputSummary,
        output_summary = c.outputSummary,
        error = c.error,
    )

    fun dbToolCallLog(row: DbToolCallLog): DomainToolCallLog = DomainToolCallLog(
        toolCallId = com.qianyan.model.ToolCallId(row.tool_call_id),
        activityId = com.qianyan.model.ActivityId(row.activity_id),
        sessionId = com.qianyan.model.AgentSessionId(row.session_id),
        projectId = com.qianyan.model.ProjectId(row.project_id),
        toolName = com.qianyan.model.agent.ToolName(row.tool_name),
        status = AgentLogStatus.valueOf(row.status),
        startedAt = epochMillisToInstant(row.started_at),
        completedAt = row.completed_at?.let { epochMillisToInstant(it) },
        inputSummary = row.input_summary,
        outputSummary = row.output_summary,
        error = row.error,
    )

    /* ---- I10 · CommitHistory（Canonical Commit / Revert 的不可变审计记录；只含引用与最小恢复快照） ---- */

    fun domainCommitHistory(e: DomainCommitHistoryEntry): DbCommitHistory = DbCommitHistory(
        history_id = e.historyId.value,
        commit_id = e.commitId.value,
        project_id = e.projectId.value,
        operation = e.operation.name,
        artifact_id = e.artifactId?.value,
        gate_id = e.gateId?.value,
        novel_id = e.target.novelId.value,
        chapter_id = e.target.chapterId.value,
        variant_id = e.target.variantId?.value,
        previous_draft_id = e.previousDraftId?.value,
        resulting_draft_id = e.resultingDraftId.value,
        previous_content = e.previousContent,
        resulting_content = e.resultingContent,
        summary = e.summary,
        reverted_history_id = e.revertedHistoryId?.value,
        previous_format = com.qianyan.model.commit.CommitFormatHistory.toStorage(e.previousFormat),
        resulting_format = com.qianyan.model.commit.CommitFormatHistory.toStorage(e.resultingFormat),
        created_at = e.createdAt.toEpochMillis(),
    )

    fun dbCommitHistory(row: DbCommitHistory): DomainCommitHistoryEntry = DomainCommitHistoryEntry(
        historyId = com.qianyan.model.commit.CommitHistoryId(row.history_id),
        commitId = com.qianyan.model.commit.CommitId(row.commit_id),
        projectId = com.qianyan.model.ProjectId(row.project_id),
        operation = com.qianyan.model.commit.CommitOperation.valueOf(row.operation),
        artifactId = row.artifact_id?.let { com.qianyan.model.change.ChangeArtifactId(it) },
        gateId = row.gate_id?.let { com.qianyan.model.workflow.WorkflowHumanGateId(it) },
        target = com.qianyan.model.workingdraft.WorkingDraftTarget(
            novelId = NovelId(row.novel_id),
            chapterId = com.qianyan.model.ChapterId(row.chapter_id),
            variantId = row.variant_id?.let { VariantId(it) },
        ),
        previousDraftId = row.previous_draft_id?.let { DraftId(it) },
        resultingDraftId = DraftId(row.resulting_draft_id),
        previousContent = row.previous_content,
        resultingContent = row.resulting_content,
        summary = row.summary,
        revertedHistoryId = row.reverted_history_id?.let { com.qianyan.model.commit.CommitHistoryId(it) },
        previousFormat = com.qianyan.model.commit.CommitFormatHistory.fromStorage(row.previous_format),
        resultingFormat = com.qianyan.model.commit.CommitFormatHistory.fromStorage(row.resulting_format),
        createdAt = epochMillisToInstant(row.created_at),
    )

    /* ---------------- Candidate Fact (Phase 3 · World Model Update) ---------------- */

    fun domainCandidateFact(e: com.qianyan.model.worldmodel.CandidateFact): com.qianyan.storage.db.CandidateFact = com.qianyan.storage.db.CandidateFact(
        candidate_id = e.candidateId,
        history_id = e.historyId,
        commit_id = e.commitId,
        novel_id = e.novelId.value,
        variant_id = e.variantId?.value,
        scope = e.scope.name,
        chapter_id = e.chapterId?.value,
        kind = e.kind.name,
        operation = e.operation.name,
        fact_name = e.factName,
        summary = e.summary,
        source_excerpt = e.sourceExcerpt,
        reason = e.reason,
        status = e.status.name,
        decision_reason = e.decisionReason,
        conflict_with = e.conflictWith,
        resulting_fact_id = e.resultingFactId,
        created_at = e.createdAt.toEpochMillis(),
    )

    fun dbCandidateFact(row: com.qianyan.storage.db.CandidateFact): com.qianyan.model.worldmodel.CandidateFact =
        com.qianyan.model.worldmodel.CandidateFact(
            candidateId = row.candidate_id,
            historyId = row.history_id,
            commitId = row.commit_id,
            novelId = NovelId(row.novel_id),
            variantId = row.variant_id?.let { VariantId(it) },
            scope = VariantScope.valueOf(row.scope),
            chapterId = row.chapter_id?.let { com.qianyan.model.ChapterId(it) },
            kind = com.qianyan.model.worldmodel.CandidateFactKind.valueOf(row.kind),
            operation = com.qianyan.model.worldmodel.CandidateFactOperation.valueOf(row.operation),
            factName = row.fact_name,
            summary = row.summary,
            sourceExcerpt = row.source_excerpt,
            reason = row.reason,
            status = com.qianyan.model.worldmodel.CandidateFactStatus.valueOf(row.status),
            decisionReason = row.decision_reason,
            conflictWith = row.conflict_with,
            resultingFactId = row.resulting_fact_id,
            createdAt = epochMillisToInstant(row.created_at),
        )

    /* ---------------- Task Queue Item (I13) ---------------- */

    fun domainTaskQueueItem(item: com.qianyan.model.taskqueue.TaskQueueItem): DbTaskQueueItem = DbTaskQueueItem(
        queue_item_id = item.queueItemId.value,
        task_id = item.taskId.value,
        project_id = item.projectId.value,
        kind = item.kind.name,
        priority = item.priority.name,
        status = item.status.name,
        queued_at = item.queuedAt.toEpochMillis(),
        available_at = item.availableAt.toEpochMillis(),
        attempt = item.attempt.toLong(),
        max_attempts = item.maxAttempts.toLong(),
        paused = if (item.paused) 1L else 0L,
        cancel_requested = if (item.cancelRequested) 1L else 0L,
        claimed_by = item.claimedBy,
        claimed_at = item.claimedAt?.toEpochMillis(),
        last_error = item.lastError,
        parent_id = item.parentId?.value,
        budget_millis = item.budget?.budgetMillis,
    )

    fun dbTaskQueueItem(row: DbTaskQueueItem): com.qianyan.model.taskqueue.TaskQueueItem =
        com.qianyan.model.taskqueue.TaskQueueItem(
            queueItemId = com.qianyan.model.taskqueue.TaskQueueItemId(row.queue_item_id),
            taskId = TaskId(row.task_id),
            projectId = ProjectId(row.project_id),
            kind = com.qianyan.model.taskqueue.TaskKind.valueOf(row.kind),
            priority = com.qianyan.model.taskqueue.TaskPriority.valueOf(row.priority),
            status = com.qianyan.model.taskqueue.TaskQueueItemStatus.valueOf(row.status),
            queuedAt = epochMillisToInstant(row.queued_at),
            availableAt = epochMillisToInstant(row.available_at),
            attempt = row.attempt.toInt(),
            maxAttempts = row.max_attempts.toInt(),
            paused = row.paused != 0L,
            cancelRequested = row.cancel_requested != 0L,
            claimedBy = row.claimed_by,
            claimedAt = row.claimed_at?.let { epochMillisToInstant(it) },
            lastError = row.last_error,
            parentId = row.parent_id?.let { com.qianyan.model.TaskId(it) },
            budget = row.budget_millis?.let { com.qianyan.model.taskqueue.TaskBudget(it) },
        )
}
