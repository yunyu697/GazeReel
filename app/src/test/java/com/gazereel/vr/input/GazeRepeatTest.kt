package com.gazereel.vr.input

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.5.1-alpha12：凝视「按住连续推进」的节拍与停止条件。
 *
 * 为什么这些只能靠单测钉住：模拟器上看到的现象是「翻页有点快」或「按不动」，
 * 两种表现背后可能是四组数字里的任意一组错了（静默期、节拍、离开判定、边界），
 * 而真机试验一次要装包、戴稳、盯十几秒，一次只能改一个假设。这里把
 * 「什么时候该再发一次」「什么时候必须停」全部用毫秒钉死。
 */
class GazeRepeatTest {

    private fun policy() = GazeRepeat(cadenceMs = 800L, settleMs = 350L)

    @Test
    fun `确认后的静默期内不再触发`() {
        val r = policy()
        r.begin("libNext", now = 1_000L)
        assertEquals("libNext", r.activeId)
        assertFalse("刚按完 100ms 不该再来一次", r.due(stillOn = true, now = 1_100L))
        assertFalse("静默期最后 1ms 也不触发", r.due(stillOn = true, now = 1_349L))
    }

    @Test
    fun `静默期结束按节拍触发`() {
        val r = policy()
        r.begin("libNext", now = 1_000L)
        assertTrue("1_350 正好到静默期结束", r.due(stillOn = true, now = 1_350L))
        assertFalse("同一毫秒不会被扣两次", r.due(stillOn = true, now = 1_350L))
        assertFalse("下一拍之前不触发", r.due(stillOn = true, now = 2_149L))
        assertTrue("第 2 拍", r.due(stillOn = true, now = 2_150L))
        assertTrue("第 3 拍", r.due(stillOn = true, now = 2_950L))
    }

    @Test
    fun `视线离开立刻终止且不会自己复活`() {
        val r = policy()
        r.begin("libNext", now = 1_000L)
        assertTrue(r.due(stillOn = true, now = 1_350L))
        assertFalse("离开了就不该再发", r.due(stillOn = false, now = 2_000L))
        assertNull("离开即取消", r.activeId)
        assertFalse(
            "回到同一目标不会自动续上 —— 必须重新停留一次才算新的选择",
            r.due(stillOn = true, now = 5_000L)
        )
    }

    @Test
    fun `翻到末页后停止推进`() {
        // 边界由调用方算进 stillOn：canRepeat(PageFlip) 在末页返回 false。
        val r = policy()
        r.begin("libNext", now = 0L)
        assertTrue(r.due(stillOn = true, now = 350L))
        assertFalse(
            "末页那一刻 stillOn=false，节拍必须停，否则每 800ms 弹一次「已经是最后一页」",
            r.due(stillOn = false, now = 1_150L)
        )
    }

    @Test
    fun `重新开始会重置节拍`() {
        val r = policy()
        r.begin("libNext", now = 0L)
        assertTrue(r.due(stillOn = true, now = 350L))
        // 换到另一个可重复目标（例如从「下一页」移到「上一页」）
        r.begin("libPrev", now = 400L)
        assertEquals("libPrev", r.activeId)
        assertFalse("重新开始后要重新等静默期", r.due(stillOn = true, now = 700L))
        assertTrue(r.due(stillOn = true, now = 750L))
    }

    @Test
    fun `取消后即使仍压着目标也不再触发`() {
        val r = policy()
        r.begin("fwd", now = 0L)
        r.cancel()
        assertNull(r.activeId)
        assertFalse(r.due(stillOn = true, now = 10_000L))
    }
}
