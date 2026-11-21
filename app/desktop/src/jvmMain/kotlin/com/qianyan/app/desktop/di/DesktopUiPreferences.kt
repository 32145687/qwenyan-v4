package com.qianyan.app.desktop.di

import java.nio.file.Files
import java.nio.file.Path
import java.util.Properties

/**
 * 桌面 UI 偏好（非业务状态，不含凭证）。
 *
 * 主题等显示偏好落盘到应用数据目录，重启后恢复；读取失败/文件损坏时回退为空偏好。
 */
class DesktopUiPreferences(private val file: Path) {

    fun readThemeMode(): String? = runCatching {
        val props = Properties()
        if (Files.exists(file)) Files.newInputStream(file).use { props.load(it) }
        props.getProperty("theme")?.takeIf { it.isNotBlank() }
    }.getOrNull()

    fun writeThemeMode(mode: String): Boolean = runCatching {
        val props = Properties()
        if (Files.exists(file)) Files.newInputStream(file).use { props.load(it) }
        props.setProperty("theme", mode)
        file.parent?.let { Files.createDirectories(it) }
        Files.newOutputStream(file).use { props.store(it, "Qianyan desktop UI preferences") }
        true
    }.getOrDefault(false)

    /** DSH-08B：创作页执行过程面板开关（默认开；缺键/损坏 → true）。 */
    fun readShowExecutionTrace(): Boolean = runCatching {
        val props = Properties()
        if (Files.exists(file)) Files.newInputStream(file).use { props.load(it) }
        props.getProperty("show_execution_trace") != "false"
    }.getOrDefault(true)

    fun writeShowExecutionTrace(value: Boolean): Boolean = runCatching {
        val props = Properties()
        if (Files.exists(file)) Files.newInputStream(file).use { props.load(it) }
        props.setProperty("show_execution_trace", value.toString())
        file.parent?.let { Files.createDirectories(it) }
        Files.newOutputStream(file).use { props.store(it, "Qianyan desktop UI preferences") }
        true
    }.getOrDefault(false)

    /** BASE-CMP-1：长会话上下文压缩开关（默认**关**；缺键 / 损坏 → false = 既有行为逐字不变）。 */
    fun readConversationCompaction(): Boolean = runCatching {
        val props = Properties()
        if (Files.exists(file)) Files.newInputStream(file).use { props.load(it) }
        props.getProperty("conversation_compaction") == "true"
    }.getOrDefault(false)

    fun writeConversationCompaction(value: Boolean): Boolean = runCatching {
        val props = Properties()
        if (Files.exists(file)) Files.newInputStream(file).use { props.load(it) }
        props.setProperty("conversation_compaction", value.toString())
        file.parent?.let { Files.createDirectories(it) }
        Files.newOutputStream(file).use { props.store(it, "Qianyan desktop UI preferences") }
        true
    }.getOrDefault(false)
}
