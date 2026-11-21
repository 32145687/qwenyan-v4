package com.qianyan.application.usecase.mcpclient

/**
 * MCP-CLI · 千言侧 MCP 客户端配置（生态入口；纯数据，零小说概念）。
 *
 * 来源 = 用户配置文件（desktop 侧 mcp-servers.properties）；缺省不存在 = 空配置 =
 * 既有行为逐字不变。凭据纪律：命令与环境变量**只允许引用环境变量名**，
 * 运行时由启动方从进程环境解析，配置文件与源码一律不得出现凭据字面量。
 */

/** 一台第三方 MCP server 的启动规格。 */
data class McpServerSpec(
    /** server 别名（日志可读性用；不参与协议）。 */
    val name: String,
    /** 可执行命令（命令名或绝对路径；不由千言 shell 解释）。 */
    val command: String,
    /** 命令参数（逐项；不含凭据字面量）。 */
    val args: List<String> = emptyList(),
    /** 注入子进程的环境变量：键 = 子进程环境变量名，值 = 宿主进程环境变量名（运行时解析取值）。 */
    val envVarNames: Map<String, String> = emptyMap(),
    /** 允许注册进 agent-loop 的远端工具名白名单（空 = 该 server 不注册任何工具）。 */
    val allowed: List<String> = emptyList(),
)

/** 全部 MCP server 配置（空 = 零行为变化）。 */
data class McpClientConfig(val servers: List<McpServerSpec> = emptyList()) {
    val isEmpty: Boolean get() = servers.isEmpty()
}
