package com.qianyan.app.desktop

import com.qianyan.app.desktop.mcp.McpServersConfigLoader
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * BASE-MCP-CLI · 桌面配置读取测试（properties 文件层；非 UI）。
 *
 * 覆盖：缺省文件不存在 = 空配置（零行为变化）；存在且合法 = 逐项解析；
 * 条目不完整（缺 command）跳过；凭据纪律断言（只允许环境变量名引用）。
 */
class McpConfigLoadTest {

    private fun dir(): Path = Files.createTempDirectory("qianyan-mcp-config")

    @Test
    fun `missing config file yields empty config`() {
        val config = McpServersConfigLoader.load(dir())
        assertTrue(config.isEmpty, "缺省文件不存在 = 空配置（零行为变化）")
        assertTrue(config.servers.isEmpty())
    }

    @Test
    fun `valid config parses command args env names and allowed list`() {
        val d = dir()
        val file = d.resolve("mcp-servers.properties")
        Files.writeString(
            file,
            """
            # 千言 MCP 客户端配置（示例；值均来自用户编辑，不含凭据字面量）
            server.1.command=uvx
            server.1.args=--quiet,serve
            server.1.env.MY_TOKEN=MY_TOKEN
            server.1.allowed=query_docs,search_web
            server.2.command=C:/tools/docs-server.exe
            server.2.allowed=query_docs
            """.trimIndent(),
        )
        val config = McpServersConfigLoader.load(d)
        assertEquals(2, config.servers.size)
        val s1 = config.servers[0]
        assertEquals("uvx", s1.command)
        assertEquals(listOf("--quiet", "serve"), s1.args)
        assertEquals(mapOf("MY_TOKEN" to "MY_TOKEN"), s1.envVarNames, "env 只允许变量名引用（键=子进程名，值=宿主变量名）")
        assertEquals(listOf("query_docs", "search_web"), s1.allowed)
        assertEquals("C:/tools/docs-server.exe", config.servers[1].command)
    }

    @Test
    fun `incomplete entry without command is skipped`() {
        val d = dir()
        val file = d.resolve("mcp-servers.properties")
        Files.writeString(
            file,
            """
            server.1.args=--quiet
            server.2.command=fake-cmd
            server.2.allowed=query_docs
            """.trimIndent(),
        )
        val config = McpServersConfigLoader.load(d)
        assertEquals(1, config.servers.size, "缺 command 的条目跳过")
        assertEquals("fake-cmd", config.servers.single().command)
    }

    /** 接线守卫：DesktopGraph 必须读取配置并注入容器（BASE-MCP-CLI 桌面最小接线；单一装配口字面量保持不变）。 */
    @Test
    fun `desktop graph wires mcp config into container`() {
        val graph = java.io.File("src/jvmMain/kotlin/com/qianyan/app/desktop/di/DesktopGraph.kt").readText()
        assertTrue("McpServersConfigLoader.load(appDir)" in graph, "DesktopGraph 必须读取 mcp-servers.properties")
        assertTrue(
            "container.mcpServers = com.qianyan.app.desktop.mcp.McpServersConfigLoader.load(appDir)" in graph,
            "配置必须在构造后注入容器（容器侧懒启动子进程）",
        )
        assertTrue(
            "ApplicationContainer.fromDriver(handle.driver, policyAssembler, configuration)" in graph,
            "既有单一装配口字面量保持不变（UsageWiringGuardTest 既有断言零回退）",
        )
    }

    /** M-11 A1：Windows 反斜杠绝对路径必须逐字保真（旧 Properties.load 会吃成 D:qwenyan-v4...）。 */
    @Test
    fun `windows absolute path with backslashes is preserved verbatim`() {
        val d = dir()
        val file = d.resolve("mcp-servers.properties")
        val original = "D:\\qwenyan-v4\\qianyan-v4\\mcp-server\\build\\install\\mcp-server\\bin\\mcp-server.bat"
        Files.writeString(file, "server.1.command=$original\n")
        val config = McpServersConfigLoader.load(d)
        assertEquals(1, config.servers.size)
        assertEquals(original, config.servers.single().command, "反斜杠路径逐字保真（不转义）")
    }

    /** A2：值含 '=' 时只按首个 '=' 分割。 */
    @Test
    fun `value containing equals is split on first equals only`() {
        val d = dir()
        val file = d.resolve("mcp-servers.properties")
        Files.writeString(file, "server.1.command=uvx\nserver.1.args=--x=1,--y=2\n")
        assertEquals(listOf("--x=1", "--y=2"), McpServersConfigLoader.load(d).servers.single().args)
    }

    /** A2：CRLF + 注释 + 空行，行为不回归。 */
    @Test
    fun `crlf comment and blank lines parse without regression`() {
        val d = dir()
        val file = d.resolve("mcp-servers.properties")
        Files.writeString(
            file,
            "# 注释\r\n\r\nserver.1.command=C:/tools/a.exe\r\nserver.1.allowed=query_docs\r\n",
        )
        val s = McpServersConfigLoader.load(d).servers.single()
        assertEquals("C:/tools/a.exe", s.command)
        assertEquals(listOf("query_docs"), s.allowed)
    }

    /** A2：正斜杠/类 Unix 路径不变。 */
    @Test
    fun `forward slash command unchanged`() {
        val d = dir()
        val file = d.resolve("mcp-servers.properties")
        Files.writeString(file, "server.1.command=/usr/local/bin/srv\n")
        assertEquals("/usr/local/bin/srv", McpServersConfigLoader.load(d).servers.single().command)
    }
}
