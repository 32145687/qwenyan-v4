package com.qianyan.application.usecase.writing

/**
 * DSH-07R · 一次写作调用内的增量显示通道（线程内生效，调用结束即清空）。
 *
 * 为什么需要它：UI 入口（[WriterFacade]）与真正调用 WriterAgent 的
 * [WritingExecutionUseCase] 之间隔着既有 Workflow 编排层；本单元不改编排签名，
 * 因此在**同一调用线程**上用 ThreadLocal 传递显示回调。
 *
 * 边界：
 *  - 只承载显示缓冲，不写正文 / Canonical / WorkingDraft，不影响候选与人工门；
 *  - [withSink] 支持嵌套并恢复外层；调用结束 remove，绝不跨任务泄漏；
 *  - null = 不流式（既有行为逐字不变）。
 */
internal object WriterDeltaSink {

    private val currentSink = ThreadLocal<((String) -> Unit)?>()

    /** 当前调用线程上的增量回调；无则 null。 */
    fun current(): ((String) -> Unit)? = currentSink.get()

    /** 在 [block] 执行期间安装 [sink]，结束后恢复原值（无原值时清除）。 */
    fun <T> withSink(sink: ((String) -> Unit)?, block: () -> T): T {
        val previous = currentSink.get()
        currentSink.set(sink)
        return try {
            block()
        } finally {
            if (previous == null) currentSink.remove() else currentSink.set(previous)
        }
    }
}
