package com.gazereel.vr.render

import android.graphics.BlurMaskFilter
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * visionOS 皮肤的形状与材质。
 *
 * 形状：不用 [Canvas.drawRoundRect]（正圆弧），每角一段三次贝塞尔近似连续曲率，
 * 切点外扩 `EXTEND`、控制点取切点距离的 `CTRL` 倍。Figma 里 `cornerSmoothing = 0.6`。
 *
 * 材质：玻璃不是「深色块 + 一圈描边」。视觉上的差别全部来自四件事，
 * 少任何一件都会立刻变成「山寨拟物」：
 *  1. **边缘不是一圈同色线**：上半圈是反光（亮）、下半圈是背光（暗），
 *     同一条 1px 线的颜色沿 y 渐变。整周统一描边 = 2010 年的圆角卡片。
 *  2. **面不是一块实色**：从顶到底有一道极弱的环境光衰减，底部一段内阴影，
 *     形成「这是一块有厚度的薄片」而不是「一个贴纸」。
 *  3. **投影在外面**，且只向下偏移、大模糊。窗口要浮起来，不能和背景齐平。
 *  4. **光要弱**。visionOS 的边缘光峰值约白 20%，超过 30% 就是塑料。
 *
 * 所有 Paint 复用，路径按尺寸缓存 —— 面板/卡片/按钮每帧几十次，不缓存会持续分配。
 */
object VisionShape {

    /** 切点外扩系数。1.0 = 正圆弧；1.28 对应 Figma smooth 0.6 的视觉量。 */
    private const val EXTEND = 1.28f

    /** 控制点位置（相对切点距离）。0.42 让曲率连续、不出现肩部。 */
    private const val CTRL = 0.42f

    /** 整面提亮色（白 4%）。参数化会让调用点多出三个用不上的开关，固定成常量。 */
    private const val LIFT = 0x10FFFFFF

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

    // ── 材质 ────────────────────────────────────────────────────────────

    private val body = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val shade = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

    /** 背板的放大绘制：双线性插值本身就是这一层唯一的「模糊」。 */
    private val backdropPaint = Paint().apply {
        isFilterBitmap = true
        isAntiAlias = false
    }

