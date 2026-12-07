package com.gazereel.vr.render

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import androidx.core.graphics.PathParser

/**
 * 图标库：原样取自 **Lucide Icons v1.87.0**，ISC License（可商用、可修改，
 * 保留版权与许可声明即可）。不再手绘、更不用 Unicode 字符 —— 后者在不同
 * 系统字体下渲染完全两样，是「山寨感」最直接的来源之一。
 *
 * 为什么用路径字符串而不是 VectorDrawable：本层的界面全部画在一张 Bitmap 上
 * （[VrUiLayer] 的软件 Canvas），没有 View 层级，也没有 Context 去 inflate
 * drawable。`PathParser` 把 24×24 视图盒的 SVG 路径直接转成 [Path]，零开销
 * 缓存，绘制时整体缩放到目标尺寸。
 *
 * 线宽约定：Lucide 原生 `stroke-width = 2`（在 24 单位空间）。画布逻辑尺寸
 * 1024×512，图标一般 21–32px，2/24 折算过去约 1.8–2.7px，与 visionOS 的
 * 细线一致；要更粗时由调用点传 `strokePx`。
 */
object Icons {

    /** 版权声明。ISC 要求在任何分发形式中保留此声明。 */
    const val LICENCE =
        "Lucide Icons v1.87.0 — ISC License — " +
            "Copyright (c) for portions of Lucide are held by Cole Bemis 2013-2022. " +
            "All other copyright (c) for Lucide are held by Lucide Contributors 2022."

    /** SVG 视图盒边长。所有路径都是 24×24 坐标系。 */
    private const val BOX = 24f

    private val DATA = mapOf(
        "CHEVRON_LEFT" to "M15,18 L9,12 L15,6",
        "CHEVRON_RIGHT" to "M9,18 L15,12 L9,6",
        "GEAR" to "M9.671 4.136a2.34 2.34 0 0 1 4.659 0 2.34 2.34 0 0 0 3.319 1.915 2.34 2.34 0 0 1 2.33 4.033 2.34 2.34 0 0 0 0 3.831 2.34 2.34 0 0 1-2.33 4.033 2.34 2.34 0 0 0-3.319 1.915 2.34 2.34 0 0 1-4.659 0 2.34 2.34 0 0 0-3.32-1.915 2.34 2.34 0 0 1-2.33-4.033 2.34 2.34 0 0 0 0-3.831A2.34 2.34 0 0 1 6.35 6.051a2.34 2.34 0 0 0 3.319-1.915 M9,12a3,3 0 1,0 6,0a3,3 0 1,0 -6,0",
        "POWER" to "M12 2v10 M18.4 6.6a9 9 0 1 1-12.77.04",
        "GRID" to "M4,3h5a1,1 0 0,1 1,1v5a1,1 0 0,1 -1,1h-5a1,1 0 0,1 -1,-1v-5a1,1 0 0,1 1,-1z M15,3h5a1,1 0 0,1 1,1v5a1,1 0 0,1 -1,1h-5a1,1 0 0,1 -1,-1v-5a1,1 0 0,1 1,-1z M15,14h5a1,1 0 0,1 1,1v5a1,1 0 0,1 -1,1h-5a1,1 0 0,1 -1,-1v-5a1,1 0 0,1 1,-1z M4,14h5a1,1 0 0,1 1,1v5a1,1 0 0,1 -1,1h-5a1,1 0 0,1 -1,-1v-5a1,1 0 0,1 1,-1z",
        "CLOCK" to "M2,12a10,10 0 1,0 20,0a10,10 0 1,0 -20,0 M12 6v6l4 2",
        "CC" to "M5,5h14a2,2 0 0,1 2,2v10a2,2 0 0,1 -2,2h-14a2,2 0 0,1 -2,-2v-10a2,2 0 0,1 2,-2z M7 15h4m4 0h2M7 11h2m4 0h4",
        "FRAME" to "M5,3h14a2,2 0 0,1 2,2v14a2,2 0 0,1 -2,2h-14a2,2 0 0,1 -2,-2v-14a2,2 0 0,1 2,-2z M7 3v18 M3 7.5h4 M3 12h18 M3 16.5h4 M17 3v18 M17 7.5h4 M17 16.5h4",
        "PLAY" to "M5 5a2 2 0 0 1 3.008-1.728l11.997 6.998a2 2 0 0 1 .003 3.458l-12 7A2 2 0 0 1 5 19z",
        "PAUSE" to "M15,3h3a1,1 0 0,1 1,1v16a1,1 0 0,1 -1,1h-3a1,1 0 0,1 -1,-1v-16a1,1 0 0,1 1,-1z M6,3h3a1,1 0 0,1 1,1v16a1,1 0 0,1 -1,1h-3a1,1 0 0,1 -1,-1v-16a1,1 0 0,1 1,-1z",
        "PREV" to "M17.971 4.285A2 2 0 0 1 21 6v12a2 2 0 0 1-3.029 1.715l-9.997-5.998a2 2 0 0 1-.003-3.432z M3 20V4",
        "NEXT" to "M21 4v16 M6.029 4.285A2 2 0 0 0 3 6v12a2 2 0 0 0 3.029 1.715l9.997-5.998a2 2 0 0 0 .003-3.432z",
        "SEEK_BACK" to "M12 6a2 2 0 0 0-3.414-1.414l-6 6a2 2 0 0 0 0 2.828l6 6A2 2 0 0 0 12 18z M22 6a2 2 0 0 0-3.414-1.414l-6 6a2 2 0 0 0 0 2.828l6 6A2 2 0 0 0 22 18z",
        "SEEK_FORWARD" to "M12 6a2 2 0 0 1 3.414-1.414l6 6a2 2 0 0 1 0 2.828l-6 6A2 2 0 0 1 12 18z M2 6a2 2 0 0 1 3.414-1.414l6 6a2 2 0 0 1 0 2.828l-6 6A2 2 0 0 1 2 18z",
        "MORE" to "M11,12a1,1 0 1,0 2,0a1,1 0 1,0 -2,0 M18,12a1,1 0 1,0 2,0a1,1 0 1,0 -2,0 M4,12a1,1 0 1,0 2,0a1,1 0 1,0 -2,0",
        "SLIDERS" to "M10 5H3 M12 19H3 M14 3v4 M16 17v4 M21 12h-9 M21 19h-5 M21 5h-7 M8 10v4 M8 12H3",
        // 2.5.1-alpha18：片库「筛选」。Lucide 的 filter（漏斗）原样搬，不自绘。
        "FILTER" to "M22 3H2l8 9.46V19l4 2v-8.54L22 3z",
        "SPEAKER" to "M11 4.702a.705.705 0 0 0-1.203-.498L6.413 7.587A1.4 1.4 0 0 1 5.416 8H3a1 1 0 0 0-1 1v6a1 1 0 0 0 1 1h2.416a1.4 1.4 0 0 1 .997.413l3.383 3.384A.705.705 0 0 0 11 19.298z M16 9a5 5 0 0 1 0 6 M19.364 18.364a9 9 0 0 0 0-12.728",
        "SUN" to "M8,12a4,4 0 1,0 8,0a4,4 0 1,0 -8,0 M12 2v2 M12 20v2 M4.93,4.93 L6.34,6.34 M17.66,17.66 L19.07,19.07 M2 12h2 M20 12h2 M6.34,17.66 L4.93,19.07 M19.07,4.93 L17.66,6.34",
        // 2.5.1-alpha25：片库标题行的两组开关。LIST 走 Lucide list；MOON 直接用稿面
        // `.lv` 里那条月牙的 path（稿与 Lucide v0.4 以后的 moon 形状不同，以稿为准）。
        "LIST" to "M8 6h13 M8 12h13 M8 18h13 M3.4 6h.01 M3.4 12h.01 M3.4 18h.01",
        "MOON" to "M19.4 14.6A8 8 0 0 1 9.4 4.6a8.2 8.2 0 1 0 10 10z",
    )

