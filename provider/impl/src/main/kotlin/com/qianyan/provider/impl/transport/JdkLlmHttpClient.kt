package com.qianyan.provider.impl.transport

import com.qianyan.provider.TimeoutConfig
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse.BodyHandlers
import java.time.Duration

/**
 * JDK 17 `java.net.http.HttpClient` 实现（P9）。
 *
 * 零第三方 HTTP 依赖，符合最小架构原则。连接超时用 [TimeoutConfig.connectMillis]，
 * 请求读超时用 [TimeoutConfig.readMillis]；超时/IO 异常原样上抛，
 * 由调用方（OpenAiChatCompletion）统一映射为 [com.qianyan.provider.ProviderException]。
 */
class JdkLlmHttpClient(
    private val client: HttpClient = HttpClient.newBuilder()
        .connectTimeout(Duration.ofMillis(TimeoutConfig().connectMillis))
        .build(),
    private val timeoutConfig: TimeoutConfig = TimeoutConfig(),
    /**
     * BASE-M-5 · 流式请求**总时长上限**（章节级长生成档位，默认 300s）。
     *
     * 既有 [TimeoutConfig.readMillis] 只约束 `send()`（响应头到达即返回）；SSE body 逐行读取
     * 无总时长界 → 章节级长生成可无限占用（M-1 真机实锤：MiMo 生成一章 >4 分钟）。
     * 超限即关流：阻塞中的读取抛 IOException（带「总时长超限」标注）→ 调用方映射为
     * 可重试失败（ProviderException）→ RetryingGateway 有界重试。正常完成路径取消看门狗。
     */
    private val streamTotalMillis: Long = 300_000L,
) : LlmHttpClient {

    override fun postJson(url: String, headers: Map<String, String>, body: String): HttpResponse {
        val builder = HttpRequest.newBuilder(URI.create(url))
            .timeout(Duration.ofMillis(timeoutConfig.readMillis))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body))
        headers.forEach { (name, value) -> builder.header(name, value) }
        val response = client.send(builder.build(), BodyHandlers.ofString())
        return HttpResponse(response.statusCode(), response.body())
    }

    /** GET（余额等只读端点）：读超时沿用 [TimeoutConfig.readMillis]，头由调用方传入。 */
    override fun getJson(url: String, headers: Map<String, String>): HttpResponse {
        val builder = HttpRequest.newBuilder(URI.create(url))
            .timeout(Duration.ofMillis(timeoutConfig.readMillis))
            .GET()
        headers.forEach { (name, value) -> builder.header(name, value) }
        val response = client.send(builder.build(), BodyHandlers.ofString())
        return HttpResponse(response.statusCode(), response.body())
    }

    /**
     * DSH-07R：SSE 流式 POST。JDK send() 在响应头到达后即返回；body 用 [BodyHandlers.ofInputStream]
     * 惰性按行读取（UTF-8），序列耗尽时关闭 reader。非 2xx 直接读完整错误体，行序列为空。
     * BASE-M-5：总时长看门狗——超过 [streamTotalMillis] 即关流，阻塞中的读取抛带标注的
     * IOException（调用方映射为可重试失败），杜绝章节级长生成无总时长界。
     */
    override fun postJsonStream(url: String, headers: Map<String, String>, body: String): StreamingHttpResponse {
        val builder = HttpRequest.newBuilder(URI.create(url))
            .timeout(Duration.ofMillis(timeoutConfig.readMillis))
            .header("Content-Type", "application/json")
            .header("Accept", "text/event-stream")
            .POST(HttpRequest.BodyPublishers.ofString(body))
        headers.forEach { (name, value) -> builder.header(name, value) }
        val response = client.send(builder.build(), BodyHandlers.ofInputStream())
        if (response.statusCode() !in 200..299) {
            val text = response.body().bufferedReader(Charsets.UTF_8).use { it.readText() }
            return StreamingHttpResponse(response.statusCode(), text, emptySequence())
        }
        val bodyStream = response.body()
        val reader = bodyStream.bufferedReader(Charsets.UTF_8)
        val deadlineFired = java.util.concurrent.atomic.AtomicBoolean(false)
        val watchdog = java.util.Timer("sse-stream-deadline", true)
        watchdog.schedule(
            object : java.util.TimerTask() {
                override fun run() {
                    deadlineFired.set(true)
                    runCatching { bodyStream.close() }
                }
            },
            streamTotalMillis,
        )
        val lines = sequence {
            try {
                while (true) {
                    val line = try {
                        reader.readLine() ?: break
                    } catch (e: java.io.IOException) {
                        if (deadlineFired.get()) {
                            throw java.io.IOException(
                                "BASE-M-5 流式总时长超限（${streamTotalMillis}ms）：生成未在时限内完成，已关流收敛",
                                e,
                            )
                        }
                        throw e
                    }
                    yield(line)
                }
            } finally {
                watchdog.cancel()
                runCatching { reader.close() }
            }
        }
        return StreamingHttpResponse(response.statusCode(), null, lines)
    }
}
