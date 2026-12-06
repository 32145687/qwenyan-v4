package com.qianyan.app.desktop.mcp

import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.time.Instant

/**
 * M-11：MCP server 级启动失败的可读呈现（日志 + 一次性提示的数据源）。
 *
 * 约定：
 * - 空 failures → [format] / [writeLog] 均返回 null，且**不创建任何文件**（无失败即无噪音）。
 * - 非空 → 每台 server 一行 `ISO时间 | server | 原因`，Append 到 `<appDir>/logs/mcp-startup.log`
 *   （目录不存在则创建）。
 *
 * 纯函数 + 可注入时间戳（[timestamp] 默认 [Instant.now]），便于单测确定性；不依赖 UI / 进程。
 */
object McpStartupReport {

    /** 格式化失败清单；空 → null。 */
    fun format(failures: Map<String, String>, timestamp: Instant = Instant.now()): String? {
        if (failures.isEmpty()) return null
        val ts = timestamp.toString()
        return failures.entries.joinToString("\n") { (server, reason) -> "$ts | $server | $reason" }
    }

    /** 追加失败清单到 `<appDir>/logs/mcp-startup.log`；空 → null 且不建文件。返回日志文件路径。 */
    fun writeLog(appDir: Path, failures: Map<String, String>, timestamp: Instant = Instant.now()): Path? {
        val content = format(failures, timestamp) ?: return null
        val logDir = appDir.resolve("logs")
        Files.createDirectories(logDir)
        val logFile = logDir.resolve("mcp-startup.log")
        Files.writeString(
            logFile,
            content + "\n",
            StandardCharsets.UTF_8,
            StandardOpenOption.CREATE,
            StandardOpenOption.APPEND,
        )
        return logFile
    }
}
