package com.qianyan.app.desktop.ui.pages

import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.qianyan.app.desktop.ui.ActionButton
import com.qianyan.app.desktop.ui.ActionLevel
import com.qianyan.app.desktop.ui.DesktopAppState
import com.qianyan.app.desktop.ui.EmptyState
import com.qianyan.app.desktop.ui.HLine
import com.qianyan.app.desktop.ui.LoadingState
import com.qianyan.app.desktop.ui.PageHeader
import com.qianyan.app.desktop.ui.SectionLabel
import com.qianyan.app.desktop.ui.Tag
import com.qianyan.app.desktop.ui.UiCard
import com.qianyan.app.desktop.ui.foreshadowStateLabel
import com.qianyan.app.desktop.ui.preview
import com.qianyan.app.desktop.ui.theme.QianyanCodeStyle
import com.qianyan.app.desktop.ui.theme.QianyanDimens
import com.qianyan.app.desktop.ui.theme.QianyanShapes
import com.qianyan.app.desktop.ui.theme.QianyanTheme
import com.qianyan.model.ChapterId
import com.qianyan.model.ForeshadowingId
import com.qianyan.model.TimelineEntryId
import com.qianyan.model.WorldRuleId
import com.qianyan.model.story.ForeshadowLifecycleState
import com.qianyan.model.workspace.WorkspaceObjectKind
import kotlinx.coroutines.launch
import com.qianyan.model.workspace.WorkspaceSelection

/* ---------------- 页内 Tab（下划线式，不是胶囊） ---------------- */

@Composable
private fun PageTabs(tabs: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    val palette = QianyanTheme.palette
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
            .padding(horizontal = QianyanDimens.PageX, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        tabs.forEachIndexed { index, label ->
            val on = index == selected
            val source = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
            val hovered by source.collectIsHoveredAsState()
            Text(
                label,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (on) FontWeight.Medium else FontWeight.Normal,
                color = when {
                    on -> palette.accent
                    hovered -> palette.text
                    else -> palette.text2
                },
                maxLines = 1,
                modifier = Modifier
                    .clip(RoundedCornerShape(QianyanShapes.r))
                    .background(
                        when {
                            on -> palette.selection
                            hovered -> palette.hover
                            else -> Color.Transparent
                        },
                    )
                    .clickable(interactionSource = source, indication = null) { onSelect(index) }
                    .padding(horizontal = 12.dp, vertical = 6.dp),
            )
        }
    }
    HLine()
}

/**
 * 12.3 · 故事（只有 故事基础 / 大纲 / 剧情 / 伏笔）。
 *
 * 真实来源：`storyFoundationRepository`（既有 StoryFoundation：题材 / 主题 / 冲突 / 承诺 /
 * 故事类型 / 视角 / 读者基调 / 写作规则）· Story State Event · Foreshadow。
 * 「大纲」在当前领域模型里**没有稳定 Canonical 来源** ⇒ 如实空态，不伪造结构树。
 */
