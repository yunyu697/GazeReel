package com.gazereel.vr.render

/**
 * V2.50 / 01 视觉换血：把配色与字号从「散落在 1864 行绘制代码里的字面量」收成一份 token。
 *
 * 所有色值的来源是 SourceVR（`xyz.skybox.player` 0.2.3.3）序列化资源里的 `Image.m_Color`
 * 与 `Text.m_Color` 直读，不是从截图上吸色。上一版从截图吸出来的强调色 `#E5C065`
 * 偏灰偏暗，真值是 `#FFD570`——同一张截图在不同显示器上吸三次会得到三个值，
 * 这也是为什么这一层必须是常量表、而不是每次重新估。
 *
 * 字号单位沿用 APK 的画布单位（1600×900 基准）。
 *
 * 换算依据（这一条决定了字号能不能照抄）：
 * - 我们的 UI 平面 2.4×1.2 米放在 2 米处 → 横向 2·atan(1.2/2) ≈ 61.9°，1024px / 61.9° ≈ 16.5 px/度；
 * - SourceVR 的界面铺满 Daydream 视野（约 96°），1600px / 96° ≈ 16.7 px/度。
 * 两边「每度多少像素」几乎相等，所以**同样的像素数在眼睛里是同样的大小**，
 * 字号可以 1:1 搬过来，不需要按画布宽度缩放。
 */
object VrTheme {

    // ── 底色 ────────────────────────────────────────────────────────
    /** 面板底。APK 里出现 26 次。 */
    var Panel = 0xFF19191A.toInt()
        private set
    /** 卡片 / 按钮底。出现 102 次，是最常用的一层。 */
    var Card = 0xFF28292B.toInt()
        private set
    /** 次级面板（嵌套一层）。 */
    var SubPanel = 0xFF232327.toInt()
        private set
    /** 面包屑胶囊。 */
    var Crumb = 0xFF2C2D2F.toInt()
        private set
    /** 未选中的进度轨道。 */
    var Track = 0x36FFFFFF
        private set

    // ── 强调 ────────────────────────────────────────────────────────
    /**
     * 唯一强调色。出现 23 次。
     *
     * 2.5.0-alpha2：不再是常量 —— 手机端三套主题的强调色由 [applyFor] 写进来。
     * 面板 / 卡片 / 文字仍是哑光中性面（见上），**只有强调色跟着主题走**；
     * 这是 v2 规范第十八节定的边界：VR 里换主题只换「一支笔」的颜色。
     */
    var Accent = 0xFFFFD570.toInt()
        private set
    /** 进度条填充，比强调色略深一档。 */
    var AccentFill = 0xFFFFC96B.toInt()
        private set
    /** 压在琥珀底上的字。 */
    var OnAccent = 0xFF333333.toInt()
        private set
    /** 缓冲段：同色 39% 不透明。凝影之前完全没有这个信息。 */
    var AccentCache = 0x63FFC96B
        private set

