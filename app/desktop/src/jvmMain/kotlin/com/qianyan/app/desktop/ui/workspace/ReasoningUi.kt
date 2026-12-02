package com.qianyan.app.desktop.ui.workspace

import com.qianyan.provider.ProviderType
import com.qianyan.provider.ReasoningEffort

/** 第三级「思考强度」的一个可选项。 */
internal data class ReasoningChoice(val effort: ReasoningEffort, val label: String)

/**
 * 第三级控件的厂商形态（同一概念，各厂商编码不同）：
 *  - DeepSeek：`reasoning_effort` 四档（none / low / high / max，默认 high）；
 *  - MiMo：`thinking.type` 开关（关 / 开，默认开）；
 *  - 离线示意：不提供思考参数。
 */
internal fun reasoningChoices(type: ProviderType): List<ReasoningChoice> = when (type) {
    ProviderType.DEEPSEEK -> listOf(
        ReasoningChoice(ReasoningEffort.NONE, "关闭"),
        ReasoningChoice(ReasoningEffort.LOW, "低"),
        ReasoningChoice(ReasoningEffort.HIGH, "高"),
        ReasoningChoice(ReasoningEffort.MAX, "最高"),
    )

    ProviderType.MIMO -> listOf(
        ReasoningChoice(ReasoningEffort.NONE, "关闭"),
        ReasoningChoice(ReasoningEffort.HIGH, "开启"),
    )

    ProviderType.MOCK, ProviderType.CUSTOM -> emptyList()
}

/** 离线示意 / 自定义供应商不发送思考参数的诚实说明；内置真实 Provider 无说明。 */
internal fun reasoningNote(type: ProviderType): String? = when (type) {
    ProviderType.MOCK -> "离线示意模型不提供思考能力，不会发送思考参数"
    ProviderType.CUSTOM -> "自定义供应商的推理参数由模型配置的等级/映射决定"
    else -> null
}

/** MiMo 只有开关：任何非 NONE 档位在 UI 上都显示为「开」。 */
internal fun effectiveChoice(type: ProviderType, effort: ReasoningEffort): ReasoningEffort =
    if (type == ProviderType.MIMO && effort != ReasoningEffort.NONE) ReasoningEffort.HIGH else effort
