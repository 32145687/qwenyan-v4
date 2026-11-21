package com.qianyan.application.usecase.tool

import com.qianyan.application.error.ApplicationException
import com.qianyan.application.usecase.chapter.ChapterUseCases
import com.qianyan.application.usecase.novel.NovelUseCases
import com.qianyan.application.usecase.project.ProjectUseCases
import com.qianyan.application.usecase.story.WorldModelReadUseCases
import com.qianyan.application.usecase.writing.WriterUseCases
import com.qianyan.model.ActivityId
import com.qianyan.model.ChapterId
import com.qianyan.model.NovelId
import com.qianyan.model.ProjectId
import com.qianyan.model.action.ActionDecision
import com.qianyan.model.action.ActionRisk
import com.qianyan.model.action.AgentAction
import com.qianyan.model.action.AgentActionKind
import com.qianyan.model.context.StoryWorldContext
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/**
 * DSH-09R · 工具作用域（DSH-10 由运行时注入）。
 *
 * 只携带读取真实数据所需的项目锚；DSH-10 起可带 `activityId`，非空时每次调用写既有 ToolCallLog。
 */
data class ReadOnlyToolScope(
    val projectId: ProjectId,
    val novelId: NovelId,
    val chapterId: ChapterId? = null,
    /** DSH-10：非空时每次工具调用写既有 ToolCallLog；为空则跳过留痕（结果照常返回）。 */
    val activityId: ActivityId? = null,
)

/**
 * DSH-09R · 四件只读工具的真实数据读取器（命名避开 ToolExecutor，避免与既有工具执行器混淆）。
 *
 * 数据来源全部是既有只读 Product Tool（GetWorldContext / GetNovel / GetProjectState /
 * ListChapters / GetLatestDraft）→ 既有 Application 读用例 → Repository；Agent 不直读
 * World Model / Canonical Repository，也不产生任何写入。
 *
 * 保护：
 *  - 每条摘要 ≤120 字、正文片段 ≤200 字、拼装 ≤2000 字（超限注明「已截断」）；
 *  - 正文检索最多扫描 20 章、命中上限 limit（默认 5，上限 20）；
 *  - 空数据返回空列表 + `ok=true`，**不伪造**；业务异常一律转为 `ok=false` 可读摘要。
 *
 * 权限：每次执行前经既有 [ActionPolicyUseCases] 的读取判定（[evaluateAction] 注入，
 * 默认 READ/SEARCH 恒放行）；拒绝 → `ok=false`，不抛异常。
 */
