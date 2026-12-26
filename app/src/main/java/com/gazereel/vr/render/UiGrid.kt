package com.gazereel.vr.render

import android.graphics.RectF

/**
 * UI 规范 v1 的**布局令牌**。19:0x 立，见 `UI_GRID.md`。v2 增补**视带**令牌（见下）。
 *
 * 为什么要有这一层：在它之前，每个浮层各自写死自己的面板与格子坐标 ——
 * 格式页 824×466、设置页 724×488、换片库 984×484，卡片 336 / 190 / 684 三种，
 * 按钮 160 / 162 / 322 / 330 / 334 …。每一屏单看都说得过去，连起来看就是「拼起来的」：
 * 标题左缘一处 178 一处 44、说明一句居中一句右对齐、按钮一行三等分一行两等分。
 *
 * 现在所有浮层只允许用这里的格子：面板一个尺寸、内容区一条左右缘、四栏一条列距、
 * 组件只有三档高度。`tools/check_ui_grid.py` 会扫源码，浮层里再出现四个纯数字的
 * `RectF(...)` 或不在字号阶梯里的字号，直接失败。
 *
 * 画布 1024×576（纹理 ×2）。所有数值是**画布单位**，不是 dp。
 *
 * **v3：画布改成设计稿的 0.8 倍。** 稿面窗口是 1280×720（16:9），v2 的画布是 1024×512
 * （2:1），两者比例不同 —— 片库贴在 2:1 画布里的 824×488 面板上，宽高比 1.689，
 * 和稿的 1.778 差一截，于是「同一个 20px」在片库是一套、在设置页是另一套。
 * v3 把画布定为 `1280×0.8 = 1024`、`720×0.8 = 576`，**唯一的换算就是 [DS]=0.8**，
 * 面板 = 整个画布（[win]），物理尺寸跟着改成 2.4×1.35 m（16:9），一个稿面像素
 * 在 140% 缩放、2 m 处 ≈ 1.5°。按稿面数值画的屏（片库、设置）从此 1:1。
 */
object UiGrid {

    // ── 画布与安全区 ────────────────────────────────────────────────
    const val CANVAS_W = 1024f
    const val CANVAS_H = 576f

    // ── 设计稿坐标系（v3）────────────────────────────────────────────
    /** 稿面 1280×720 → 画布 1024×576 的**唯一**换算。 */
    const val DS = 0.8f
    /** 窗口 = 整张画布。稿 `.win{width:1280;height:720;border-radius:46}` × 0.8。 */
    const val WIN_W = 1024f
    const val WIN_H = 576f
    /** 窗口圆角：稿 46 × 0.8 = 36.8。 */
    const val WIN_R = 46f * DS

    // ── 舞台缩放（2.10.8 从 VrUiLayer 提到这里）──────────────────────
    //
    // 各处面板都按稿面 1280×720 设计单位画，再经 `stageApply` 缩到画布上。
    // 这个系数过去写在 VrUiLayer 里、值是 0.85，于是「设计单位 → 画布 px」的
    // 真实倍率只有 0.68；而就绪页、复位卡这些画布直绘层是 1.00，
    // 同一个字号令牌在两处差 47%。2.10.8 把系数抬到 0.96（族间差 30%），
    // 2.10.9 让直绘层也乘 [STAGE]，全站只剩一个落屏角。
    //
    // 提到 UiGrid 而不是留在 VrUiLayer：VrType 也要用它算「画布令牌」，
    // 而 VrType 不能反向依赖 VrUiLayer。
    /** 舞台缩放：1280×720 设计舞台 → 画布。上限 0.96，1.0 时四边正好贴死画布。 */
    const val STAGE_K = 0.96f
    /** 设计单位 → 画布 px 的唯一倍率。舞台族由 `stageApply` 施加，直绘族取字号时乘它。 */
    const val STAGE = DS * STAGE_K

    fun win(): RectF = RectF(0f, 0f, WIN_W, WIN_H)

