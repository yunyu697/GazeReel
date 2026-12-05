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
    val Panel = 0xFF19191A.toInt()
    /** 卡片 / 按钮底。出现 102 次，是最常用的一层。 */
    val Card = 0xFF28292B.toInt()
    /** 次级面板（嵌套一层）。 */
    val SubPanel = 0xFF232327.toInt()
    /** 面包屑胶囊。 */
    val Crumb = 0xFF2C2D2F.toInt()
    /** 未选中的进度轨道。 */
    val Track = 0x36FFFFFF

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
    }

    // ── 文字 ────────────────────────────────────────────────────────
    val Ink = 0xFFFFFFFF.toInt()
    val Ink2 = 0xFFC9C9C9.toInt()
    val Ink3 = 0xFF8A8A8A.toInt()
    val Ink4 = 0xFF7D7D7D.toInt()
    /** 时间码专用。 */
    val Time = 0xFF777777.toInt()

    // ── 线 ──────────────────────────────────────────────────────────
    val Line = 0x12FFFFFF
    val Line2 = 0x1FFFFFFF

    // ── 语义色（只有两种，不做装饰）────────────────────────────────
    /** 「再稳一下」这类提示，不是报错。 */
    val Warn = 0xFFFFB74D.toInt()
    /** 失败 / 断开。 */
    val Danger = 0xFFF87171.toInt()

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
    const val GLASS_TOP = 0x14FFFFFF
    /** 底部内阴影（黑 26%）。 */
    const val GLASS_BOTTOM = 0x42000000
    /** 内容层顶部的可点暗示（白 5.5%）。 */
    const val CARD_LIFT = 0x0EFFFFFF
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
    const val PANEL_VEIL = 0xC0202025.toInt()

    /**
     * 亮场景（片库 / 设置）的面色：75% 的 #36363C。
     *
     * 为什么分场景：visionOS 的窗口即使在全黑环境里也是一块**中亮的板**，因为
     * 它的材质本身在发光；我们的面板在片库页没有任何视频垫底，25% 透光透到的是
     * 纯黑，等于一块近实心深灰板 —— 远看「不存在」，这正是「和 vision pro 差得远」
     * 的最大一项。播放页相反：底下有画面，板子必须退一档，否则抢画面。
     *
     * 三档同帧实测（`tools/tune_glass.sh veil C0xxxxxx`，片库页、无视频）：
     * `C0202025` 面板沉进黑底只剩轮廓；`C02C2C32` 成形但偏闷；**`C036363C` 板面
     * 独立成型、白字 13.0:1，最接近 visionOS**；再亮到 #444 就开始压过白字。
     */
    const val PANEL_VEIL_LIT = 0xC036363C.toInt()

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
    const val PILL_VEIL = 0xE8161A20.toInt()
    const val CARD_VEIL = 0xE8181113.toInt()

    /** 浮层实际用的底：真机热调覆盖不透明度，色相保持不变。 */
    fun floatVeil(base: Int): Int =
        GlassTune.floatAlpha?.let { (it shl 24) or (base and 0x00FFFFFF) } ?: base
    /** 设置卡片的哑光面，比面板再亮一档。 */
    const val CARD_FACE = 0xFF28282D.toInt()
    /** 上半圈反光（白 40%）。暗场玻璃靠这一圈才立得住。 */
    const val RIM_TOP = 0x66FFFFFF
    /** 下半圈背光（黑 30%）。 */
    const val RIM_BOTTOM = 0x4D000000
    /** 面板外投影。 */
    const val PANEL_SHADOW = 0xB3000000.toInt()
    /** 未高亮按钮的垂直渐变，上亮下暗。 */
    const val BTN_TOP = 0xFF303035.toInt()
    const val BTN_BOTTOM = 0xFF1B1B1F.toInt()
    const val BTN_RIM_TOP = 0x1CFFFFFF
    const val BTN_RIM_BOTTOM = 0x33000000

    // ── 圆角 ────────────────────────────────────────────────────────
    /**
     * visionOS 对照：标准窗口 1280×720pt 用 r=46pt（3.6% 宽 / 6.4% 高），
     * 我们的面板 824×488px 按宽折算约 29.6px。A 档先取 16 —— 面板内边距
     * 只有 20px（CONTENT_L 120 减面板左 100），圆角超过内边距会切到页脚按钮，
     * 待布局按 visionOS 重排后再逼近 29.6。
     */
    const val R_PANEL = 16f
    const val R_CARD = 12f
    const val R_BUTTON = 12f
    const val R_PILL = 99f

    // ── 动效（毫秒，来自 AnimationClip / 代码常量）──────────────────
    const val MS_HOVER = 100
    const val MS_PANEL = 200
    const val MS_OPEN = 300
    const val MS_SCENE = 500
}
