package com.qianyan.app.desktop.ui

/**
 * 把内部错误文本翻译为用户可读提示。
 *
 * 活动日志 / 任务异常里会带 `InvalidPlanningOutput(...)`、JSON 解析细节、HTTP 状态等内部信息；
 * 作者界面只展示能指导下一步的短句，原始细节仍保留在日志中用于排查。
 */
internal fun userFacingErrorText(raw: String?): String? {
    if (raw.isNullOrBlank()) return null
    val text = raw.trim()
    val lower = text.lowercase()
    return when {
        "invalidplanningoutput" in lower ||
            ("planner" in lower && ("json" in lower || "无法解析" in text)) ->
            "模型返回的内容无法解析，本次规划没有完成。请重试，或换一个模型。"

        "invalidwritingoutput" in lower ||
            ("writer" in lower && "json" in lower) ->
            "模型返回的正文格式不正确，本次写作没有完成。请重试。"

        "invalidcritiqueoutput" in lower -> "模型返回的评审格式不正确，请重试。"
        "invalidrevisionoutput" in lower -> "模型返回的修订格式不正确，请重试。"

        "missing_focus_chapter" in lower || "missingfocuschapter" in lower ->
            "这个任务需要先选中一个章节。请在左侧选择章节后再试。"

        "ratelimit" in lower || "rate limit" in lower || "429" in lower ->
            "调用太频繁了，请稍后再试。"

        "authenticationfailed" in lower || "401" in lower || "403" in lower ||
            "api key" in lower || "apikey" in lower || "credentialmissing" in lower ->
            "API Key 无效或未配置，请到「设置 › AI Provider」检查。"

        "timeout" in lower -> "请求超时，请检查网络后重试。"

        "tokenlimit" in lower || "context_length" in lower ->
            "内容超出模型上下文限制，请缩短内容或换用更大上下文的模型。"

        "providerunavailable" in lower -> "AI 服务暂时不可用，请稍后重试。"

        "已由作者中止" in text -> "已由作者中止本次任务。"
        "运行中止" in text -> "任务已中止，请检查当前作品与章节后重试。"
        "unexpected" in lower -> "执行过程中出现异常，请重试。"

        else -> {
            // 未识别的错误：只保留“像人话”的短句，其余一律用通用提示，避免泄露实现细节。
            val looksHuman = text.length <= 80 &&
                !text.contains("=") &&
                text.any { it.code in 0x4E00..0x9FFF }
            if (looksHuman) "执行失败：$text" else "执行失败，请重试。"
        }
    }
}

/** 会话消息的展示文本：去掉 runId 等内部标识，已知中止/错误码换成可读文案。 */
internal fun userFacingMessageText(raw: String): String {
    val cleaned = raw.replace(Regex("""\s*[（(]runId=[^)）]*[)）]"""), "")
    return when {
        "MISSING_FOCUS_CHAPTER" in cleaned ->
            "这个任务需要先选中一个章节。请在左侧选择章节后再试。"
        "已由作者中止" in cleaned -> "已由作者中止本次任务。"
        "运行中止" in cleaned -> "任务已中止，请检查当前作品与章节后重试。"
        else -> cleaned
    }
}
