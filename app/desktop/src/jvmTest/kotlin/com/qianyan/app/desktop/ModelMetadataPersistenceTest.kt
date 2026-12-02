package com.qianyan.app.desktop

import com.qianyan.app.desktop.di.CustomModel
import com.qianyan.app.desktop.di.CustomModelCatalog
import com.qianyan.app.desktop.di.CustomProviderModel
import com.qianyan.app.desktop.di.CustomProviderStore
import com.qianyan.provider.ProviderType
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** 模型能力元数据（上下文 / 输入类型 / 能力 / 推理等级 / 映射）能落盘并读回。 */
class ModelMetadataPersistenceTest {

    @Test
    fun `custom model metadata round trips through models properties`() {
        val dir = Files.createTempDirectory("qianyan-model-meta")
        val catalog = CustomModelCatalog(dir.resolve("models.properties"))
        val model = CustomModel(
            provider = ProviderType.DEEPSEEK,
            modelId = "deepseek-v4-flash",
            label = "DeepSeek V4 Flash",
            enabled = true,
            smartConfig = false,
            contextWindow = "1000000",
            maxOutputTokens = "64000",
            inputTypes = listOf("文本", "图片"),
            capabilities = listOf("原生联网搜索", "对话中系统消息"),
            reasoningLevels = listOf("disabled", "low", "high", "max"),
            reasoningMapping = """{"low":{"reasoning_effort":"low"}}""",
        )
        assertTrue(catalog.write(listOf(model)))

        val read = catalog.read().first { it.modelId == "deepseek-v4-flash" }
        assertEquals(false, read.smartConfig)
        assertEquals("1000000", read.contextWindow)
        assertEquals("64000", read.maxOutputTokens)
        assertEquals(listOf("文本", "图片"), read.inputTypes)
        assertEquals(listOf("原生联网搜索", "对话中系统消息"), read.capabilities)
        assertEquals(listOf("disabled", "low", "high", "max"), read.reasoningLevels)
        assertEquals("""{"low":{"reasoning_effort":"low"}}""", read.reasoningMapping)
    }

    @Test
    fun `custom provider model metadata round trips through provider store`() {
        val dir = Files.createTempDirectory("qianyan-provider-meta")
        val store = CustomProviderStore(dir.resolve("custom-providers.properties"))
        val provider = store.add("Kimi", "https://api.moonshot.cn/v1")!!
        val model = CustomProviderModel(
            modelId = "kimi-k2",
            label = "Kimi K2",
            enabled = true,
            smartConfig = true,
            contextWindow = "256000",
            maxOutputTokens = "32000",
            inputTypes = listOf("文本", "图片"),
            capabilities = listOf("结构化输出"),
            reasoningLevels = listOf("low", "high"),
            reasoningMapping = "reasoning_effort=low",
        )
        assertTrue(store.addModel(provider.id, model))

        val read = store.find(provider.id)!!.models.single()
        assertEquals("256000", read.contextWindow)
        assertEquals("32000", read.maxOutputTokens)
        assertEquals(listOf("文本", "图片"), read.inputTypes)
        assertEquals(listOf("结构化输出"), read.capabilities)
        assertEquals(listOf("low", "high"), read.reasoningLevels)
        assertEquals("reasoning_effort=low", read.reasoningMapping)
    }
}
