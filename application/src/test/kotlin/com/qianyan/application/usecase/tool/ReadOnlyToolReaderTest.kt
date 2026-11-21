package com.qianyan.application.usecase.tool

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.qianyan.application.di.ApplicationContainer
import com.qianyan.model.CharacterId
import com.qianyan.model.EventId
import com.qianyan.model.ForeshadowingId
import com.qianyan.model.NovelId
import com.qianyan.model.ProjectId
import com.qianyan.model.WorldId
import com.qianyan.model.WorldRuleId
import com.qianyan.model.action.ActionDecision
import com.qianyan.model.action.ActionRisk
import com.qianyan.model.action.AgentAction
import com.qianyan.model.action.AgentActionKind
import com.qianyan.model.character.Character
import com.qianyan.model.knowledge.FactLevel
import com.qianyan.model.story.Foreshadow
import com.qianyan.model.timeline.Event
import com.qianyan.model.timeline.EventStatus
import com.qianyan.model.timeline.EventType
import com.qianyan.model.world.WorldRule
import com.qianyan.provider.impl.MockLLMGateway
import com.qianyan.storage.db.QianyanDbFactory
import com.qianyan.storage.db.QianyanDbHandle
import kotlinx.datetime.Clock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * DSH-09R · 四只读工具真实数据路径（真实内存库 + 既有 UseCase）。
 *
 * 覆盖：世界观命中/空世界、基础设定/无设定、正文检索 limit 与 20 章上限、字段拼装 2000 字截断、
 * 缺作用域不伪造、ActionPolicy 拒绝不抛异常。
 */
class ReadOnlyToolReaderTest {

    private val now = Clock.System.now()

    private class F(
        val app: ApplicationContainer,
        val handle: QianyanDbHandle,
        val executor: ReadOnlyToolReader,
    ) {
        fun close() {
            ReadOnlyToolCatalog.unbind()
            handle.driver.close()
        }
    }

    private fun fixture(
        evaluate: (AgentActionKind) -> ActionDecision = { kind ->
            ActionDecision.Allowed(AgentAction(kind), ActionRisk.LOW, "只读动作")
        },
    ): F {
        val handle = QianyanDbFactory.open(JdbcSqliteDriver.IN_MEMORY)
        val app = ApplicationContainer.fromDriver(handle.driver, MockLLMGateway())
        val executor = ReadOnlyToolReader(
            novels = app.novels,
            projects = app.projects,
            chapters = app.chapters,
            writer = app.writerUseCases,
            worldRead = app.worldModelRead,
            evaluateAction = evaluate,
        )
        return F(app, handle, executor)
    }

    private fun createNovel(
        app: ApplicationContainer,
        title: String,
        genre: List<String> = emptyList(),
        synopsis: String = "",
    ): NovelId = app.novels.createOriginal(title = title, genre = genre, synopsis = synopsis)

    private fun scopeOf(app: ApplicationContainer, novelId: NovelId): ReadOnlyToolScope {
        val projectId: ProjectId = app.novels.getNovel(novelId)!!.projectId
        return ReadOnlyToolScope(projectId = projectId, novelId = novelId)
    }

    private fun seedWorld(app: ApplicationContainer, novelId: NovelId, description: String = "") {
        app.storyState.saveCharacter(
            Character(
                characterId = CharacterId("c-shen"),
                novelId = novelId,
                name = "沈青梧",
                personality = listOf("冷静"),
                goals = listOf("夺回家产"),
                description = description,
                createdAt = now,
                updatedAt = now,
            ),
        )
        app.storyState.saveWorldRule(
            WorldRule(
                ruleId = WorldRuleId("r-1"),
                worldId = WorldId("w-1"),
                novelId = novelId,
                content = "灵气枯竭，术法代价翻倍",
                category = "世界规则",
            ),
        )
        app.storyState.saveForeshadow(
            Foreshadow(
                foreshadowId = ForeshadowingId("f-1"),
                novelId = novelId,
                content = "玉佩伏笔：母亲留下",
                createdAt = now,
            ),
        )
        app.storyState.saveEvent(
            Event(
                id = EventId("e-1"),
                novelId = novelId,
                name = "茶楼对质",
                type = EventType.MAIN_PLOT,
                what = "出示真账本",
                factLevel = FactLevel.INFERRED,
                status = EventStatus.CONFIRMED,
                createdAt = now,
            ),
        )
    }

