package com.qianyan.application.usecase.writing

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * DSH-07R · 增量显示通道（ThreadLocal）作用域测试。
 *
 * 只验证"一次写作调用内安装、嵌套恢复、调用后清空"；不涉及任何业务逻辑。
 */
class WriterDeltaSinkTest {

    @Test
    fun `sink is scoped to the call and restored after nesting`() {
        assertNull(WriterDeltaSink.current(), "默认无 sink")

        val outerReceived = mutableListOf<String>()
        WriterDeltaSink.withSink({ outerReceived += it }) {
            assertNotNull(WriterDeltaSink.current(), "外层调用内必须可见")

            WriterDeltaSink.withSink(null) {
                assertNull(WriterDeltaSink.current(), "内层 null 覆盖外层")
            }
            assertNotNull(WriterDeltaSink.current(), "内层退出后必须恢复外层")
        }

        assertNull(WriterDeltaSink.current(), "调用结束必须清空，防止串到下一次任务")
        assertEquals(emptyList(), outerReceived, "withSink 本身不得产生增量")
    }
}
