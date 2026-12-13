package com.qianyan.app.desktop.ui

/**
 * M-9-FIX · 失败摘要识别与一层剥离。
 *
 * 兼容库里已存在的历史行前缀「运行中止（」与新前缀「运行失败（」（NovelAgent 非作者中止失败
 * 的 summary 形态）；取第一个全角冒号之后的 detail 交 [userFacingErrorText] 翻译。
 * 返回 null = 非失败摘要（调用方走原规则）；返回 "" = 是失败摘要但取不到 detail。
 * 只剥离一层：detail 不得再次进入剥离逻辑（防御嵌套——detail 再以失败前缀开头时按取不到处理）。
 */
private fun failedSummaryDetail(text: String): String? {
    if (!text.startsWith("运行中止（") && !text.startsWith("运行失败（")) return null
    val detail = text.substringAfter('：', "").trim()
    if (detail.startsWith("运行中止（") || detail.startsWith("运行失败（")) return ""
    return detail
}

/** 失败摘要的统一翻译（两个入口共用；取不到 detail 或翻译不出 → 通用未完成句）。 */
private fun translateFailedSummary(text: String): String? {
    val detail = failedSummaryDetail(text) ?: return null
    if (detail.isEmpty()) return "任务未完成，请重试。"
    return userFacingErrorText(detail) ?: "任务未完成，请重试。"
}

/**
 * M-33：HTTP 状态码按**词边界**判定，不用裸子串。
 *
 * 裸子串 `"429" in lower` 会被错误 detail 里的 UUID（如 `…53142931…` 含 `4293`）或长数字
 * （如 `54031` 含 `403`）误命中，把真实错误翻成「调用太频繁」/「API Key 无效」；
 * 词边界下这些位置的前后均为字字符，不构成边界，只有独立的 `429` / `HTTP 429` 才命中。
 */
private val http429Pattern = Regex("""\b429\b""")
private val httpAuthStatusPattern = Regex("""\b(401|403)\b""")

/**
 * 把内部错误文本翻译为用户可读提示。
 *
 * 活动日志 / 任务异常里会带 `InvalidPlanningOutput(...)`、JSON 解析细节、HTTP 状态等内部信息；
 * 作者界面只展示能指导下一步的短句，原始细节仍保留在日志中用于排查。
 * M-9-FIX：既有规则链保持原位原序（全句含关键字时优先——如历史行
 * 「运行中止（MISSING_FOCUS_CHAPTER）：…」仍由 missing_focus_chapter 规则给出精确句）；
 * 既有规则不命中时，失败摘要（历史「运行中止（」/ 新「运行失败（」）经 [translateFailedSummary]
 * 剥一层 detail 再走本规则链；作者中止路径（「已由作者中止」）不受影响。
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

        "missing_focus_chapter" in lower || "missingfocuschapter" in lower || "activechapterid" in lower ->
            "这个任务需要先选中一个章节。请在左侧选择章节后再试。"

        "ratelimit" in lower || "rate limit" in lower || http429Pattern.containsMatchIn(lower) ->
            "调用太频繁了，请稍后再试。"

        "authenticationfailed" in lower || httpAuthStatusPattern.containsMatchIn(lower) ||
            "api key" in lower || "apikey" in lower || "credentialmissing" in lower ->
            "API Key 无效或未配置，请到「设置 › AI Provider」检查。"

        "timeout" in lower -> "请求超时，请检查网络后重试。"

        "tokenlimit" in lower || "context_length" in lower ->
            "内容超出模型上下文限制，请缩短内容或换用更大上下文的模型。"

        "providerunavailable" in lower -> "AI 服务暂时不可用，请稍后重试。"

        // M-9-FIX：删除原「运行中止 → 任务已中止…」整体替换（失败被呈现为中止的界面侧根因）；
        // 失败摘要改由 translateFailedSummary 剥 detail 后走本规则链。
        "已由作者中止" in text -> "已由作者中止本次任务。"
        "unexpected" in lower -> "执行过程中出现异常，请重试。"

        // M-9 残留 a：会话已取消（非作者主动中止）——不暴露 AgentSession 内部 ID。
        "agentsession 已取消" in lower -> "任务所属的会话已取消，请重新发起任务。"

        else ->
            // M-9-FIX：既有规则不命中时兜底失败摘要（一层剥离），再退回 looksHuman 判定。
            translateFailedSummary(text) ?: run {
                // 未识别的错误：只保留“像人话”的短句，其余一律用通用提示，避免泄露实现细节。
                val looksHuman = text.length <= 80 &&
                    !text.contains("=") &&
                    text.any { it.code in 0x4E00..0x9FFF }
                if (looksHuman) "执行失败：$text" else "执行失败，请重试。"
            }
    }
}

/**
 * 会话消息的展示文本：去掉 runId 等内部标识，已知中止/错误码换成可读文案。
 * M-9-FIX：既有规则（MISSING_FOCUS / 已由作者中止）保持原位原序；删除原「运行中止 →
 * 任务已中止…」整体替换，失败摘要（历史「运行中止（」/ 新「运行失败（」）在 else 兜底，
 * 经 [translateFailedSummary] 与 [userFacingErrorText] 同源翻译。
 */
internal fun userFacingMessageText(raw: String): String {
    val cleaned = raw.replace(Regex("""\s*[（(]runId=[^)）]*[)）]"""), "")
    return when {
        "MISSING_FOCUS_CHAPTER" in cleaned || "activeChapterId" in cleaned ->
            "这个任务需要先选中一个章节。请在左侧选择章节后再试。"
        "已由作者中止" in cleaned -> "已由作者中止本次任务。"
        else -> translateFailedSummary(cleaned) ?: cleaned
    }
}
