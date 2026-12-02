package com.qianyan.app.desktop

import com.qianyan.app.desktop.adapter.FileProviderCredentialStore
import com.qianyan.app.desktop.di.DesktopGraph
import com.qianyan.provider.ReasoningEffort
import com.qianyan.provider.ProviderType
import com.qianyan.provider.impl.transport.JdkLlmHttpClient
import com.qianyan.provider.impl.transport.LlmHttpClient
import java.nio.file.Files
import java.nio.file.Path
import java.util.Properties
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 自定义供应商（OpenAI 兼容）：存储、密钥隔离、激活与回退。
 *
 * 全部使用临时 appDir；不发起真实网络请求（装配只构造网关）。
 */
class DesktopCustomProviderTest {

    private fun graphAt(
        dir: Path = Files.createTempDirectory("qianyan-custom-provider"),
        client: LlmHttpClient = JdkLlmHttpClient(),
    ): DesktopGraph {
        val ctor = DesktopGraph::class.java.getDeclaredConstructor(
            Path::class.java,
            FileProviderCredentialStore::class.java,
            LlmHttpClient::class.java,
        )
        ctor.isAccessible = true
        return ctor.newInstance(dir, FileProviderCredentialStore(dir), client)
    }

    private fun credentials(dir: Path): Properties = Properties().apply {
        val file = dir.resolve("credentials.properties").toFile()
        if (file.exists()) file.inputStream().use { load(it) }
    }

    private fun selection(dir: Path): Properties = Properties().apply {
        dir.resolve("provider-selection.properties").toFile().inputStream().use { load(it) }
    }

    @Test
    fun `custom provider stores model and activates with isolated credential`() {
        val dir = Files.createTempDirectory("qianyan-custom-activate")
        val graph = graphAt(dir)

        val provider = assertNotNull(graph.addCustomProvider("Kimi", "https://api.moonshot.cn/v1"))
        assertTrue(graph.addCustomProviderModel(provider.id, "kimi-k2", "Kimi K2"))
        assertTrue(graph.saveCustomProviderKey(provider.id, "custom-secret"))

        val activated = graph.saveProviderConfig(
            ProviderType.CUSTOM,
            modelId = "kimi-k2",
            customProviderId = provider.id,
        )
        assertTrue(activated, "激活失败：${graph.providerMessage.value}")
        assertEquals(ProviderType.CUSTOM, graph.provider.value)
        assertEquals(provider.id, graph.customProviderId.value)
        assertEquals("kimi-k2", graph.effectiveModel.value)
        assertEquals("https://api.moonshot.cn/v1", graph.lastBuiltConfiguration?.baseUrl)
        assertEquals(provider.id, graph.lastBuiltConfiguration?.customProviderId)
        assertNull(graph.lastBuiltConfiguration?.reasoningEffort, "自定义供应商不携带思考参数")

        assertEquals("CUSTOM", selection(dir).getProperty("selected"))
        assertEquals(provider.id, selection(dir).getProperty("custom"))
        assertEquals("custom-secret", credentials(dir).getProperty("custom:${provider.id}"))
        assertNull(credentials(dir).getProperty("CUSTOM"), "自定义 Key 不写进枚举名键")
        assertNull(credentials(dir).getProperty("apiKey"), "Key 不得进入 provider-selection")
    }

    @Test
    fun `removing active custom provider falls back to mock and clears key`() {
        val dir = Files.createTempDirectory("qianyan-custom-remove")
        val graph = graphAt(dir)
        val provider = assertNotNull(graph.addCustomProvider("Kimi", "https://api.moonshot.cn/v1"))
        assertTrue(graph.addCustomProviderModel(provider.id, "kimi-k2", "Kimi K2"))
        assertTrue(graph.saveCustomProviderKey(provider.id, "custom-secret"))
        val activated = graph.saveProviderConfig(
            ProviderType.CUSTOM,
            modelId = "kimi-k2",
            customProviderId = provider.id,
        )
        assertTrue(activated, "激活失败：${graph.providerMessage.value}")

        assertTrue(graph.removeCustomProvider(provider.id))

        assertEquals(ProviderType.MOCK, graph.provider.value, "删除当前自定义供应商必须回退离线示意")
        assertEquals("mock-v1", graph.effectiveModel.value)
        assertTrue(graph.customProviders().isEmpty())
        assertNull(credentials(dir).getProperty("custom:${provider.id}"), "删除后必须清掉该供应商 Key")
    }

    @Test
    fun `custom provider only exposes enabled models when active`() {
        val dir = Files.createTempDirectory("qianyan-custom-models")
        val graph = graphAt(dir)
        val provider = assertNotNull(graph.addCustomProvider("自建", "https://example.invalid/v1"))
        assertTrue(graph.addCustomProviderModel(provider.id, "model-a", "A"))
        assertTrue(graph.addCustomProviderModel(provider.id, "model-b", "B"))
        assertTrue(graph.setCustomProviderModelEnabled(provider.id, "model-b", false))
        assertTrue(graph.saveCustomProviderKey(provider.id, "key"))
        assertTrue(graph.saveProviderConfig(ProviderType.CUSTOM, customProviderId = provider.id))

        assertEquals(listOf("model-a"), graph.customModels(ProviderType.CUSTOM).map { it.modelId })
        assertEquals("model-a", graph.effectiveModel.value)

        assertTrue(graph.setCustomProviderModelEnabled(provider.id, "model-a", false))
        assertTrue(graph.customModels(ProviderType.CUSTOM).isEmpty())
        assertFalse(graph.isCustomConfigured("missing"), "未知 id 不得视为已配置")
    }

    @Test
    fun `custom provider without base url is rejected by assembly`() {
        val dir = Files.createTempDirectory("qianyan-custom-invalid")
        val graph = graphAt(dir)
        val provider = assertNotNull(graph.addCustomProvider("无端点", ""))
        assertTrue(graph.addCustomProviderModel(provider.id, "m1", "M1"))
        assertTrue(graph.saveCustomProviderKey(provider.id, "key"))

        assertFalse(
            graph.saveProviderConfig(ProviderType.CUSTOM, modelId = "m1", customProviderId = provider.id),
            "缺 Base URL 必须拒绝切换",
        )
        assertEquals(ProviderType.MOCK, graph.provider.value)
    }
}