@Composable
fun StoryPage(state: DesktopAppState) {
    val palette = QianyanTheme.palette
    var tab by remember { mutableStateOf(0) }
    var foundation by remember { mutableStateOf<StoryFoundationView?>(null) }
    var events by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    var foreshadows by remember { mutableStateOf<List<ForeshadowRow>>(emptyList()) }
    var chapterTitles by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var loading by remember { mutableStateOf(true) }

    LaunchedEffect(state.novel?.novelId, state.refreshKey) {
        val novelId = state.novel?.novelId
        if (novelId == null) {
            loading = false
            return@LaunchedEffect
        }
        loading = true
        state.load {
            val f = it.storyFoundationRepository.getStoryFoundation(novelId)
            foundation = f?.let { found ->
                StoryFoundationView(
                    version = "v${found.version}",
                    genre = found.genre.joinToString(" · ") { g -> g.value },
                    theme = found.direction.theme,
                    conflict = found.direction.conflict,
                    promise = found.direction.promise,
                    storyType = found.direction.storyType,
                    pov = found.audience.pov,
                    readerTone = found.audience.readerTone,
                    rules = found.policy.rules,
                )
            }
            events = it.storyState.listEvents(novelId, null).map { e -> e.name to e.description }
            foreshadows = it.storyState.listForeshadows(novelId, null).map { f2 ->
                ForeshadowRow(
                    id = f2.foreshadowId.value,
                    content = f2.content,
                    state = f2.state.name,
                    chapterLabel = f2.chapterId?.value,
                )
            }
            chapterTitles = it.chapters.listByNovel(novelId, null)
                .associate { ch -> ch.chapterId.value to "第 ${ch.order} 章 ${ch.title}" }
        }
        loading = false
    }

    Column(Modifier.fillMaxSize()) {
        PageHeader("故事", meta = state.novel?.title)
        PageTabs(listOf("总览", "故事基础", "大纲", "剧情", "伏笔", "故事方向", "叙事账本", "上下文包", "滚动地平线"), tab) { tab = it }

        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(QianyanDimens.PageX)) {
            when {
                state.novel == null -> EmptyState("尚未打开作品", "从顶部「当前作品」打开或新建作品")
                loading -> LoadingState()
                tab == 0 -> StoryOverview(foundation, events, foreshadows, chapterTitles)
                tab == 1 -> StoryFoundationBlock(foundation)
                tab == 2 -> EmptyState(
                    "大纲没有稳定来源",
                    "当前领域模型里没有 Canonical 的分卷 / 分幕结构（不伪造）。剧情节拍请见「剧情」。",
                )

                tab == 3 -> if (events.isEmpty()) {
                    EmptyState("还没有事件", "Story State 里还没有事件记录")
                } else {
                    Column(Modifier.fillMaxWidth()) {
                        events.forEach { (name, desc) ->
                            Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                                Text(name.ifBlank { "未命名事件" }, style = MaterialTheme.typography.bodyLarge, color = palette.text)
                                if (desc.isNotBlank()) {
                                    Spacer(Modifier.height(3.dp))
                                    Text(desc, style = MaterialTheme.typography.bodySmall, color = palette.text2, maxLines = 4)
                                }
                            }
                            HLine()
                        }
                    }
                }

                tab == 4 -> ForeshadowLedgerTab(state, foreshadows, chapterTitles)
                tab == 5 -> StoryDirectionTab(state)
                tab == 6 -> NarrativeLedgerTab(state)
                tab == 7 -> ContextPackTab(state)
                else -> RollingHorizonTab(state)
            }
            Spacer(Modifier.height(24.dp))
            Text(
                "以上为只读展示：这些设定是 Qianyan 写作时的约束来源。点击条目会把「当前对象」切到该对象。",
                style = MaterialTheme.typography.labelSmall,
                color = palette.text3,
            )
        }
    }
}