    /**
     * 2.5.0-alpha2：把手机端主题的强调色搬进 VR。
     *
     * 色值取自 `res/values/themes.xml` 的 `gr_accent`（青 #67E8F9 / 琥珀 #FFD570 /
     * 靛蓝 #8FA8FF），不是从截图上吸的 —— 三套主题的正文/次要/强调对比度都已实测
     * （17.01/7.15/12.74、16.90/7.99/13.48、17.19/7.77/8.30），都在 AA 之上。
     *
     * 只改强调色与「压在强调色上的字」，面板与文字令牌不动。
     */
    fun applyFor(themeId: String) {
        accentTheme = themeId
        when (themeId) {
            "vision" -> {
                // visionOS 26：控件层无彩色。进度、播放头、选中态全是白，
                // 强调色只用于「错误 / 警告」两个语义（Warn / Danger）。
                //
                // 三个值的取法：
                // · Accent 纯白 —— 播放头、图标、选中描边用它，与 #202025 面板底
                //   对比 15.8:1，比原来的琥珀（8.4:1）高一档；
                // · AccentFill 比纯白压 4% —— 进度条是成片的白，纯白在 VR 里会
                //   轻微过曝并晕开，F5F5F7 保住边缘；
                // · OnAccent 近黑 #1A1A1F —— 压在白底上的字，对比 17.4:1，
                //   这是 visionOS primary button（白底深字）的读法。
                Accent = 0xFFFFFFFF.toInt()
                AccentFill = 0xFFF5F5F7.toInt()
                OnAccent = 0xFF1A1A1F.toInt()
                AccentCache = 0x66FFFFFF
            }
            "cyan" -> {
                Accent = 0xFF67E8F9.toInt()
                AccentFill = 0xFF5FD8E8.toInt()
                // 青比琥珀亮，压在上面的字要用近黑，否则白字对比度只有 1.6:1。
                OnAccent = 0xFF10222A.toInt()
                AccentCache = 0x6367E8F9
            }
            "indigo" -> {
                Accent = 0xFF8FA8FF.toInt()
                AccentFill = 0xFF839BF0.toInt()
                OnAccent = 0xFF141824.toInt()
                AccentCache = 0x638FA8FF
            }
            else -> {
                Accent = 0xFFFFD570.toInt()
                AccentFill = 0xFFFFC96B.toInt()
                OnAccent = 0xFF333333.toInt()
                AccentCache = 0x63FFC96B
            }
        }
        applyPalette()
        if (mode == MODE_LIGHT) applyAccentLight(accentTheme)
    }

    // ── 明暗两档（2.5.1-alpha22）────────────────────────────────────────
    /**
     * 明暗是**第二条轴**，与强调色互不影响：配色管「哪支笔」，明暗管「写在哪种纸上」。
     *
     * 真相源在 `ThemeStore.ofLook()`；这里只把值落到一组 `var` 上。每帧由
     * `VrUiLayer.render` 按当前页再调用一次 —— **播放页永远压回暗色**：白玻璃压在
     * 电影画面上，暗场面里板子比幕还亮，眼睛会先落在板上，这与「看片」的目的相反。
     *
     * 亮色这一套不是凭手感填的色：面板 #FAFBFD、正文 #14161B，WCAG 实测 **16.75:1**；
     * 次要 #4B515B **7.4:1**；弱提示 #6F7681 **4.24:1**。
     *
     * 强调色在亮底上必须换一档，因为原色是给暗底调的：青 #67E8F9 在白板上只有
     * **1.34:1**、琥珀 #FFD570 **1.30:1**、靛蓝 #8FA8FF **2.11:1**，等于看不见。
     * 压深之后青 #0B6F86 **5.35:1**、琥珀 #B4700C **3.69:1**、靛蓝 #3E56C4 **5.83:1**、
     * 中性 #14161B **16.75:1**；白字压在填充上 #0E7C93 / #A6650A / #4C66D6 / #23262D 分别是
     * **4.86 / 4.68 / 5.03 / 15.14 : 1**，全部在 AA 之上。
     */
    const val MODE_DARK = "dark"
    const val MODE_LIGHT = "light"

    /** 当前生效的明暗。默认暗。 */
    var mode: String = MODE_DARK
        private set

    /** 当前强调色主题 —— 切明暗时要拿它把强调色重算一遍。 */
    private var accentTheme: String = "vision"

    /** 切明暗。幂等：同一档重复调用不做任何事以外的工作，可以每帧调。 */
    /** 2.5.1-alpha23：绘制代码里还有一批「只为暗底写死」的行内高光 / 外投影 / 开关色 ——
     *  亮色下它们在白底上等于没画（0x1AFFFFFF 顶光、0x33000000 外投影、0xFF3A3A40 关态轨道…）。
     *  用 onLight(暗值, 亮值) 就地选，不再为每个点堆一个新 token。 */
    fun onLight(dark: Long, light: Long): Int = (if (mode == MODE_LIGHT) light else dark).toInt()
    fun applyMode(id: String) {
        mode = if (id == MODE_LIGHT) MODE_LIGHT else MODE_DARK
        applyFor(accentTheme)
    }

