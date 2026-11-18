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
        val reader = response.body().bufferedReader(Charsets.UTF_8)
        val lines = sequence {
            try {
                while (true) {
                    val line = reader.readLine() ?: break
                    yield(line)
                }
            } finally {
                reader.close()
            }
        }
        return StreamingHttpResponse(response.statusCode(), null, lines)
    }
}