@Composable
private fun StoryOverview(
    foundation: StoryFoundationView?,
    events: List<Pair<String, String>>,
    foreshadows: List<ForeshadowRow>,
    chapterTitles: Map<String, String>,
) {
    val palette = QianyanTheme.palette
    Column(Modifier.fillMaxWidth()) {
        SectionLabel("故事线")
        if (foundation == null) {
            EmptyState("故事基础尚未确认", "确认后会在这里显示题材、主题、冲突与承诺")
        } else {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(13.dp)) {
                UiCard(
                    modifier = Modifier.weight(1f),
                    title = foundation.theme.ifBlank { "故事基础" },
                    meta = listOf(foundation.genre, foundation.pov).filter { it.isNotBlank() }.joinToString(" · "),
                    tags = listOf(foundation.storyType, foundation.readerTone).filter { it.isNotBlank() },
                ) {
                    if (foundation.conflict.isNotBlank()) {
                        Spacer(Modifier.height(9.dp))
                        Text(foundation.conflict, style = MaterialTheme.typography.bodySmall, color = palette.text2, maxLines = 4)
                    }
                }
                UiCard(
                    modifier = Modifier.weight(1f),
                    title = "叙事承诺",
                    meta = "故事方向",
                    tags = foundation.rules.take(2).map { preview(it, 12) },
                ) {
                    Spacer(Modifier.height(9.dp))
                    Text(
                        foundation.promise.ifBlank { "尚未填写承诺" },
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.text2,
                        maxLines = 4,
                    )
                }
            }
        }

        Spacer(Modifier.height(22.dp))
        SectionLabel("剧情节点 · ${events.size}")
        if (events.isEmpty()) {
            EmptyState("还没有事件", "Story State 里还没有事件记录")
        } else {
            events.take(6).forEach { (name, desc) ->
                Row(Modifier.fillMaxWidth().padding(vertical = 9.dp), verticalAlignment = Alignment.Top) {
                    Column(Modifier.weight(1f)) {
                        Text(name.ifBlank { "未命名事件" }, style = MaterialTheme.typography.bodyLarge, color = palette.text, maxLines = 2)
                        if (desc.isNotBlank()) {
                            Spacer(Modifier.height(3.dp))
                            Text(desc, style = MaterialTheme.typography.bodySmall, color = palette.text2, maxLines = 2)
                        }
                    }
                    Spacer(Modifier.width(10.dp))
                    Tag("事件", palette.text3)
                }
                HLine()
            }
        }

        Spacer(Modifier.height(22.dp))
        SectionLabel("伏笔 · ${foreshadows.size}")
        if (foreshadows.isEmpty()) {
            EmptyState("还没有伏笔", "Story State 里还没有伏笔记录")
        } else {
            foreshadows.take(6).forEach { row ->
                Row(Modifier.fillMaxWidth().padding(vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(row.content.ifBlank { row.id }, style = MaterialTheme.typography.bodyLarge, color = palette.text, maxLines = 2)
                        val where = row.chapterLabel?.let { chapterTitles[it] }
                        if (where != null) {
                            Spacer(Modifier.height(2.dp))
                            Text(where, style = QianyanCodeStyle, color = palette.text3)
                        }
                    }
                    Spacer(Modifier.width(10.dp))
                    Tag(foreshadowStateLabel(row.state), statusTintForForeshadow(row.state))
                }
                HLine()
            }
        }

        Spacer(Modifier.height(24.dp))
        Text(
            "以上为只读展示：这些设定是 Qianyan 写作时的约束来源。",
            style = MaterialTheme.typography.labelSmall,
            color = palette.text3,
        )
    }
}

@Composable
private fun statusTintForForeshadow(state: String): Color = when (state) {
    "RESOLVED" -> QianyanTheme.palette.add
    "ABANDONED" -> QianyanTheme.palette.text3
    "ACTIVE" -> QianyanTheme.palette.accent
    else -> QianyanTheme.palette.text2
}

private data class StoryFoundationView(
    val version: String,
    val genre: String,
    val theme: String,
    val conflict: String,
    val promise: String,
    val storyType: String,
    val pov: String,
    val readerTone: String,
    val rules: List<String>,
)

/**
 * T-O07-A · 伏笔账本（作者入口）：埋下 → 推进 → 兑现（绑章节）→ 放弃。
 *
 * 只写 Original 伏笔的生命周期元数据（`foreshadowAuthoring`，零正文写入）；终态不可再迁移。
 */