    /**
     * 控制层玻璃（面板、按钮）。
     *
     * @param veil 面色，带 alpha：留一点视频透上来，这是「玻璃」的前提
     * @param ambientTop 顶部环境光衰减的起点色
     * @param innerBottom 底部内阴影色，模拟薄片厚度
     * @param rimTop 上半圈反光色，峰值不超过白 20%
     * @param rimBottom 下半圈背光色
     * @param shadow 外部投影色，0 表示不投影（贴在别的面板上的控件）
     * @param backdrop 玻璃后面的世界（视频缩略图，见 [GlassBackdrop]）。为 null 时
     *   这块玻璃就是「不透的」，只是面更实
     */
    fun drawGlass(
        canvas: Canvas,
        rect: RectF,
        radius: Float,
        veil: Int,
        ambientTop: Int,
        innerBottom: Int,
        rimTop: Int,
        rimBottom: Int,
        shadow: Int,
        shadowDy: Float = 12f,
        backdrop: Bitmap? = null
    ) {
        val w = rect.width()
        val h = rect.height()
        val p = path(w, h, radius)

        // 1) 外投影：只向下、大模糊、低不透明。窗口靠它离开背景。
        if (shadow != 0) {
            shade.shader = null
            shade.color = shadow
            shade.maskFilter = BlurMaskFilter(radius * 2f + 10f, BlurMaskFilter.Blur.NORMAL)
            canvas.save()
            canvas.translate(rect.left, rect.top + shadowDy)
            canvas.drawPath(p, shade)
            canvas.restore()
            shade.maskFilter = null
        }

        // 2) 背板：玻璃后面的世界。先画它，再把半透明的面压上去 —— 顺序反了
        //    就变成「在一块不透明的板上贴了张小图」。
        if (backdrop != null) {
            canvas.save()
            canvas.translate(rect.left, rect.top)
            canvas.clipPath(p)
            backdropPaint.alpha = 255
            canvas.drawBitmap(backdrop, null, RectF(0f, 0f, w, h), backdropPaint)
            canvas.restore()
        }

        // 3) 面
        body.shader = null
        body.color = veil
        draw(canvas, rect, radius, body)

        canvas.save()
        canvas.translate(rect.left, rect.top)
        canvas.clipPath(p)

        // 3) 整面提亮：玻璃永远比它背后的东西亮一档，这是「一层薄片浮在内容上」
        //    的底气。没有这一层，暗场景下面板和黑背景是一块，只剩一圈边。
        body.shader = null
        body.color = GlassTune.lift ?: LIFT
        canvas.drawRect(0f, 0f, w, h, body)

        // 3) 顶部环境光衰减：占上半部，很弱，只让面「有光从上面来」
        val ambientH = h * 0.72f
        shade.shader = LinearGradient(
            0f, 0f, 0f, ambientH,
            ambientTop, ambientTop and 0x00FFFFFF, Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, w, ambientH, shade)

        // 4) 底部内阴影：短距离、暗，制造厚度
        val innerH = min(20f, h * 0.14f)
        shade.shader = LinearGradient(
            0f, h - innerH, 0f, h,
            0x00000000, innerBottom, Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, h - innerH, w, h, shade)
        shade.shader = null

        // 4b) 顶部「迎光面」：一条 1.2px 的实高光，两端淡出。
        //     这是整套材质里最便宜也最像玻璃的一笔 —— 弧形上缘总有一道反光。
        if (rimTop ushr 24 > 0) {
            rim.strokeWidth = 2.5f
            rim.shader = LinearGradient(
                0f, 0f, w, 0f,
                intArrayOf(0x00FFFFFF, rimTop, rimTop, 0x00FFFFFF),
                floatArrayOf(0f, 0.10f, 0.90f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawLine(radius * 0.6f, 1.2f, w - radius * 0.6f, 1.2f, rim)
            rim.shader = null
        }
        canvas.restore()

        // 5) 边缘：上半圈亮、下半圈暗，同一条线沿 y 渐变
        canvas.save()
        canvas.translate(rect.left, rect.top)
        rim.strokeWidth = 1.1f

        canvas.save()
        canvas.clipRect(0f, 0f, w, h / 2f)
        rim.shader = LinearGradient(
            0f, 0f, 0f, h / 2f + 1f,
            rimTop, rimTop and 0x00FFFFFF, Shader.TileMode.CLAMP
        )
        canvas.drawPath(p, rim)
        canvas.restore()

        canvas.save()
        canvas.clipRect(0f, h / 2f, w, h)
        rim.shader = LinearGradient(
            0f, h / 2f, 0f, h,
            0x00000000, rimBottom, Shader.TileMode.CLAMP
        )
        canvas.drawPath(p, rim)
        canvas.restore()

        rim.shader = null
        canvas.restore()
    }

    /**
     * 内容层哑光面（设置卡片、列表行）。
     *
     * 内容层必须哑光：不做镜面、不做外投影、不加边线，只靠「比窗口面亮一档」
     * 和顶部一丝可点的暗示区分。玻璃只属于导航与控制。
     */
    fun drawMatte(
        canvas: Canvas,
        rect: RectF,
        radius: Float,
        face: Int,
        liftTop: Int,
        shadeBottom: Int
    ) {
        val w = rect.width()
        val h = rect.height()
        val p = path(w, h, radius)

        body.shader = null
        body.color = face
        draw(canvas, rect, radius, body)

        canvas.save()
        canvas.translate(rect.left, rect.top)
        canvas.clipPath(p)

        shade.shader = LinearGradient(
            0f, 0f, 0f, 10f,
            liftTop, liftTop and 0x00FFFFFF, Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, w, 10f, shade)

        shade.shader = LinearGradient(
            0f, h - 10f, 0f, h,
            0x00000000, shadeBottom, Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, h - 10f, w, h, shade)
        shade.shader = null
        canvas.restore()
    }
}
