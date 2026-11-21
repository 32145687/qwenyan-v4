package com.qianyan.mcpserver

import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.io.OutputStreamWriter

/** stdio 分帧：逐行读请求、逐行写 JSON 响应并 flush；通知（null）不输出。 */
class StdioLoop(
    private val protocol: McpProtocol,
    private val input: InputStream,
    private val output: OutputStream,
) {

    fun run() {
        val reader = BufferedReader(InputStreamReader(input, Charsets.UTF_8))
        val writer = BufferedWriter(OutputStreamWriter(output, Charsets.UTF_8))
        while (true) {
            val line = reader.readLine() ?: break
            val response = protocol.handleLine(line) ?: continue
            writer.write(response)
            writer.newLine()
            writer.flush()
        }
    }
}