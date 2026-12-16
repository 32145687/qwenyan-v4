package com.qianyan.app.desktop.ui.pages

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.qianyan.app.desktop.ui.ActionButton
import com.qianyan.app.desktop.ui.ActionLevel
import com.qianyan.app.desktop.ui.DesktopAppState
import com.qianyan.app.desktop.ui.EmptyState
import com.qianyan.app.desktop.ui.HLine
import com.qianyan.app.desktop.ui.LoadingState
import com.qianyan.app.desktop.ui.PageHeader
import com.qianyan.app.desktop.ui.PendingNote
import com.qianyan.app.desktop.ui.QianyanTabs
import com.qianyan.app.desktop.ui.SectionLabel
import com.qianyan.app.desktop.ui.SourceNote
import com.qianyan.app.desktop.ui.Tag
import com.qianyan.app.desktop.ui.preview
import com.qianyan.app.desktop.ui.statusLabel
import com.qianyan.app.desktop.ui.theme.QianyanCodeStyle
import com.qianyan.app.desktop.ui.theme.QianyanDimens
import com.qianyan.app.desktop.ui.theme.QianyanTheme
import com.qianyan.app.desktop.ui.write.messageFor
import com.qianyan.application.usecase.author.AuthorCoreAggregator
import com.qianyan.model.TxtDocumentId
import com.qianyan.model.author.AuthorContext
import com.qianyan.model.author.AuthorCoreCandidate
import com.qianyan.model.author.AuthorCoreStatus
import com.qianyan.model.decision.DecisionPolicy
import com.qianyan.model.decision.DecisionType
import kotlinx.coroutines.launch

/**
 * 作者智能（P16–P19 · `authorContextProjection` + `decisionModelUseCases`；M-37 接入写入口）。
 *
 * **只读投影**：`authorContextProjection.project(novelId)` → `AuthorContext`
 * （偏好 / 风格核心 / Author DNA 三份投影一次取回，无副作用）；
 * `decisionModelUseCases.decide(authorContext, types)` → `List<DecisionPolicy>`（stateless，不调 LLM）。
 *
 * **M-37 写入口（只经 Application seam）**：
 *  - 候选核心「确认 / 拒绝」→ `authorCoreGateway.confirmCoreCandidate / rejectCoreCandidate`
 *    （确认须达 min-observation 门槛，见 [authorCandidateConfirmable]）；
 *  - Author DNA「重建」→ `authorDnaGateway.analyze(authorId, 本书 TXT)`（新 version + 候选 Feature）。
 *
 * 仍未接入：偏好手工补充/确认、Core 学习开关暂停/恢复、DNA 特征确认/拒绝（界面如实标注）。
 */
