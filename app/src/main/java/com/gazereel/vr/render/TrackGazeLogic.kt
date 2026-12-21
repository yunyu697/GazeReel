package com.gazereel.vr.render

/**
 * 轨道控件（进度条 / 瞳距 / 设置页各轨道）的凝视三态算术。
 *
 * 2026-12-21 用户定的口径，逐条对应：
 *  ① **悬停**（charge = 0）：滑块**不动**，只在候选位置画一条竖线。
 *     无极轨道 = 准星 x；分档轨道 = 准星会落到的那一档（[snap]）。
 *  ② **触发**（charge > 0）：滑块立刻搬到竖线位置，环随 charge 放大。
 *  ③ **完成**（lit）：滑块停在落点。
 *  ④ **中断**：滑块回原状态位置 —— 进度条的「原位」是当前播放进度，自己会往前走。
 *
 * 这段逻辑原来散在五处绘制里，写的是「准星 x ?: 上次落点 ?: 当前值」，
 * 于是悬停就搬滑块、中断又被残留的落点定住（用户报的「滑块不回当前进度」）。
 *
 * 这里只放算术、不碰 Android，好让 JVM 单测直接断言四种状态
 * （`app/src/test/.../TrackGazeLogicTest.kt`）。
 */
object TrackGazeLogic {

    /** 单个轨道控件的跨帧记忆。每个命中 id 一份，跨控件不串味。 */
    class State {
        /** 触发后滑块所在位置。NaN = 没有正在进行的操作。 */
        var jump = Float.NaN
    }

    /**
     * 算一帧的「滑块 x / 竖线 x / 充能 p」。
     *
     * @param st     该控件的状态（会被更新）
     * @param valueX 原状态位置：进度条 = 当前进度的 x；其它 = 值位置的 x
     * @param hoverX 准星在轨道上的 x（调用方已按档位吸附）；null = 没压在轨上
     * @param charge 凝视充能进度（0..1）
     * @param lit    刚确认（`.lit` 那一段）
     */
    fun step(
        st: State,
        valueX: Float,
        hoverX: Float?,
        charge: Float,
        lit: Boolean
    ): Triple<Float, Float?, Float> {
        val charging = hoverX != null && charge > 0.001f
        if (charging) st.jump = hoverX
        val tickX = hoverX ?: if (lit && !st.jump.isNaN()) st.jump else null
        val knobX = if ((charging || lit) && !st.jump.isNaN()) st.jump else valueX
        // 既没压着、也不在「刚确认」窗口里 —— 这一手操作已经结束，落点作废。
        if (hoverX == null && !lit) st.jump = Float.NaN
        return Triple(knobX, tickX, if (charging) charge else 0f)
    }

    /**
     * 分档吸附：把准星 x 落到最近一档，竖线才停在「会调到的那一档」上。
     * 无极轨道（ticks ≤ 1）原样返回。瞳距 51 档 = 50.0–75.0 / 0.5 一步。
     */
    fun snap(x: Float, l: Float, r: Float, ticks: Int): Float {
        if (ticks <= 1 || r <= l) return x
        val clamped = x.coerceIn(l, r)
        val i = Math.round((clamped - l) / (r - l) * (ticks - 1))
        return l + (r - l) * i / (ticks - 1)
    }
}
