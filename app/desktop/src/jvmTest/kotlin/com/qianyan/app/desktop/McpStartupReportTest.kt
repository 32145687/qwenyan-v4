package com.qianyan.app.desktop

import com.qianyan.app.desktop.mcp.McpStartupReport
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * M-11 A4：MCP 启动失败报告的空 / 非空两态（不触达 UI / 进程，纯格式化 + 落盘）。
 */
class McpStartupReportTest {

    private fun dir(): Path = Files.createTempDirectory("qianyan-mcp-report")

    @Test
    fun `empty failures produce null format and null log without creating file`() {
        val d = dir()
        assertNull(McpStartupReport.format(emptyMap()), "空失败 → format 返回 null")
        assertNull(McpStartupReport.writeLog(d, emptyMap()), "空失败 → writeLog 返回 null")
        assertFalse(Files.exists(d.resolve("logs/mcp-startup.log")), "空失败不得创建日志文件")
    }

    @Test
    fun `non empty failures format lines and append log containing server and reason`() {
        val d = dir()
        val ts = Instant.parse("2026-12-02T10:00:00Z")
        val failures = linkedMapOf("docs" to "initialize 握手失败", "web" to "启动失败: boom")

        val formatted = assertNotNull(McpStartupReport.format(failures, ts))
        assertTrue(formatted.contains("2026-12-02T10:00:00Z | docs | initialize 握手失败"))
        assertTrue(formatted.contains("2026-12-02T10:00:00Z | web | 启动失败: boom"))

        val path = assertNotNull(McpStartupReport.writeLog(d, failures, ts))
        assertTrue(Files.exists(path), "非空失败 → 日志文件已创建")
        val content = Files.readString(path)
        assertTrue(content.contains("docs"), "日志含 server 名")
        assertTrue(content.contains("启动失败: boom"), "日志含原因")
    }
}