@Composable
private fun ForeshadowLedgerTab(
    state: DesktopAppState,
    foreshadows: List<ForeshadowRow>,
    chapterTitles: Map<String, String>,
) {
    val palette = QianyanTheme.palette
    val novelId = state.novel?.novelId
    var content by remember(novelId) { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var payoffFor by remember { mutableStateOf<String?>(null) }
    val defaultChapterId = state.workspace.selection
        ?.takeIf { it.kind == WorkspaceObjectKind.CHAPTER }
        ?.chapterId

    fun create() {
        if (novelId == null || busy || content.isBlank()) return
        busy = true
        state.scope.launch {
            val ok = runCatching {
                state.load { it.foreshadowAuthoring.create(novelId, defaultChapterId, content) }
            }.isSuccess
            busy = false
            if (ok) content = ""
            state.toast(if (ok) "已埋下伏笔" else "埋下伏笔失败")
            state.refreshKey++
        }
    }

    fun transition(id: String, target: ForeshadowLifecycleState, payoff: ChapterId? = null) {
        if (novelId == null || busy) return
        busy = true
        payoffFor = null
        state.scope.launch {
            val result = runCatching {
                state.load {
                    it.foreshadowAuthoring.transition(novelId, ForeshadowingId(id), target, null, payoff)
                }
            }
            busy = false
            state.toast(
                result.fold(
                    onSuccess = { when (target) {
                        ForeshadowLifecycleState.ACTIVE -> "伏笔已推进"
                        ForeshadowLifecycleState.RESOLVED -> "伏笔已兑现"
                        else -> "伏笔已放弃"
                    } },
                    onFailure = { e -> e.message ?: "操作失败" },
                ),
            )
            state.refreshKey++
        }
    }

    Column(Modifier.fillMaxWidth()) {
        SectionLabel("埋下伏笔")
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.weight(1f)
                    .clip(RoundedCornerShape(QianyanShapes.r3))
                    .background(palette.soft)
                    .padding(horizontal = 12.dp, vertical = 9.dp),
            ) {
                if (content.isEmpty()) {
                    Text("一句话描述这条伏笔…", style = MaterialTheme.typography.bodySmall, color = palette.text3)
                }
                BasicTextField(
                    value = content,
                    onValueChange = { content = it },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(color = palette.text),
                    cursorBrush = SolidColor(palette.accent),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Spacer(Modifier.width(8.dp))
            ActionButton(
                "埋下伏笔",
                ActionLevel.PRIMARY,
                enabled = !busy && content.isNotBlank(),
                onClick = { create() },
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(
            if (defaultChapterId != null) "默认埋在当前章节" else "先在左侧选中章节，否则伏笔不绑定章节",
            style = MaterialTheme.typography.labelSmall,
            color = palette.text3,
        )

        Spacer(Modifier.height(18.dp))
        SectionLabel("伏笔 · ${foreshadows.size}")
        if (foreshadows.isEmpty()) {
            EmptyState("还没有伏笔", "在上方输入一条伏笔并埋下")
        } else {
            foreshadows.forEach { row ->
                Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            row.content.ifBlank { row.id },
                            style = MaterialTheme.typography.bodyLarge,
                            color = palette.text,
                            maxLines = 2,
                            modifier = Modifier.weight(1f).clickable {
                                state.workspace.select(
                                    WorkspaceSelection(
                                        projectId = state.novel!!.projectId,
                                        kind = WorkspaceObjectKind.FORESHADOW,
                                        novelId = state.novel!!.novelId,
                                        foreshadowId = ForeshadowingId(row.id),
                                    ),
                                )
                            },
                        )
                        Spacer(Modifier.width(10.dp))
                        Tag(foreshadowStateLabel(row.state), statusTintForForeshadow(row.state))
                    }
                    row.chapterLabel?.let { id -> chapterTitles[id] }?.let { where ->
                        Spacer(Modifier.height(2.dp))
                        Text(where, style = QianyanCodeStyle, color = palette.text3)
                    }
                    Spacer(Modifier.height(8.dp))
                    when (row.state) {
                        "PLANTED" -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            ActionButton("推进为进行中", ActionLevel.SECONDARY, enabled = !busy) {
                                transition(row.id, ForeshadowLifecycleState.ACTIVE)
                            }
                            ActionButton("放弃", ActionLevel.TEXT, enabled = !busy) {
                                transition(row.id, ForeshadowLifecycleState.ABANDONED)
                            }
                        }

                        "ACTIVE" -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Box {
                                ActionButton("兑现…", ActionLevel.SECONDARY, enabled = !busy && chapterTitles.isNotEmpty()) {
                                    payoffFor = row.id
                                }
                                DropdownMenu(
                                    expanded = payoffFor == row.id,
                                    onDismissRequest = { payoffFor = null },
                                ) {
                                    chapterTitles.entries.forEach { (id, label) ->
                                        DropdownMenuItem(
                                            text = { Text(label, color = palette.text) },
                                            onClick = { transition(row.id, ForeshadowLifecycleState.RESOLVED, ChapterId(id)) },
                                        )
                                    }
                                }
                            }
                            ActionButton("放弃", ActionLevel.TEXT, enabled = !busy) {
                                transition(row.id, ForeshadowLifecycleState.ABANDONED)
                            }
                        }

                        else -> {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                ActionButton("推进为进行中", ActionLevel.SECONDARY, enabled = false) {}
                                ActionButton("兑现…", ActionLevel.SECONDARY, enabled = false) {}
                            }
                            Spacer(Modifier.height(4.dp))
                            Text(
                                if (row.state == "RESOLVED") "已兑现，不可再迁移" else "已放弃，不可再迁移",
                                style = MaterialTheme.typography.labelSmall,
                                color = palette.text3,
                            )
                        }
                    }
                }
                HLine()
            }
        }
    }
}