@Composable
fun AuthorPage(state: DesktopAppState) {
    val palette = QianyanTheme.palette
    val scope = rememberCoroutineScope()
    var tab by remember { mutableStateOf(0) }
    var context by remember { mutableStateOf<AuthorContext?>(null) }
    var policies by remember { mutableStateOf<List<DecisionPolicy>>(emptyList()) }
    // M-37：待确认候选核心（authorCoreGateway.viewCandidates；REVOKED/STABLE 不出现）
    var candidates by remember { mutableStateOf<List<AuthorCoreCandidate>>(emptyList()) }
    // M-37：DNA 重建可用素材（本书 TXT；空 ⇒ 后端只会产出 EMPTY version，故在 UI 阻断）
    var txtDocIds by remember { mutableStateOf<List<TxtDocumentId>>(emptyList()) }
    var coreError by remember { mutableStateOf<String?>(null) }
    var dnaError by remember { mutableStateOf<String?>(null) }
    var dnaSummary by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }

    val novel = state.novel
    LaunchedEffect(novel?.novelId, state.refreshKey) {
        loading = true
        state.load {
            val ctx = it.authorContextProjection.project(novel?.novelId)
            context = ctx
            policies = runCatching {
                it.decisionModelUseCases.decide(ctx, DecisionType.STORY_DIRECTION, DecisionType.WRITING_STYLE)
            }.getOrDefault(emptyList())
            candidates = runCatching { it.authorCoreGateway.viewCandidates() }.getOrDefault(emptyList())
            txtDocIds = runCatching {
                novel?.novelId
                    ?.let { novelId -> it.txts.findDocumentsByNovel(novelId).map { doc -> doc.documentId } }
                    .orEmpty()
            }.getOrDefault(emptyList())
        }
        loading = false
    }

    val ctx = context
    Column(Modifier.fillMaxSize()) {
        PageHeader(
            "作者智能",
            meta = novel?.title ?: "全局",
            actions = {
                Text(
                    "读取：authorContextProjection.project(${if (novel == null) "null" else "novelId"})",
                    style = QianyanCodeStyle,
                    color = palette.text3,
                )
            },
        )
        QianyanTabs(
            listOf(
                "偏好 · ${ctx?.preferences?.size ?: 0}",
                "风格核心 · ${ctx?.cores?.size ?: 0}",
                "Author DNA · ${ctx?.dna?.size ?: 0}",
                "决策模型 · ${policies.size}",
            ),
            tab,
        ) { tab = it }

        Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(QianyanDimens.PageX)) {
            when {
                loading -> LoadingState()

                tab == 0 -> Column(Modifier.fillMaxWidth()) {
                    if (ctx == null || ctx.preferences.isEmpty()) {
                        EmptyState("还没有作者偏好", "偏好来自作者长期创作决策的沉淀（P16–P17 学习链路）")
                    } else {
                        ctx.preferences.forEach { p ->
                            Column(Modifier.fillMaxWidth().padding(vertical = 7.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(p.statement, style = MaterialTheme.typography.bodyLarge, color = palette.text, modifier = Modifier.weight(1f))
                                    Tag(statusLabel(p.dimension.name), palette.text3)
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        "置信 ${(p.confidence.value * 100).toInt()}%",
                                        style = QianyanCodeStyle,
                                        color = palette.text3,
                                    )
                                }
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    "作用域 ${statusLabel(p.scope.name)}${p.revocable.let { if (it) " · 可撤销" else "" }}",
                                    style = QianyanCodeStyle,
                                    color = palette.text3,
                                )
                            }
                            HLine()
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    PendingNote(
                        "authorPreferenceUseCases.addExplicitPreference / confirmPreference / rejectPreference",
                        "手工补充与确认偏好本轮未接入。",
                    )
                    SourceNote("来源：authorContextProjection.project（只读投影）")
                }

                tab == 1 -> Column(Modifier.fillMaxWidth()) {
                    if (ctx == null || ctx.cores.isEmpty()) {
                        EmptyState("还没有风格核心", "风格核心由长期证据沉淀并确认（authorCoreUseCases）")
                    } else {
                        ctx.cores.forEach { c ->
                            Column(Modifier.fillMaxWidth().padding(vertical = 7.dp)) {
                                Text(c.statement, style = MaterialTheme.typography.bodyLarge, color = palette.text)
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    listOfNotNull(
                                        "pattern ${c.patternKey}",
                                        statusLabel(c.scope.name),
                                        "置信 ${(c.confidence.value * 100).toInt()}%",
                                        c.condition?.let { "条件 $it" },
                                    ).joinToString("  ·  "),
                                    style = QianyanCodeStyle,
                                    color = palette.text3,
                                )
                            }
                            HLine()
                        }
                    }
                    Spacer(Modifier.height(14.dp))
                    SectionLabel("候选核心（待确认）· ${candidates.size}")
                    if (candidates.isEmpty()) {
                        Text(
                            "还没有候选核心：门决策（通过确认 / 拒绝）会沉淀观测，累计 ≥" +
                                "${AuthorCoreAggregator.MIN_OBSERVATION} 次观测后即可在此确认。",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.text3,
                        )
                    } else {
                        candidates.forEach { c ->
                            Column(Modifier.fillMaxWidth().padding(vertical = 7.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        c.statement.ifBlank { c.patternKey },
                                        style = MaterialTheme.typography.bodyLarge,
                                        color = palette.text,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Tag(
                                        if (authorCandidateConfirmable(c)) "可确认" else "观测 ${c.observationCount}/${AuthorCoreAggregator.MIN_OBSERVATION}",
                                        if (authorCandidateConfirmable(c)) palette.accent else palette.text3,
                                    )
                                }
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    listOfNotNull(
                                        "pattern ${c.patternKey}",
                                        statusLabel(c.scope.name),
                                        "观测 ${c.observationCount}",
                                        "置信 ${(c.confidence.value * 100).toInt()}%",
                                    ).joinToString("  ·  "),
                                    style = QianyanCodeStyle,
                                    color = palette.text3,
                                )
                                Spacer(Modifier.height(6.dp))
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    ActionButton(
                                        "确认",
                                        ActionLevel.TEXT,
                                        authorCandidateConfirmable(c) && !state.busy,
                                    ) {
                                        coreError = null
                                        scope.launch {
                                            try {
                                                val core = state.load { it.authorCoreGateway.confirmCoreCandidate(c.candidateId) }
                                                state.toast("已确认风格核心 v${core.version}（STABLE）")
                                                state.refreshKey++
                                            } catch (e: Exception) {
                                                coreError = messageFor(e)
                                            }
                                        }
                                    }
                                    ActionButton(
                                        "拒绝",
                                        ActionLevel.TEXT,
                                        authorCandidateRejectable(c) && !state.busy,
                                    ) {
                                        coreError = null
                                        scope.launch {
                                            try {
                                                state.load { it.authorCoreGateway.rejectCoreCandidate(c.candidateId) }
                                                state.toast("已拒绝候选「${c.patternKey}」")
                                                state.refreshKey++
                                            } catch (e: Exception) {
                                                coreError = messageFor(e)
                                            }
                                        }
                                    }
                                }
                            }
                            HLine()
                        }
                    }
                    coreError?.let { message ->
                        Spacer(Modifier.height(6.dp))
                        Text(message, style = MaterialTheme.typography.bodySmall, color = palette.del)
                    }
                    Spacer(Modifier.height(12.dp))
                    PendingNote(
                        "authorCoreUseCases.pauseCoreLearning / resumeCoreLearning",
                        "学习开关（暂停/恢复）本轮仍未接入。",
                    )
                    SourceNote(
                        "来源：authorContextProjection.project（STABLE 只读投影）+ authorCoreGateway.viewCandidates（待确认候选）；" +
                            "确认 / 拒绝经 confirmCoreCandidate / rejectCoreCandidate",
                    )
                }

                tab == 2 -> Column(Modifier.fillMaxWidth()) {
                    if (ctx == null || ctx.dna.isEmpty()) {
                        EmptyState("还没有 Author DNA", "DNA 从作者样本中提炼（authorDnaUseCases.rebuild，需 LLM）")
                    } else {
                        ctx.dna.forEach { f ->
                            Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(f.featureKey, style = QianyanCodeStyle, color = palette.text3)
                                    Spacer(Modifier.width(8.dp))
                                    Text(f.value.ifBlank { "—" }, style = MaterialTheme.typography.bodyLarge, color = palette.text, modifier = Modifier.weight(1f))
                                    Text("${(f.confidence.value * 100).toInt()}%", style = QianyanCodeStyle, color = palette.text3)
                                }
                                if (f.statement.isNotBlank()) {
                                    Text(preview(f.statement, 90), style = MaterialTheme.typography.bodySmall, color = palette.text2)
                                }
                            }
                            HLine()
                        }
                    }
                    Spacer(Modifier.height(14.dp))
                    val blockReason = dnaRebuildBlockReason(txtDocIds.size)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        ActionButton("重建 DNA", ActionLevel.PRIMARY, blockReason == null && !state.busy) {
                            dnaError = null
                            val documentIds = txtDocIds
                            scope.launch {
                                try {
                                    val dna = state.load { container ->
                                        val authorId = container.authorIntelligenceGateway
                                            .getOrCreateAuthorProfile().profileId
                                        container.authorDnaGateway.analyze(authorId, documentIds)
                                    }
                                    dnaSummary = "最新版本 v${dna.version} · ${dna.features.size} 个候选特征（确认后才进入上方投影）"
                                    state.toast("DNA 重建完成：v${dna.version}（${dna.features.size} 个候选特征）")
                                    state.refreshKey++
                                } catch (e: Exception) {
                                    dnaError = messageFor(e)
                                }
                            }
                        }
                        Spacer(Modifier.width(8.dp))
                        Text(
                            "素材 ${txtDocIds.size} 份 TXT（本书）",
                            style = QianyanCodeStyle,
                            color = palette.text3,
                        )
                    }
                    blockReason?.let { reason ->
                        Spacer(Modifier.height(4.dp))
                        Text(reason, style = MaterialTheme.typography.bodySmall, color = palette.text3)
                    }
                    dnaSummary?.let { summary ->
                        Spacer(Modifier.height(6.dp))
                        Text(summary, style = MaterialTheme.typography.bodySmall, color = palette.text2)
                    }
                    dnaError?.let { message ->
                        Spacer(Modifier.height(6.dp))
                        Text(message, style = MaterialTheme.typography.bodySmall, color = palette.del)
                    }
                    Spacer(Modifier.height(12.dp))
                    PendingNote(
                        "authorDnaUseCases.confirmFeature / rejectFeature",
                        "DNA 特征确认 / 拒绝本轮仍未接入（本单只接「重建」）。",
                    )
                    SourceNote("来源：authorDnaGateway.analyze(authorId, 本书 TXT)（重建必调 LLM，产出新 version + 候选 Feature）")
                }

                else -> Column(Modifier.fillMaxWidth()) {
                    Text(
                        "决策模型把作者上下文解析成策略（P19 · stateless：只读作者上下文，不自行 decide）。",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.text2,
                    )
                    Spacer(Modifier.height(12.dp))
                    if (policies.isEmpty()) {
                        EmptyState("没有可展示的策略", "需要作者上下文（偏好 / 风格核心 / DNA）才能解析出策略")
                    } else {
                        policies.forEach { p ->
                            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    when (p.decisionType) {
                                        DecisionType.STORY_DIRECTION -> "故事方向"
                                        DecisionType.WRITING_STYLE -> "文风表达"
                                    },
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = palette.text,
                                    modifier = Modifier.weight(1f),
                                )
                                Tag(statusLabel(p.outcome.name), palette.accent)
                                Spacer(Modifier.width(6.dp))
                                Text(statusLabel(p.source.name), style = QianyanCodeStyle, color = palette.text3)
                            }
                            HLine()
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    SectionLabel("说明")
                    Text(
                        "策略由后端一次性产生并随 Checkpoint 持久化（FD-4）；UI 只做展示，不参与决策、不重算。",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.text3,
                        fontWeight = FontWeight.Normal,
                    )
                    SourceNote("来源：decisionModelUseCases.decide(authorContext, types)（只读）")
                }
            }
        }
    }
}