    private fun obj(result: ReadOnlyToolResult) = Json.parseToJsonElement(result.content!!).jsonObject

    /* 1. query_worldview：有数据 → 条数与摘要（每条 ≤120），经 Catalog.bind 三参入口 */
    @Test
    fun `query worldview returns matched entries with bounded summaries`() {
        val f = fixture()
        val novelId = createNovel(f.app, "世界观书")
        seedWorld(f.app, novelId, description = "甲".repeat(300))
        val scope = scopeOf(f.app, novelId)
        ReadOnlyToolCatalog.bind(f.executor)
        try {
            val result = ReadOnlyToolCatalog.executeScoped("query_worldview", mapOf("query" to "沈青梧"), scope)

            assertTrue(result.ok, "读取应成功: ${result.summary}")
            val json = obj(result)
            val items = json["items"]!!.jsonArray
            assertEquals(1, items.size)
            assertEquals("人物", items[0].jsonObject["kind"]!!.jsonPrimitive.content)
            assertEquals("沈青梧", items[0].jsonObject["name"]!!.jsonPrimitive.content)
            val summary = items[0].jsonObject["summary"]!!.jsonPrimitive.content
            assertTrue(summary.length <= 120, "单条摘要必须 ≤120 字（实际 ${summary.length}）")
        } finally {
            f.close()
        }
    }

    /* 2. query_worldview：空世界 → 空列表 ok=true（不伪造） */
    @Test
    fun `query worldview on empty world returns ok with zero entries`() {
        val f = fixture()
        val novelId = createNovel(f.app, "空世界书")
        val result = f.executor.execute("query_worldview", mapOf("query" to "任何人"), scopeOf(f.app, novelId))

        assertTrue(result.ok)
        assertEquals(0, obj(result)["count"]!!.jsonPrimitive.content.toInt())
        assertTrue(obj(result)["items"]!!.jsonArray.isEmpty())
        assertTrue("命中 0 条" in result.summary, "summary=${result.summary}")
        f.close()
    }

    /* 3. query_foundation：题材/梗概/人物卡；kind 过滤生效 */
    @Test
    fun `query foundation returns metadata and character cards`() {
        val f = fixture()
        val novelId = createNovel(f.app, "基础设定书", genre = listOf("东方玄幻", "成长"), synopsis = "少年自雨夜起势。")
        seedWorld(f.app, novelId)
        val scope = scopeOf(f.app, novelId)

        val all = f.executor.execute("query_foundation", emptyMap(), scope)
        assertTrue(all.ok, "读取应成功: ${all.summary}")
        val names = obj(all)["items"]!!.jsonArray.map { it.jsonObject["name"]!!.jsonPrimitive.content }
        assertTrue("题材" in names, "names=$names")
        assertTrue("梗概" in names, "names=$names")
        assertTrue("沈青梧" in names, "人物卡摘要必须在 items 中：$names")

        val onlyCharacter = f.executor.execute("query_foundation", mapOf("kind" to "人物"), scope)
        val kinds = obj(onlyCharacter)["items"]!!.jsonArray.map { it.jsonObject["kind"]!!.jsonPrimitive.content }
        assertTrue(kinds.isNotEmpty() && kinds.all { it == "人物" }, "kind=人物 只返回人物：$kinds")
        f.close()
    }

    /* 4. query_foundation：无任何基础数据 → 空列表 ok=true */
    @Test
    fun `query foundation without data returns empty ok`() {
        val f = fixture()
        val novelId = createNovel(f.app, "空设定书")
        val result = f.executor.execute("query_foundation", emptyMap(), scopeOf(f.app, novelId))

        assertTrue(result.ok)
        assertEquals(0, obj(result)["count"]!!.jsonPrimitive.content.toInt())
        assertTrue(obj(result)["items"]!!.jsonArray.isEmpty())
        f.close()
    }