    /** 稿面矩形（1280×720 空间）→ 画布矩形。 */
    fun ds(l: Float, t: Float, r: Float, b: Float): RectF =
        RectF(l * DS, t * DS, r * DS, b * DS)

    /** 稿面矩形（左上 + 宽高）→ 画布矩形。 */
    fun dsRect(l: Float, t: Float, w: Float, h: Float): RectF =
        ds(l, t, l + w, t + h)

    // ── 浮层 = 稿里的「面板」：980×640 @ (150,40)，圆角 30 ─────────────────
    // 稿 `.setp` / `.flt` / `.fmt` / `.subt` / `.styl` / `.cab` 同一组数值。
    const val SHEET_L = 150f
    const val SHEET_T = 40f
    const val SHEET_W = 980f
    const val SHEET_H = 640f
    const val SHEET_R = 30f
    /** 稿 `.seth{height:64}` / `.settabs{left:32;top:74}` / `.setgrid{left:32;top:130}`。 */
    const val SHEET_HEAD = 64f
    const val SHEET_PAD = 32f
    const val TABS_T = 74f
    const val TAB_W = 120f
    const val TAB_H = 32f
    const val TABS_H = 40f
    /**
     * 稿 `.setgrid{left:36;top:92;width:948;columns:repeat(2,466px);column-gap:16;row-gap:8;
     * grid-auto-rows:82px}` + `.srow{height:82;border-radius:18;padding:0 24}`。
     *
     * 2.5.2-alpha18：**整组换成当前稿值**。上一版沿用旧稿（450/68/130/72），
     * 行矮一档、起点低 38、列窄 16 —— 于是同一屏里「稿是 82 高、机上是 68 高」，
     * 节标题挤在行缝里、动作行比稿宽一倍。数值只认稿选择器，不沿用旧稿。
     */
    const val SROW_T = 92f
    const val SROW_W = 466f
    const val SROW_H = 82f
    /** 466 + column-gap 16。 */
    const val SROW_DX = 482f
    /** 82 + row-gap 8。 */
    const val SROW_DY = 90f
    /** 内容区左右边距：稿 `.setgrid{left:36}`，与页眉 `.seth{padding:0 32}` 不是同一个数。 */
    const val GRID_PAD = 36f

    /**
     * 2.5.2-alpha15：设置页的**一条栅格**（一节标题 + 一组行）。
     *
     * 用户判「排版很乱」的根子是**没有分区**：11 格平铺，开关、数值、下拉、动作混排，
     * 谁也读不出「哪几项是一回事」。所以页面先切 2–3 节，节标题 15px 次级色，
     * 节与节之间 20px 空白；节内行距 72（行高 64 + 缝 8），全页同一条节奏。
     */
    const val SC_HEAD = 15f
    /** 节标题行高：标题基线 = top + 13，下沿 = top + 18。 */
    const val SC_HEAD_H = 18f
    /** 节与节之间的空档（上一节末行下沿 → 下一节标题上沿）。 */
    const val SC_GAP = 20f
    /** 页眉只留导航条与「完成」，内容从 84 起（页签下沿 52 + 32）。 */
    const val SC_TOP = 84f

    /**
     * 在 [top]–[bottom] 之间均分 [n] 行的上沿，行高 [h]，行距按剩余空间算、上限 [maxGap]。
     *
     * 无上限时，3 行的页会被摊成 130 的间距 —— 一眼看去像「行与行没关系」，反而更乱。
     * 72（= 一行的标准行距 SROW_DY）是硬上限：页内行数与内容多少都走同一个节奏，
     * 少内容的那几页就**自然地**在下半张板留白，而不是被拉开成几座孤岛。
     */
    fun tops(n: Int, top: Float, bottom: Float, h: Float = SROW_H, maxGap: Float = SROW_DY): FloatArray {
        if (n <= 0) return floatArrayOf()
        val gap = if (n == 1) 0f
        else ((bottom - top - n * h) / (n - 1)).coerceIn(8f, maxGap)
        return FloatArray(n) { top + it * (h + gap) }
    }

