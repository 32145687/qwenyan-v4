package com.qianyan.application.error

/**
 * M-25-FIX · 落库文案写入侧清洗。
 *
 * M-19-FIX 只清洗了 UI 显示面（desktop ErrorText 读侧翻译）；落库文案（AgentConversationMessage.content /
 * Activity.error）仍可能携带内部词（activeChapterId / I11 等），导出 / 历史回放 / 详情展开等直读字段的
 * 路径会泄露。本函数在**写入侧**清洗用户可见文案，与 desktop ErrorText 的读侧防御形成两道闸。
 *
 * 纪律：
 *  - 只映射已知错误码，未知码**保持现状原样**（不建大翻译体系）；
 *  - 映射句与 desktop ui/ErrorText.kt 的 missing_focus 规则**同句逐字一致**；
 *  - 清洗只作用于用户可见 summary / error 文案；NovelAgentFailure(e.code, e.detail) 诊断原文保留不动。
 */
object UserFacingFailureText {

    /** 与 desktop ui/ErrorText.kt missing_focus 规则逐字一致（M-19 文案，不得自造）。 */
    const val FOCUS_CHAPTER_SENTENCE: String = "这个任务需要先选中一个章节。请在左侧选择章节后再试。"

    /**
     * 用户可见失败文案：错误码优先，detail 含 activechapterid（任意大小写变体）兜底。
     *
     * @param code 稳定错误码（如 [com.qianyan.model.novelagent.NovelAgentErrorCodes.MISSING_FOCUS_CHAPTER]）；
     *   无码场景传空串。
     * @param detail 失败 detail 原文；未命中映射时**原样返回**。
     */
    fun of(code: String, detail: String): String {
        // 错误码优先：只映射已知码
        val codeLower = code.lowercase()
        if ("missing_focus_chapter" in codeLower || "missingfocuschapter" in codeLower) return FOCUS_CHAPTER_SENTENCE
        // detail 兜底：小写变体同样命中（ErrorText 同口径关键词）
        val detailLower = detail.lowercase()
        if ("activechapterid" in detailLower || "missing_focus_chapter" in detailLower || "missingfocuschapter" in detailLower) {
            return FOCUS_CHAPTER_SENTENCE
        }
        // 未知码 / 未命中：保持现状原样
        return detail
    }
}

/** [UserFacingFailureText.of] 的函数式入口（提示词约定名）。 */
fun userFacingFailureText(code: String, detail: String): String = UserFacingFailureText.of(code, detail)
