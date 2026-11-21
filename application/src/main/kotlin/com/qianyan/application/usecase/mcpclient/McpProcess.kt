package com.qianyan.application.usecase.mcpclient

import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter

/**
 * MCP 子进程传输抽象（BASE-MCP-CLI）：生产实现包 JDK [Process]；测试注入内存流假件
 * （协议与失败隔离测试不依赖真实进程）。
 *
 * 约定：一行一条 JSON-RPC 消息（UTF-8）；[readLine] 返回 null = 流关闭 / 进程已死。
 */
interface McpProcess {
    /** 发送一行请求（实现方保证 flush）。 */
    fun writeLine(line: String)

    /** 读取一行响应；null = EOF / 进程退出。 */
    fun readLine(): String?

    /** 进程是否仍存活。 */
    fun isAlive(): Boolean

    /** 销毁子进程（幂等）。 */
    fun destroy()
}

/** 生产实现：JDK Process API（零新依赖）。 */
class ProcessMcpProcess(
    command: String,
    args: List<String>,
    /** 注入子进程的环境变量（键值均为**已解析**的字面值；解析在调用方完成）。 */
    env: Map<String, String>,
) : McpProcess {

    private val process: Process = ProcessBuilder(listOf(command) + args).apply {
        environment().putAll(env)
        redirectErrorStream(false)
    }.start()

    private val writer: BufferedWriter =
        BufferedWriter(OutputStreamWriter(process.outputStream, Charsets.UTF_8))

    private val reader: BufferedReader =
        BufferedReader(InputStreamReader(process.inputStream, Charsets.UTF_8))

    @Synchronized
    override fun writeLine(line: String) {
        writer.write(line)
        writer.newLine()
        writer.flush()
    }

    override fun readLine(): String? = reader.readLine()

    override fun isAlive(): Boolean = process.isAlive

    override fun destroy() {
        process.destroy()
    }
}

/** 子进程工厂（测试注入假件；生产用 [processMcpProcessFactory]）。 */
fun interface McpProcessFactory {
    /** 解析环境变量后启动子进程；不可用（命令不存在等）可抛异常，由调用方按 server 级失败处理。 */
    fun start(spec: McpServerSpec, resolvedEnv: Map<String, String>): McpProcess
}

/** 生产工厂：JDK Process API。 */
val processMcpProcessFactory: McpProcessFactory =
    McpProcessFactory { spec, resolvedEnv -> ProcessMcpProcess(spec.command, spec.args, resolvedEnv) }