    /**
     * 2.5.2-alpha24：**帧内局部改档**。
     *
     * 设置板在稿里是「深玻璃 + 白字」两档同一套（`.styl{--gf-panel:rgba(24,26,32,.93);
     * --gf-fg:rgba(255,255,255,.96)}`），它的卡片、轨道、分隔线也必须跟着是暗档那一套。
     * 之前只钉了文字色，卡片仍跟着亮档走 —— 结果深板上浮起一排纯白空卡，
     * 卡片上的字又按白墨画，实际等于没字（转储实测整页 13 张卡全空白）。
     *
     * 这里在绘制这一块期间真的把皮切到暗档，出去立刻切回，作用域内所有
     * `onLight(...)` / `Ink` / `CARD_VEIL` 一次性对齐，不用为一个板重抄一套 token。
     * 必须同步调用（绘制是单线程），且外层档位只读不缓存跨帧状态。
     */
    inline fun <T> scopedDark(block: () -> T): T {
        if (mode == MODE_DARK) return block()
        applyMode(MODE_DARK)
        try {
            return block()
        } finally {
            applyMode(MODE_LIGHT)
        }
    }

    /** 中性面 / 文字 / 玻璃在两种明暗下的全部取值。改这里就是改整张皮。 */
    private fun applyPalette() {
        if (mode == MODE_LIGHT) {
            Panel = 0xFFF3F4F8.toInt()
            Card = 0xFFFFFFFF.toInt()
            SubPanel = 0xFFE7EAF0.toInt()
            Crumb = 0xFFDFE4EC.toInt()
            Track = 0x33000000
            Ink = 0xFF14161B.toInt()
            Ink2 = 0xFF4B515B.toInt()
            Ink3 = 0xFF6C7380.toInt()
            Ink4 = 0xFF6F7681.toInt()
            Time = 0xFF6F7681.toInt()
            Line = 0x14000000
            Line2 = 0x24000000
            Warn = 0xFFB4700C.toInt()
            Danger = 0xFFD14343.toInt()
            GLASS_TOP = 0x1FFFFFFF
            GLASS_BOTTOM = 0x22000000
            // 亮底上「抬起」必须是极淡的黑影：白雾在白板上等于没画。
            CARD_LIFT = 0x0D000000
            PANEL_VEIL = 0xEAFAFBFD.toInt()
            PANEL_VEIL_LIT = 0xF2F5F6F9.toInt()
            PILL_VEIL = 0xEAF7F9FC.toInt()
            CARD_VEIL = 0xEAFBF8F7.toInt()
            CARD_FACE = 0xFFFFFFFF.toInt()
            RIM_TOP = 0x14FFFFFF
            RIM_BOTTOM = 0x1F000000
            PANEL_SHADOW = 0x40000000
            BTN_TOP = 0xFFFFFFFF.toInt()
            BTN_BOTTOM = 0xFFE6E9F0.toInt()
            BTN_RIM_TOP = 0x1AFFFFFF
            BTN_RIM_BOTTOM = 0x1A000000
        } else {
            Panel = 0xFF19191A.toInt()
            Card = 0xFF28292B.toInt()
            SubPanel = 0xFF232327.toInt()
            Crumb = 0xFF2C2D2F.toInt()
            Track = 0x36FFFFFF
            Ink = 0xFFFFFFFF.toInt()
            Ink2 = 0xFFC9C9C9.toInt()
            Ink3 = 0xFF8A8A8A.toInt()
            Ink4 = 0xFF7D7D7D.toInt()
            Time = 0xFF777777.toInt()
            Line = 0x12FFFFFF
            Line2 = 0x1FFFFFFF
            Warn = 0xFFFFB74D.toInt()
            Danger = 0xFFF87171.toInt()
            GLASS_TOP = 0x14FFFFFF
            GLASS_BOTTOM = 0x42000000
            CARD_LIFT = 0x0EFFFFFF
            PANEL_VEIL = 0xEE202025.toInt()
            // 2.5.2-alpha1：与下面那个同名默认值必须同源 —— 这里才是每帧真正生效的赋值，
            // 只改默认值不改这里，等于没改（本轮就是这么先白改了一次）。
            PANEL_VEIL_LIT = 0x991E2128.toInt()
            PILL_VEIL = 0xEE161A20.toInt()
            CARD_VEIL = 0xEE181113.toInt()
            CARD_FACE = 0xFF28282D.toInt()
            RIM_TOP = 0x66FFFFFF
            RIM_BOTTOM = 0x4D000000
            PANEL_SHADOW = 0x85000000.toInt()
            BTN_TOP = 0xFF303035.toInt()
            BTN_BOTTOM = 0xFF1B1B1F.toInt()
            BTN_RIM_TOP = 0x1CFFFFFF
            BTN_RIM_BOTTOM = 0x33000000
        }
    }

