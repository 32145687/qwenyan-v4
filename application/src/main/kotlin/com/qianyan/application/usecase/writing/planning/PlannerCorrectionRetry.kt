package com.qianyan.application.usecase.writing.planning

import com.qianyan.application.error.ApplicationError
import com.qianyan.application.error.ApplicationException

/**
 * Planner 纠正重试上限（不含首次尝试；总尝试 ≤ 1 + 该值 = 3）。
 *
 * 工作流链（[PlanningExecutionUseCase]）与自然语言链（NovelAgent 的 WRITING / PLAN 两个技能入口）共用；
 * 两条链的总尝试上界各自由自己的测试钉死，不靠放宽可见性另开入口。
 */
internal const val PLANNER_MAX_CORRECTION_RETRIES: Int = 2

/**
 * Planner 的**有界**纠正重试（O-73 P1/P3，M-14-FIX2 抽出共用）。
 *
 * 语义与抽取前逐字等价：
 *  - 仅对 [ApplicationError.InvalidPlanningOutput] 重试；其它错误（网络 / 鉴权 / Agent 循环）立即上抛；
 *  - 首次调用 correction 为 null；之后 input 末尾追加「【修正】」指令（由 [plannerCorrectionText] 生成）；
 *  - 耗尽 [maxRetries] 次重试后，抛出**最后一次**的原类型化错误，绝无第 4 次调用。
 *
 * 调用方只负责把 correction 透传给 Planner（本函数不改提示词、不改解析器）。
 */
internal fun <T> withPlannerCorrectionRetry(
    maxRetries: Int = PLANNER_MAX_CORRECTION_RETRIES,
    attempt: (correction: String?) -> T,
): T {
    var lastError: ApplicationException? = null
    for (index in 0..maxRetries) {
        val correction: String? = lastError?.let { error ->
            val detail = (error.error as? ApplicationError.InvalidPlanningOutput)?.detail ?: throw error
            plannerCorrectionText(detail)
        }
        try {
            return attempt(correction)
        } catch (e: ApplicationException) {
            if (e.error !is ApplicationError.InvalidPlanningOutput) throw e
            lastError = e
        }
    }
    throw checkNotNull(lastError)
}

/**
 * 重试时追加的修正指令正文（PlannerAgent 以「【修正】」前缀缀在输入末尾）。
 *
 * 既有四句逐字保留；末尾追加「英文双引号」一句（M-14-FIX2 步骤 3），针对字符串值缺英文右引号这一类畸形。
 * 只做文案提示，不改写模型输出。
 */
internal fun plannerCorrectionText(detail: String): String =
    "上一次输出无法解析为规划 JSON：$detail。" +
        "请只输出合法 JSON 对象（顶层 chapterGoal），字符串内引号必须转义；" +
        "不要把 JSON 包进 {\"answer\":…} 协议字段，直接输出 JSON 本体；" +
        "键值对之间用逗号分隔，不要用分号。" +
        "每个字符串值必须以英文双引号 \" 开始并以英文双引号 \" 结束；" +
        "中文引号（“”「」）只能出现在字符串内部，不能当作字符串的结束引号。"
