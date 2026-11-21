package com.qianyan.mcpserver

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.qianyan.application.di.ApplicationContainer
import java.io.File
import kotlin.system.exitProcess

/**
 * MCP-SRV-POC stdio 入口。
 *
 * DB 路径：--db <path> > QIANYAN_DB_PATH > %APPDATA%\Qianyan\qianyan.db；文件必须已存在。
 * 启动前只读探测 user_version 必须为 29；正式打开走只读 JDBC（不调用 QianyanDbFactory.open，禁止自动建库/迁移）。
 * stdout 仅输出 JSON-RPC 响应；诊断全部走 stderr。
 */
fun main(args: Array<String>) {
    val dbFile = resolveDbPath(args)
    if (dbFile == null) {
        System.err.println("MCP-SRV: 无法确定 DB 路径（--db / QIANYAN_DB_PATH / %APPDATA% 均不可用）")
        exitProcess(2)
    }
    if (!dbFile.isFile) {
        System.err.println("MCP-SRV: DB 文件不存在: ${dbFile.absolutePath}")
        exitProcess(2)
    }

    val version = try {
        probeUserVersion(dbFile)
    } catch (e: Exception) {
        System.err.println("MCP-SRV: DB 探测失败: ${e.message}")
        exitProcess(1)
    }
    if (version != EXPECTED_USER_VERSION) {
        System.err.println("MCP-SRV: user_version=$version（期望 $EXPECTED_USER_VERSION），拒绝启动")
        exitProcess(3)
    }

    val opened = openReadOnly(dbFile)
    System.err.println(
        "MCP-SRV: db=${dbFile.absolutePath} user_version=$version open_mode=${opened.mode}",
    )
    val container = ApplicationContainer.fromDriver(opened.driver, NoLlmGateway())
    val tools = QianyanReadOnlyTools(container)
    StdioLoop(McpProtocol(tools.descriptors, tools::call), System.`in`, System.out).run()
}

private const val EXPECTED_USER_VERSION = 29

private data class OpenedDb(val driver: SqlDriver, val mode: String)

private fun resolveDbPath(args: Array<String>): File? {
    val flagIndex = args.indexOf("--db")
    if (flagIndex >= 0 && flagIndex + 1 < args.size) {
        return File(args[flagIndex + 1]).absoluteFile
    }
    val env = System.getenv("QIANYAN_DB_PATH")?.takeIf { it.isNotBlank() }
    if (env != null) return File(env).absoluteFile
    val appData = System.getenv("APPDATA")?.takeIf { it.isNotBlank() } ?: return null
    return File(appData, "Qianyan/qianyan.db").absoluteFile
}

private fun readOnlyUrls(file: File): List<String> {
    val absolute = file.absoluteFile.toPath().normalize().toString().replace('\\', '/')
    return listOf(
        "jdbc:sqlite:file:$absolute?mode=ro",
        "jdbc:sqlite:file:///$absolute?mode=ro",
    )
}

private fun queryUserVersion(driver: SqlDriver): Int =
    driver.executeQuery(
        null,
        "PRAGMA user_version",
        { cursor -> QueryResult.Value(cursor.getLong(0)?.toInt() ?: -1) },
        0,
    ).value

private fun probeUserVersion(file: File): Int {
    var lastError: Exception? = null
    for (url in readOnlyUrls(file)) {
        val driver = JdbcSqliteDriver(url)
        try {
            return queryUserVersion(driver)
        } catch (e: Exception) {
            lastError = e
        } finally {
            runCatching { driver.close() }
        }
    }
    System.err.println("MCP-SRV: mode=ro 探测不可用，回退普通驱动只读探测: ${lastError?.message}")
    val driver = JdbcSqliteDriver("jdbc:sqlite:${file.absolutePath.replace('\\', '/')}")
    try {
        return queryUserVersion(driver)
    } finally {
        runCatching { driver.close() }
    }
}

private fun openReadOnly(file: File): OpenedDb {
    var lastError: Exception? = null
    for (url in readOnlyUrls(file)) {
        try {
            val driver = JdbcSqliteDriver(url)
            queryUserVersion(driver)
            return OpenedDb(driver, "ro")
        } catch (e: Exception) {
            lastError = e
        }
    }
    System.err.println("MCP-SRV: mode=ro 正式打开不可用，回退普通驱动（代码不写库）: ${lastError?.message}")
    val driver = JdbcSqliteDriver("jdbc:sqlite:${file.absolutePath.replace('\\', '/')}")
    return OpenedDb(driver, "rw-fallback")
}