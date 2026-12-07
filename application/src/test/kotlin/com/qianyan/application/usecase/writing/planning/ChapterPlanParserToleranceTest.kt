package com.qianyan.application.usecase.writing.planning

import com.qianyan.model.ActId
import com.qianyan.model.ArcId
import com.qianyan.model.NovelId
import com.qianyan.model.VariantScope
import com.qianyan.model.story.ChapterPlan
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * M-14-FIX2 · ChapterPlanParser 的「尾随内容」结构容错。
 *
 * 唯一容错：整段解码失败后，按字符串感知方式截取**首个完整对象**再解码一次。
 * 不做尾逗号 / 引导语剥离 / 引号补全 / 弯引号替换；不改 unwrap。
 *
 * 夹具来源：11-30（对象后跟 `"})`）与 12-02（对象后跟 `,"emotionalDirection":…`）真机形状，
 * 以及 24 号报告附录的 X-short / X-brace 内容级畸形。
 */
class ChapterPlanParserToleranceTest {

    private val s = ChapterPlanStructure(
        novelId = NovelId("novel-1"),
        arcId = ArcId("arc-1"),
        actId = ActId("act-1"),
        scope = VariantScope.ORIGINAL,
        chapterPlanId = "cp-1",
    )

    private fun parse(raw: String): ChapterPlan = ChapterPlanParser.parse(raw, s)

    private fun failureMessage(raw: String): String =
        assertFailsWith<PlanningException.InvalidOutput> { parse(raw) }.message ?: ""

    /** 去掉第 5) 步追加的诊断后缀，只比较改前文本（前缀）。 */
    private fun coreMessage(message: String): String = message.substringBefore("（原文长度")

    private val valid = """{"chapterGoal":"继续写第一章","mainConflict":"conf-1",""" +
        """"characterGoals":{"c-1":"护住同伴"},"expectedEvents":["遇险","突围"],""" +
        """"emotionalDirection":"紧张","endingHook":"门后有人","constraints":["第三人称"],""" +
        """"forbiddenEvents":["降智"]}"""

    /* a) 11-30 形态：完整对象之后跟 "}) → 成功，字段与不带尾随逐字相同 */
    @Test
    fun `trailing quote paren tail is tolerated with identical fields`() {
        val expected = parse(valid)
        val actual = parse(valid + "\"伏笔B待后续兑现\",\"不出现超自然元素、打斗或武力碾压情节\"]})")

        assertEquals(expected, actual)
    }

    /* b) 12-02 形态：完整对象之后跟 ,"emotionalDirection":"…" → 成功，取首个对象 */
    @Test
    fun `trailing comma field tail is tolerated and takes first object`() {
        val expected = parse(valid)
        val actual = parse(valid + ",\"emotionalDirection\":\"更悲伤\"")

        assertEquals(expected, actual)
    }

    /* c) 完整对象之后跟第二个对象 → 取首个对象（同一结构规则的自然覆盖） */
    @Test
    fun `second object after first is ignored`() {
        val expected = parse(valid)
        val actual = parse(valid + """{"chapterGoal":"第二个对象"}""")

        assertEquals(expected, actual)
    }

    /* 对照：不带任何尾随的合法对象仍照常解析（容错不改变正常路径） */
    @Test
    fun `valid object without tail parses unchanged`() {
        assertEquals("继续写第一章", parse(valid).chapterGoal)
    }

    /* d1) 空输出：逐字 empty plan output（不参与容错） */
    @Test
    fun `empty output keeps original message`() {
        assertEquals("Planner 输出无法解析: empty plan output", failureMessage(""))
        assertEquals("Planner 输出无法解析: empty plan output", failureMessage("   "))
    }

    /* d2) 缺 chapterGoal：带不带尾随，改前报错相同（只多出第 5 步追加的诊断后缀） */
    @Test
    fun `missing chapter goal reports same error with and without tail`() {
        val withoutTail = failureMessage("""{"mainConflict":"x"}""")
        val withTail = failureMessage("{\"mainConflict\":\"x\"}\"尾随\"")

        // 第 5) 步的预期影响：detail 末尾追加长度/offset 上下文，改前文本作为前缀逐字保留。
        assertEquals(coreMessage(withoutTail), coreMessage(withTail))
        assertTrue("chapterGoal" in withoutTail, "必须指出缺 chapterGoal: $withoutTail")
        assertTrue("（原文长度" in withTail, "必须追加原文长度：$withTail")
    }

    /* d3) 首字符不是 {（含引导语）：不剥离引导语，仍失败 */
    @Test
    fun `leading prose is not stripped`() {
        val message = failureMessage("""好的，规划如下：{"chapterGoal":"继续写第一章"}""")

        assertTrue(message.startsWith("Planner 输出无法解析: illegal json or wrong field type:"), message)
    }

    /* e) 首个对象不完整：截不出完整对象 → 失败，类型不变 */
    @Test
    fun `incomplete first object fails with same type`() {
        assertFailsWith<PlanningException.InvalidOutput> {
            parse("{\"chapterGoal\":\"x\"")
        }
        assertFailsWith<PlanningException.InvalidOutput> {
            parse("{\"chapterGoal\":\"x\"" + "尾随")
        }
    }

    /* f) 首个完整对象本身不合法 + 尾随：改前报错相同（不被尾随部分掩盖） */
    @Test
    fun `invalid first object is not masked by trailing content`() {
        val withoutTail = failureMessage("""{"mainConflict":"x"}""")
        val withTail = failureMessage("""{"mainConflict":"x"}{"chapterGoal":"y"}""")

        assertEquals(coreMessage(withoutTail), coreMessage(withTail))
    }

    /* 第 5) 步：offset 只能从异常信息的「at offset N:」解析；取到即追加窗口原文（有界） */
    @Test
    fun `failure detail appends bounded offset context`() {
        // 尾逗号：本单不做容错（候选 == 原文），用于钉住 offset 解析与窗口追加。
        val message = failureMessage("""{"chapterGoal":"x",}""")
        val detail = message.substringAfter("Planner 输出无法解析: ")

        assertTrue("（原文长度" in message, message)
        assertTrue("offset 附近原文：" in message, "必须带 offset 窗口：$message")
        assertTrue("◆" in message, "窗口必须用 ◆ 分隔前后：$message")
        assertTrue(detail.length <= 600 + "…（已截断）".length, "detail 必须 ≤600：${detail.length}")
    }

    /* g) 字符串值缺英文右引号（真机 12-04 两条夹具）→ 仍失败，类型 InvalidPlanningOutput */
    @Test
    fun `missing closing english quote still fails`() {
        assertTrue("illegal json" in failureMessage("""{"chapterGoal":"x","endingHook":"有人也在门后听着，而且比那人更早。”}"""))
        assertTrue("illegal json" in failureMessage("""{"chapterGoal":"x","endingHook":"abc”}"""))
    }

    /* h) 字符串内含转义引号与花括号：截取位置正确 */
    @Test
    fun `escaped quote and brace inside string do not break extraction`() {
        val plan = parse("""{"chapterGoal":"a\"b}c"}""" + "\"尾随\"")

        assertEquals("""a"b}c""", plan.chapterGoal)
    }
}