    fun sheet(h: Float = SHEET_H): RectF =
        RectF(SHEET_L, SHEET_T, SHEET_L + SHEET_W, SHEET_T + h)

    /** 稿面设置行（**全稿坐标**）：第 [col] 列（0/1）、第 [row] 行、占 [span] 列。 */
    fun srow(col: Int, row: Int, span: Int = 1, top: Float = 0f, h: Float = SROW_H): RectF {
        val l = SHEET_L + GRID_PAD + col * SROW_DX
        val t = SHEET_T + SROW_T + top + row * SROW_DY
        val w = span * SROW_W + (span - 1) * 16f
        return RectF(l, t, l + w, t + h)
    }

    /**
     * 稿面设置行（**面板局部**）：原点在面板左上角。
     *
     * 绘制时画布已经被 translate(SHEET_L×DS, SHEET_T×DS) + scale(DS) 推到面板坐标系里，
     * 那时用的就是这一个 —— 数值与稿的 CSS 逐项相同（左 36 / 上 92 / 行 82 / 列 466），
     * 而 [srow] 是同一行的全稿坐标版，留给「和整窗比位置」的校验用。
     */
    fun srowLocal(col: Int, row: Int, span: Int = 1, top: Float = 0f, h: Float = SROW_H): RectF {
        val l = GRID_PAD + col * SROW_DX
        val t = SROW_T + top + row * SROW_DY
        val w = span * SROW_W + (span - 1) * 16f
        return RectF(l, t, l + w, t + h)
    }

    /** 稿 `.srow.act.wide{width:360;justify-self:center}`：整行居中、固定 360 宽。 */
    fun srowActWide(row: Int, h: Float = SROW_H): RectF {
        val w = 360f
        val l = (SHEET_W - w) / 2f
        val t = SROW_T + row * SROW_DY
        return RectF(l, t, l + w, t + h)
    }

    /** 任何内容都不越过这一圈。 */
    const val SAFE = 20f

    // ── 浮层面板：一个尺寸，永远居中 ────────────────────────────────
    const val PANEL_W = 824f
    const val PANEL_H = 488f
    const val PANEL_L = (CANVAS_W - PANEL_W) / 2f   // 100
    const val PANEL_T = (CANVAS_H - PANEL_H) / 2f   // 12
    const val PANEL_R = PANEL_L + PANEL_W           // 924
    const val PANEL_B = PANEL_T + PANEL_H           // 500

    // ── 内容区：左右各 20 内边距 ────────────────────────────────────
    const val PAD = 20f
    const val CONTENT_L = PANEL_L + PAD             // 120
    const val CONTENT_W = PANEL_W - PAD * 2f        // 784
    const val CONTENT_R = CONTENT_L + CONTENT_W     // 904

    // ── 四栏栅格 ────────────────────────────────────────────────────
    const val COL_W = 184f
    const val GUTTER = 16f
    const val COL_STEP = COL_W + GUTTER             // 200
    /** 列起点：120 / 320 / 520 / 720。 */
    fun colX(index: Int): Float = CONTENT_L + index * COL_STEP

    /** 占 [cols] 栏的宽度：184 / 384 / 584 / 784。 */
    fun spanW(cols: Int): Float = cols * COL_W + (cols - 1) * GUTTER

    // ── 垂直节奏 ────────────────────────────────────────────────────
    /** 单行卡片 / 按钮高度。 */
    const val H_ROW = 56f
    /** 格式格高度。 */
    const val H_FMT = 96f
    /** 大设置格 / 柜子卡高度。 */
    const val H_BIG = 110f
    /** 同一块里卡片之间的间距。 */
    const val ROW_GAP = 5f
    /** 分区块之间的间距。 */
    const val BLOCK_GAP = 20f