/**
 * M-37 · 候选核心「确认」可点判定（纯投影，供页面与测试共用）。
 *
 * 只认**待确认**候选且达到 `confirmCoreCandidate` 的 min-observation 门槛
 * （[AuthorCoreAggregator.MIN_OBSERVATION]）：未达门槛就点确认必然被后端拒绝，
 * 故 UI 不提供按钮，避免把"不可确认"误报成"操作失败"。
 */
fun authorCandidateConfirmable(candidate: AuthorCoreCandidate): Boolean =
    candidate.status == AuthorCoreStatus.CANDIDATE &&
        candidate.observationCount >= AuthorCoreAggregator.MIN_OBSERVATION

/** M-37 · 候选核心「拒绝」可点判定：仅待确认候选；STABLE / REVOKED 为既有终态，本页不改写。 */
fun authorCandidateRejectable(candidate: AuthorCoreCandidate): Boolean =
    candidate.status == AuthorCoreStatus.CANDIDATE

/**
 * M-37 · Author DNA 重建的阻断原因（null = 可点）。
 *
 * 无 TXT 素材时 `AuthorDnaUseCases.rebuild` 只会产出 EMPTY version（无 Feature），
 * 在 UI 先阻断并说明缺什么，比让用户看到一个"空成功"更诚实。
 */
fun dnaRebuildBlockReason(sourceCount: Int): String? =
    if (sourceCount <= 0) "没有可用的 TXT 素材：先在「素材」页导入 TXT，再重建 DNA" else null
