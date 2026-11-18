package com.qianyan.provider.impl.transport

/**
 * DSH-07R · SSE（Server-Sent Events）行解析器。
 *
 * 只做协议层解析，不涉及模型/字段语义：
 *  - `data:` 行累积，空行派发一个事件（多行 data 以 `\n` 连接）；
 *  - 注释 / 心跳行（以 `:` 开头）与其后的空行忽略；
 *  - `[DONE]` 终止：不派发该负载，之后不再产出；
 *  - 跨 chunk 半行由内部行缓冲拼接（[feed] 可接收任意切分）；
 *  - 流结束时若仍有未闭合 data，由 [finish] 派发。
 */
internal class SseParser {

    private val lineBuffer = StringBuilder()
    private val data = StringBuilder()
    private var done = false

    /** 追加一段原始文本，返回本次**完整派发**的 data 负载。 */
    fun feed(chunk: String): List<String> {
        if (done) return emptyList()
        lineBuffer.append(chunk)
        val out = mutableListOf<String>()
        while (!done) {
            val newline = lineBuffer.indexOf("\n")
            if (newline < 0) break
            var line = lineBuffer.substring(0, newline)
            lineBuffer.delete(0, newline + 1)
            if (line.endsWith("\r")) line = line.dropLast(1)
            dispatch(line, out)
        }
        return out
    }

    /** 流结束：派发残余 data（无末尾空行时也不丢）。 */
    fun finish(): List<String> {
        if (done) return emptyList()
        val out = mutableListOf<String>()
        if (lineBuffer.isNotEmpty()) {
            var line = lineBuffer.toString()
            lineBuffer.clear()
            if (line.endsWith("\r")) line = line.dropLast(1)
            dispatch(line, out)
        }
        flush(out)
        return out
    }

    private fun dispatch(line: String, out: MutableList<String>) {
        if (line.isEmpty()) {
            flush(out)
            return
        }
        if (line.startsWith(":")) return
        if (!line.startsWith("data:")) return
        var value = line.substring(5)
        if (value.startsWith(" ")) value = value.substring(1)
        if (data.isNotEmpty()) data.append('\n')
        data.append(value)
    }

    private fun flush(out: MutableList<String>) {
        if (data.isEmpty()) return
        val payload = data.toString()
        data.clear()
        if (payload.trim() == "[DONE]") {
            done = true
        } else {
            out += payload
        }
    }
}