class ReadOnlyToolReader(
    novels: NovelUseCases,
    projects: ProjectUseCases,
    chapters: ChapterUseCases,
    writer: WriterUseCases,
    worldRead: WorldModelReadUseCases,
    private val evaluateAction: (AgentActionKind) -> ActionDecision = { kind ->
        ActionDecision.Allowed(AgentAction(kind), ActionRisk.LOW, "只读/派生动作，不改动任何长期事实")
    },
) {

    private val worldTool = GetWorldContextTool(novels, worldRead)
    private val novelTool = GetNovelTool(novels)
    private val projectStateTool = GetProjectStateTool(projects)
    private val listChaptersTool = ListChaptersTool(novels, chapters)
    private val latestDraftTool = GetLatestDraftTool(novels, chapters, writer)

    init {
        // 依赖方向守卫：执行器只持有既有读用例（构造即校验），不触碰 Repository / 写能力。
        require(ReadOnlyToolCatalog.specs.all { it.readOnly }) { "只读工具目录必须全只读" }
    }

    /** 执行一件工具；所有失败均返回 `ok=false`，不向调用方抛异常。 */
    fun execute(name: String, args: Map<String, String>, scope: ReadOnlyToolScope): ReadOnlyToolResult {
        val spec = ReadOnlyToolCatalog.findBy(name) ?: return ReadOnlyToolResult(false, "未知工具: $name")
        val validation = spec.validate(args)
        if (!validation.ok) {
            return ReadOnlyToolResult(false, "参数校验失败：${validation.errors.joinToString("; ")}")
        }
        val actionKind = if (name == "search_prose") AgentActionKind.SEARCH else AgentActionKind.READ
        denialReason(actionKind)?.let { return ReadOnlyToolResult(false, "权限拒绝：$it") }

        // DSH-10B（O-118）：留痕只由 RuntimeEventMapper 的 TOOL_CALL/TOOL_RESULT 写一次；
        // reader 不再直写 ToolCallLog，避免同一次调用产生两行。
        return try {
            when (name) {
                "query_worldview" -> queryWorldview(args.getValue("query").trim(), scope)
                "query_foundation" -> queryFoundation(args["kind"]?.takeIf { it.isNotBlank() }, scope)
                "search_prose" -> searchProse(
                    query = args.getValue("query").trim(),
                    limit = args["limit"]?.toIntOrNull() ?: DEFAULT_LIMIT,
                    scope = scope,
                )
                "assemble_fields" -> assembleFields(args.getValue("fields"), scope)
                else -> ReadOnlyToolResult(false, "未知工具: $name")
            }
        } catch (e: ApplicationException) {
            ReadOnlyToolResult(false, "读取失败：${e.message ?: e.error}")
        } catch (e: Exception) {
            ReadOnlyToolResult(false, "读取失败：${e.message ?: e::class.simpleName}")
        }
    }

    // ---------- query_worldview ----------

    private fun queryWorldview(query: String, scope: ReadOnlyToolScope): ReadOnlyToolResult {
        val items = worldviewItems(query, scope)
        val content = buildJsonObject {
            put("query", query)
            put("count", items.size)
            putJsonArray("items") { items.forEach { addWorldItem(it) } }
        }.toString()
        val summary = if (items.isEmpty()) {
            "命中 0 条"
        } else {
            "命中 ${items.size} 条：" + items.take(10).joinToString("、") { it.name }
        }
        return ReadOnlyToolResult(true, summary, content)
    }

    private fun worldviewItems(query: String, scope: ReadOnlyToolScope): List<WorldItem> {
        val world = worldTool.call(scope.projectId, GetWorldContextInput(scope.novelId.value))
        return buildList {
            world.characters.filter {
                matches(query, it.name, it.description, it.personality.joinToString(" "), it.goals.joinToString(" "))
            }.forEach { c ->
                add(WorldItem("人物", c.name, clip(characterSummary(c))))
            }
            world.worldRules.filter { matches(query, it.content, it.category) }.forEach { r ->
                add(WorldItem("设定", r.category.ifBlank { "世界规则" }, clip("设定：${r.content}")))
            }
            world.foreshadows.filter { matches(query, it.content) }.forEach { f ->
                add(WorldItem("伏笔", "伏笔", clip("伏笔：${f.content}")))
            }
            world.events.filter { matches(query, it.name, it.what) }.forEach { e ->
                add(WorldItem("事件", e.name, clip("事件：${e.name}（${e.what}）")))
            }
            memoryTexts(world).filter { matches(query, it) }.distinct().forEach { text ->
                add(WorldItem("记忆", "记忆条目", clip(text)))
            }
        }
    }

    private fun characterSummary(c: com.qianyan.model.character.Character): String = buildString {
        append("人物：").append(c.name)
        if (c.personality.isNotEmpty()) append("；性格：").append(c.personality.joinToString("、"))
        if (c.goals.isNotEmpty()) append("；目标：").append(c.goals.joinToString("、"))
        if (c.description.isNotBlank()) append("；").append(c.description)
    }

    private fun memoryTexts(world: StoryWorldContext): List<String> =
        world.canon + world.worldState + world.facts + world.memories

    // ---------- query_foundation ----------

    private fun queryFoundation(kind: String?, scope: ReadOnlyToolScope): ReadOnlyToolResult {
        val items = foundationItems(kind, scope)
        val state = projectStateTool.call(scope.projectId, GetProjectStateInput(scope.projectId.value))
        val content = buildJsonObject {
            put("kind", kind ?: "全部")
            put("count", items.size)
            // 故事方向当前无只读来源（StoryFoundation 无读用例外露），如实标注，不伪造。
            put("storyDirection", "未提供（当前只读工具无 Foundation 来源）")
            put("activeVariantId", state.state?.activeVariantId?.value ?: "")
            put("activeChapterId", state.state?.activeChapterId?.value ?: "")
            putJsonArray("items") { items.forEach { addWorldItem(it) } }
        }.toString()
        val summary = if (items.isEmpty()) "基础设定 0 条" else "基础设定 ${items.size} 条"
        return ReadOnlyToolResult(true, summary, content)
    }

    private fun foundationItems(kind: String?, scope: ReadOnlyToolScope): List<WorldItem> {
        val novel = novelTool.call(scope.projectId, GetNovelInput(scope.novelId.value))
        val world = worldTool.call(scope.projectId, GetWorldContextInput(scope.novelId.value))
        return buildList {
            if (kind == null || kind == "设定") {
                if (novel.genre.isNotEmpty()) {
                    add(WorldItem("设定", "题材", clip("题材：${novel.genre.joinToString("、")}")))
                }
                if (novel.synopsis.isNotBlank()) {
                    add(WorldItem("设定", "梗概", clip("梗概：${novel.synopsis}")))
                }
            }
            if (kind == null || kind == "人物") {
                world.characters.forEach { c -> add(WorldItem("人物", c.name, clip(characterSummary(c)))) }
            }
            if (kind == null || kind == "大纲") {
                listChaptersTool.call(scope.projectId, ListChaptersInput(scope.novelId.value))
                    .chapters
                    .sortedBy { it.order }
                    .take(MAX_CHAPTER_SCAN)
                    .forEach { ch -> add(WorldItem("大纲", ch.title, clip("章节：${ch.title}（${ch.status}）"))) }
            }
        }
    }

    // ---------- search_prose ----------

    private fun searchProse(query: String, limit: Int, scope: ReadOnlyToolScope): ReadOnlyToolResult {
        val hits = proseHits(query, limit, scope)
        val content = buildJsonObject {
            put("query", query)
            put("count", hits.size)
            putJsonArray("hits") {
                hits.forEach { hit ->
                    addJsonObject {
                        put("chapterId", hit.chapterId)
                        put("chapterTitle", hit.chapterTitle)
                        put("order", hit.order)
                        put("excerpt", hit.excerpt)
                    }
                }
            }
        }.toString()
        return ReadOnlyToolResult(true, "命中 ${hits.size} 段（limit=$limit，最多扫描 $MAX_CHAPTER_SCAN 章）", content)
    }

    private fun proseHits(query: String, limit: Int, scope: ReadOnlyToolScope): List<ProseHit> {
        val chapters = listChaptersTool.call(scope.projectId, ListChaptersInput(scope.novelId.value))
            .chapters
            .sortedBy { it.order }
            .take(MAX_CHAPTER_SCAN)
        val hits = mutableListOf<ProseHit>()
        for (chapter in chapters) {
            if (hits.size >= limit) break
            val draft = try {
                latestDraftTool.call(scope.projectId, GetLatestDraftInput(chapter.chapterId.value))
            } catch (e: ApplicationException) {
                null // 该章尚无草稿：跳过，不伪造
            }
            val text = draft?.content?.takeIf { it.isNotBlank() } ?: continue
            val index = text.indexOf(query, ignoreCase = true)
            if (index < 0) continue
            hits += ProseHit(chapter.chapterId.value, chapter.title, chapter.order, excerpt(text, index))
        }
        return hits
    }

    /** 以命中位置为中心取 ≤200 字片段（含省略号也在预算内）。 */
    private fun excerpt(text: String, index: Int): String {
        val start = (index - 40).coerceAtLeast(0)
        val prefix = if (start > 0) "…" else ""
        val hasSuffix = start + EXCERPT_MAX < text.length
        val suffix = if (hasSuffix) "…" else ""
        val take = EXCERPT_MAX - prefix.length - suffix.length
        val end = minOf(text.length, start + take)
        return prefix + text.substring(start, end) + suffix
    }

    // ---------- assemble_fields ----------

    private fun assembleFields(fieldsArg: String, scope: ReadOnlyToolScope): ReadOnlyToolResult {
        val fields = fieldsArg.split(",").map { it.trim() }.filter { it.isNotEmpty() }
        val blocks = mutableListOf<String>()
        for (field in fields) {
            val worldview = worldviewItems(field, scope)
            val foundation = foundationItems(field.takeIf { it in FOUNDATION_KINDS }, scope)
            val prose = proseHits(field, ASSEMBLE_PROSE_LIMIT, scope)
            blocks += "## $field"
            if (worldview.isEmpty() && foundation.isEmpty() && prose.isEmpty()) {
                blocks += "（无匹配数据）"
                continue
            }
            worldview.forEach { blocks += "- [${it.kind}] ${it.name}：${it.summary}" }
            foundation.forEach { blocks += "- [${it.kind}] ${it.name}：${it.summary}" }
            prose.forEach { blocks += "- [正文] ${it.chapterTitle}：${it.excerpt}" }
        }
        val joined = blocks.joinToString("\n")
        val truncated = joined.length > ASSEMBLE_MAX
        val body = if (truncated) {
            joined.take(ASSEMBLE_MAX - TRUNCATION_MARKER.length) + TRUNCATION_MARKER
        } else {
            joined
        }
        val content = buildJsonObject {
            put("fields", fields.joinToString(","))
            put("chars", body.length)
            put("truncated", truncated)
            put("content", body)
        }.toString()
        val summary = "拼装 ${fields.size} 个字段，${body.length} 字" + if (truncated) "（已截断）" else ""
        return ReadOnlyToolResult(true, summary, content)
    }

    // ---------- 公共 ----------

    private fun denialReason(kind: AgentActionKind): String? = when (val decision = evaluateAction(kind)) {
        is ActionDecision.Allowed -> null
        is ActionDecision.Denied -> decision.reason
        is ActionDecision.NeedsHuman -> decision.reason
    }

    private fun matches(query: String, vararg fields: String): Boolean =
        fields.any { it.contains(query, ignoreCase = true) }

    private fun clip(text: String, max: Int = SUMMARY_MAX): String =
        if (text.length <= max) text else text.take(max - 1) + "…"

    private fun kotlinx.serialization.json.JsonArrayBuilder.addWorldItem(item: WorldItem) {
        addJsonObject {
            put("kind", item.kind)
            put("name", item.name)
            put("summary", item.summary)
        }
    }

    private data class WorldItem(val kind: String, val name: String, val summary: String)

    private data class ProseHit(
        val chapterId: String,
        val chapterTitle: String,
        val order: Int,
        val excerpt: String,
    )

    companion object {
        const val SUMMARY_MAX = 120
        const val EXCERPT_MAX = 200
        const val ASSEMBLE_MAX = 2000
        const val MAX_CHAPTER_SCAN = 20
        const val DEFAULT_LIMIT = 5
        private const val ASSEMBLE_PROSE_LIMIT = 2
        private const val TRUNCATION_MARKER = "\n（已截断）"
        private val FOUNDATION_KINDS = setOf("人物", "设定", "大纲")
    }
}
