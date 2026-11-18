package com.qianyan.provider.impl

import com.qianyan.provider.ChatMessage
import com.qianyan.provider.ChatRole
import com.qianyan.provider.LLMGateway
import com.qianyan.provider.ModelProfile
import com.qianyan.provider.ProviderAssembler
import com.qianyan.provider.ProviderConfiguration
import com.qianyan.provider.ProviderException
import com.qianyan.provider.ProviderRequest
import com.qianyan.provider.ProviderResponse
import com.qianyan.provider.ProviderType
import com.qianyan.provider.RetryConfig
import com.qianyan.provider.Usage
import com.qianyan.provider.UsageSink
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * DSH-07R · 流式路径的记账与重试语义。
 *
 *  - UsageRecordingAssembler：流式走 delegate.streamWithUsage，末块 usage 按真实值记一条；
 *  - RetryingGateway：流式不做整段重试（失败直接抛，避免重复输出）。
 */
class StreamingGovernanceTest {

    private val request = ProviderRequest(
        model = ModelProfile("test-model"),
        messages = listOf(ChatMessage(ChatRole.USER, "hi")),
    )

    private class RecordingSink : UsageSink {
        val records = mutableListOf<Usage>()
        override fun record(provider: ProviderType, modelId: String?, usage: Usage) {
            records += usage
        }
    }

    private class StreamingGateway(private val usage: Usage?) : LLMGateway {
        var streamWithUsageCalls = 0
        override fun chat(request: ProviderRequest): ProviderResponse = error("流式记账不得回落到 chat")
        override fun stream(request: ProviderRequest): Sequence<String> = error("必须走 streamWithUsage")
        override fun streamWithUsage(request: ProviderRequest, onUsage: (Usage) -> Unit): Sequence<String> {
            streamWithUsageCalls += 1
            return sequence {
                yield("甲")
                yield("乙")
                usage?.let(onUsage)
            }
        }
    }

    @Test
    fun `stream records usage from final chunk`() {
        val sink = RecordingSink()
        val gateway = StreamingGateway(Usage(10, 5, 15))
        val assembler = UsageRecordingAssembler(
            delegate = object : ProviderAssembler {
                override fun assemble(config: ProviderConfiguration): LLMGateway = gateway
                override fun validate(config: ProviderConfiguration): List<String> = emptyList()
            },
            sink = sink,
            modelId = "test-model",
        )

        val deltas = assembler.assemble(ProviderConfiguration(ProviderType.MIMO, request.model)).stream(request).toList()

        assertEquals(listOf("甲", "乙"), deltas)
        assertEquals(1, gateway.streamWithUsageCalls, "必须走流式 usage 通道")
        assertEquals(listOf(Usage(10, 5, 15)), sink.records, "末块 usage 必须按真实值记一条")
    }

    @Test
    fun `stream without usage records nothing`() {
        val sink = RecordingSink()
        val assembler = UsageRecordingAssembler(
            delegate = object : ProviderAssembler {
                override fun assemble(config: ProviderConfiguration): LLMGateway = StreamingGateway(null)
                override fun validate(config: ProviderConfiguration): List<String> = emptyList()
            },
            sink = sink,
            modelId = "test-model",
        )

        assertEquals(
            listOf("甲", "乙"),
            assembler.assemble(ProviderConfiguration(ProviderType.MIMO, request.model)).stream(request).toList(),
        )
        assertTrue(sink.records.isEmpty(), "全零/缺失 usage 按既有口径不记账")
    }

    private class FailingStreamGateway : LLMGateway {
        var chatCalls = 0
        var streamCalls = 0

        override fun chat(request: ProviderRequest): ProviderResponse {
            chatCalls += 1
            return ProviderResponse(message = ChatMessage(ChatRole.ASSISTANT, "ok"), usage = Usage(0, 0, 0))
        }

        override fun stream(request: ProviderRequest): Sequence<String> {
            streamCalls += 1
            throw ProviderException.Timeout("connect timeout")
        }
    }

    @Test
    fun `retrying gateway does not retry streams`() {
        val fake = FailingStreamGateway()
        val retrying = RetryingGateway(fake, RetryConfig(maxRetries = 2, backoffMillis = 1)) { }

        assertFailsWith<ProviderException.Timeout> { retrying.stream(request).toList() }

        assertEquals(1, fake.streamCalls, "流式失败不得整段重试（避免重复输出）")
        assertEquals(0, fake.chatCalls, "流式不得回落到 chat")
    }
}
