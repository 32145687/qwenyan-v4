package com.qianyan.application.usecase.agentruntime

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * BASE-4 · 运行时事件模型测试（原 DSH-04 契约测试的等价覆盖重建）。
 *
 * 覆盖：摘要契约（≤80 字、超长截断加 …、直接构造超限必须拒绝），以及
 * 「零小说概念」源码扫描硬断言（agentruntime 包）。原假件编排回放 / 取消 / 失败 /
 * 权限三态用例随 InMemoryDshRuntime 与 Permission* 死类型删除（处置见 BASE-4 报告），
 * 生产路径由 ToolCallingRuntimeTest / ToolLoopTest / EventBusConvergenceTest 真实覆盖。
 */
class RuntimeModelsTest {

    /* 1. 摘要契约：≤80 字，超长截断加 …；直接构造超限必须拒绝 */
    @Test
    fun `event summary is capped at eighty characters`() {
        val long = "字".repeat(200)
        assertEquals(RuntimeEvent.MAX_SUMMARY, RuntimeEvent.summarize(long).length)
        assertTrue(RuntimeEvent.summarize(long).endsWith("…"))
        assertEquals("短摘要", RuntimeEvent.summarize("短摘要"))
        assertFailsWith<IllegalArgumentException> {
            RuntimeEvent(RuntimeEventKind.MODEL_CALL, "model", long)
        }
    }

    /* 2. 零小说概念：agentruntime 包源码不得出现业务类型标识符（注释除外） */
    @Test
    fun `agentruntime package has zero novel domain concepts`() {
        val dir = Path.of("src/main/kotlin/com/qianyan/application/usecase/agentruntime")
        val files = Files.list(dir).use { stream ->
            stream.filter { it.fileName.toString().endsWith(".kt") }.toList()
        }
        assertTrue(files.isNotEmpty(), "运行时包不得为空")

        val forbidden = listOf("Novel", "Chapter", "Canonical", "HumanGate", "WorldModel")
        val offenders = files.flatMap { path ->
            val code = stripComments(Files.readString(path))
            forbidden.filter { Regex("\\b$it\\b").containsMatchIn(code) }
                .map { "${path.fileName}: $it" }
        }
        assertTrue(offenders.isEmpty(), "运行时包不得出现小说领域标识符：$offenders")
    }

    /** 去掉块注释与行注释后再扫描（说明文字不算标识符）。 */
    private fun stripComments(source: String): String =
        source.replace(Regex("/\\*[\\s\\S]*?\\*/"), "")
            .lineSequence()
            .joinToString("\n") { it.substringBefore("//") }
}
