package com.qianyan.app.desktop.mcp

import com.qianyan.application.usecase.mcpclient.McpClientConfig
import com.qianyan.application.usecase.mcpclient.McpServerSpec
import java.nio.file.Files
import java.nio.file.Path
import java.util.Properties

/**
 * BASE-MCP-CLI · 桌面侧 MCP 配置读取（properties 文件；**非 UI 页面**，属配置层）。
 *
 * 文件位置：`<appDir>/mcp-servers.properties`。**缺省文件不存在 = 空配置 = 既有行为逐字不变**。
 *
 * 格式（每台 server 一个编号，编号从 1 连续；注释以 # 开头）：
 * ```
 * # server.1.command=uvx                  # 可执行命令（命令名或绝对路径；不经 shell 解释）
 * # server.1.args=--quiet,serve           # 命令参数（逗号分隔）
 * # server.1.env.MY_TOKEN=MY_TOKEN        # 子进程环境变量：键=子进程变量名，值=宿主环境变量名
 * #                                       # （凭据纪律：只允许环境变量**名**，运行时解析取值，禁止字面量）
 * # server.1.allowed=query_docs,search_web # 允许注册进 agent-loop 的远端工具名（逗号分隔白名单）
 * ```
 * 非法行 / 不完整条目（缺 command）跳过不报错（配置层容错：单条坏配置不影响其余与主任务）。
 */
object McpServersConfigLoader {

    private const val FILE_NAME = "mcp-servers.properties"

    /** 从 appDir 读取配置；文件不存在 → 空配置。 */
    fun load(appDir: Path): McpClientConfig = loadFrom(appDir.resolve(FILE_NAME))

    /** 从指定路径读取（测试注入临时目录用）。 */
    fun loadFrom(path: Path): McpClientConfig {
        if (!Files.exists(path)) return McpClientConfig()
        val properties = Properties()
        try {
            Files.newInputStream(path).use { properties.load(it) }
        } catch (_: Exception) {
            return McpClientConfig()
        }
        val indices = properties.stringPropertyNames()
            .mapNotNull { key -> Regex("^server\\.(\\d+)\\.").find(key)?.groupValues?.get(1) }
            .toSortedSet()
        val servers = indices.mapNotNull { index ->
            val prefix = "server.$index."
            val command = properties.getProperty("${prefix}command")?.trim().orEmpty()
            if (command.isEmpty()) return@mapNotNull null // 缺 command = 条目不完整，跳过
            val args = properties.getProperty("${prefix}args")?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() } ?: emptyList()
            val envVarNames = properties.stringPropertyNames()
                .filter { it.startsWith("${prefix}env.") }
                .associate { key ->
                    key.removePrefix("${prefix}env.").trim() to properties.getProperty(key).trim()
                }
            val allowed = properties.getProperty("${prefix}allowed")?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() } ?: emptyList()
            McpServerSpec(
                name = properties.getProperty("${prefix}name")?.trim().takeIf { !it.isNullOrEmpty() } ?: "server-$index",
                command = command,
                args = args,
                envVarNames = envVarNames,
                allowed = allowed,
            )
        }
        return McpClientConfig(servers)
    }
}
