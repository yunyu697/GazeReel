package com.gazereel.vr.render

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * visionOS 皮肤的圆角几何。
 *
 * 为什么不用 [Canvas.drawRoundRect]：那是正圆弧。visionOS 的窗口与控件用
 * 连续曲率（Figma 里 `cornerSmoothing = 0.6`，取自 visionOS 26 UI Kit 的
 * `Examples/Window` 与全部控件节点），观感差别在于「角不是突然起弧，而是
 * 从直边平滑过渡进去」。正圆弧在我们这种 16px 级的圆角上看起来像 Android 卡片，
 * 连续曲率才像 Apple 的窗口。
 *
 * 实现方式：每个角用一段三次贝塞尔替代 1/4 圆弧，切点外扩到 `r × EXTEND`，
 * 控制点取切点距离的 `CTRL` 倍。这是常见的超椭圆近似，不引入数学库。
 *
 * 缓存：同一尺寸与圆角的 Path 只建一次，绘制时 translate 到目标矩形。
 * 面板/卡片/按钮每帧几十个，不缓存会持续分配 Path 触发 GC 抖动。
 */
object VisionShape {

    /** 切点外扩系数。1.0 = 正圆弧；1.28 对应 Figma smooth 0.6 的视觉量。 */
    private const val EXTEND = 1.28f

    /** 控制点位置（相对切点距离）。0.42 让曲率连续、不出现肩部。 */
    private const val CTRL = 0.42f

    private data class Key(val w: Int, val h: Int, val r: Int)

    private val cache = HashMap<Key, Path>(64)

    /** 以 (0,0) 为左上角、宽 w 高 h、圆角 radius 的连续曲率路径。 */
    fun path(w: Float, h: Float, radius: Float): Path {
        val key = Key(
            (w * 2f).roundToInt(),
            (h * 2f).roundToInt(),
            (radius * 2f).roundToInt()
        )
        cache[key]?.let { return it }

        val r = radius.coerceAtLeast(0f).coerceAtMost(min(w, h) / 2f)
        val a = min(r * EXTEND, min(w, h) / 2f)
        val c = a * CTRL
        val p = Path()

        p.moveTo(a, 0f)
        p.lineTo(w - a, 0f)
        p.cubicTo(w - a + c, 0f, w, a - c, w, a)
        p.lineTo(w, h - a)
        p.cubicTo(w, h - a + c, w - a + c, h, w - a, h)
        p.lineTo(a, h)
        p.cubicTo(a - c, h, 0f, h - a + c, 0f, h - a)
        p.lineTo(0f, a)
        p.cubicTo(0f, a - c, a - c, 0f, a, 0f)
        p.close()

        cache[key] = p
        return p
    }

    /** 把连续曲率路径画到 rect 上，paint 的 style/颜色/宽度原样生效。 */
    fun draw(canvas: Canvas, rect: RectF, radius: Float, paint: Paint) {
        val p = path(rect.width(), rect.height(), radius)
        canvas.save()
        canvas.translate(rect.left, rect.top)
        canvas.drawPath(p, paint)
        canvas.restore()
    }

    /**
     * 玻璃厚度：在形状顶部画一段向下渐隐的高光，底部画一段极淡的暗边。
     *
     * visionOS 的窗口不是「一块半透明色」，而是「顶部亮、底部沉」的薄片
     * （kit `Materials/Views` 的分层就是这个意思）。这里用两段线性渐变近似，
     * 不做实时模糊 —— 单 pass 里没有背景可采样。
     */
    fun drawGlassEdge(
        canvas: Canvas,
        rect: RectF,
        radius: Float,
        topColor: Int,
        bottomColor: Int,
        topHeight: Float = 16f
    ) {
        val p = path(rect.width(), rect.height(), radius)
        canvas.save()
        canvas.translate(rect.left, rect.top)
        canvas.clipPath(p)

        val topPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        topPaint.shader = android.graphics.LinearGradient(
            0f, 0f, 0f, topHeight, topColor, topColor and 0x00FFFFFF, android.graphics.Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, rect.width(), topHeight, topPaint)

        val bottomPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        bottomPaint.shader = android.graphics.LinearGradient(
            0f, rect.height() - topHeight, 0f, rect.height(),
            0x00000000, bottomColor, android.graphics.Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, rect.height() - topHeight, rect.width(), rect.height(), bottomPaint)

        canvas.restore()
        topPaint.shader = null
        bottomPaint.shader = null
    }
}
