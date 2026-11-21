package com.qianyan.mcpserver

import com.qianyan.provider.LLMGateway
import com.qianyan.provider.ProviderRequest
import com.qianyan.provider.ProviderResponse

/** MCP-SRV-POC：任何 LLM 调用都必须 fail-fast（不读凭据、不联网）。 */
class NoLlmGateway : LLMGateway {
    override fun chat(request: ProviderRequest): ProviderResponse =
        throw IllegalStateException("MCP-SRV-POC 禁止调用 LLM")
}