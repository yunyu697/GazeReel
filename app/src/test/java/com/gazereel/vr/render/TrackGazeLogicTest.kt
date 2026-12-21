package com.gazereel.vr.render

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 轨道控件凝视三态的算术断言（2026-12-21 用户口径）。
 *
 * 这一组的存在意义：上一版滑块写的是「准星 x ?: 上次落点 ?: 当前值」，
 * 悬停就把滑块搬走、中断还被残留落点定住（用户报「进度条滑块不回当前进度」）。
 * 三条状态各断一次，回归时不可能再悄悄改回去。
 */
class TrackGazeLogicTest {

    private val valueX = 300f     // 当前进度所在位置

    @Test
    fun `悬停只画线 滑块不动`() {
        val st = TrackGazeLogic.State()
        val (knob, tick, p) = TrackGazeLogic.step(st, valueX, 900f, 0f, false)
        assertEquals(valueX, knob, 0.01f)     // 滑块 = 当前进度
        assertEquals(900f, tick!!, 0.01f)     // 竖线 = 准星位置
        assertEquals(0f, p, 0.01f)
    }

    @Test
    fun `充能后滑块立刻跳到竖线`() {
        val st = TrackGazeLogic.State()
        val (knob, tick, p) = TrackGazeLogic.step(st, valueX, 900f, 0.35f, false)
        assertEquals(900f, knob, 0.01f)
        assertEquals(900f, tick!!, 0.01f)
        assertEquals(0.35f, p, 0.01f)
    }

    @Test
    fun `完成停在落点`() {
        val st = TrackGazeLogic.State()
        TrackGazeLogic.step(st, valueX, 900f, 0.8f, false)          // 充能中
        val (knob, tick, p) = TrackGazeLogic.step(st, valueX, null, 0f, true)  // 落值后视线已移开
        assertEquals(900f, knob, 0.01f)
        assertEquals(900f, tick!!, 0.01f)
        assertEquals(0f, p, 0.01f)
    }

    @Test
    fun `中断回原状态位置`() {
        val st = TrackGazeLogic.State()
        TrackGazeLogic.step(st, valueX, 900f, 0.5f, false)          // 充能到一半走了
        val (knob, tick, _) = TrackGazeLogic.step(st, valueX, null, 0f, false)
        assertEquals(valueX, knob, 0.01f)     // 进度条回当前进度，不回落点
        assertNull(tick)
    }

    @Test
    fun `落点只在本次操作内有效 下一手不许复用`() {
        val st = TrackGazeLogic.State()
        TrackGazeLogic.step(st, valueX, 900f, 1f, false)
        TrackGazeLogic.step(st, valueX, null, 0f, true)     // lit 窗口过去
        TrackGazeLogic.step(st, valueX, null, 0f, false)
        // 再压到轨上但还没充能：滑块仍应是当前值，不是上一手的 900
        val (knob, tick, _) = TrackGazeLogic.step(st, 320f, 600f, 0f, false)
        assertEquals(320f, knob, 0.01f)
        assertEquals(600f, tick!!, 0.01f)
    }

    /** 瞳距：50.0–75.0 / 0.5 一步 = 51 档，竖线必须吸附到档位。 */
    @Test
    fun `分档吸附落到最近一档`() {
        val l = 0f
        val r = 100f
        val ticks = 51                       // 每档 2px
        // 每档 2px：41.2 → 第 21 档 = 42；38.9 → 第 19 档 = 38
        assertEquals(42f, TrackGazeLogic.snap(41.2f, l, r, ticks), 0.01f)
        assertEquals(38f, TrackGazeLogic.snap(38.9f, l, r, ticks), 0.01f)
        assertEquals(0f, TrackGazeLogic.snap(-5f, l, r, ticks), 0.01f)
        assertEquals(100f, TrackGazeLogic.snap(120f, l, r, ticks), 0.01f)
    }

    @Test
    fun `无极轨道不吸附`() {
        assertEquals(41.2f, TrackGazeLogic.snap(41.2f, 0f, 100f, 0), 0.01f)
        assertEquals(41.2f, TrackGazeLogic.snap(41.2f, 0f, 100f, 1), 0.01f)
    }
}