    /** 浮层标题基线。 */
    const val TITLE_Y = 50f
    /** 首行内容上沿。 */
    const val BODY_TOP = 64f
    /** 底部按钮行上沿；下沿 = 554，距窗口底 22（稿 `.pager{bottom:22}`）。 */
    const val BUTTON_Y = 498f
    const val BUTTON_B = BUTTON_Y + H_ROW           // 554
    /** 最后一行卡片的下沿上限（再往下就压按钮了）。 */
    const val BODY_BOTTOM_MAX = 489f

    // ── 视带（v2，见 `UI_GRID.md` 章节十一）──────────────────────────
    /**
     * 画布 → 仰角。窗口 2.4×1.35 m、`uiScale = 140%`（2.5.2-alpha3 起的默认）时
     * 1024×576 对应 **79.9°×50.6°**，所以 1px ≈ 0.078°（横）/ 0.0879°（纵）。
     * 注意：这里是**固定口径**，不跟用户改缩放联动 —— 视带是「行在面板内的相对位置」，
     * 换算成绝对仰角只用于「会不会低到需要抬头」这一个人体工学判断，取默认档即可。
     */
    fun degOf(y: Float): Float = 25.3f - y * 50.6f / CANVAS_H

    /** 带 2 上沿 = −6.00°：视线中心 ±6° 的下界，调节条从这里起。 */
    const val BAND2_TOP = 356f
    /** 带 3 上沿 ≈ −18.45°：页脚按钮行，只放「退出本层」。与 [BUTTON_Y] 同值。 */
    const val BAND3_TOP = 498f

    /** 调节条轨道高与命中高。命中 30px ≈ 2.0°，低于它凝视压不准。 */
    const val SLIDER_H = 8f
    const val SLIDER_HIT_H = 30f
    /** 条上下各留的死区：这一段里不许有别的命中盒。 */
    const val SLIDER_DEAD = 12f

    // ── 常用矩形 ────────────────────────────────────────────────────
    fun panel(): RectF = RectF(PANEL_L, PANEL_T, PANEL_R, PANEL_B)

    /** 从第 [col] 栏起、占 [cols] 栏、上沿 [top]、高 [h]。 */
    fun cell(col: Int, cols: Int, top: Float, h: Float): RectF {
        val l = colX(col)
        return RectF(l, top, l + spanW(cols), top + h)
    }

    /** 横向居中、占 [cols] 栏（条状提示、居中按钮行用）。 */
    fun centered(cols: Int, top: Float, h: Float): RectF {
        val w = spanW(cols)
        val l = (CANVAS_W - w) / 2f
        return RectF(l, top, l + w, top + h)
    }

    /**
     * 一行等距按钮：从第 [col] 栏起，每个按钮占 [cols] 栏中的 [unit] 栏。
     * 间距固定 [GUTTER]，所以 [count] × unit 栏必须正好铺满 [cols]。
     */
    fun row(col: Int, cols: Int, top: Float, h: Float, count: Int, unit: Int): List<RectF> {
        val need = count * spanW(unit) + GUTTER * (count - 1)
        require(need <= spanW(cols) + 0.5f) { "按钮行 ${count}×${unit} 栏放不进 ${cols} 栏" }
        val out = ArrayList<RectF>(count)
        var x = colX(col)
        repeat(count) {
            out += RectF(x, top, x + spanW(unit), top + h)
            x += spanW(unit) + GUTTER
        }
        return out
    }

    /** 浮层底部按钮行：宽度按栏分配，整体右对齐内容右缘。 */
    fun footer(vararg units: Int): List<RectF> {
        var total = GUTTER * (units.size - 1)
        for (u in units) total += spanW(u)
        var x = CONTENT_R - total
        val out = ArrayList<RectF>(units.size)
        for (u in units) {
            out += RectF(x, BUTTON_Y, x + spanW(u), BUTTON_B)
            x += spanW(u) + GUTTER
        }
        return out
    }
}
