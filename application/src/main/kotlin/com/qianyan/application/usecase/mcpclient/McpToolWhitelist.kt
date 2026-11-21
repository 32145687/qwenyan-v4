package com.qianyan.application.usecase.mcpclient

import com.qianyan.application.usecase.tool.ReadOnlyToolCatalog

/**
 * MCP-CLI · 白名单门（复用 D-B 冻结机制语义，BASE-MCP-CLI）。
 *
 * 规则（与 ReadOnlyToolContract 同源，不复制清单、只复用常量）：
 *  1. 只注册配置 allowed 清单内的远端工具（白名单外不可注册不可调用）；
 *  2. 命中 [ReadOnlyToolCatalog.FORBIDDEN_PREFIXES] 的工具名一律拒绝
 *     （save / commit / update / delete / apply / write 前缀，大小写不敏感）；
 *  3. [ReadOnlyToolCatalog.writeToolNames] 恒为空 —— MCP 远端工具同样不得出现写工具。
 */
object McpToolWhitelist {

    /** 白名单门：返回允许注册的远端工具描述（过滤后子集；顺序与发现顺序一致）。 */
    fun admitted(
        discovered: List<McpRemoteToolDescriptor>,
        allowed: List<String>,
    ): List<McpRemoteToolDescriptor> = discovered.filter { tool ->
        tool.name in allowed && ReadOnlyToolCatalog.isNameAllowed(tool.name)
    }

    /** 被拒绝的工具名与原因（审计 / 报告用；顺序与发现顺序一致）。 */
    fun rejected(discovered: List<McpRemoteToolDescriptor>, allowed: List<String>): List<Pair<String, String>> {
        val admittedNames = admitted(discovered, allowed).map { it.name }
        return discovered
            .filter { it.name !in admittedNames }
            .map { tool ->
                tool.name to if (tool.name !in allowed) "不在配置白名单" else "命中禁写前缀"
            }
    }
}