private data class ForeshadowRow(
    val id: String,
    val content: String,
    val state: String,
    val chapterLabel: String?,
)

@Composable
private fun StoryFoundationBlock(foundation: StoryFoundationView?) {
    val palette = QianyanTheme.palette
    if (foundation == null) {
        EmptyState("故事基础尚未确认", "Story Foundation 确认后会在此显示题材、主题、冲突与写作规则")
        return
    }
    Column(Modifier.fillMaxWidth()) {
        SectionLabel("故事基础 · ${foundation.version}")
        StoryField("题材", foundation.genre)
        StoryField("主题", foundation.theme)
        StoryField("冲突", foundation.conflict)
        StoryField("承诺", foundation.promise)
        StoryField("故事类型", foundation.storyType)
        StoryField("叙事视角", foundation.pov)
        StoryField("读者基调", foundation.readerTone)

        if (foundation.rules.isNotEmpty()) {
            Spacer(Modifier.height(18.dp))
            SectionLabel("写作规则")
            foundation.rules.forEach { rule ->
                Text(
                    "· ${preview(rule, 90)}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.text2,
                    modifier = Modifier.padding(vertical = 2.dp),
                )
            }
        }
    }
}

@Composable
private fun StoryField(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.Top) {
        Text(
            label,
            style = MaterialTheme.typography.bodySmall,
            color = QianyanTheme.palette.text3,
            modifier = Modifier.width(72.dp),
        )
        Text(
            value.ifBlank { "—" },
            style = MaterialTheme.typography.bodyMedium,
            color = QianyanTheme.palette.text,
            modifier = Modifier.weight(1f),
        )
    }
}

/**
 * 12.4 · 世界（只有 世界规则 / 地点 / 势力 / 时间线）。
 *
 * 真实来源：Story State WorldRule · TimelineEntry。
 * 「地点」「势力」在当前领域模型里没有稳定 Canonical 来源 ⇒ 如实空态。
 */
