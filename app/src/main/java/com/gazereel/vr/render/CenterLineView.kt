package com.gazereel.vr.render

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View

/**
 * alpha35：**手机物理屏幕的中心线**。
 *
 * 用户原话：「我说的中心线是手机屏幕的中心线，用来方便用户把手机放进盒子的时候对准盒子的。」
 * 这一步发生在**戴镜之前**——人拿着手机、盒子还开着，靠这条线把屏幕中线对准纸盒的
 * 中隔板 / 中线，扣上盖子之后就不用再拿出来。
 *
 * 它必须是**屏幕空间**的一层 View，不能画进 `VrUiLayer` 那张 1024×512 的 UI 纹理：
 * `VrRenderer` 对 LEFT / RIGHT 各设一次 glViewport，UI 纹理每眼各画一遍，
 * 画布的 `W/2` 是「每眼视口中心」而不是手机物理屏幕中线；`Optics.lensShiftDeg()`
 * 还会让每眼光轴偏移，画布中心 ≠ 光轴 ≠ 物理中线。画进 GL 会变成每眼各一条、
 * 且都不在盒子中线上，还跟着桶形畸变弯。
 *
 * 只在 `!gazeArmed` 时可见（`VrActivity` 每帧开关），按触发键上膛后立刻收起。
 *
 * 自研边界：只有一个 `onDraw()`，不进 GL、不参与头追、不注册凝视目标。
 *
 * 2026-12-19：形态换成「下半段一条粗白线」，依据是用户的原话「实际放手机的时候
 * 其实只需要对下面的位置」：
 * - **只画下部 2/3**（顶部 30% 到距底 3.5%）。通长的线会把视线引到上半段去，
 *   而真实的对位只看屏幕下半段与隔板的相对位置；
 * - 去掉上下端标与中心刻度 —— 它们只是标记，不参与对位；
 * - 主线 1.5 → 3px、白 62% → 94%，贯穿全屏的深衬底改成只垫 9px / 55% 的软垫。
 *   前一版 10px 衬底 + 3px 青线，视觉宽度到了 13px，是屏幕上最重的一笔。
 */
class CenterLineView(context: Context) : View(context) {

    /** 软垫：只保证压到亮画面时白线还在，不参与造型。 */
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF080A0E.toInt()
        strokeWidth = 9f
        alpha = 140
        style = Paint.Style.STROKE
    }

    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
        strokeWidth = 3f
        alpha = 240
        strokeCap = Paint.Cap.ROUND
        style = Paint.Style.STROKE
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val x = width / 2f
        val h = height.toFloat()
        if (h <= 0f) return

        val top = h * 0.30f
        // 底端留 h*3.5%：真机底边有圆角与导航条，画到边会被切。
        val bottom = h - h * 0.035f

        canvas.drawLine(x, top, x, bottom, glow)
        canvas.drawLine(x, top, x, bottom, line)
    }
}
