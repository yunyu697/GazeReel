package com.gazereel.vr.render

import android.graphics.BlurMaskFilter
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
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
    const val EXTEND = 1.28f

    /**
     * 超椭圆指数（=|x/a|^n + |y/a|^n = 1 里的 n）。
     *
     * 2.5.2-alpha23：原来每角只用**一段**三次贝塞尔（控制点取切点的 0.42），
     * 在 46px 半径下曲线中段明显偏直 —— 用户原话「整个界面的圆角看起来有点别扭，
     * 感觉并不圆」。单段三次在这么大的外扩量下只能拟合出一个近似切角。
     * 改成按超椭圆取样（n=4，与 Figma smooth 0.6 的观感一致），曲率连续、角上饱满。
     *
     * **这个值必须和 `GlUtils.PANEL_BLUR_FRAGMENT` 里的 n 一致** —— 面板的
     * backdrop 模糊遮罩就是用同一条曲线算的，两边一旦不同，遮罩会盖到面板弧线
     * 外面，那块被模糊的暗部就是用户反复指出的「圆角外的黑直角」。
     */
    const val SQ_N = 4f

    /** 每角取样段数。10 段在 59px 外扩量下弦长 <6px，2× 纹理下看不出一段段。 */
    private const val CORNER_STEPS = 10

    /** 整面提亮色（白 4%）。参数化会让调用点多出三个用不上的开关，固定成常量。 */
    private const val LIFT = 0x10FFFFFF

    /**
     * UI 画布的**逻辑**尺寸。不能用 `canvas.width`：主画布是 2048×1024 的位图，
     * `render()` 里统一 `canvas.scale(2f)` 之后逻辑坐标才是 1024×512，而
     * `Canvas.getWidth()` 返回的是位图宽（2048），拿它去除 rect.left 会差一倍。
     * 由 [VrUiLayer.render] 每次开画前写一次。
     */
    var canvasW = 1024f
    var canvasH = 512f

    /**
     * UI 画布每像素占多少度。由 [VrUiLayer.render] 按 `panelSpec` 的物理尺寸算：
     * 平面恒在 2 m（`ProjectionMesh.uiQuad` 的 `2f * f`），宽 2.4 m 时张角
     * ≈ 61.9°，除以 1024 px 得 0.0604°/px；高 1.2 m 时 ≈ 33.4°，除以 512 得 0.0652°/px。
     *
     * 这两个系数是「玻璃后面那块」能不能对上的关键。不换算就直接拿
     * 「面板在画布上的比例」当 UV（alpha3 之前的做法），等于把 62° 的画面
     * 当成 180° 用，取到的区域大 3 倍、位置整体偏下 50°，网格片上一眼就穿帮。
     */
    var degPerPxU = 0.0604f
    var degPerPxV = 0.0652f

    /** 视频投影的水平/垂直张角（度）。180° 半球是默认，`fisheye` 由渲染层改写。 */
    var videoFovDeg = 180f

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
        val k = 2f / SQ_N
        val p = Path()

        // 2.5.2-alpha23：四个角改成按超椭圆取样（见 [SQ_N] 的说明）。
        // (0,0) 起笔，顺时针一圈；1.0 起的直边长度由切点 a 决定。
        p.moveTo(a, 0f)
        p.lineTo(w - a, 0f)
        corner(p, w - a, a, 1f, -1f, a, k)       // 右上
        p.lineTo(w, h - a)
        corner(p, w - a, h - a, 1f, 1f, a, k)    // 右下
        p.lineTo(a, h)
        corner(p, a, h - a, -1f, 1f, a, k)       // 左下
        p.lineTo(0f, a)
        corner(p, a, a, -1f, -1f, a, k)          // 左上
        p.close()

        cache[key] = p
        return p
    }

    /**
     * 画一个超椭圆角：圆心在 (cx, cy)、半径 a，从「上/左切点」扫到「右/下切点」。
     * [sx]/[sy] 决定这个角朝哪个象限外凸（右上 = +1/-1，左下 = -1/+1 …）。
     *
     * **必须按弧长取样，不能按角度等间隔**：超椭圆（n=4）在切点附近的参数速度
     * 是无穷大 —— 角度上 1/10 步长会直接跨过 0.3a，第一段弦就成了一条直线，
     * 角看起来是「削角」而不是圆角（alpha23 第一次改就是这样，放大图一眼可见）。
     * 这里先用 64 点建弧长表，再按等弧长挑 [CORNER_STEPS] 个点。
     */
    private fun corner(p: Path, cx: Float, cy: Float, sx: Float, sy: Float, a: Float, k: Float) {
        val dense = 64
        val xs = FloatArray(dense + 1)
        val ys = FloatArray(dense + 1)
        var total = 0f
        for (i in 0..dense) {
            val u = (Math.PI / 2.0) * (1.0 - i.toDouble() / dense)
            val dx = a * Math.pow(Math.cos(u), k.toDouble()).toFloat()
            val dy = a * Math.pow(Math.sin(u), k.toDouble()).toFloat()
            xs[i] = cx + sx * dx
            ys[i] = cy + sy * dy
            if (i > 0) {
                val ddx = xs[i] - xs[i - 1]
                val ddy = ys[i] - ys[i - 1]
                total += Math.sqrt((ddx * ddx + ddy * ddy).toDouble()).toFloat()
            }
        }
        var seg = 1
        var acc = 0f
        var step = 0f
        for (i in 0..dense) {
            if (i > 0) {
                val ddx = xs[i] - xs[i - 1]
                val ddy = ys[i] - ys[i - 1]
                acc += Math.sqrt((ddx * ddx + ddy * ddy).toDouble()).toFloat()
            }
            if (step == 0f) step = total / CORNER_STEPS
            if (acc + 1e-4f >= step * seg && seg <= CORNER_STEPS) {
                p.lineTo(xs[i], ys[i])
                seg++
            }
        }
        p.lineTo(cx + sx * a, cy) // 终点 = 切点本身，保证和下一段直边接得上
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
        backdrop: Bitmap? = null,
        /**
         * 12-11：整面提亮覆盖。默认 null = 沿用全局（[GlassTune.lift] 或 [LIFT]）。
         * 只有「稿里明确没有这一层」的面才传 0 —— 目前是瞳距浮条（稿 `.ipd` 只声明了
         * veil + 两条内描边 + 投影，没有提亮层，实测带 LIFT 时内部比稿亮 14 级）。
         */
        lift: Int? = null
    ) {
        val w = rect.width()
        val h = rect.height()
        val p = path(w, h, radius)

        // 1) 外投影：只向下、大模糊、低不透明。窗口靠它离开背景。
        //
        // 2.5.2-alpha1：**投影只能落在面板外面**。
        // 之前这里直接 `drawPath(p)`，投影被画在面板正下方，而面板自己是半透明的 ——
        // 于是「透光」透到的是它自己那块 70% 黑底，面板实测不透明度 237/255（93%），
        // 玻璃彻底变成一块实心黑板的描边，外侧还多出一圈硬边黑框（用户原话：
        // “片库背面为什么还有黑色的框，加这个黑框的意义是什么，那 ui 做透明的效果
        // 不就完全没有了吗”）。实测：把 veil 调成 0x00，面板内部 alpha 仍是 185。
        //
        // 设计稿 `.win` 用的是 `box-shadow`，CSS 规范里阴影**裁到 border-box 之外**，
        // 从不画到元素底下 —— 这里照同一条语义：先把面板形状从画布上挖掉，再画投影。
        if (shadow != 0) {
            shade.shader = null
            shade.color = shadow
            shade.maskFilter = BlurMaskFilter(radius * 2f + 10f, BlurMaskFilter.Blur.NORMAL)
            canvas.save()
            canvas.translate(rect.left, rect.top)
            canvas.clipOutPath(p)
            canvas.translate(0f, shadowDy)
            canvas.drawPath(p, shade)
            canvas.restore()
            shade.maskFilter = null
        }

        // 2) 背板：玻璃后面的世界。先画它，再把半透明的面压上去 —— 顺序反了
        //    就变成「在一块不透明的板上贴了张小图」。
        //
        //    2.5.1-alpha4：**按面板自己的位置裁切**，且用「角度」而不是「画布比例」换算。
        //    缩略图是整幅抓的；面板在 2 m 处张 62°×33°，而视频是 180° 半球，
        //    两者差 3 倍，直接把画布比例当 UV 会取到一块大 3 倍、且整体偏下的区域。
        if (backdrop != null) {
            val bw = backdrop.width
            val bh = backdrop.height
            // 面板四边 → 偏离视线中心的张角 → 视频 UV。
            // u: 0.5 + θ/fov（equirect 水平）；bitmap 是左上原点，所以 v 用 0.5 − θ/fov。
            val cu = degPerPxU / videoFovDeg
            val cv = degPerPxV / videoFovDeg
            val cxu = canvasW * 0.5f
            val cyu = canvasH * 0.5f
            val u0 = 0.5f + (rect.left - cxu) * cu
            val u1 = 0.5f + (rect.right - cxu) * cu
            val v0 = 0.5f - (rect.top - cyu) * cv
            val v1 = 0.5f - (rect.bottom - cyu) * cv
            val src = Rect(
                (u0 * bw).roundToInt().coerceIn(0, bw - 1),
                (v0 * bh).roundToInt().coerceIn(0, bh - 1),
                (u1 * bw).roundToInt().coerceIn(1, bw),
                (v1 * bh).roundToInt().coerceIn(1, bh)
            )
            if (src.right > src.left && src.bottom > src.top) {
                canvas.save()
                canvas.translate(rect.left, rect.top)
                canvas.clipPath(p)
                backdropPaint.alpha = 255
                canvas.drawBitmap(backdrop, src, RectF(0f, 0f, w, h), backdropPaint)
                canvas.restore()
            }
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
        body.color = lift ?: GlassTune.lift ?: LIFT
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
        //
        // 5a) 2.5.2-alpha20（I13）：稿 `.win` 写的是 `inset 0 0 0 1px rgba(255,255,255,.16)`
        //     —— **一整圈**细边。原来只有上半圈有高光、下半圈是暗线，于是右下弧在亮背景里
        //     等于没有边（用户拿放大图指过）。这里补一圈低不透明度的整圈细边，
        //     alpha 取 rimTop 的 42%，再叠原来那半圈渐变，上亮下微亮，读数一致。
        canvas.save()
        canvas.translate(rect.left, rect.top)
        rim.shader = null
        rim.strokeWidth = 1.0f
        val ringA = ((rimTop ushr 24) * 0.42f).toInt().coerceIn(0, 255)
        rim.color = (rimTop and 0x00FFFFFF) or (ringA shl 24)
        canvas.drawPath(p, rim)
        canvas.restore()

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