@Composable
fun WorldPage(state: DesktopAppState) {
    val palette = QianyanTheme.palette
    var tab by remember { mutableStateOf(0) }
    var rules by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    var timeline by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    var chapterTitles by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var loading by remember { mutableStateOf(true) }

    LaunchedEffect(state.novel?.novelId, state.refreshKey) {
        val novelId = state.novel?.novelId
        if (novelId == null) {
            loading = false
            return@LaunchedEffect
        }
        loading = true
        state.load {
            rules = it.storyState.listWorldRules(novelId, null).map { r -> r.ruleId.value to r.content }
            timeline = it.storyState.listTimelineEntries(novelId, null)
                .map { t -> t.id.value to t.description }
            chapterTitles = it.chapters.listByNovel(novelId, null)
                .associate { ch -> ch.chapterId.value to "第 ${ch.order} 章" }
        }
        loading = false
    }

    Column(Modifier.fillMaxSize()) {
        PageHeader("世界", meta = state.novel?.title)
        PageTabs(listOf("世界规则", "地点", "势力", "时间线", "全量视图"), tab) { tab = it }

        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(QianyanDimens.PageX)) {
            when {
                state.novel == null -> EmptyState("尚未打开作品", "从顶部「当前作品」打开或新建作品")
                loading -> LoadingState()

                tab == 0 -> if (rules.isEmpty()) {
                    EmptyState("还没有世界规则", "Story State 里还没有世界规则记录")
                } else {
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        rules.forEach { (id, content) ->
                            UiCard(
                                modifier = Modifier.fillMaxWidth(),
                                meta = "世界规则",
                                onClick = {
                                    state.workspace.select(
                                        WorkspaceSelection(
                                            projectId = state.novel!!.projectId,
                                            kind = WorkspaceObjectKind.WORLD_RULE,
                                            novelId = state.novel!!.novelId,
                                            worldRuleId = WorldRuleId(id),
                                        ),
                                    )
                                },
                            ) {
                                Text(content, style = MaterialTheme.typography.bodyMedium, color = palette.text, maxLines = 5)
                            }
                        }
                    }
                }

                tab == 1 -> EmptyState("地点没有稳定来源", "当前领域模型里没有 Canonical 的地点实体（不伪造）")

                tab == 2 -> EmptyState("势力没有稳定来源", "当前领域模型里没有 Canonical 的势力实体（不伪造）")

                tab == 3 -> if (timeline.isEmpty()) {
                    EmptyState("还没有时间线条目", "Story State 里还没有时间线记录")
                } else {
                    Column(Modifier.fillMaxWidth().padding(start = 4.dp)) {
                        timeline.forEachIndexed { index, (id, desc) ->
                            Row(Modifier.fillMaxWidth()) {
                                // 时间线轴：细线 + 节点（不是彩色图形）
                                Column(Modifier.width(18.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                    Box(
                                        Modifier.width(7.dp).height(7.dp)
                                            .clip(RoundedCornerShape(4.dp))
                                            .background(palette.lineStrong),
                                    )
                                    if (index != timeline.lastIndex) {
                                        Box(Modifier.width(1.dp).height(34.dp).background(palette.line))
                                    }
                                }
                                Spacer(Modifier.width(10.dp))
                                Column(
                                    Modifier.weight(1f).clickable {
                                        state.workspace.select(
                                            WorkspaceSelection(
                                                projectId = state.novel!!.projectId,
                                                kind = WorkspaceObjectKind.TIMELINE_ENTRY,
                                                novelId = state.novel!!.novelId,
                                                timelineEntryId = TimelineEntryId(id),
                                            ),
                                        )
                                    }.padding(bottom = 10.dp),
                                ) {
                                    Text(
                                        desc.ifBlank { id },
                                        style = MaterialTheme.typography.bodyLarge,
                                        color = palette.text,
                                        maxLines = 3,
                                    )
                                }
                            }
                        }
                    }
                }
                else -> WorldFullViewTab(state)
            }
            Spacer(Modifier.height(24.dp))
            Text(
                "以上为只读展示：这些设定是 Qianyan 写作时的约束来源。",
                style = MaterialTheme.typography.labelSmall,
                color = palette.text3,
            )
        }
    }
}
