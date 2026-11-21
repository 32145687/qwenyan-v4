package com.qianyan.application.usecase.mcpclient

import com.qianyan.agent.tool.Tool

/**
 * MCP-CLI · 全量编排器（BASE-MCP-CLI）：对每台配置的 server 完成
 * 「启动 → 握手 → 发现 → 白名单过滤 → 包装为 [Tool]」。
 *
 * 失败隔离（server 级）：任一 server 启动失败 / 握手失败 / 发现失败 → 该 server 贡献为空、
 * 记录可读原因，其余 server 与主任务不受影响（不抛异常）。
 * 生命周期有界：握手/发现/调用超时见 [McpStdioClient] 常量；[close] 销毁全部子进程；
 * 注册 JVM shutdown hook 兜底销毁（应用退出不留孤儿进程）。
 * 环境变量解析：spec.envVarNames（子进程键 → 宿主环境变量名）在启动前经 [envResolver] 解析，
 * 值一律来自宿主环境（凭据纪律：配置与源码只有变量名，无字面量）；未解析到的变量不注入。
 * 空配置 = 不创建任何进程、零行为变化。
 */
class McpToolSet(
    val config: McpClientConfig,
    private val processFactory: McpProcessFactory = processMcpProcessFactory,
    /** 环境变量解析器（默认 = 宿主进程环境；测试注入固定表）。 */
    private val envResolver: (String) -> String? = { name -> System.getenv(name) },
) {

    private val clients = mutableListOf<McpStdioClient>()

    /** server 级失败原因（名称 → 可读原因；审计 / 报告用）。 */
    val failures: Map<String, String>

    /** 可注册进 agent-loop 工具链的远端工具（server 级失败 = 空贡献）。 */
    val tools: List<Tool>

    init {
        val failures = LinkedHashMap<String, String>()
        val collected = mutableListOf<Tool>()
        for (spec in config.servers) {
            try {
                val resolvedEnv = spec.envVarNames.mapNotNull { (key, hostVarName) ->
                    envResolver(hostVarName)?.let { key to it }
                }.toMap()
                val process = processFactory.start(spec, resolvedEnv)
                val client = McpStdioClient(process)
                clients += client
                if (!client.initialize()) {
                    failures[spec.name] = "initialize 握手失败（协议错误 / 超时 / 进程退出）"
                    client.close()
                    continue
                }
                val discovered = client.listTools()
                if (discovered == null) {
                    failures[spec.name] = "tools/list 失败（协议错误 / 超时 / 进程退出）"
                    client.close()
                    continue
                }
                val admitted = McpToolWhitelist.admitted(discovered, spec.allowed)
                val rejected = McpToolWhitelist.rejected(discovered, spec.allowed)
                rejected.forEach { (name, reason) ->
                    failures[spec.name] = (failures[spec.name]?.plus("；") ?: "") + "工具 $name 拒绝：$reason"
                }
                admitted.forEach { descriptor -> collected += McpRemoteTool(client, descriptor) }
            } catch (e: Exception) {
                failures[spec.name] = "启动失败: ${e.message ?: e::class.simpleName}"
            }
        }
        this.failures = failures
        this.tools = collected
        if (clients.isNotEmpty()) {
            Runtime.getRuntime().addShutdownHook(
                Thread({ clients.forEach { runCatching { it.close() } } }, "mcp-toolset-shutdown"),
            )
        }
    }

    /** 销毁全部子进程（幂等）。 */
    fun close() {
        clients.forEach { runCatching { it.close() } }
    }
}