    private val cache = HashMap<String, Path>(DATA.size)

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    /** 取缓存路径；解析失败返回 null（图标缺失时宁可不画，也不抛到渲染循环里）。 */
    private fun path(name: String): Path? = cache[name] ?: DATA[name]?.let { d ->
        runCatching { PathParser.createPathFromPathData(d) }
            .getOrNull()
            ?.also { cache[name] = it }
    }

    /**
     * 以 ([cx],[cy]) 为中心画一个边长 [size] 的图标。
     *
     * @param strokePx 期望的**画布像素**线宽；内部换算回 24 单位空间，
     *   所以传 2.4 就是「看起来 2.4px 粗」，与图标大小无关。
     *   默认取 2.4 而不是 Lucide 原生的 2：同样圆头圆角，SF Symbols 的笔画
     *   在光学上比 Lucide 重一档，并排时 2.0 显细、发灰（2026-12-05 实拍对比）。
     *   23px 的图标行里 2.4 才立得住；再粗到 2.8 就糊成一团。
     * @param filled 实心（播放/暂停这类填充型图标）
     */
    fun draw(
        canvas: Canvas,
        name: String,
        cx: Float,
        cy: Float,
        size: Float,
        color: Int,
        strokePx: Float = 2.4f,
        filled: Boolean = false
    ) {
        val p = path(name) ?: return
        val k = size / BOX
        paint.color = color
        // 填充型用 FILL_AND_STROKE 而不是 FILL：Lucide 的 skip-back 这类图标是
        // 「实心三角 + 一条零面积的竖线（M3 20V4）」，纯填充会把竖线吃掉；
        // 带上同色描边才能把两部分一起画出来，顺带把尖角磨圆一点。
        paint.style = if (filled) Paint.Style.FILL_AND_STROKE else Paint.Style.STROKE
        paint.strokeWidth =
            if (filled) strokePx * 0.55f * BOX / size else strokePx * BOX / size
        canvas.save()
        canvas.translate(cx - size / 2f, cy - size / 2f)
        canvas.scale(k, k)
        canvas.drawPath(p, paint)
        canvas.restore()
    }
}