    /** 亮底专用强调色（原色是为暗底调的，压深一档才看得见）。 */
    private fun applyAccentLight(themeId: String) {
        when (themeId) {
            "vision" -> {
                Accent = 0xFF14161B.toInt()
                AccentFill = 0xFF23262D.toInt()
                OnAccent = 0xFFFFFFFF.toInt()
                AccentCache = 0x3314161B
            }
            "cyan" -> {
                Accent = 0xFF0B6F86.toInt()
                AccentFill = 0xFF0E7C93.toInt()
                OnAccent = 0xFFFFFFFF.toInt()
                AccentCache = 0x330B6F86
            }
            "amber" -> {
                Accent = 0xFFB4700C.toInt()
                AccentFill = 0xFFA6650A.toInt()
                OnAccent = 0xFFFFFFFF.toInt()
                AccentCache = 0x33B4700C
            }
            "indigo" -> {
                Accent = 0xFF3E56C4.toInt()
                AccentFill = 0xFF4C66D6.toInt()
                OnAccent = 0xFFFFFFFF.toInt()
                AccentCache = 0x333E56C4
            }
        }
    }

    // ── 文字 ────────────────────────────────────────────────────────
    var Ink = 0xFFFFFFFF.toInt()
        private set
    var Ink2 = 0xFFC9C9C9.toInt()
        private set
    var Ink3 = 0xFF8A8A8A.toInt()
        private set
    var Ink4 = 0xFF7D7D7D.toInt()
        private set
    /** 时间码专用。 */
    var Time = 0xFF777777.toInt()
        private set

    // ── 线 ──────────────────────────────────────────────────────────
    var Line = 0x12FFFFFF
        private set
    var Line2 = 0x1FFFFFFF
        private set

    // ── 语义色（只有两种，不做装饰）────────────────────────────────
    /** 「再稳一下」这类提示，不是报错。 */
    var Warn = 0xFFFFB74D.toInt()
        private set
    /** 失败 / 断开。 */
    var Danger = 0xFFF87171.toInt()
        private set

    // ── 字号阶梯（画布单位，1600 基准）──────────────────────────────
    /** 68：整屏唯一的大标题（如「换片库」）。 */
    const val HERO = 40f
    /** 40：区块标题。 */
    const val TITLE = 30f
    /** 30：列表主项 / 卡片名，出现最多的一档。 */
    const val ITEM = 26f
    /** 26：正文。 */
    const val BODY = 21f
    /**
     * 19：控件标签。取 visionOS 26 kit 的 tab label 实测值
     * （`Tab Bar` [3:70967] → `State=Idle` [121:91558]，fs=19 / Medium / ls=0）。
     * 夹在 BODY 21 与 META 17 之间，正好填上「控件上那行小字」缺的一档。
     */
    const val LABEL = 19f
    /** 21：次要说明。 */
    const val META = 17f
    /** 17：角标 / 时间码。 */
    const val TINY = 15f

