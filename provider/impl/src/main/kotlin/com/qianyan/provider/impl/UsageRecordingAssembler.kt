package com.qianyan.provider.impl

import com.qianyan.provider.LLMGateway
import com.qianyan.provider.ProviderAssembler
import com.qianyan.provider.ProviderConfiguration
import com.qianyan.provider.ProviderRequest
import com.qianyan.provider.ProviderResponse
import com.qianyan.provider.Usage
import com.qianyan.provider.UsageSink

/**
 * 用量记账装饰器（A-14 装配口）：包装 delegate 的 [ProviderAssembler.assemble]，
 * 在 [LLMGateway.chat] 成功后把 [ProviderResponse.usage] 交给 [sink]。
 *
 * 语义边界：
 *  - 只有成功返回且 usage 有实际 token 才记录（全零 usage 视为厂商未上报，不计一次调用）；
 *  - chat 的异常原样抛出且不记录；
 *  - 记账是旁路：sink 自身抛错被吞掉，绝不影响聊天链路；
 *  - [validate] 原样委托，配置期行为不变。
 */
class UsageRecordingAssembler(
    private val delegate: ProviderAssembler,
    private val sink: UsageSink,
    private val modelId: String? = null,
) : ProviderAssembler {

    override fun assemble(config: ProviderConfiguration): LLMGateway {
        val gateway = delegate.assemble(config)
        val recordedModel = modelId ?: config.model?.id
        return object : LLMGateway {
            override fun chat(request: ProviderRequest): ProviderResponse {
                val response = gateway.chat(request)
                record(config, recordedModel, response.usage)
                return response
            }

            /**
             * DSH-07R：流式记账。真实网关经 [LLMGateway.streamWithUsage] 在末块回传 usage；
             * 缺失（或全零）按既有口径不记账。增量顺序原样透传。
             */
            override fun stream(request: ProviderRequest): Sequence<String> = sequence {
                var usage: Usage? = null
                gateway.streamWithUsage(request) { usage = it }.forEach { yield(it) }
                usage?.let { record(config, recordedModel, it) }
            }

            override fun streamWithUsage(request: ProviderRequest, onUsage: (Usage) -> Unit): Sequence<String> =
                sequence {
                    gateway.streamWithUsage(request) { u ->
                        record(config, recordedModel, u)
                        onUsage(u)
                    }.forEach { yield(it) }
                }
        }
    }

    /** 既有口径：全零 usage 视为厂商未上报，不计一次调用；sink 抛错被吞掉。 */
    private fun record(config: ProviderConfiguration, modelId: String?, usage: Usage) {
        if (usage.promptTokens > 0 || usage.completionTokens > 0 || usage.totalTokens > 0) {
            runCatching { sink.record(config.provider, modelId, usage) }
        }
    }

    override fun validate(config: ProviderConfiguration): List<String> = delegate.validate(config)
}
