package com.qianyan.application.usecase.tool

import com.qianyan.model.tool.ToolParameterSpec

/** DSH-09 · 参数校验结果（ok=false 时 errors 非空，逐条可读）。 */
data class ReadOnlyToolValidation(val ok: Boolean, val errors: List<String>)

/** 一次工具执行的返回结构。 */
data class ReadOnlyToolResult(val ok: Boolean, val summary: String, val content: String? = null)

/**
 * DSH-09 · 只读工具契约（名称 / 描述 / 参数 / 校验）。
 *
 * 禁写条款（硬约束，契约测试硬断言）：
 *  - 全部 [readOnly] == true；
 *  - [ReadOnlyToolCatalog.writeToolNames] 为空；
 *  - 名称不得以 save / commit / update / delete / apply / write 开头（大小写不敏感）。
 * 铁律②：执行体走既有 application 读用例，Agent 不直读 World Model；
 * DSH-09R 起 `executeScoped(name, args, scope)` 走真实只读数据；无作用域的两参 `execute` 一律
 * 返回「缺少作用域」——**不伪造数据**。
 */
data class ReadOnlyToolSpec(
    val name: String,
    val description: String,
    val params: List<ToolParameterSpec> = emptyList(),
    val readOnly: Boolean = true,
) {
    init {
        require(description.length <= 200) { "工具描述不得超过 200 字（实际 ${description.length}）" }
    }

    /** 参数校验（结构性；DSH-10 接入真实数据源后在此追加领域校验）。 */
    fun validate(args: Map<String, String>): ReadOnlyToolValidation = when (name) {
        "query_worldview" -> validateRequired(args, "query")
        "search_prose" -> validateSearchProse(args)
        "query_foundation" -> validateFoundation(args)
        "assemble_fields" -> validateAssembleFields(args)
        else -> ReadOnlyToolValidation(false, listOf("未知工具: $name"))
    }

    private fun validateRequired(args: Map<String, String>, key: String): ReadOnlyToolValidation {
        val errors = mutableListOf<String>()
        if (args[key].isNullOrBlank()) errors += "参数 $key 不能为空"
        return ReadOnlyToolValidation(errors.isEmpty(), errors)
    }

    private fun validateSearchProse(args: Map<String, String>): ReadOnlyToolValidation {
        val errors = mutableListOf<String>()
        if (args["query"].isNullOrBlank()) errors += "参数 query 不能为空"
        args["limit"]?.takeIf { it.isNotBlank() }?.let { raw ->
            val limit = raw.toIntOrNull()
            when {
                limit == null -> errors += "参数 limit 必须是整数"
                limit < 1 || limit > 20 -> errors += "参数 limit 必须在 1..20（实际 $limit）"
            }
        }
        return ReadOnlyToolValidation(errors.isEmpty(), errors)
    }

    private fun validateFoundation(args: Map<String, String>): ReadOnlyToolValidation {
        val errors = mutableListOf<String>()
        args["kind"]?.takeIf { it.isNotBlank() }?.let { kind ->
            if (kind !in KINDS) errors += "参数 kind 只能是 ${KINDS.joinToString("/")}（实际 $kind）"
        }
        return ReadOnlyToolValidation(errors.isEmpty(), errors)
    }

    private fun validateAssembleFields(args: Map<String, String>): ReadOnlyToolValidation {
        val errors = mutableListOf<String>()
        val fields = args["fields"]?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
        if (fields.isEmpty()) errors += "参数 fields 不能为空（逗号分隔字段名）"
        return ReadOnlyToolValidation(errors.isEmpty(), errors)
    }

    private companion object {
        val KINDS = setOf("人物", "设定", "大纲")
    }
}

/**
 * DSH-09 · 只读工具目录（初版四件；D-B 裁决 2026-11-17 冻结）。
 *
 * 禁写条款：[writeToolNames] 恒为空；新增工具必须 readOnly 且过黑名单检查
 * （[isNameAllowed]），契约测试硬断言。
 */
object ReadOnlyToolCatalog {

    /** 名称黑名单前缀（大小写不敏感）。 */
    val FORBIDDEN_PREFIXES: List<String> = listOf("save", "commit", "update", "delete", "apply", "write")

    val specs: List<ReadOnlyToolSpec> = listOf(
        ReadOnlyToolSpec(
            name = "query_worldview",
            description = "查询本作品世界观：按关键词命中人物 / 设定 / 伏笔状态，返回条目摘要列表（命中数 + 名称）。",
            params = listOf(ToolParameterSpec("query", "关键词", true)),
        ),
        ReadOnlyToolSpec(
            name = "search_prose",
            description = "检索前文：按关键词检索已确认正文片段，返回章节号 + 片段（limit 默认 5，上限 20）。",
            params = listOf(
                ToolParameterSpec("query", "关键词", true),
                ToolParameterSpec("limit", "返回条数（1..20，默认 5）", false),
            ),
        ),
        ReadOnlyToolSpec(
            name = "query_foundation",
            description = "查询故事基础条目摘要：kind 可选（人物 / 设定 / 大纲），缺省返回全部类别摘要。",
            params = listOf(ToolParameterSpec("kind", "类别（人物/设定/大纲）", false)),
        ),
        ReadOnlyToolSpec(
            name = "assemble_fields",
            description = "按字段名取设定并拼接上下文片段（≤2000 字），供写作前按需组装设定。",
            params = listOf(ToolParameterSpec("fields", "逗号分隔字段名", true)),
        ),
    )

    /** 禁写条款：写工具名集合恒为空。 */
    val writeToolNames: Set<String> = emptySet()

    /** 名称黑名单检查：不得以禁用前缀开头（大小写不敏感）。 */
    fun isNameAllowed(name: String): Boolean =
        FORBIDDEN_PREFIXES.none { name.lowercase().startsWith(it) }

    fun findBy(name: String): ReadOnlyToolSpec? = specs.firstOrNull { it.name == name }

    /** DSH-09R：读取器绑定（DSH-10 启动时装配；未绑定时 executeScoped 返回可读错误）。 */
    @Volatile
    private var boundReader: ReadOnlyToolReader? = null

    fun bind(reader: ReadOnlyToolReader) {
        boundReader = reader
    }

    fun unbind() {
        boundReader = null
    }

    /**
     * DSH-09R：带作用域的真实数据执行入口。
     *
     * @param reader 显式读取器（测试 / 多实例）；缺省使用 [bind] 的读取器。
     */
    fun executeScoped(
        name: String,
        args: Map<String, String>,
        scope: ReadOnlyToolScope,
        reader: ReadOnlyToolReader? = null,
    ): ReadOnlyToolResult {
        val target = reader ?: boundReader
            ?: return ReadOnlyToolResult(false, "缺少执行器：请先 bind(ReadOnlyToolReader) 或显式传入")
        return target.execute(name, args, scope)
    }

    /**
     * 无作用域执行：**保留**两参签名但不再伪造数据。
     *
     * 缺作用域 → `ok=false`（缺少作用域：未接入真实数据源，不返回任何内容）。
     */
    fun execute(name: String, args: Map<String, String>): ReadOnlyToolResult {
        val spec = findBy(name)
            ?: return ReadOnlyToolResult(false, "未知工具: $name")
        val validation = spec.validate(args)
        if (!validation.ok) {
            return ReadOnlyToolResult(false, "参数校验失败：${validation.errors.joinToString("; ")}")
        }
        return ReadOnlyToolResult(
            false,
            "缺少作用域：projectId / novelId 未提供，未接入真实数据源（不返回任何数据）",
        )
    }
}