    // ── 玻璃材质（visionOS 26 皮肤）──────────────────────────────────
    /**
     * 玻璃靠四件事成立，缺一件就变拟物：弱边缘光、面内的环境光衰减、
     * 底部内阴影（厚度）、外部投影（离地）。
     *
     * 上一版把面板做成不透明实底 + 顶部 16px 白雾 + 1.5px 全周描边，
     * 等于「黑板上刷一道白漆再描个框」，这是山寨味的来源。现在：
     * 一、面留 5% 让视频透上来；二、边缘上亮下暗沿 y 渐变；三、光峰值白 20%。
     *
     * 数值出处：`<kitsRoot>/hig/visionOS 26 (Community).fig` →
     * `Materials/Views`（窗口面 white .07 + gray .15）与组件状态图的边缘高光，
     * 按 8bit alpha 折算并压到 VR 内可读的低强度。
     */
    /** 顶部环境光起点（白 12%）。UI 在 VR 里被缩到约 1/4，1px 的细节全部消失，光必须成片。 */
    var GLASS_TOP = 0x14FFFFFF
        private set
    /** 底部内阴影（黑 26%）。 */
    var GLASS_BOTTOM = 0x42000000
        private set
    /** 内容层顶部的可点暗示（白 5.5%）。 */
    var CARD_LIFT = 0x0EFFFFFF
        private set
    /**
     * 面板面色：75% 的 #202025（25% 透光）。
     *
     * 三条都必须成立，缺一条就变山寨：**比环境亮**（VR 里背景是纯黑与暗视频，
     * 一块 #19191A 的黑玻璃在黑底上根本不存在）、**透出被模糊过的背景**（25% 是
     * [GlassBackdrop] 那张 48×24 缩略图放大后的结果，不是原始画面 —— 直接透原始
     * 画面时 alpha13% 就会出现格子线穿堂的脏条纹）、**面上有从顶到底的明暗**。
     *
     * 实测（高对比网格片，最严苛）：0xD4+step0.22 几乎不透、像实心片；0xB0+0.22
     * 背后网格散成色带但线还在；**0xC0+0.45 网格彻底消失、只剩大块明暗**，白字
     * 仍清晰，最接近 visionOS；0x76+0.22 面板边界消失、可读性崩。结论是模糊半径
     * 比透光率更决定「像不像」，透光率只用来配平观感。真机用
     * `tools/tune_glass.sh` 在 ±0x08 / ±0.06 内微调。
     */
    var PANEL_VEIL = 0xEE202025.toInt()
        private set

    /**
     * 亮场景（片库 / 设置）的面色：**设计稿 `.win` 的 `--winbg` 原值**
     * `rgba(30,33,40,.60)`，折成 8 位 alpha = `0xEE1E2128`（60% 不透明、40% 透光）。
     *
     * 2.5.2-alpha1：改回设计值。
     *
     * 之前用的是 0xC036363C（75% 不透明、25% 透光），理由是“片库背后是纯黑，
     * 25% 透光透到纯黑等于一块不存在的板”。这个前提在 alpha29 之后**已经不成立**了：
     * 片库背后现在是全景环境底，40% 透出来的是一张真的厅，不是黑。
     * 再叠上本轮修掉的“投影画进面板内部”（面板实测 93% 不透明），玻璃才彻底失效。
     *
     * 播放页仍用 [PANEL_VEIL] 那档深色：那边压着视频，透光主要靠 [GlassBackdrop]
     * 的模糊缩略图，和这里不是同一个前提。
     */
    var PANEL_VEIL_LIT = 0x991E2128.toInt()
        private set

    /**
     * 浮层底：提示胶囊（冷调 `PILL_VEIL`）与失败 / 拒绝卡（暖调 `CARD_VEIL`）。
     *
     * 浮层面积小、又压在视线正中，透到背景就等于「白字浮在视频上」—— 可读性先崩，
     * 玻璃感反而排在第二位。定稿 **13% 透光（0xE8）**，是面板 25% 的一半。
     * 早先这两处写的是 0xF5（4% 透光），背板一直在算模糊、肉眼看不出，等于白接。
     *
     * 真机用 `tools/tune_glass.sh float E8` 只调不透明度，色相不动（三处色调本来就
     * 不同，整体覆盖 ARGB 会把冷 / 暖一起抹平）。
     */
    var PILL_VEIL = 0xEE161A20.toInt()
        private set
    var CARD_VEIL = 0xEE181113.toInt()
        private set

