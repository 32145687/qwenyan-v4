package com.qianyan.app.desktop.mcp

import com.qianyan.application.usecase.mcpclient.McpClientConfig
import com.qianyan.application.usecase.mcpclient.McpServerSpec
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path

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
 *
 * M-11 修复：**不再用 `java.util.Properties.load`**——它把 `\` 当转义，Windows 绝对路径
 * （如 `D:\a\b\mcp-server.bat`）会被吃成 `D:abmcp-server.bat`。这里改为**逐行按首个 `=` 切分**的
 * 纯文本解析：UTF-8 读取、只 trim 两端空白、**不做任何反斜杠/Unicode 转义**，路径逐字保真；
 * 其余语义（缺省空、缺 command 跳过、env/allowed 逗号分割、未知键忽略、单条坏行不影响其余）不变。
 */
object McpServersConfigLoader {

    private const val FILE_NAME = "mcp-servers.properties"

    /** 从 appDir 读取配置；文件不存在 → 空配置。 */
    fun load(appDir: Path): McpClientConfig = loadFrom(appDir.resolve(FILE_NAME))

    /** 从指定路径读取（测试注入临时目录用）。 */
    fun loadFrom(path: Path): McpClientConfig {
        if (!Files.exists(path)) return McpClientConfig()
        val lines: List<String> = try {
            Files.readAllLines(path, StandardCharsets.UTF_8)
        } catch (_: Exception) {
            return McpClientConfig()
        }
        // 键→值（原样，不做转义处理）；同名键后者覆盖前者（与 Properties 覆盖语义一致）。
        val props = LinkedHashMap<String, String>()
        for ((index, rawLine) in lines.withIndex()) {
            // 去掉首行可能存在的 UTF-8 BOM（不是转义，仅是编码标记）。
            val line = if (index == 0 && rawLine.isNotEmpty() && rawLine[0] == '\uFEFF') rawLine.substring(1) else rawLine
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) continue // 空行 / 注释
            val eq = line.indexOf('=')
            if (eq < 0) continue // 无 '=' 的坏行，忽略
            val key = line.substring(0, eq).trim()
            if (key.isEmpty()) continue
            props[key] = line.substring(eq + 1).trim() // 仅按**首个** '=' 切分；值原样保留（含后续 '=' 与反斜杠）
        }
        val indices = props.keys
            .mapNotNull { key -> Regex("^server\\.(\\d+)\\.").find(key)?.groupValues?.get(1) }
            .toSortedSet()
        val servers = indices.mapNotNull { index ->
            val prefix = "server.$index."
            val command = props["${prefix}command"]?.trim().orEmpty()
            if (command.isEmpty()) return@mapNotNull null // 缺 command = 条目不完整，跳过
            val args = props["${prefix}args"]?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() } ?: emptyList()
            val envVarNames = props
                .filterKeys { it.startsWith("${prefix}env.") }
                .map { (key, value) -> key.removePrefix("${prefix}env.").trim() to value.trim() }
                .toMap()
            val allowed = props["${prefix}allowed"]?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() } ?: emptyList()
            McpServerSpec(
                name = props["${prefix}name"]?.trim()?.takeIf { it.isNotEmpty() } ?: "server-$index",
                command = command,
                args = args,
                envVarNames = envVarNames,
                allowed = allowed,
            )
        }
        return McpClientConfig(servers)
    }
}