    /* 5. search_prose：命中 + limit 截断 + 每段 ≤200 */
    @Test
    fun `search prose respects limit and excerpt bound`() {
        val f = fixture()
        val novelId = createNovel(f.app, "检索书")
        val scope = scopeOf(f.app, novelId)
        repeat(3) { index ->
            val chapter = f.app.chapters.createNextChapter("第 ${index + 1} 章", novelId)
            f.app.writerGateway.saveFirstDraft(chapter.chapterId, "雨夜" + "甲".repeat(500) + "的结尾")
        }

        val result = f.executor.execute("search_prose", mapOf("query" to "雨夜", "limit" to "2"), scope)

        assertTrue(result.ok, "检索应成功: ${result.summary}")
        val hits = obj(result)["hits"]!!.jsonArray
        assertEquals(2, hits.size, "limit=2 必须截断到 2 条")
        hits.forEach { hit ->
            val excerpt = hit.jsonObject["excerpt"]!!.jsonPrimitive.content
            assertTrue(excerpt.length <= 200, "单段必须 ≤200 字（实际 ${excerpt.length}）")
            assertTrue("雨夜" in excerpt, "片段必须包含命中词")
        }
        f.close()
    }

    /* 6. search_prose：最多扫描 20 章（第 21+ 章的命中不可见） */
    @Test
    fun `search prose scans at most twenty chapters`() {
        val f = fixture()
        val novelId = createNovel(f.app, "二十章书")
        val scope = scopeOf(f.app, novelId)
        repeat(25) { index ->
            val chapter = f.app.chapters.createNextChapter("第 ${index + 1} 章", novelId)
            if (index == 24) {
                f.app.writerGateway.saveFirstDraft(chapter.chapterId, "雨夜终章命中")
            }
        }

        val result = f.executor.execute("search_prose", mapOf("query" to "雨夜"), scope)

        assertTrue(result.ok)
        assertEquals(0, obj(result)["count"]!!.jsonPrimitive.content.toInt(), "第 25 章超出 20 章扫描上限")
        f.close()
    }

    /* 7. assemble_fields：≤2000 字；超限截断并注明「已截断」 */
    @Test
    fun `assemble fields marks truncation at two thousand characters`() {
        val f = fixture()
        val novelId = createNovel(
            f.app,
            "拼装书",
            genre = listOf("东方玄幻"),
            synopsis = "甲".repeat(3000),
        )
        // 25 个同名命中人物 × 每条 ≤120 字 → 拼装必然超过 2000 字。
        repeat(25) { index ->
            f.app.storyState.saveCharacter(
                Character(
                    characterId = CharacterId("c-$index"),
                    novelId = novelId,
                    name = "角色%02d".format(index),
                    description = "乙".repeat(300),
                    createdAt = now,
                    updatedAt = now,
                ),
            )
        }
        val scope = scopeOf(f.app, novelId)

        val result = f.executor.execute("assemble_fields", mapOf("fields" to "角色"), scope)

        assertTrue(result.ok, "拼装应成功: ${result.summary}")
        val content = obj(result)["content"]!!.jsonPrimitive.content
        assertTrue(content.length <= 2000, "拼装内容必须 ≤2000 字（实际 ${content.length}）")
        assertTrue("已截断" in content, "超限必须注明已截断")
        assertTrue(true == obj(result)["truncated"]!!.jsonPrimitive.content.toBoolean())

        val empty = f.executor.execute("assemble_fields", mapOf("fields" to ", ,"), scope)
        assertFalse(empty.ok, "空 fields 必须拒绝")
        assertTrue("参数校验失败" in empty.summary)
        f.close()
    }

    /* 8. 两参 execute：缺作用域 → ok=false，且不伪造内容 */
    @Test
    fun `execute without scope reports missing scope and never fabricates`() {
        val result = ReadOnlyToolCatalog.execute("query_worldview", mapOf("query" to "主角"))

        assertFalse(result.ok)
        assertTrue("缺少作用域" in result.summary, "summary=${result.summary}")
        assertTrue("未接入" in result.summary, "兼容 DSH-09 既有断言（未接入真实数据源）")
        assertNull(result.content, "缺作用域不得返回任何数据")
    }

    /* 9. ActionPolicy 拒绝 → ok=false，不抛异常 */
    @Test
    fun `denied action returns ok false without throwing`() {
        val f = fixture(evaluate = { kind ->
            ActionDecision.Denied(AgentAction(kind), ActionRisk.HIGH, "测试拒绝")
        })
        val novelId = createNovel(f.app, "权限书")

        val result = f.executor.execute("query_worldview", mapOf("query" to "沈"), scopeOf(f.app, novelId))

        assertFalse(result.ok)
        assertTrue("权限拒绝" in result.summary, "summary=${result.summary}")
        assertNull(result.content)
        f.close()
    }
}