    /** 浮层实际用的底：真机热调覆盖不透明度，色相保持不变。 */
    fun floatVeil(base: Int): Int =
        GlassTune.floatAlpha?.let { (it shl 24) or (base and 0x00FFFFFF) } ?: base

    /**
     * 2.9.6：界面透明度档（1.00 / 0.92 / 0.84 / 0.76）。`VrUiLayer.render` 每帧从设置写入。
     *
     * 只乘「面」—— 面板 veil、卡片底、浮层底、左栏底。**文字 / 图标 / 描边一律不乘**：
     * 字跟着一起透，76% 档在暗场景里白字就掉到 4.5:1 以下、戴镜读小字开始费劲 ——
     * 那不是「透明」，那是「看不清」。所以这个倍数只出现在 [dim] 的调用点上，
     * 而 [dim] 只被 drawMatte / 面板 / 底栏三类「面」调用。
     */
    var uiAlpha: Float = 1f

    /** 把一个面色的 alpha 按当前透明度档缩一档。无色（alpha=0）与满档原样返回。 */
    fun dim(color: Int): Int {
        if (uiAlpha >= 0.999f) return color
        val a = Math.round(((color ushr 24) and 0xFF) * uiAlpha).coerceIn(0, 0xFF)
        return (a shl 24) or (color and 0x00FFFFFF)
    }
    /** 设置卡片的哑光面，比面板再亮一档。 */
    var CARD_FACE = 0xFF28282D.toInt()
        private set
    /** 上半圈反光（白 40%）。暗场玻璃靠这一圈才立得住。 */
    var RIM_TOP = 0x66FFFFFF
        private set
    /** 下半圈背光（黑 30%）。 */
    var RIM_BOTTOM = 0x4D000000
        private set
    /**
     * 面板外投影。
     *
     * 2.5.2-alpha1：0xB3（70%）→ 0x85（52%）。设计稿 `--shadow` 最外一层就是
     * `0 50px 120px rgba(0,0,0,.52)`，另外两层（.30 / .24）是高光/接触影。
     * 之前取 70% 是为了让面板从纯黑底里“浮”出来；现在背后有全景，70% 的黑晕
     * 在全景上就是一圈明显的黑框。投影从此只画在窗口外侧（见 [VisionShape.drawGlass]）。
     */
    var PANEL_SHADOW = 0x85000000.toInt()
        private set
    /** 未高亮按钮的垂直渐变，上亮下暗。 */
    var BTN_TOP = 0xFF303035.toInt()
        private set
    var BTN_BOTTOM = 0xFF1B1B1F.toInt()
        private set
    var BTN_RIM_TOP = 0x1CFFFFFF
        private set
    var BTN_RIM_BOTTOM = 0x33000000
        private set

    // ── 圆角 ────────────────────────────────────────────────────────
    /**
     * visionOS 对照：标准窗口 1280×720pt 用 r=46pt（3.6% 宽 / 6.4% 高），
     * 我们的面板 824×488px 按宽折算约 29.6px。A 档先取 16 —— 面板内边距
     * 只有 20px（CONTENT_L 120 减面板左 100），圆角超过内边距会切到页脚按钮，
     * 待布局按 visionOS 重排后再逼近 29.6。
     */
    const val R_PANEL = 30f
    const val R_CARD = 18f
    const val R_BUTTON = 18f
    const val R_PILL = 100f

    // ── 动效（毫秒，来自 AnimationClip / 代码常量）──────────────────
    const val MS_HOVER = 100
    const val MS_PANEL = 200
    const val MS_OPEN = 300
    const val MS_SCENE = 500
}
