package com.qianyan.application.usecase.tool

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * DSH-09 · 只读工具契约测试（禁写条款硬断言 + 参数校验 + 未接入语义）。
 */
class ReadOnlyToolContractTest {

    @Test
    fun `catalog has exactly the four frozen read only tools`() {
        assertEquals(
            setOf("query_worldview", "search_prose", "query_foundation", "assemble_fields"),
            ReadOnlyToolCatalog.specs.map { it.name }.toSet(),
            "D-B 裁决（2026-11-17）：白名单初版四件冻结",
        )
        assertEquals(4, ReadOnlyToolCatalog.specs.size)
        ReadOnlyToolCatalog.specs.forEach { spec ->
            assertTrue(spec.description.length <= 200, "${spec.name} 描述 ≤200 字")
            assertTrue(spec.validate(mapOf()).let { !it.ok } || spec.params.isNotEmpty(), "有参数定义或无参可用")
        }
    }

    @Test
    fun `write clause holds - all read only and no write tool names`() {
        assertTrue(ReadOnlyToolCatalog.specs.all { it.readOnly }, "全部工具必须只读")
        assertTrue(ReadOnlyToolCatalog.writeToolNames.isEmpty(), "写工具名集合必须为空")
        // 黑名单前缀零命中（大小写不敏感）
        ReadOnlyToolCatalog.specs.forEach { spec ->
            assertTrue(ReadOnlyToolCatalog.isNameAllowed(spec.name), "${spec.name} 不得命中禁用前缀")
        }
        // 反向验证：写类名称必须被拒
        assertFalse(ReadOnlyToolCatalog.isNameAllowed("save_content"))
        assertFalse(ReadOnlyToolCatalog.isNameAllowed("CommitDraft"))
        assertFalse(ReadOnlyToolCatalog.isNameAllowed("UPDATE_Worldview"))
        assertFalse(ReadOnlyToolCatalog.isNameAllowed("deleteChapter"))
        assertFalse(ReadOnlyToolCatalog.isNameAllowed("apply_candidate"))
        assertFalse(ReadOnlyToolCatalog.isNameAllowed("WriteProse"))
    }

    @Test
    fun `parameter validation rejects blanks and out of range limits`() {
        // query_worldview：空 query 拒绝
        val worldview = ReadOnlyToolCatalog.findBy("query_worldview")!!
        assertFalse(worldview.validate(mapOf("query" to "")).ok)
        assertTrue(worldview.validate(mapOf("query" to "主角")).ok)

        // search_prose：limit 超上界 / 非整数拒绝；1..20 通过
        val prose = ReadOnlyToolCatalog.findBy("search_prose")!!
        assertFalse(prose.validate(mapOf("query" to "伏笔", "limit" to "25")).ok, "limit 超上界 20 拒绝")
        assertFalse(prose.validate(mapOf("query" to "伏笔", "limit" to "0")).ok)
        assertFalse(prose.validate(mapOf("query" to "伏笔", "limit" to "abc")).ok, "非整数拒绝")
        assertTrue(prose.validate(mapOf("query" to "伏笔", "limit" to "20")).ok)
        assertTrue(prose.validate(mapOf("query" to "伏笔")).ok, "limit 缺省 = 默认 5")

        // query_foundation：kind 白名单
        val foundation = ReadOnlyToolCatalog.findBy("query_foundation")!!
        assertFalse(foundation.validate(mapOf("kind" to "魔法")).ok, "kind 越界拒绝")
        assertTrue(foundation.validate(mapOf("kind" to "人物")).ok)
        assertTrue(foundation.validate(mapOf()).ok, "kind 缺省 = 全部类别")

        // assemble_fields：空 fields 拒绝
        val assemble = ReadOnlyToolCatalog.findBy("assemble_fields")!!
        assertFalse(assemble.validate(mapOf("fields" to ", ,")).ok, "空字段列表拒绝")
        assertTrue(assemble.validate(mapOf("fields" to "人物, 伏笔")).ok)
    }

    @Test
    fun `execute returns not wired before DSH-10 - never fabricates data`() {
        val wired = ReadOnlyToolCatalog.execute("query_worldview", mapOf("query" to "主角"))
        assertFalse(wired.ok)
        assertTrue("未接入" in wired.summary, "未接入必须明说")
        assertEquals(null, wired.content, "不得返回伪造内容")

        val unknown = ReadOnlyToolCatalog.execute("save_content", mapOf())
        assertFalse(unknown.ok)
        assertTrue("未知工具" in unknown.summary)
    }

}
