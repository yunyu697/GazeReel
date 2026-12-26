package com.gazereel.vr.render

import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Build
import android.os.SystemClock
import com.gazereel.vr.core.FieldOfView
import com.gazereel.vr.core.FisheyePreset
import com.gazereel.vr.core.GazeTarget
import com.gazereel.vr.core.Projection
import com.gazereel.vr.core.Refusal
import com.gazereel.vr.core.StereoLayout
import com.gazereel.vr.core.TriggerBinding
import com.gazereel.vr.core.VrAction
import com.gazereel.vr.core.VrFormat
import com.gazereel.vr.data.db.MediaItemEntity
import com.gazereel.vr.data.PosterRepository
import com.gazereel.vr.player.SpatialAudio
import com.gazereel.vr.player.SubtitleParser
import com.gazereel.vr.ui.AdjustFeedback
import com.gazereel.vr.ui.AlignCountdown
import com.gazereel.vr.ui.CABINETS_PER_PAGE
import com.gazereel.vr.ui.Cabinet
import com.gazereel.vr.ui.LibraryFilter
import com.gazereel.vr.ui.MediaStack
import com.gazereel.vr.ui.ThemeStore
import com.gazereel.vr.ui.PostureTracker
import com.gazereel.vr.ui.VrOverlay
import com.gazereel.vr.ui.VrScreen
import com.gazereel.vr.ui.VrSettings
import com.gazereel.vr.ui.VrUiState
import java.util.Locale
import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import com.gazereel.vr.data.RunLog
import com.gazereel.vr.data.db.mediaKeyOf

/**
 * **只给 debug 包用的取证通道。**
 *
 * 音量 / 亮度浮条只有在「控制台已显示 + 准星压在键上 150ms」才出现，而模拟器上
 * 准星钉不住（`GazeDetector` 的 `mustClear` 闸门、`keyevent 66` 又是「切换」不是
 * 「开」），于是这条链路以前只能靠运气拍。这里把两个变量单独暴露出来：
 *
 * - [forceKey]：`volume` / `brightness`。非空时浮条按 [forceFraction] 恒定显示，
 *   不再由准星决定（用于拍「档位渲染对不对」和「会不会闪」）；
 * - [adjX]：非空时，落档算术里的 x 用它取代真实凝视点（用于验「准星 x → 档位」
 *   这一段，正是「只能调到 100」出问题的地方）。
 *
 * 生产包里两个字段恒为 null，没有分支成本。
 */
object UiProbe {
    var forceKey: String? = null
    var forceFraction: Float? = null
    var adjX: Float? = null
    /**
     * 3.0.1：浮条与进度条交接的**逐帧采样**开关（`overlay` 里的 `peektrace:1`）。
     *
     * 这两条带子在同一个竖直区带里叠了 14px，「谁先出现、同时有多实」只在帧序列里
     * 看得出来。截屏抽帧拍不到（一帧一张，也没法对齐时间），而 `RunLog.append`
     * 是文件 IO，每帧一条会把渲染线程拖住 —— 所以这里是先攒内存、退场走完再一次落盘。
     */
    var traceTiming = false
}

/**
 * PRD 4.4 / 4.3：把世界锁定 UI 用 Canvas 画到一张纹理，再由 VrRenderer
 * 分别贴到左右眼的 2 米平面上。凝视进度环画在同一张纹理里，
 * 因此左右眼必然同时出现、位置一致，双眼融合不会冲突。
 *
 * 阶段二：片库海报位图、断点进度提示、字幕行与新增设置开关全部在这张纹理上合成。
 */
class VrUiLayer(
    private val posterLoader: (String) -> Bitmap? = { null },
    /**
     * 无封面时的**通用占位封面**（`drawable-nodpi/poster_placeholder.jpg`，1254×1881）。
     *
     * 由用户在「列表 + 海报墙双板稿」评审时定的：`① 墙缝 17/16 不改` `② 对于无海报的
     * 视频，生成一张通用的海报图占位`。之前 [drawIdentity] 走的是「日期 + 时间大字」
     * 或一枚淡播放三角 —— 同一排里三张卡两套长相，切个视图又换一套。
     *
     * 图本身是近黑的深灰蓝 + 斜向柔光 + 暗角，**刻意压得比内容暗**：占位卡是「这里还
     * 没有封面」，不该比有封面的卡更抢眼（上一版光柱雾那张就被否了：「整屏最抢眼，
     * 占位比内容还亮」）。留 null 时退回旧的文字/三角兜底。
     *
     * 3.0.2 核对稿 `visionos-lib-photo.html`（有海报的那一版）与
     * `visionos-lib-placeholder.html`（无海报、整排都是占位）：两份的行/格几何逐项同值
     * （`.row` 466×82 r12、`.rth` 100×56 r9、`.rtt` 20sp/26、`.rts`/`.rtd` 15sp/21、
     * `.cell` 225×168 r18、`.cov` 225×112），差别只在缩略图里画什么：
     * 前者 `drawPosterInto` 贴封面，后者落到这张占位图。两份稿本身不区分明暗，
     * 落地按 `VrTheme.onLight` 走两档。
     */
    private val placeholderPoster: Bitmap? = null,

    /**
     * 「画面格式」六格的缩略图，键 = `360 / 180 / 220 / 270 / 2d / fisheye`，值 200×84。
     *
     * **这些图不是代码画的，是从稿里导出来的**：`visionos-format-sample.html` 用 JS
     * 逐像素把同一块程序化全景按六种投影各贴一遍，`assets/format/preview_*.png` 就是那
     * 六张 canvas 的原始像素（1:1，200×84）。
     *
     * 为什么不照稿的算法在 Kotlin 里重算：第一版就是重算的，结果 2D 与鱼眼两格的边界
     * 对不上 —— 稿的 2D 幕是「球面上按 tan 比例裁出来的弧边」，鱼眼是「等距圆盘」，
     * 两边的采样归一一不一致肉眼立刻看得出。既然稿已经把这六张图算好了，就直接用它的
     * 结果，别在两套实现之间找 1.07 倍的偏差。
     */
    private val formatPreviews: Map<String, Bitmap> = emptyMap()
) {

    companion object {
        const val W = 1024
        /** v3：画布 = 设计稿 1280×720 的 0.8 倍，16:9（见 `UiGrid` 顶部注释）。 */
        const val H = 576

        /**
         * alpha3 / 15:0x：位图绘制倍率（逻辑坐标不变，只提分辨率）。
         *
         * 之前 1024×512 的 UI 纹理直接贴到 2 米外的平面上，而真机离屏靶是
         * 2656×1220 —— 那 1.8 米宽的平面在靶上占约 1430px，纹理只有 1024px，
         * **被拉伸 1.4 倍才铺满**，所以文字边缘一直是糊的。字号再调大也只是把
         * 糊的字放大，读起来仍然吃力。
         *
         * 现在画布实际按 2048×1024 分配，`render()` 里统一 `canvas.scale(2f)`，
         * 所有绘制坐标、GazeTarget.rect 仍然用 1024×512 这套逻辑单位，一行都不用改。
         * 代价是位图内存 2MB → 8MB，可接受（真机堆 512MB）。
         */
        const val TEX_SCALE = 2

        /**
         * 2.6.0：准星从 UI 位图里拆出来单独画。
         *
         * 位图是「内容签名变了才重传」的（省每帧 2MB），准星画在里面就被钉在
         * 10fps、每格约 0.7° 上，实机观感是「转头时准星一格一格跳」。
         * 现在给准星一张自己的小纹理（[CROSS_TEX] 见方），位置由每帧重建的
         * 小 quad 决定，60fps 跟手；位图那条省电策略一行不动。
         *
         * [CROSS_PX]：这张纹理覆盖多少个**画布单位**。准星环 r=11、描边 3，
         * 外径 25，取 32 留 3.5 的余量。quad 的物理边长由渲染器按
         * `CROSS_PX / W × 面板宽` 换算，所以视觉大小与原位图里**完全一致**。
         * [CROSS_SCALE]：每画布单位的纹理像素数（4 倍超采样，准星是全屏最细的
         * 一条曲线，2 倍在 2 米外仍能看出棱）。
         */
        const val CROSS_PX = 32
        const val CROSS_SCALE = 4
        const val CROSS_TEX = CROSS_PX * CROSS_SCALE

        // V2.50 / 01：配色全部改从 VrTheme 取（APK 序列化真值），
        // 这里保留旧名字，是为了让 1864 行绘制代码不用一次性改完——
        // 逐个函数重写时再把调用点换成 VrTheme.xxx，避免「改名 + 改布局」混在一次改动里。
        private val C_PANEL: Int get() = VrTheme.Panel
        private val C_PANEL_HI: Int get() = VrTheme.Card
        private val C_BORDER: Int get() = VrTheme.Line2
        /**
         * V2.50：强调色从品牌青蓝 `#67E8F9` 改为 SourceVR 的琥珀 `#FFD570`。
         *
         * 原来那个青蓝是「科技感」的默认答案，但它和视频画面抢注意力：
         * 用户自己的片子里大量是暖色（室内、日落、肤色），青蓝压在上面像一层滤镜。
         * 琥珀是画面里本来就有的颜色，只在「现在该点这个」时出现，反而更跳。
         */
        private val C_ACCENT: Int get() = VrTheme.Accent
        /** 高亮按钮副标题：白底上的二级文字，70% 的 OnAccent（约 7.5:1）。 */
        private val SUB_ON_ACCENT: Int get() = 0xB31A1A1F.toInt()
        private val C_TEXT: Int get() = VrTheme.Ink
        private val C_MUTED: Int get() = VrTheme.Ink2
        private val C_POSTER: Int get() = VrTheme.SubPanel
        private val C_DIM: Int get() = VrTheme.Ink4
        /** V2.38：倒计时最后一程还在动时的提示色。不用红色——那是报错，这里是「再稳一下」。 */
        private val C_WARN: Int get() = VrTheme.Warn
        /** 20:2x：片库「本机解不了」角标是失败态，用 Danger，不用 Warn。 */
        private val C_DANGER: Int get() = VrTheme.Danger

        // 片库格子：4 列 × 2 行，每格 232×165px。
        // V2.13：格子在画布里变高（原来 106px），配合片库专用的大平面，
        // 每格从约 10.0°×5.3° 变成约 14.0°×10.8°，标题从 17px 提到 26px。
        private const val CELL_W = 232f
        /**
         * V2.16：格子从 165px 收到 145px，把底栏（424–490）腾出来放
         * 「返回播放 / 返回全部叠」。145px 在 2.4×1.2 米的平面上约 9.4°，
         * 仍然远高于「单目标 ≥6°×4°」。两行顶部 114 / 266，正中 256 仍落在行间缝里，
         * 准星静止时压不到任何一格——这条性质不能因为改尺寸丢掉。
         */
        private const val CELL_H = 145f
        private val CELL_LEFT = floatArrayOf(24f, 272f, 520f, 768f)
        private val CELL_TOP = floatArrayOf(114f, 266f)

        /**
         * V2.50 / 01：片库三栏。
         *
         * **比例不是照抄 SourceVR 的。** 它的三栏是 14.8% / 40.6% / 14.8%，
         * 因为操作工具是 Daydream 手柄的激光指针——像素级指哪打哪，卡片可以很小。
         * 我们只有凝视：一个目标至少要占 6°×4°（这条是 V2.16 定的），
         * 按 1024px / 61.9° ≈ 16.5 px/度 折算，卡片宽不得小于约 99px。
         *
         * 照抄 40.6% 的中栏，4 列卡片只剩 5.4°，会掉到门槛以下。
         * 所以中栏加到 54.7%（560px），卡片 116×72 = 7.0°×4.7°，两样都过线。
         * 左栏同时从 7 行收到 6 行、行高从 44 提到 60（2.9° → 3.9°），
         * 「返回播放」从底栏挪到右栏做成一张大卡——那是戴镜后最常用的一个动作，
         * 值得占掉整块右栏，而不是和「退出」挤在同一列。
         */
    // ── 片库版式：**稿面原值直落**（`output/design-compare/GazeReel-界面.html`）──
    //
    // 稿 `.win{width:1280;height:720;border-radius:46}`。
    //
    // 2.5.2-alpha5（v3）：画布已经改成设计稿的 0.8 倍（1024×576，`UiGrid.DS`），
    // 片库这层**不再有自己的一套缩放**——下面每个坐标就是稿面上那个数，
    // 全局那一次 `canvas.scale(DS)` 落在 `render()` 之前，和别的屏共享同一个比例。
    // 原来这里是 824/1280=0.64375 加一个垂直居中量，那正是「同为 20px、片库却比
    // 设置页小 1.6 倍」的来源。
    private val LIB_S = UiGrid.DS
    /** 2.9.4：片库左栏导航的带区（页眉下沿 → 页脚分线），居中算式见 [drawLibraryRail]。 */
    private val LIB_RAIL_TOP = 92f
    private val LIB_RAIL_BOTTOM = 616f
    /** 片库面板占画布的比例：2.8.9 起 0.85（原为稿面的 2/3）。 */
    // 为什么不再是 2/3：那是**桌面稿**的版面比例（1920 舞台上放 1280 的窗口），
    // 搬进 VR 之后换算成角度才发现代价全落在字号上 —— 1280 设计宽只铺到 53°，
    // 1 设计 px ≈ 0.0417°，正文 20px = 0.83°，比手机端小一半，用户连着两轮都说小。
    // 抬到 0.85 之后面板 68°×43°，画布两侧那圈空黑用掉，整页文字与控件等比 ×1.28，
    // 而且**没有任何一处坐标需要重排**（这层是纯舞台缩放）。
    // 上限卡在 0.85 而不是 1.0：画布本身正好是面板的物理平面，1.0 时面板四边压在
    // 视口外（2.5.2-alpha24 踩过：sheet 从 (0,0) 起、右侧整列落在画布外）。
    // 2.10.8：0.85 → 0.96。字号四轮没被认可的真根因不是令牌数值，是**这一个系数**：
    // 舞台族（设置页 / 控制台 / 各浮层 / 片库）实际落在画布上的是 `DS × STAGE_K`，
    // 而就绪页、瞳距、朝向、复位卡这些「画布直绘」层直接按画布 px 画，系数是 1.00。
    // 于是同一个 `VrType.BODY` 在设置页是 0.68×28 = 19.0 画布 px（1.67°），
    // 在就绪页是 28 画布 px（2.46°）—— 差 47%，用户看到的就是「设置页字小、引导页字大」。
    // 抬到 0.96 后舞台族 0.768 → 21.5 画布 px（1.89°），与直绘族差 23%（原来 47%）；
    // 与片库完全同系数（片库也走 stageApply）。上限卡在 0.96 而不是 1.0：
    // 面板就是 1280×720 整张舞台（`SET_W/SET_H`），1.0 时 1280×0.8 = 1024 = 画布宽、
    // 四边正好贴死（2.5.2-alpha24 踩过：sheet 从 (0,0) 起、右侧整列落在画布外），
    // 0.96 留 20×12 的边距，纯舞台缩放、零坐标改动。
    private val STAGE_K = UiGrid.STAGE_K
    private val STAGE_X = (W - 1280f * UiGrid.DS * STAGE_K) / 2f
    private val STAGE_Y = (H - 720f * UiGrid.DS * STAGE_K) / 2f
    private val LIB_OY = 0f

    // 稿 `.grid{left:36;top:92;width:948;columns:repeat(4,225px);rows:168px;gap:14px 16px}`
    // 在 `.content{left:260}` 里 → 格左 296 / 537 / 778 / 1019。
    private val LIB_LEFT = floatArrayOf(296f, 537f, 778f, 1019f)
    private val LIB_TOP = floatArrayOf(92f, 274f, 456f)
    // 稿 `[data-view="list"] .grid{repeat(2,466px);rows 82;gap 8px 16px}` → 2 × 6 = 12。
    private val LIB_LIST_LEFT = floatArrayOf(296f, 778f)
    private val LIB_LIST_TOP = floatArrayOf(92f, 182f, 272f, 362f, 452f, 542f)

    // 2.5.2-alpha15：第三档「海报墙」——竖版 2:3 海报卡，5 列 × 2 行 = 10 格一页。
    //
    // 数值怎么来的（稿里没有这一档，全部按已有栅格派生，不是手感）：
    //   · 栏宽 948（`.grid` left:36 width:948）；5 张卡 + 4 条 17 间距 = 948
    //     → 卡宽 176（948 - 68 = 880 / 5），高 = 176 × 1.5 = 264（真海报 2:3）；
    //   · 5 张左缘：296 + 176n + 17n = 296 / 489 / 682 / 875 / 1068，右缘 1244
    //     正好落在 `.grid` 的 948 右边界上（与另两档同一栏宽）；
    //   · 纵向：带区 92 → 640（页脚 654 起），2×264 + 16 = 544，剩 4 → 上对齐，
    //     首行 92、次行 372（次行底 636，离页脚还有 18）。
    private val LIB_WALL_LEFT = floatArrayOf(296f, 489f, 682f, 875f, 1068f)
    private val LIB_WALL_TOP = floatArrayOf(92f, 372f)
    private const val LIB_WALL_W = 176f
    private const val LIB_WALL_H = 264f

    // 稿字阶（`body[data-type="cc"]`：--fs-title:25 / --fs-row:20 / --fs-sub:20 /
    // --fs-meta:15 / --lh-row:26）。`.sh b` 单独写死 26，`.pn` 实测 16，
    // 角标 11.5（`.dur` / `.badge`）、列表角标 10.5、`不支持` 11。
    //
    // 2.5.2-alpha5：**字阶回到稿面原值，取消 alpha3 的两档放大。**
    //
    // alpha3 放大是因为当时片库叠了 0.64375 的二次缩小：稿面 20px 行名只剩
    // 12.9 画布 px = 0.87°，而设置页正文 21px = 1.42°，同机两页差 1.6 倍。
    // v3 把画布本身改成 1280×720 的 0.8 倍之后，这个缩小不存在了：
    //   画布 px = 2.4 m × 140% / 1024 = 3.281 mm；稿面 20px = 16 画布 px
    //   = 52.5 mm，2 m 处 **1.50°**（alpha3 的 1.46° 是同量级，放大档没必要留）。
    // 副信息 15px = 1.13°、标题 25px = 1.88°，与设置页（稿面 20/18）同一把尺子。
    private val LIB_TYPE_BOOST_BODY = 1f
    private val LIB_TYPE_BOOST_HEAD = 1f

    private val LIB_FS_HEAD = 26f * LIB_TYPE_BOOST_HEAD
    private val LIB_FS_TITLE = 25f * LIB_TYPE_BOOST_HEAD
    private val LIB_FS_ROW = 20f * LIB_TYPE_BOOST_BODY
    private val LIB_FS_SUB = 16f * LIB_TYPE_BOOST_BODY
    private val LIB_FS_META = 15f * LIB_TYPE_BOOST_BODY
    private val LIB_FS_TAG = 11.5f * LIB_TYPE_BOOST_BODY
    private val LIB_FS_TAG_LIST = 10.5f * LIB_TYPE_BOOST_BODY
    private val LIB_FS_BAD = 11f * LIB_TYPE_BOOST_BODY

    // 2.8.9 起：片库的**导航、头行、分区标题、空态、翻页**不再用稿面 px，改成与设置页
    // 同一把尺子（[VrType]）。2.8.10 补全：上一版只把左栏与头行换了令牌，中栏分区标题、
    // 空态标题、翻页仍是稿面 25/20/16 —— 同一屏里两套尺子，于是「设置字太大、片库字太小」。
    // 卡片、海报、列表**内部**（[LIB_FS_ROW] 及以下）仍按稿面 px，用户明确说那几处没问题，
    // 且它们是固定尺寸卡里的排版，不与本组混用。
    // 2.10.8：这五个名字原来是 `val`，类初始化时把当时的 `VrType.BODY` 等**快照**走一次；
    // 而 VrType 从 2.9.6 起是每帧 `applyScale` 重算的 var —— 于是拨字号档时片库的导航、
    // 分区标题、页标题、空态、翻页全都不动（用户「字号档像没用」的一半原因在这里，
    // 另一半是舞台系数，见 [STAGE_K]）。改成 getter 后每次读都是当前令牌。
    private val LIB_FS_NAV get() = VrType.BODY
    private val LIB_FS_CHROME get() = VrType.SMALL
    private val LIB_FS_HEADLINE get() = VrType.HEAD
    private val LIB_FS_SECTION get() = VrType.TITLE
    private val LIB_FS_HINT get() = VrType.SMALL

    /** 设计坐标 → 画布坐标；只用于命中区注册，不动任何一个像素。 */
    private fun libHit(l: Float, t: Float, r: Float, b: Float): RectF =
        RectF(l * LIB_S, LIB_OY + t * LIB_S, r * LIB_S, LIB_OY + b * LIB_S)

    /**
     * 稿面行盒 → 基线。
     *
     * 浏览器里每个文字都有自己的行盒（`line-height`），文字在盒里按字体度量居中；
     * 直接给基线就等于自己猜了一版行距。这里按同一套规则反算：
     * baseline = 盒顶 + (盒高 − 字体高) / 2 − ascent。
     *
     * `CJK_NUDGE`：稿子排的是 SF Pro / PingFang，安卓上落到 Noto Sans CJK，同号字的
     * ascent/descent 比例更大，按上面的公式落笔会比稿子高 2–4px（20px 与 25px 都实测过：
     * 侧栏行 −2~−4、导航标题 −4、继续观看 −3）。差量与字号成正比，按 0.15×字号补回去，
     * 不做逐处魔法数。
     */
    private fun baselineIn(top: Float, height: Float, paint: Paint): Float {
        val fm = paint.fontMetrics
        return top + (height - (fm.descent - fm.ascent)) / 2f - fm.ascent + paint.textSize * CJK_NUDGE
    }

        /** 见 [baselineIn]：CJK 字体度量差，按字号比例下沉。 */
        const val CJK_NUDGE = 0.15f

        private const val COL_T = 12f
        private const val COL_B = 500f
        // 2.5.1-alpha25：一个窗口 = 侧栏 + 内容：侧栏 260、内容 1020，合计 1280。
        // 下面这几个值只给「非片库」的老版式用；片库走 LIB_* 的稿面坐标。
        private const val COL_L = 100f
        private const val COL_LW = 167f
        private const val COL_M = 267f
        private const val COL_MW = 657f
        private const val COL_R = 800f
        private const val COL_RW = 184f
        /** alpha43：左栏 4 行（上一页/下一页已移到底栏），行高 70、间距 36。 */
        private const val RAIL_H = 70f
        /**
         * alpha43：中栏从 4 列 × 3 行改成 **3 列 × 3 行**，一页 9 格
         * （`VrUiState.PAGE_SIZE` 同步改 9）。
         *
         * 真机反馈「一行排 4 个图标有点挤」：4 列时每格只有 116px、格间距 16px，
         * 卡片名挤成一行还容易和邻格看串。3 列后每格 157px（+35%），格间距 20.5px。
         *
         * **为什么不是 4 行**：`cell()` 把名字画在卡外 `rect.bottom + 22f`。
         * 4 行时最后一行 bottom = 422，名字落到 444 —— 正好压进底栏（432–480），
         * 和页码 / 分页按钮叠字（alpha43 首版快照实测）。3 行时行距 42px，
         * 名字（15px 高）落在行间空隙正中：上一行 176 底、名字 198、下一行 218 顶，
         * 最后一行 bottom 404、名字 426，离底栏 6px，谁都不压。
         */

        /** 20260712_143022 这类相机 / 手机命名。 */
        private val STAMP_COMPACT =
            Regex("(\\d{4})(\\d{2})(\\d{2})[_-](\\d{2})(\\d{2})(\\d{2})")

        /** 2026-07-12 14.30.22 / 2026-07-12 14:30 这类导出后改名。 */
        private val STAMP_LOOSE =
            Regex("(\\d{4})-(\\d{2})-(\\d{2})[ _T](\\d{2})[:.](\\d{2})(?:[:.](\\d{2}))?")

        /** 控制台相对舒适中心再低多少（约 13°，与旧版的 −0.46 米等值）。 */
        private const val CONSOLE_DROP_RAD = 0.2269f

        // 17:7x：唤出热区与徽标的对称轴。
        //
        // **基准轴 = 参考系水平线（pitch 0）**，球面 / 180° / 鱼眼的内容正前方
        // 就是这条线。影院（PLANE_2D）不直接用它：用户认定的「当前正前方」是
        // 正在看的银幕中心，比水平线高 atan(screenCenterY / SCREEN_DISTANCE)
        // ≈ 7.1°，且随幕宽档位变化。实际轴由 [wakeAxisDeg] 按投影现算。
        //
        // 2026-11-16 真机反馈：轴钉在 0° 时，用户低头约 90° 才碰到下区、
        // 抬头 78° 反而越过上区。原因正是这 7.1° 差——按用户口径，
        // 「低头/抬头 78°」必须从当前看的内容中心量起，不是从水平线量起。
        //
        // 上下由「轴线 ± 单侧张角」推导，不写两个独立的字面量：只要改 SPAN，
        // 两侧同步移动，对称不可能被漏改破坏。
        const val WAKE_AXIS_DEG = 0f

        // 20:1x 定过「调到 75-81 度」；2026-11-19 真机反馈带子够得到、
        // 但 ±78° 太难操作，改为中心 ±68°。仍按两条边说话：
        // 内缘（靠轴线）±65°、外缘 ±71°，中心与半高由这两条边推导。
        // 动机：38-44° 太靠中间、看片时容易误触发；外移到视野边缘后，只有刻意
        // 抬头/低头才进得去。误触发交给「位置」挡，不再靠把热区做小来挡。
        const val WAKE_INNER_DEG = 65f
        const val WAKE_OUTER_DEG = 71f
        const val WAKE_SPAN_DEG = (WAKE_INNER_DEG + WAKE_OUTER_DEG) / 2f
        /**
         * 上下带宽：内缘 ±65°、外缘 ±71° → 中心 ±68°、半高 **3°**、每条 **6° 高**。
         *
         * 19:1x 定的是 38°~44°（中心 ±41°）；20:1x 判「太靠中间，容易误触发」，
         * 整体外移到 75°~81°；2026-11-19 真机「够得到但难操作」，内收到 65°~71°，
         * 带宽仍是 6°、仍关于 0° 对称。带宽不跟着加宽：带子越厚，越容易在正常
         * 观影的抬头动作里踩进来。
         *
         * 半高由两条边推导（`(外缘 − 内缘) / 2`），和中心一样只有一个来源。
         */
        const val WAKE_HALF_DEG = (WAKE_OUTER_DEG - WAKE_INNER_DEG) / 2f

        /**
         * 横向半宽 **±12.6°（整条 25.2°）**。
         *
         * 20:1x 用户：「唤醒条横向太短了，非常难找到」。18:5x 曾从 ±6.6° 收到 ±3.2°
         * 是为了压误触发；现在带子外移到视野边缘（当前 ±68°），误触发由**位置**挡住，
         * 横向就可以放宽，让「刻意抬头找那条线」时更容易压中。
         *
         * 这个数不是随手取的：细线 quad 的横向张角必须严格等于命中区宽度，
         * 而 quad 又必须和纹理同宽高比。纹理 1024×64（宽高比 16）、quad 高 0.056 m，
         * 于是 quad 宽 = 0.056×16 = 0.896 m，2 米处张角 2·atan(0.896/4)=25.25°，
         * 半宽取 12.6°。`check_wake_zone.py` 会把这两条等式钉死。
         */
        const val WAKE_HALF_WIDTH_DEG = 12.6f

        // 视觉走独立纹理 + 独立 quad，不画进 1024×512 主画布：
        // 主画布在播放页只覆盖 ±16.7°，唤醒带远在画布之外，画不出来；
        // 而把主画布放大到能装下唤醒带，字幕与按钮的字号比例会一起塌掉。
        //
        // 18:5x：提示从「胶囊 + 文字 + 进度环」改成**一条细线**（用户要求）。
        // 纹理 1024×64，线厚 [WAKE_LINE_PX] px ≈ 0.35°（真机约 5px），其余全透明。
        const val WAKE_W = 1024
        const val WAKE_H = 64
        const val WAKE_LINE_PX = 14f

        /**
         * quad 尺寸（米，2 米处）：0.896×0.056 ≈ **25.2°×1.6°**，宽高比 16:1。
         *
         * 必须同时满足两件事：宽高比 == 纹理宽高比（1024/64 = 16，否则拉伸），
         * 横向张角 == 热区宽度（`2 × WAKE_HALF_WIDTH_DEG`，否则看着线外也触发）。
         */
        const val WAKE_QUAD_W = 0.896f
        const val WAKE_QUAD_H = 0.056f
    }

    /**
     * UI 平面的物理尺寸与俯角。
     *
     * V2.13：片库单独用一块更大的平面。原因不是「想大一点」，是分辨率账：
     * 1.8×0.9 米在 2 米外只占约 48.5°×25.4°，1024×512 的画布摊到这个角度上，
     * 17px 的标题落到屏幕里只剩不到 9 个像素——真机上就是「看不清、认不出是哪一部」。
     */
    /**
     * UI 平面的物理尺寸与朝向。
     *
     * V2.19c：朝向存的是**角度**（yaw / pitch），不是「米」。平面要整块转向候选方向，
     * 而转向必须发生在几何里（`ProjectionMesh.uiQuad`）——平移会让大角度下的卡片
     * 被压扁到 `cos θ`，抬头 60° 就只剩一半高。存角度还有一个好处：
     * `gazePoint` 直接用这两个角度，不需要 atan2 反解。
     */
    data class PanelSpec(
        val width: Float,
        val height: Float,
        val yaw: Float,
        val pitch: Float,
        /**
         * alpha35 / 02：头锁定层。true 时这块 UI 在**相机空间**渲染（恒在眼前正中、
         * 与头姿态零耦合），yaw/pitch 不参与。用于「戴稳了？」这类塞手机/调头带时
         * 必须始终可见、又绝不能跟着姿态抖的屏。
         */
        val headLocked: Boolean = false
    )

    /**
     * V2.19 / B5：俯角只有「控制台比正前方低 13°」这一条相对规则，**没有绝对俯角**。
     *
     * 上一版把 −0.46 米写死在控制台上、片库与浮层一律 0，看起来是对的，
     * 因为「正前方」被默认成了水平前方。躺下之后脸朝上，画面还挂在天花板前面，
     * 用户只能仰头——这就是「脖子累」最直接的来源。
     *
     * 修法**不是**把 UI 平面往上挪（那样 UI 单独飞走、视频留在原地，更怪），
     * 而是缓转整个参考系：确认「把正前方挪到这里」后，Provider 用 0.8 秒
     * 把世界转到用户此刻的视线方向，视频 / UI / 字幕 / 准星作为一个整体一起转。
     * 参考系换了之后，这里的相对规则自动成立，不需要任何额外补偿。
     *
     * V2.19c：姿态确认卡是唯一的例外——它的平面**转到候选姿态的视线正前方**。
     * 原来它跟控制台一样在世界锁定的中心，于是卡片永远出现在「正前方附近」，
     * 用户为了确认还得转头去找它，而「转头」本身就在改变他要确认的那个姿势。
     */
    fun panelSpec(state: VrUiState): PanelSpec {
        // alpha43：UI 整体缩放只改**平面的物理尺寸**，不动 1024×512 画布里的任何坐标。
        // 三个理由：① 1900 行绘制代码与全部 GazeTarget.rect 一律不用改；
        // ② gazePoint() 用同一份 spec.width/height 反算准星落点，命中判定自动同步；
        // ③ 放大的是「每像素占多少度」，文字与图标一起变清楚，间距也等比放大，不会变挤。
        // 上限 140% 由 VrSettings 的档位约束，避免片库平面被推出纸盒视场。
        val k = state.settings.uiScalePercent / 100f
        // alpha3 / 15:0x：**所有界面统一到 2.4×1.2**，不再让播放页/设置页用 1.8×0.9。
        //
        // 旧值 1.8×0.9 是「控制台只占画面下方一条」留下的。问题是同一张画布
        // 铺到更小的平面上，每度像素变大 —— 也就是说**同样的字号
        // 在控制台上比片库小 22%**。而控制台字号本来就比片库小（15 vs 25），
        // 两者相乘差到 2 倍以上，真机反馈就是「片库调大有用，控制台和设置还是看不清」。
        //
        // 2.5.2-alpha5（v3）：画布从 1024×512（2:1）换成 1024×576（16:9，稿面 1280×720
        // 的 0.8 倍），**宽不变、高从 1.2 m 变成 1.35 m**，这样画布像素在横竖两个方向
        // 都是 2.34 mm、比例 1.778 与稿 `.win` 一致。代价只有一个：窗口在竖向上多占
        // 12.5% 的视场（45.4° → 50.6°，140% 时），换来的是稿面数值能 1:1 落地。
        val w = 2.4f * k
        val h = 1.35f * k
        // alpha35 / 02：「戴稳了？」改成**头锁定层**，不再每帧跟着视线重建世界 quad。
        //
        // 旧做法是主线程每帧把当前视线写进 armPromptYaw/Pitch，GL 线程再据此重建
        // 世界坐标 quad；两线程姿态不同步，面板相对视线来回游——这就是「闪」。
        // 本屏不注册任何凝视目标，所以直接走相机空间：恒在眼前正中、与姿态零耦合。
        // 头锁定渲染在 VrRenderer 里用「去掉姿态旋转」的 MVP 实现（IPD 视差保留）。
        if (!state.gazeArmed) {
            return PanelSpec(w, h, 0f, 0f, headLocked = true)
        }
        // V2.38：重定倒计时期间，面板朝向 = 当前视线方向（每帧由 coordinator 写下）。
        // 整块面板因此贴在眼前跟着头走：卡片永远在「你正在看的地方」偏下一点点，
        // 用户不需要去找它，也就不会为了找它而把视线从想要的方向上挪开。
        state.alignCountdown?.let {
            return PanelSpec(w, h, it.yaw, it.pitch)
        }
        val candidate = state.postureCandidate
        if (candidate != null) {
            // 候选方向 = 用户此刻正在看的方向。卡片就摆在那儿，居中。
            return PanelSpec(w, h, state.postureYaw, candidate)
        }
        return when {
            state.screen == VrScreen.PLAYER && state.overlay == VrOverlay.NONE ->
                PanelSpec(w, h, 0f, -CONSOLE_DROP_RAD)
            state.screen == VrScreen.LIBRARY && state.overlay == VrOverlay.NONE ->
                // 与 w/h 等价，写成 w/h 是为了让「四个界面同一个尺寸」在代码里没有特例分支。
                PanelSpec(w, h, 0f, 0f)
            else -> PanelSpec(w, h, 0f, 0f)
        }
    }

    private val bitmap =
        Bitmap.createBitmap(W * TEX_SCALE, H * TEX_SCALE, Bitmap.Config.ARGB_8888)
    private val canvas = Canvas(bitmap)

    /**
     * 玻璃背板：当前视频画面的极小缩略图（[GlassBackdrop] 每 8 帧抓一次）。
     *
     * 只在 GL 线程写、GL 线程读（`render()` 就在那条线程上），不需要同步。
     * 为 null 时玻璃退化成「不透的实面」，面板本身仍然成立。
     */
    var backdrop: Bitmap? = null

    /**
     * 本帧真正画出来的面板形状（**画布坐标**，含圆角半径），供 GL 端做 backdrop blur 的遮罩。
     *
     * 为什么不在 GL 端另写一份面板几何：面板有三套写法（片库是 1280 设计空间 + 0.64375
     * 缩放、浮层是 `UiGrid.panel()`、播放控制台又是一套）。谁画谁负责记录，GL 只读结果，
     * 就不会出现「模糊范围」和「面板位置」各写一遍、改一处漏一处。
     */
    data class PanelShape(
        val left: Float, val top: Float, val right: Float, val bottom: Float, val radius: Float
    )

    var panelShape: PanelShape? = null
        private set

    private val maskTmp = android.graphics.RectF()

    private val targets = mutableListOf<GazeTarget>()

    /**
     * 面板局部稿面坐标 → 画布坐标的换算（v3）。
     *
     * 平时是恒等（1:1、偏移 0）；只有 [sheetFrame] 里改成 DS=0.8 + 面板原点偏移，
     * 那段里画的数字都是稿面像素（32 / 130 / 466 / 68），命中的矩形却必须回到
     * 画布 1024×576 才能和凝视落点比。
     */
    private var hitScale = 1f
    private var hitDx = 0f
    private var hitDy = 0f

    /** 取证用：id → 设计坐标矩形（见 [proofRects]）。每次切页随 targets 一起清。 */
    private val proofMap = HashMap<String, RectF>()

    /** 取证用：id → **画布坐标**矩形（与 `ui-dump.png` 同一坐标系，可以逐像素量）。 */
    private val proofCanvasMap = HashMap<String, RectF>()

    init {
        // dumpui 落盘时顺带写一份命中区 JSON（画布像素）。文字是否落在行中线上、
        // 行高内距是否按令牌排，都靠这份坐标对着 PNG 量 —— 目测只能凭感觉说「像偏了」。
        // 注意：坐标必须在 `addHit` 当时换算 —— 落盘发生在 stageRestore 之后，
        // 那时 `hitScale/hitDx` 已经还原成默认值，事后再换算会得到一份 1:1 的假坐标。
        UiDump.canvasRects = { proofCanvasMap }
    }

    /** 取证用：每个 id 上次打日志的时刻，避免每帧刷屏。 */
    private val proofAt = HashMap<String, Long>()

    /**
     * 页面局部坐标（设计单位）→ 凝视坐标（1024×576 画布）。
     *
     * 2.5.2-alpha27：**只有这一处允许做这套换算**。alpha26 把「舞台」收口进
     * [stageApply] 之后，命中矩形走 [addHit] 自动映射、值范围却还在用旧的
     * `x * UiGrid.DS`（少了 `STAGE_X + … * STAGE_K`）—— 同一个轨道于是出现两个范围：
     * 命中区在屏幕右侧一小段，值范围却在画布左侧更宽的一段。音量/亮度浮条的
     * 分数因此恒被 clamp 到 1（只能到 100），进度条的落点也整体偏左。
     * 现在 [addHit] 与值范围都只调这一个函数，两套坐标不可能再分家。
     */
    private fun canvasX(x: Float) = x * hitScale + hitDx

    /** 同上，纵向（进度轨 / 轨道命中只需 x，这个留给将来纵向取值）。 */
    private fun canvasY(y: Float) = y * hitScale + hitDy

    /**
     * 2.5.5-alpha6：**画布点 → 当前坐标系**，从 `canvas.getMatrix()` 反算。
     *
     * 为什么非要有这一条：alpha5 之前「滑块该画在哪」有四种写法 ——
     *   · 进度条 `gazeCursor.x / UiGrid.DS`（**漏了 STAGE_X 与 STAGE_K**）；
     *   · 瞳距胶囊同一句；
     *   · 浮条与设置行 `(x − hitDx) ÷ hitScale`（对，但手动抄了逆变换）。
     * 第一种在画布正中恰好对得上、越往两边偏得越多 —— `STAGE_X = (W - 1280·DS·K)/2`
     * 只有在中点才与 `x/DS` 相等。用户原话「只有在进度条中间是能对上的，离中间越远
     * 偏离得越厉害」就是这条公式。手抄逆变换那种是第二颗雷：任何新加一层
     * `translate/scale`（例如片库的 COL_L、浮条的 innerX）都会让手抄的 dx 过期。
     *
     * 现在只认这一处：任意嵌套变换下都把准星换回**当前正在绘制的局部坐标**，
     * 轨道范围与钮、填充、定位线全部用它的输出。位图坐标 = 画布坐标 × [TEX_SCALE]，
     * 所以先乘回去再乘逆矩阵。
     */
    private val inverseTmp = android.graphics.Matrix()
    private val localPt = FloatArray(2)

    private fun localXOf(p: PointF): Float {
        canvas.getMatrix(inverseTmp)
        if (!inverseTmp.invert(inverseTmp)) return p.x
        localPt[0] = p.x * TEX_SCALE
        localPt[1] = p.y * TEX_SCALE
        inverseTmp.mapPoints(localPt)
        return localPt[0]
    }

    /** 准星在**当前绘制坐标系**里的 x；没上膛/没画准星时 null。 */
    private fun gazeLocalX(): Float? = gazeCursor?.let { localXOf(it) }

    /**
     * 注册凝视目标：矩形先按当前坐标系换算回画布。
     *
     * [repeatable] 为 true 表示按住可连发（播放页的双翼快退快进用它）。
     */
    private fun addHit(
        id: String,
        name: String,
        rect: RectF,
        action: VrAction,
        repeatable: Boolean = false,
        lift: RectF? = null,
        liftRadius: Float = 0f,
        /**
         * 插到目标表**最前面**：命中按表序取第一个包含落点的，所以这就是「浮在上层」。
         *
         * 片库的排序/场景弹层是画在卡片**之后**的（后画 = 视觉在上），但命中表是
         * 先来先得 —— 压在弹层底下的那张集合卡仍然先匹配，弹层右半截于是成了
         * 「点了没反应 / 点出一张卡」。2026-12-23 取证实测：`libMenu:scene:*`
         * 与两张集合卡重叠 1830–3440du²，主诉求就是这里。
         */
        top: Boolean = false
    ) {
        proofMap[id] = RectF(rect)
        proofCanvasMap[id] = RectF(
            canvasX(rect.left), canvasY(rect.top), canvasX(rect.right), canvasY(rect.bottom)
        )
        val t = GazeTarget(
            id, name,
            RectF(canvasX(rect.left), canvasY(rect.top), canvasX(rect.right), canvasY(rect.bottom)),
            action, repeatable,
            lift?.let { RectF(canvasX(it.left), canvasY(it.top), canvasX(it.right), canvasY(it.bottom)) },
            liftRadius * hitScale
        )
        if (top) targets.add(0, t) else targets += t
    }

    /**
     * render() 在 GL 线程写、输入层在主线程读的一帧快照。
     *
     * alpha35：**目标列表与进度条轨道范围必须一起发布**。先写一版用两个
     * 独立的 volatile 标量存轨道，在 render() 开头清零、drawPlayer() 里才赋值；
     * 中间那几毫秒若主线程恰好确认一次 SeekAt，就会读到 0 并退回兜底 50% ——
     * 用户明明盯着 30% 却跳到一半。现在两者装进同一个不可变对象，一次 volatile
     * 写完成发布，读侧永远拿到「同一帧的目标 + 同一帧的轨道」。
     */
    private data class UiTargets(
        val list: List<GazeTarget>,
        val seekLeft: Float,
        val seekRight: Float,
        /** 2.5.0-alpha2：调节条（音量 / 亮度）本帧的轨道范围与键名。 */
        val adjLeft: Float = 0f,
        val adjRight: Float = 0f,
        val adjKey: String = ""
    )

    @Volatile
    private var snapshot = UiTargets(emptyList(), 0f, 0f)

    /** 本帧正在绘制的轨道范围；只在 GL 线程用，随 [snapshot] 一次性发布。 */
    private var pendingSeekLeft = 0f
    private var pendingSeekRight = 0f
    private var pendingAdjLeft = 0f
    private var pendingAdjRight = 0f
    private var pendingAdjKey = ""

    /** 本帧的真实凝视落点；drawPlayer() 用它画「将跳到这里」的轨道标记。 */
    private var gazeCursor: PointF? = null

    /**
     * 2.5.5-alpha6：取证用的准星落点覆盖（`gaze:x;y` 令牌）。
     * 只影响这一帧画在哪，不参与命中判定；正常运行恒为 null。
     */
    var debugCursor: PointF? = null

    /**
     * 2026-12-19：取证件 —— 把某一屏强制画到画布最上层（`hold:align|posture|buffer|tail`）。
     *
     * 为什么需要它：这几屏都挂在「传感器 / 播放事件」上，无头模拟器里既没有陀螺仪、
     * 也不会真的把一部片播完，`am start` 打不出来，于是没法对稿。这里直接调用同一段
     * draw 函数，入参用 `state.copy(...)` 钉住的样品值 —— **只走绘制、不改 state、
     * 不注册任何凝视目标**，正常启动恒为 null，用户路径一行都不变。
     */
    var debugHold: String? = null

    /**
     * 2.9.2：取证件 —— 只替换「切换片库」那层用的柜子列表（`cabdemo:<n>`）。
     *
     * 理由同上：模拟器片库恒空，空态只有一块提示板，双列列表的真实形态无从验证。
     * 正常启动恒为 null，绘制读的是 `state.cabinets`，真实数据路径一行都不变。
     */
    var debugCabinets: List<com.gazereel.vr.ui.Cabinet>? = null

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    /**
     * 2.6.0：准星自己的 128×128 位图与画布（与 [bitmap] / [canvas] 分开）。
     *
     * 不能借用主画布：主画布每帧 `eraseColor` + 全量重画，准星纹理只在亮暗档变了
     * 才重传一次，用它会被擦掉。
     */
    private val crossBitmap =
        Bitmap.createBitmap(CROSS_TEX, CROSS_TEX, Bitmap.Config.ARGB_8888)
    private val crossCanvas = Canvas(crossBitmap)
    /** 2.5.5-alpha5：准星定位线的专用画笔（1px 细线，不复用共享 stroke）。 */
    private val cursorLine = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val cursorTickHalo = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    /**
     * 稿 `.rail b` 的投影画笔（`0 2px 7px rgba(0,0,0,.34)`）。
     *
     * 亮档的设置卡是近白玻璃，白钮压在它上面**只靠这层投影才看得出是个把手**；
     * 少画这一层，整行就只剩一根灰轨 —— 2.5.2-alpha32 前「银幕张角」那行就是这么坏的。
     * 单开一支画笔，是因为 `setShadowLayer` 挂在共享的 [fill] 上会污染别处。
     */
    private val knobShadow = Paint(Paint.ANTI_ALIAS_FLAG)
    /** 2.5.2-alpha26：[surface] 的复用轮廓，避免每帧给每个面新建 Path。 */
    private val surfaceClip = Path()
    /** [stageApply] / [stageRestore] 的命中换算暂存（嵌套层级恒为 1）。 */
    private var stageS = 1f
    private var stageDx = 0f
    private var stageDy = 0f
    /** 播放控制台浮条的外投影专用：drawGlass 的模糊半径跟着圆角走，这里要自己定。 */
    private val barShadow = Paint(Paint.ANTI_ALIAS_FLAG)
    /** 稿 `.peek` 的投影：`0 16px 36px -14px rgba(0,0,0,.70)`，28 圆角给前者会糊成一团。 */
    private val pillShadow = Paint(Paint.ANTI_ALIAS_FLAG)
    /** 稿 `.ring`：控制台键外面那圈蓄力弧（inset −7 / 2.2 → 2.8 描边）。 */
    private val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xF0FFFFFF.toInt()
        strokeWidth = 2.2f
    }
    /** 调节浮层的进出场（稿 `.peek`：opacity .16s ease-out + translateY 4→0）。 */
    private var adjKeyLast: String? = null
    private var adjFeedbackRef: AdjustFeedback? = null
    private var loggedAdjKey: String? = null
    private var adjDrawSeq = 0
    private var adjSeenAt = 0L
    private var adjRevealAt = 0L
    /** 填充动画（稿 `.peek b`：width .22s ease-out）。 */
    private var fillAnimFrom = 0f
    private var fillAnimTo = 0f
    private var fillAnimCurrent = 0f
    private var fillAnimAt = 0L
    /** 本帧凝视进度，供滑块充能（稿 `.pk-knob` 的 `--p` → 6px 环）。 */
    private var gazeHoldProgress = 0f

    /* ── 稿 1288：浮条「悬停 150ms 浮出 / 离开 600ms 收起」 ───────────────── */
    /** 当前处在打开态的浮条键：`volume` / `brightness`；null = 没开。 */
    private var peekKey: String? = null
    /** 准星进入该键的时刻，用来判 150ms 的悬停阈值。 */
    private var peekSinceAt = 0L
    /** 准星离开后的收起时刻（600ms 后才真收）；0 = 还在悬停。 */
    private var peekHideAt = 0L
    /**
     * 2.5.2-alpha28：浮条的进场/退场改成**单一连续量**。
     *
     * 原来 alpha 由两个分支各算一份：进场取 `(now-since-150)/160`、退场取
     * `(hideAt-now)/600`。准星在按钮与浮条之间来回（按钮底边与 `adjTrack`
     * 命中区是相接的，边界上会来回跳）时，两个分支来回切换，alpha 会在
     * 衰减到一半时**直接跳回满值** —— 这就是用户报的「音量浮条闪烁」。
     * 现在只有一个 `peekA`，每帧按 dt 向目标（显示 1 / 收起 0）逼近，
     * 无论状态怎么跳，画面都不会跳。
     */
    private var peekA = 0f
    /**
     * 2.10.6：浮条的进出改成**定长缓动**，不再用指数逼近。
     *
     * 用户的原话是「亮度和音量浮条不要做成渐隐，或者要做就做好一点，现在看起来就像
     * 是透明度在闪」。闪不是渐隐本身的问题，是**三条尾巴叠在一起**：
     *   ① 指数逼近的收尾没有终点 —— 收起后 `peekA` 还要在 0 以上拖 400ms，
     *      这段时间浮条已经淡到看不清，屏幕上是「一会儿有一会儿没有」的浅影；
     *   ② `visible` 在「指到键 / 滑到轨道 / 飘到空白」之间抖动时，每帧都重新给一个
     *      中间值，指数曲线于是来回抖；
     *   ③ 侧键驻留那条路直接把 `peekA` 灌成 1，松手又掉回指数曲线，一硬一软。
     *
     * 现在只有三个量：起点 [peekFromA]、目标 [peekToA]、起点时刻 [peekMoveAt]。
     * 目标一变就以**当前值**为新起点跑一段固定时长（进场 90ms、退场 200ms），
     * 曲线是三段 ease-out —— 中途不跳、收尾有终点、快慢可预期。
     */
    private var peekFromA = 0f
    private var peekToA = 0f
    private var peekMoveAt = 0L
    /** 上一次算 alpha 的时刻（只剩探针日志用，动画不再依赖 dt）。 */
    private var peekAtPrev = 0L
    /** 退场动画期间还要照最后那个键画，所以单独留一份「要画哪条」。 */
    private var peekDrawKey: String? = null
    /**
     * 2.10.4：本帧浮条在不在场（含「落值浮条」那一段）。
     *
     * 由 [updatePeekHover] 在画面板**之前**写入，`drawConsole` 据此让进度条整条退场 ——
     * 浮条一出现，进度条就不画、也不注册 `seekBar` 命中。这是用户定下的正解：
     * 两者本来就会重叠，靠收命中下沿只是绕，直接从显示层分开既不叠也不抢。
     */
    private var peekShown = false

    /**
     * 3.0.1：进度条的让位 / 接手**也是定长缓动**，不再是一条 `if`。
     *
     * 用户最初报「音量/亮度浮条隐藏后进度条没有立刻出现」，2.10.5 把判据从
     * `peekA > 0` 换成「浮条该在」之后那条修好了；剩下的是反过来的一面 ——
     * 浮条退场要 200ms，而进度条是**硬跳**出来的。两条带子在竖直方向叠 14px
     * （进度条带 496..552，浮条 454..510），浮条还半实的时候整条进度轨连滑块一起
     * 拍上去，看到的是一小段时间里两条轨同时半透 —— 这就是「闪」的另一半。
     *
     * 现在三件事：
     *   ① 进度条有自己的 alpha [progressA]，进 80ms / 收 60ms，三段 ease-out，
     *      与浮条同一族曲线（不是 .16s 渐隐那套）；
     *   ② **浮条 alpha 降到 [PEEK_PROGRESS_GATE] 以下才开始进** —— 交叠窗口里
     *      浮条已经淡到几乎看不见，实测 `a × p` 峰值远低于 0.10；
     *   ③ **让位不做缓动，接手才缓动**：浮条哪怕只有一点点实，进度条这一帧就必须为 0。
     *      收的那 60ms 一试就出问题 —— 侧键驻留是瞬间满值的，实测第一帧就
     *      `a=1.000 p=1.000` 同时成立，两条轨全亮叠着，正好是要消灭的那种双实影。
     *      用户抱怨的是它「硬跳出来」（接手），不是它消失，所以只有接手走 80ms。
     *
     * 命中语义**不跟着 alpha 走**：`seekBar` 仍然只在 `!peekShown` 时注册。
     * 否则浮条在场的那一小段里会有一条「看得见一点、却已经收不到落点」的空档。
     */
    private var progressA = 1f
    private var progressFromA = 1f
    private var progressToA = 1f
    private var progressMoveAt = 0L
    /** 浮条淡到这个值以下，进度条才开始进（见 [progressA] 的 ②）。 */
    /** 浮条淡到 `PEEK_PROGRESS_GATE` 以下，进度条才开始进（见 [progressA]）。 */
    private val PEEK_PROGRESS_GATE = 0.15f
    private val PROGRESS_IN_MS = 80f
    /** 逐帧采样缓冲（只在 [UiProbe.traceTiming] 时填，退场走完一次落盘）。 */
    private val peekTrace = ArrayList<String>(512)

    /**
     * 2.10.6：**只负责把浮条带出来的键**（音量 / 亮度）。
     *
     * 这两个键不画蓄力弧（[posButton] 的 `peekOnly`），也不参加统一的 `.gz` 渐亮
     * （[draw] 里的 `gazeLift` 用这张表排除）。给它们充能是纯多余：浮条在准星压上去
     * 的那一帧就出来了，键上再转 900ms 的圈、再满格停一下，用户只会读成「卡住」。
     */
    private val PEEK_ONLY_IDS = setOf("pVol", "pLum")

    /**
     * 2026-12-09：凝视 = **目标自己被照亮**，不再是围绕准星的进度环。
     *
     * 这一层原来画的是 `r30` 的弧（`drawArc(-90°, 360*progress)`）——那是我们
     * 自己发明的东西，稿里从来没有。用户指名过：确认过的动效只有「蓄力 + 高亮」。
     * 稿的写法在 `GazeReel-界面.html`：`.gz` 是一个与元素同尺寸、同圆角的光层，
     * `opacity:calc(var(--p)/100)`，`--p = pow(t,1.8)*100`、`t` 满格 900ms；
     * 满格后 `.done` 停在峰值 **200ms**，再 `.fade` 用 **300ms**
     * `cubic-bezier(.4,0,.65,1)` 退掉。
     *
     * 输入层确认那一刻就把 progress 归零（`GazeDetector` 发完动作立刻复位），
     * 所以「满格那一顿 + 淡出」只能由绘制层自己记住上一个目标来做。
     */
    private var gazeDoneId: String? = null
    private var gazeDoneAt = 0L
    /**
     * 轨道控件的凝视三态（2026-12-21 用户定的口径）。
     *
     * 起因：滑块原来写成 `视线 x ?: 上次落点 ?: 当前值` —— 视线一进轨滑块就搬过去，
     * 中途中断又靠残留的 `lastSeekX` 定住，进度条于是「停在半路不回当前进度」。
     *
     * 现在的顺序：
     *   ① 悬停（p=0）：滑块**不动**，只在候选位置画一条竖线；
     *      （无极轨道 = 准星 x；分档轨道 = 准星会落到的那一档）
     *   ② 触发（p>0）：滑块立刻搬到竖线位置，环随 p 放大；
     *   ③ 完成：滑块停在落点（`.lit` 放大 420ms）；
     *   ④ 中断：滑块回原状态位置 —— 进度条的「原位」是当前播放进度，会自己往前走。
     *
     * 每个 id 各记一份，进度条 / 瞳距 / 设置页各轨道互不串味。
     */
    private val trackGazes = HashMap<String, TrackGazeLogic.State>()

    /**
     * 算轨道控件的「滑块 x / 竖线 x / 充能 p」三件套。
     *
     * 算术在 [TrackGazeLogic]（纯函数，JVM 单测直接断言四种状态）；这里只负责
     * 按命中 id 取各自那份记忆。口径见 [TrackGazeLogic] 的类注释。
     */
    private fun trackGaze(
        id: String, valueX: Float, hoverX: Float?, charge: Float, lit: Boolean
    ): Triple<Float, Float?, Float> =
        TrackGazeLogic.step(trackGazes.getOrPut(id) { TrackGazeLogic.State() },
            valueX, hoverX, charge, lit)

    /** 分档轨道吸附：把准星 x 落到最近一档（无极轨道 ticks ≤ 1，原样返回）。 */
    private fun snapTrackX(x: Float, l: Float, r: Float, ticks: Int): Float =
        TrackGazeLogic.snap(x, l, r, ticks)
    /** 上一帧的屏 + 浮层；用来在换屏那一刻清掉跨屏残留的「刚确认」状态。 */
    private var lastScreen: VrScreen? = null
    private var lastOverlay: VrOverlay? = null
    private var gazeFrameNow = 0L
    private var peekHoldLogAt = 0L

    /** 稿：满格停在峰值 200ms。 */
    private val GAZE_HOLD_MS = 200L

    /** 稿 `.gz.fade{transition:opacity .3s}`。 */
    private val GAZE_FADE_MS = 300L

    /** 稿 1288：浮条「悬停按钮 150ms 浮出（不走凝视确认）」。 */
    private val PEEK_HOVER_MS = 150L

    /** 稿 1288：浮条「离开 600ms 才收起」。 */
    private val PEEK_LEAVE_MS = 600L

    /**
     * 2.10.6：浮条淡入 / 淡出的固定时长。
     *
     * 进场 90ms：压住「准星一压上去就有反馈」的即时感，又不至于硬切；
     * 退场 200ms：够看清它退、也不拖尾巴（旧指数曲线的尾巴是 400ms 以上）。
     */
    private val PEEK_IN_MS = 90f
    private val PEEK_OUT_MS = 200f

    /** 蓄力光层专用笔：不复用 fill/stroke，免得污染后续绘制。 */
    private val liftFill = Paint(Paint.ANTI_ALIAS_FLAG)
    /**
     * 2.5.2-alpha21（I14）：所有「浮条」的上沿环统一成同一个值。
     *
     * 原来音量/亮度浮条用 24%（0x3D）、播放进度浮条用 22%（0x38），
     * 同屏并排时能看出两条环一亮一暗 —— 稿里只有一支笔，这里也就只该有一个值。
     */
    private val FLOAT_RIM_TOP = 0x2EFFFFFF

    private val liftGlow = Paint(Paint.ANTI_ALIAS_FLAG)

    /** 播放页控制台的三个锚点：进度轨上沿、音量键心、亮度键心（画布坐标）。 */
    private val PROG_T = 504f
    private val VOL_BTN_X = 344f
    private val LUM_BTN_X = 264f

    /**
     * 浮条锚点全部从稿推出来，别再手写魔法数：
     * `.posbtn` 44×44 圆心在控制条中线（[BAR_CY]=590）→ 键顶 568；
     * `.peek{bottom:calc(100% + 58px)}` → 浮条底 510；`.peek` 高 56 → 顶 454。
     */
    private val BAR_CY = 590f
    // 2.8.11：控制台键 44 → 52（r 22 → 26）、图标 22 → 26、命中 58 → 68。
    // 用户报「控制台的按钮太小」；浮条锚点 [PEEK_TOP] 由本半径推出，会自动上抬 4。
    private val POS_BTN_R = 26f
    private val PEEK_W = 280f
    private val PEEK_H = 56f
    private val PEEK_GAP = 58f
    private val PEEK_TOP = BAR_CY - POS_BTN_R - PEEK_GAP - PEEK_H  // 454

    /* ── 浮条内部几何（胶囊局部坐标 0..280 × 0..56）───────────────────────── */
    /** 轨道左沿（稿 `.pk-trk{left:16}`）。 */
    private val PEEK_TRACK_L = 16f
    /**
     * 轨道右沿：稿 `.pk-trk{width:208}` → 16+208 = **224**，这里收到 **192**。
     *
     * 2.10.4：稿的读数是两位（60 / 80），三位就撞。用户报的正是这个：
     * 「调到 100 时数值会和轨道重叠」。读数右对齐在 264（`.pk-val{right:16}`），
     * VrType.BODY 下「100」量到约 50 宽 → 左缘 ≈ 214；而轨道画到 224 —— 直接压上，
     * 100% 时滑块的右缘更是探到 234。
     *
     * 让位量按「三位数最宽 + 滑块半径 + 间隙」反解，不拍脑袋：
     * `264 − 50（三位数字宽）− 10（滑块半径）− 12（间隙）= 192`。
     * 这是**登记过的偏离**（稿 208 → 176），判据里写明了理由，不是随手缩。
     */
    private val PEEK_TRACK_R = 192f
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

    /**
     * 画矢量图标复用的路径（翻页 chevron 等）。
     *
     * 用 SVG 路径手画而不是字形：字形把图标当文字排，基线/字面框会把三角推到偏下，
     * 用户连续两轮点名「图标都不居中」就是它。路径按 viewBox 的几何居中摆，端点对称。
     */
    private val glyphPath = Path()
    /** 格式页六格缩略图专用：只开双线性过滤，颜色与 alpha 不参与。 */
    private val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = C_TEXT; textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT_BOLD
    }
    private val small = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = C_MUTED; textAlign = Paint.Align.CENTER
    }
    /** 行尾灰字（字幕轨道那行的手选文件名）：单独一支，不借 [small] 免得字号串味。 */
    private val hintTxt = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x8AFFFFFF.toInt(); textAlign = Paint.Align.RIGHT
    }
    /**
     * 2.5.1-alpha3：visionOS kit 的 tab 标签是 `SF Pro Medium`，不是 Regular。
     * 中文对应 `sans-serif-medium`（思源黑体 Medium）——Regular 的细笔画在
     * 暗场 + 1/4 缩放里会糊成一团，这也是「标签不好看」的直接原因之一。
     */
    private val medium = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = C_TEXT; textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
    /**
     * 稿里 600 档的字面（`.ipd h3` / `.ipdval b` / `.cbtn.on` 都写的是 600）。
     *
     * 12-11 实测：`label()` 走的是默认族（Roboto Regular 400），同一句「瞳距」的
     * 墨量只有稿的 1/3（连通块面积 819 vs 2388），一眼就能看出「比稿细一档」。
     * `Typeface.create(family, weight, italic)` 从 API 28 起可用，可变字体的 Roboto
     * 能真取到 600；更老的机器回落 `sans-serif-medium`(500)，仍比 Regular 近。
     * 这是把稿声明的档位取回来，不是换字体族。
     */
    private val typeSemi: Typeface by lazy {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            // android.jar 里只有 create(Typeface,int,boolean) 这一个三元重载（API 28 起
            // 第二参按「weight 1..1000」解释），没有 create(String,int,boolean) ——
            // 必须先把族取成 Typeface 再传 weight，否则 Kotlin 报实参类型不匹配。
            Typeface.create(Typeface.create("sans-serif", Typeface.NORMAL), 600, false)
        } else {
            Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
    }
    private val typeMedium: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    /** 片库里「日期 + 时刻」用的粗体；与 text 分开是为了互不污染字号。 */
    private val strong = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = C_TEXT; textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT_BOLD
    }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = C_ACCENT; style = Paint.Style.STROKE; strokeWidth = 8f
    }
    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    /** V2.19：真画面底部的身份条渐变，每次用时重设 shader。 */
    private val scrimPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    fun currentTargets(): List<GazeTarget> = snapshot.list

    /**
     * 取证用：本次绘制里每个目标**在页面设计坐标系**（1280×720 那一套，未经
     * 舞台缩放/位移）的矩形，与 [currentTargets] 一一对应。
     *
     * 为什么不直接量落盘图或反算画布矩阵：画布只有 1024×576、浮层还乘了
     * STAGE_K，肉眼在缩放图上量出来反复是误报（本轮已推翻 4 条）。设计坐标是
     * `addHit` 的入参，是代码里的真值，直接跟常量（`UIO_INSET`、`FLT_SEG_W`…）
     * 比才有意义。
     */
    fun proofRects(): Map<String, RectF> = proofMap

    /**
     * alpha35：把「按凝视点连续取值」这类动态动作，在 dispatch 前换成具体值。
     *
     * `GazeTarget.action` 是画界面时注册的静态值，那会儿准星还不知道会落在哪儿。
     * 旧版把进度条切成 5 段、每段给一个段中心的固定 fraction，于是用户明明盯着
     * 30% 的位置，跳转却落到 20% 或 40%——真机上就是「进度在凝视点左右飘」。
     *
     * 照 Android `SeekBar` / Material `Slider` 的契约：触点 x 线性映射到 value。
     * 这里的 x 取 [gazePoint]，与 [drawCursor] 用的是同一个落点，所以「看到的准星」
     * 和「跳到的位置」是同一个数。凝视通道与触发键通道都必须走这里。
     */
    fun resolveAction(action: VrAction, rotation: FloatArray, state: VrUiState): VrAction =
        resolveAction(action, gazePoint(rotation, state))

    /**
     * 2.5.2-alpha33：**只吃「已经算好的那一个落点」**，不再自己重算。
     *
     * 这是「看得见、点不对」的结构性根因：命中用的是输入层那个 PointF，
     * 落值却又按头姿重算一遍 x，两个数只要差一点，玩家看到的位置就不是
     * 落到的位置。现在输入层把命中的同一个 PointF 交下来，命中与落值必然一致。
     */
    fun resolveAction(action: VrAction, point: PointF): VrAction {
        // 2.5.2-alpha33：**滑块只剩这一条换算路**。
        //
        // 进度条（SeekAt / TrackAt("seek")）、音量 / 亮度浮条、设置页每一行轨道、
        // 瞳距胶囊，全部按同一契约：准星压在轨道上的 x，线性映射成 0..1，就是落点。
        // 有分段的（音量 10 档、张角 4 档…）由协调器按档位表吸附；没有分段的
        // （进度、瞳距）直接连续落值。差别只在「要不要吸档」，不在「能不能操作」。
        if (action is VrAction.TrackAt) {
            if (action.right <= action.left) return VrAction.SetAdjust("", 0f)
            val x = UiProbe.adjX ?: point.x
            val f = ((x - action.left) / (action.right - action.left)).coerceIn(0f, 1f)
            RunLog.append(
                "dbg",
                "轨道换算 ${action.key} l=${"%.1f".format(action.left)} r=${"%.1f".format(action.right)} " +
                    "x=${"%.1f".format(x)} f=${"%.3f".format(f)} probe=${UiProbe.adjX}"
            )
            return if (action.key == "seek") VrAction.SeekTo(f) else VrAction.SetAdjust(action.key, f)
        }
        if (action === VrAction.AdjustAt) {
            // 瞳距胶囊仍走这组快照（它只有一条轨，且是独占层，没有第二条会覆盖它）。
            val snap = snapshot
            if (snap.adjKey.isEmpty() || snap.adjRight <= snap.adjLeft) return VrAction.SetAdjust("", 0f)
            val x = UiProbe.adjX ?: point.x
            val f = ((x - snap.adjLeft) / (snap.adjRight - snap.adjLeft)).coerceIn(0f, 1f)
            // 2026-12-12：**不再有「预览」第二段**。稿 1288 的 1.2s 停留与凝视本身的
            // 确认时长（gaze_ms_v2 900ms）叠在一起，等于要求用户在一条会移动的浮条上
            // 停两次；而浮条 600ms 就收，第二段永远落不下来 —— 这正是「只能显示、
            // 无法操作」。停一次（凝视确认）就落档，与进度条完全一致。
            return VrAction.SetAdjust(snap.adjKey, f)
        }
        if (action !== VrAction.SeekAt) return action
        // 一次拿到同一帧的轨道范围；不能用两个独立字段，见 UiTargets 的注释。
        val snap = snapshot
        val left = snap.seekLeft
        val right = snap.seekRight
        // 控制台已经收起 / 目标还没注册时，不猜一个位置：宁可不动，也不要乱跳。
        if (right <= left) return VrAction.SeekTo(0.5f)
        val x = point.x
        return VrAction.SeekTo(((x - left) / (right - left)).coerceIn(0f, 1f))
    }

    /** 准星射线与 UI 平面的交点命中哪个目标；凝视与触发键共用此判定。 */
    fun targetAt(rotation: FloatArray, state: VrUiState): GazeTarget? =
        targetAt(gazePoint(rotation, state))

    /**
     * 2.5.2-alpha33：**按「已算好的那一个落点」命中**。
     *
     * 输入层的落点可以来自真实头姿，也可以来自调试钉点（`GazeDetector.debugPoint`）。
     * 命中与落值必须是**同一个 PointF**，否则「准星看到压在轨道上」而
     * 「换算时又按头姿重新算了一个 x」—— 玩家看到的是前者，落下的是后者。
     */
    fun targetAt(point: PointF): GazeTarget? =
        currentTargets().firstOrNull { it.rect.contains(point.x, point.y) }

    /** 播放控制台置于视野下方约 13°，其余界面居中（PRD 3.5）。 */
    fun panelPitch(state: VrUiState): Float = panelSpec(state).pitch

    /**
     * 当前投影下用户认定的「正前方」仰角（度，抬头为正）。
     *
     * 口径 2026-11-16：「低头 / 抬头」必须从**当前正在看的内容中心**
     * 量起，不是从参考系水平线量起（当时的带子中心是 ±78°；2026-11-19
     * 内收到 ±68°，口径不变）。
     * - `PLANE_2D`：银幕中心，仰角 = atan(screenCenterY / SCREEN_DISTANCE)，
     *   张角档会改 centerY（70° 时 1.071 m，暗场时 0），所以必须按
     *   [VrSettings.screenSpanDeg] 与 [VrSettings.screenCurved] 现算。
     * - 球面 / 180° / 鱼眼：内容以视线为中心，仍是基准 0°。
     *
     * 命中区与细线 quad 必须同时用这个函数的结果，否则「看到的线」和
     *「压中的区」会差一个银幕仰角——正是真机上的那个偏差。
     */
    fun wakeAxisDeg(state: VrUiState): Float =
        if (state.format.projection == Projection.PLANE_2D) {
            Math.toDegrees(
                atan2(
                    ProjectionMesh.screenCenterY(
                        state.settings.screenSpanDeg, state.settings.screenCurved
                    ).toDouble(),
                    ProjectionMesh.SCREEN_DISTANCE.toDouble()
                )
            ).toFloat()
        } else WAKE_AXIS_DEG

    /** 上区中心：当前内容正前方 + [WAKE_SPAN_DEG]。 */
    fun wakeUpDeg(state: VrUiState): Float = wakeAxisDeg(state) + WAKE_SPAN_DEG

    /** 下区中心：当前内容正前方 − [WAKE_SPAN_DEG]。 */
    fun wakeDownDeg(state: VrUiState): Float = wakeAxisDeg(state) - WAKE_SPAN_DEG

    /**
     * 头部姿态 → 准星在 UI 画布上的落点。面板尺寸与朝向都会影响映射。
     *
     * V2.19c：面板不再恒在正前方（姿态确认卡会整块转到候选方向），
     * 所以落点必须减掉面板自己的朝向，否则卡片上的按钮永远点不中。
     */
    fun gazePoint(rotation: FloatArray, state: VrUiState): PointF {
        val spec = panelSpec(state)
        // alpha35 / 02：头锁定层的落点恒为画布正中——画布跟着头走，用户永远在看中心。
        if (spec.headLocked) return PointF(W / 2f, H / 2f)
        val fx = -rotation[8]
        val fy = -rotation[9]
        val fz = -rotation[10]
        val yaw = atan2(fx.toDouble(), -fz.toDouble())
        val pitch = asin(fy.coerceIn(-1f, 1f).toDouble())
        val halfWidth = atan2((spec.width / 2f).toDouble(), 2.0)
        val halfHeight = atan2((spec.height / 2f).toDouble(), 2.0)
        val x = W / 2.0 + (yaw - spec.yaw) / halfWidth * (W / 2.0)
        val y = H / 2.0 - (pitch - spec.pitch) / halfHeight * (H / 2.0)
        return PointF(x.toFloat(), y.toFloat())
    }

    /** V2.43：当前凝视目标，供片库的「悬停放大」用（只影响绘制，不改命中区）。 */
    private var activeGazeTargetId: String? = null

    /** 2.5.0-alpha2：本帧的状态快照，只给字幕样式这类「只拿到文本」的绘制用。 */
    private var currentState: VrUiState? = null

    private fun state(): VrUiState = currentState ?: VrUiState()

    fun render(
        state: VrUiState,
        gazeTargetId: String?,
        gazeProgress: Float,
        cursor: PointF? = null
    ): Bitmap {
        bitmap.eraseColor(Color.TRANSPARENT)
        // 本帧没有面板就不能再拿上一帧的矩形去模糊（否则「浮层收起」后会糊一块空气）。
        panelShape = null
        // alpha3 / 15:0x：逻辑坐标仍是 1024×512，位图是 2 倍。每帧重置再缩放，
        // 不依赖上一帧残留的矩阵（Canvas 的 matrix 跨帧保留，漏重置就会越缩越小）。
        canvas.setMatrix(null)
        canvas.scale(TEX_SCALE.toFloat(), TEX_SCALE.toFloat())
        // 背板取样要用逻辑尺寸（1024×512）而不是画布位图宽高（2048×1024），否则
        // 面板位置换算出来的比例会差一倍，玻璃后面又是一片错位。
        VisionShape.canvasW = W.toFloat()
        VisionShape.canvasH = H.toFloat()
        // UI 平面恒在 2 m（ProjectionMesh.uiQuad 的 `2f * f`），物理宽高来自 panelSpec。
        // 每像素张角 = 2·atan(半宽 / 2m) / 画布像素。这个数变了（切 uiScale 档位）玻璃
        // 后面的取景范围就得跟着变，所以每帧重算，不能写成常量。
        val spec = panelSpec(state)
        VisionShape.degPerPxU =
            (Math.toDegrees(2.0 * atan((spec.width * 0.5f / 2f).toDouble())).toFloat() / W)
        VisionShape.degPerPxV =
            (Math.toDegrees(2.0 * atan((spec.height * 0.5f / 2f).toDouble())).toFloat() / H)
        // VR180 片源 = 180° 半球；360 或 220/270 档取它自己的张角，鱼眼取 180 兜底。
        VisionShape.videoFovDeg = state.format.fov.degrees?.toFloat() ?: 180f
        targets.clear()
        proofMap.clear()
        proofCanvasMap.clear()
        activeGazeTargetId = gazeTargetId
        gazeHoldProgress = gazeProgress
        // 2026-12-09：确认后的「满格一顿 → 淡出」改由输入层的显式事件驱动
        // （`GazeDetector.confirmSeq` → [noteGazeConfirm]）。原来想靠「上一帧
        // progress 到 1、这一帧归零」推：progress 一到 1 当帧就被归零，绘制层
        // 很可能一帧都没见过 1；而「视线移开」输出也是 (null,0)，猜会误判。
        gazeFrameNow = SystemClock.elapsedRealtime()
        if (gazeProgress > 0.001f) gazeDoneId = null
        // 2026-12-09：换屏 / 换浮层那一刻，上一屏「刚确认」的那个 id 不许再往下传 ——
        // 各屏的 id 本来就有重名（`退出`、`row`、`railItem`…），拿它去本屏 find
        // 会命中另一块元素，光斑就落在与当前画面无关的地方（「空白处显示动效」）。
        if (lastScreen != state.screen || lastOverlay != state.overlay) {
            gazeDoneId = null
            trackGazes.clear()
            lastScreen = state.screen
            lastOverlay = state.overlay
        }
        if (gazeDoneId != null && gazeFrameNow - gazeDoneAt > GAZE_HOLD_MS + GAZE_FADE_MS) {
            gazeDoneId = null
        }
        // 2.5.0-alpha2：字幕样式要在 `drawSubtitle` 里读当前设置，而那里只拿到一行文本，
        // 所以每帧把状态挂一下（录制在渲染循环内，跨帧不保留别的语义）。
        currentState = state
        // 2.5.1-alpha22：每帧把「用户选的明暗」落到 token 上。播放页（且没有浮层）
        // 一律压回暗色 —— 白玻璃压在电影画面上会把对比吃掉，暗场面里板子比幕还亮，
        // 眼睛会先落在板上，这与「看片」的目的相反。浮层盖在播放页之上时不压：
        // 那时画面已被浮层挡住，保留用户刚选过的明暗更一致。
        VrTheme.applyMode(
            if (state.screen == VrScreen.PLAYER && state.overlay == VrOverlay.NONE)
                VrTheme.MODE_DARK else state.look
        )

        // 2.9.6：字号档与界面透明度档每帧落一次。两条都**从基准值重算**，不在上一帧的
        // 结果上再乘一次 —— 档位来回拨不会漂；`VrTheme.uiAlpha` 是满档时 dim() 直接短路。
        VrType.applyScale(state.settings.uiFontPercent)
        VrTheme.uiAlpha = state.settings.uiOpacityPercent / 100f
        // alpha35：轨道每帧重算；控制台收起时归零，避免拿上一帧的旧轨道换算。
        pendingSeekLeft = 0f
        pendingSeekRight = 0f
        pendingAdjLeft = 0f
        pendingAdjRight = 0f
        pendingAdjKey = ""
        // 2.5.5-alpha6：取证口。模拟器没有陀螺仪，头姿恒定 → 准星永远钉在画布正中，
        // 「滑块跟不跟准星」在正中恰好是对的（`x/DS` 与真值只在中点相等），于是
        // 这个缺陷在模拟器上永远是假绿。所以 `gaze:x;y` 除了喂探测器，也把这一帧
        // **画出来的准星**移到同一点：只有准星能离开中点，这条判据才验得出来。
        gazeCursor = debugCursor ?: cursor
        // 2026-12-09：每帧从「画布坐标」起步。各块画布（片库 / 窗口 / 板）各自
        // 发布自己的换算，退出时还原；这里兜一次底，是为了「上一帧在板里、
        // 这一帧在画布上」这种切换帧不会带进残留的比例。
        hitScale = 1f
        hitDx = 0f
        hitDy = 0f

        // V2.19c：姿态确认卡出现时，**只画这一张卡**。
        //
        // 它要摆在候选方向的视线正前方，而整个面板只有一个（`panelSpec` 会把平面
        // 整块挪过去）。如果这时还画下层界面，控制台和片库会跟着一起平移几十度——
        // 那正是「检测到就动画面」这个禁忌本身。下层不画，就没有东西会跳。
        // 视频是另一层，完全不受影响，所以「画面一帧不动」仍然成立。
        // V2.38：倒计时那一层同样独占，而且**不注册任何凝视目标**。
        // 此时用户正在靠转头摆姿态，任何可点的东西都会被顺眼扫到。
        // 2026-12-19：取证件里「独占层」那两屏（重定中心 / 姿势建议）不进 state，而是把
        // 入参换成样品值，让它们走**正式分支**。原因：叠在下层画完之后再画，画布的变换是
        // 下层留下的，实测环整体偏 (+4.5, −5) canvas px —— 那种图拿去对稿会变成假差异。
        val holdState = when (debugHold) {
            "align" -> state.copy(
                alignCountdown = AlignCountdown(
                    totalMs = 3_000L, remainingMs = 2_000L,
                    yaw = 0f, pitch = 0f, movedDeg = 12, steady = false
                )
            )
            "posture" -> state.copy(
                gazeArmed = true, postureCandidate = 0.314f,
                postureYaw = -0.14f, postureRemainingMs = 5_200L
            )
            // 19:3x：片尾提示也改走正式分支。原来它在最上层「叠一张」，下面还是片库，
            // 转储出来是一枚胶囊浮在柜子列表上 —— 形状能看，位置关系全错。
            // atTail 是计算属性（时长有值 + 未播 + 未缓冲 + 位置进末尾 300ms），
            // 所以给的是让成立的那几个原始量，不是直接塞一个布尔。
            "tail" -> state.copy(
                screen = VrScreen.PLAYER, consoleVisible = false,
                gazeArmed = true, durationMs = 600_000L, positionMs = 599_900L,
                playing = false, buffering = false
            )
            else -> state
        }
        val countdown = holdState.alignCountdown
        val postureUp = holdState.gazeArmed && holdState.postureCandidate != null
        // 15:5x：调节条改为**独占一层**，不再叠在下层界面上。
        //
        // 旧做法是先把片库/设置/控制台画完，再把调节卡盖上去 —— 用户看到的是
        // 「两块 UI 打在一起」，而且那张卡在画布 y 48–252，换算到 −13° 的面板上
        // 正好落在视线 **−10.7° ~ +1.6°**，也就是画面正中偏上，挡住的恰恰是
        // 调亮度时要看着的那块内容。
        //
        // 独占之后不需要再考虑「盖不盖得住」，也不会出现「点了下层按钮」这种
        // 目标顺序问题（原来的做法要先保存下层 targets 再恢复，专门防这个）。
        val adjust = state.feedback?.takeIf { it.untilMs > SystemClock.elapsedRealtime() }
        // 2.10.4：**浮条的显隐先算一步，再画面板**。
        //
        // `drawConsole` 必须知道本帧浮条在不在，才能决定进度条画不画（用户定的新规则：
        // 浮条显示时进度条整条不显示，这样两者既不重叠、也不互相抢命中）。
        // 原来判定与绘制挤在 `drawPeekHover` 里、且排在 `drawPlayer` 之后 ——
        // 控制台拿不到本帧的结论，只能靠「收命中下沿」这种几何让位去绕。
        // 瞳距气泡不算：它在底部 692，不与进度条同带，让位反而会把它下面那条抽空。
        updatePeekHover(state, feedbackKey = adjust?.key?.takeIf { it != "ipd" })
        // 19:2x：被明确拒绝的片源（未缝合双鱼眼 360）单独占一层。
        // 排在这里而不是压在 drawMessage 上：它比「播放失败」更该被看见 ——
        // 画面是在动的、看起来「能看」，不说清楚用户根本不会发现哪里不对。
        // 上膛前不抢这层：那时准星还不确认任何目标，「戴稳了？」的提示必须先出来，
        // 否则会出现「卡片摆在那儿、按钮点不动、也没有任何解释」的死角。
        val refusal = activeRefusal(state)
        if (countdown != null) {
            drawAlignCountdown(countdown)
        } else if (refusal != null) {
            drawRefusal(refusal)
        } else if (postureUp) {
            drawPosturePrompt(holdState)
        } else if (adjust != null) {
            // 12-09：亮度 / 音量浮条在稿里是**挂在控制台按钮上**的一条（`.peek` 绝对定位在各
            // `.posbtn` 里，bottom: calc(100% + 58px)），所以控制台和进度条照旧在它下面。
            // 独占一层是对的，但「独占」不该等于「下层的控制台也没了」——那样浮条就悬在空里，
            // 也没法证明它真的抬到了进度条上方（用户否决的唯一方向就是往下放）。
            // 所以这里先把播放页（幕面边缘 + 进度条 + 控制台）画出来，**清空它的凝视目标**，
            // 再画浮条：看得见、点不到，输入仍只归浮条。瞳距不走这条 —— 用户要的是
            // 「调瞳距时界面上只有瞳距调节条」。
            if (adjust.key == "ipd" && state.screen == VrScreen.PLAYER) {
                // 采取「只剩画面 + 瞳距条」这一层，但**字幕留下**（稿面 ipd 态同样保留
                // `.pcap`）：瞳距影响的就是双眼视差，调的时候最该看见的是画面里的字幕是否
                // 重影，把字幕一起收掉等于把参照物拿走。
                drawSubtitleLine(state)
            } else if (state.screen == VrScreen.PLAYER) {
                drawPlayer(state)
                targets.clear()
                proofMap.clear()
                proofCanvasMap.clear()
                pendingSeekLeft = 0f
                pendingSeekRight = 0f
                pendingAdjLeft = 0f
                pendingAdjRight = 0f
                pendingAdjKey = ""
            }
            drawAdjustFeedback(state, adjust)
        } else {
            when (state.overlay) {
                VrOverlay.FORMAT -> drawFormat(state)
                VrOverlay.SETTINGS -> drawSettings(state)
                // 2.5.1-alpha18：片库检索层（筛选 + 排序），从片库左栏进、回片库。
                VrOverlay.FILTER -> drawFilter(state)
                // 2.5.0-alpha2：字幕两条路各一层。轨道层从控制台进，样式层从设置进。
                VrOverlay.SUBTITLE_TRACK -> drawSubtitleTracks(state)
                VrOverlay.SUBTITLE_STYLE -> drawSubtitleStyle(state)
                VrOverlay.NONE -> when (holdState.screen) {
                    // V2.18：柜子层盖在片库上，不另开一个 screen——它只换「看哪个片源」，
                    // 其余状态（翻页、断点、播放器）都不用重建。
                    VrScreen.LIBRARY -> if (state.cabinetsOpen) drawCabinets(state) else drawLibrary(state)
                    // 19:3x：取证件 `hold:tail` 把 screen 扳到 PLAYER 之后必须**用 holdState** 画，
                    // 用 state 等于白改（第一版就是这样：胶囊从转储里整个消失）。
                    VrScreen.PLAYER -> drawPlayer(holdState)
                }
            }

            // V2.9：还没上膛就盖一层提示。这里不注册任何目标，凝视此时也不生效。
            if (!state.gazeArmed) drawArmPrompt(state)
        }

        // V2.46 / P0：统一提示层压在所有界面之上，包括「控制台已淡出」的播放页。
        drawMessage(state)

        // 2026-12-10：**稿 1288 的浮条打开方式**。音量 / 亮度键在稿里不是「按一下 +1 档」，
        // 而是「准星停在键上 150ms 就浮出浮条（不走凝视确认），滑到条上再在原地充能
        // 1.2s 落值，离开 600ms 收起」。这一层画在 UI 画布坐标上，与落值后的浮条
        // 同一张皮、同一个锚点（进度轨上沿 −12），只多一条「预览」的来源。
        if (adjust == null) drawPeekHover(state)

        // 目标与轨道范围一次发布：输入层不会读到「新目标 + 旧轨道」的半帧状态。
        snapshot = UiTargets(
            targets.toList(), pendingSeekLeft, pendingSeekRight,
            pendingAdjLeft, pendingAdjRight, pendingAdjKey
        )

        // 2026-12-09：稿 `.gz` —— 命中项自己渐亮。确认那一刻 id 会立刻变 null，
        // 所以这里退回 `gazeDoneId`，把「满格停 200ms → 淡出 300ms」画完。
        val liftId = gazeTargetId ?: gazeDoneId
        val liftHit = liftId?.let { id -> targets.firstOrNull { it.id == id } }
        // `seekBar` 不参加：它的可视元素是轨 + 滑块，命中带是 852×56 的整条空带，
        // 照亮这一带等于在进度条上方糊一块白光（「空白处显示动效」）。进度条自己
        // 的反馈是 `.posknob` 的缩放 + 光晕 + 定位短线，见 drawConsole。
        if (liftHit != null && !liftHit.id.startsWith("wakeConsole") &&
            liftHit.id != "seekBar" && liftHit.id != "adjTrack" &&
            liftHit.id !in PEEK_ONLY_IDS
        ) {
            // `adjTrack` 与 `seekBar` 同一口径：它的可视元素是「8 高的轨 + 18 的滑块」，
            // 命中带却是上下各外扩的整条（268×48）。照亮这条带等于在轨道上糊一片白光，
            // 而进度条的做法一直是「轨道不亮、滑块自己放大 + 光晕」。
            // 12-11：用户一句「一样是滑块，你对比一下进度条」把这处不一致点出来，改齐。
            //
            // 2.10.6：`pVol` / `pLum` 也退出去（[PEEK_ONLY_IDS]）。2.10.4 只在
            // [posButton] 里掐了蓄力弧，**漏了这一层统一的 `.gz` 渐亮** —— 准星压在
            // 音量/亮度键上时，那颗键仍然会从暗渐到亮、满格停一下再淡掉，用户看到的
            // 就是「怎么还有充能动画」。这两个键的职责只是「把浮条带出来」，
            // 该给的反馈是蓝轮廓，不是充能。
            gazeLift(liftHit)
        }

        // 2026-12-19：取证件里这两屏是**叠加层**（本来就有下层画面），所以留在最上层画。
        // 重定中心 / 姿势建议走的是上面的正式独占分支，见 [holdState]。
        when (debugHold) {
            "buffer" -> drawBufferingHint(
                state.copy(
                    buffering = true, wantPlay = true,
                    durationMs = 600_000L, bufferedMs = 252_000L
                )
            )
            // atTail 是计算属性（durationMs 有值 + 未播 + 未缓冲 + 位置进入末尾 300ms），
            // 所以这里给的是让它成立的那几个原始量，而不是直接塞一个布尔。
            //
            // 19:3x："tail" 已挪进 [holdState]，走播放页的正式分支 —— 画在这里是叠在片库上。
        }

        // V2.14：光标跟着视线走，不再钉在画布正中。
        // 原来画在 (W/2, H/2)，而控制台的平面在 −13°，准星与真实视线差着十几度，
        // 用户看到的是一个「不动的小圈」，只能靠触发临近的按钮去猜。
        // 传 [holdState] 而不是 state：取证件时独占层的入参在 holdState 里，
        // 传 state 会让「这一层有没有目标」的判据看不到那个伪造的 postureCandidate，
        // 准星就照样画在两张按钮中间（实测第一轮就是这样漏掉的）。
        //
        // 2.6.0：**只在取证件时画进位图**。正常运行准星已经搬到
        // `VrRenderer` 的独立 quad 上（位图按需重传，准星画在里面只有 10fps）。
        // 转储图里必须仍能看见准星落在哪儿 —— 「准星压没压住控件」的对稿证据
        // 全靠它，所以这里不是删掉，是降级成取证专用。
        // 取证件本来就走 `UiDump.active()` 强制重绘，不存在「纹理不刷新」的问题。
        if (UiDump.active()) cursor?.let { drawCursor(it, holdState) }

        // 17:6x：唤醒区的环画在独立徽标纹理里（热区在 ±38°，主画布只覆盖 ±16.7°，
        // 在这里画只会被画布边界裁掉 —— 用户看到的「圈被遮挡」就是这个）。
        // 2026-12-09：这里原来画的是 `r30` 的进度弧（`drawArc(-90°, 360*progress)`），
        // 是自创的第二套凝视反馈，稿里没有。已删除，改由下面的 [gazeLift] 按稿
        // 把**目标自己**照亮（`.gz`：opacity = --p、满格停 200ms、淡出 300ms）。
        // 唤醒区仍走它自己的徽标纹理，不参加这一层。
        // debug 通道：按给定画布 x 走一遍落档算术并落日志（见 [UiProbe.adjX]）。
        // 这是「只能调到 100」唯一可复现的取证点：轨道范围与准星 x 取自同一帧的
        // snapshot，算出来的 f 就是真机上会落的那个值，不依赖模拟器摆准星。
        UiProbe.adjX?.let { probeX ->
            val snap = snapshot
            if (snap.adjRight > snap.adjLeft) {
                val f = ((probeX - snap.adjLeft) / (snap.adjRight - snap.adjLeft)).coerceIn(0f, 1f)
                RunLog.append(
                    "debug",
                    "落档 %s x=%.1f 轨道[%.1f, %.1f] f=%.3f → 值 %.0f".format(
                        snap.adjKey, probeX, snap.adjLeft, snap.adjRight, f, f * 100f
                    )
                )
                UiProbe.adjX = null
            }
        }

        return bitmap
    }

    /**
     * 2026-12-09：一个目标此刻的「蓄力亮度」，0..1。
     *
     * 口径全部来自稿 `GazeReel-界面.html`（第 1793–1818 行的 `gazeAt`）：
     * - 蓄力：`p = min(1, (now - t0) / 900)`，亮度 `pow(p, 1.8)`（`gz --p`）；
     * - 满格：`.done` 停在峰值，`setTimeout(..., 200)`；
     * - 淡出：`.gz.fade{transition:opacity .3s cubic-bezier(.4,0,.65,1)}` → 300ms。
     *
     * Canvas 里读不到 bezier，用 `1 - q^1.6` 近似那条 ease-in；数值只在这两处
     * 出现（`GAZE_HOLD_MS` / `GAZE_FADE_MS`），换口径只改这三行。
     */
    private fun gazePower(id: String?): Float {
        if (id == null) return 0f
        if (id == activeGazeTargetId) return gazeHoldProgress.coerceIn(0f, 1f)
        if (id != gazeDoneId) return 0f
        val dt = gazeFrameNow - gazeDoneAt
        if (dt < GAZE_HOLD_MS) return 1f
        val q = ((dt - GAZE_HOLD_MS).toFloat() / GAZE_FADE_MS).coerceIn(0f, 1f)
        if (q >= 1f) return 0f
        return 1f - Math.pow(q.toDouble(), 1.6).toFloat()
    }

    /**
     * 输入层刚确认了一个目标（GL 线程从 `GazeDetector.confirmSeq` 转过来）。
     *
     * 只记 id 与时刻；收尾动画由 [gazePower] 按 `SystemClock.elapsedRealtime()`
     * 推。时间取这里而不是输入层那次 `now`，是为了和 `gazeFrameNow` 同一个时钟基准 ——
     * 两个时钟混用会让那 200ms 变成负数或几百毫秒。
     */
    fun noteGazeConfirm(id: String?) {
        if (id == null) return
        if (id.startsWith("wakeConsole")) return
        gazeDoneId = id
        gazeDoneAt = SystemClock.elapsedRealtime()
        android.util.Log.w("GZPROOF", "confirm id=" + id)
    }

    /**
     * 「确认了」这一档：稿 `.done` 只发生在满格之后，卡面高亮（`.done .lift{opacity:1}`）
     * 属于确认反馈，不属于蓄力过程。原来判据是 `activeGazeTargetId == id`——一压上去
     * 就整块提亮，蓄力的渐变被它挡掉，这也是「看着像有个环在跑」的一半原因。
     */
    private fun gazeHot(id: String?): Boolean = id != null && gazePower(id) >= 0.97f

    /**
     * 稿 `.gz`：与元素同尺寸、同圆角的三层光 —— 外发光 / 主色层 / 卡面提亮，
     * 每层的强度都乘同一个 `--p`。**不画描边**：稿里那 1px 是 `inset box-shadow`，
     * 落在元素自己边上；我们用模糊外发光代替，圆角差半像素也看不出来。
     */
    private fun gazeLift(target: GazeTarget) {
        val p = gazePower(target.id)
        if (p <= 0.002f) return
        val box = target.liftRect ?: target.rect
        if (box.width() <= 1f || box.height() <= 1f) return
        // 取证：光斑到底贴在哪、命中矩形在哪。GZPROOF 是给 adb logcat 看的通道。
        if (p > 0.12f && gazeFrameNow - (proofAt[target.id] ?: 0L) > 2000L) {
            proofAt[target.id] = gazeFrameNow
            android.util.Log.w(
                "GZPROOF",
                "lift id=" + target.id + " p=" + p + " box=" + box.toShortString() +
                    " hit=" + target.rect.toShortString() + " scale=" + hitScale
            )
        }
        val radius = if (target.liftRadius > 0f) target.liftRadius
        else Math.min(box.width(), box.height()) * 0.22f
        // 稿 `.lift` 的 `0 0 44px -2px rgba(255,255,255,.96)`：在 1024×512 画布上
        // 44 收到 16 的模糊，沿卡外 5px 描一圈再糊出去，才像「光从卡后透出来」；
        // 直接填一块会在卡内生出一张白板。
        //
        // 2026-12-11（用户原话「充能的光晕有点宽，VR 内看起来有点糊，收窄一点」）：
        // 原来 10px 线宽 + 16px 模糊 = 外沿实际扩到 ~21px，在双目 2400×1080 上相当于
        // 卡外 34 物理像素的灰雾，边缘没有落点，读起来是「糊」而不是「亮」。
        // 收窄为 6px 线宽 + 9px 模糊、贴边 3px：外扩合计 ~12px，光仍从卡后透出，
        // 但边界有明确落点。别再把 blur 调回 16 —— 那正是「宽而糊」的来源。
        // 2026-12-19（2.6.0-rc1）复核：曾怀疑「选中胶囊的白雾糊到邻居」是这圈 glow 外扩
        // 过大，于是收到 4/5/2。实测两版裁图逐像素一样 —— 那团白是**凝视准星**落在胶囊
        // 边缘上，不是 glow。既然没有依据，数值一律回原，不把未取证的视觉变更塞进 RC。
        liftGlow.style = Paint.Style.STROKE
        liftGlow.strokeWidth = 6f
        liftGlow.maskFilter = BlurMaskFilter(9f, BlurMaskFilter.Blur.NORMAL)
        liftGlow.color = ((p * 0.96f * 255f).toInt().coerceIn(0, 255) shl 24) or
            // 2.5.5-alpha5：光晕是**白光**写在暗档里 —— 亮档（浅玻璃/浅卡面）上这圈白
            // 与底色几乎同亮度，用户原话「亮色主题的充能效果也是白色，完全看不出来」。
            // 与其余浮层同一口径：亮档给深墨，暗档维持稿面的白。
            (VrTheme.onLight(0x00FFFFFF, 0x0014161B) and 0x00FFFFFF)
        canvas.drawRoundRect(
            RectF(box.left - 3f, box.top - 3f, box.right + 3f, box.bottom + 3f),
            radius + 3f, radius + 3f, liftGlow
        )
        // 稿 `.burn`：`accent 14%` 的底 + `opacity:calc(var(--p)/100*0.55)`
        liftGlow.maskFilter = null
        liftGlow.strokeWidth = 0f
        liftGlow.style = Paint.Style.FILL
        liftGlow.color = ((p * 0.55f * 0.14f * 255f).toInt().coerceIn(0, 255) shl 24) or
            (C_ACCENT and 0x00FFFFFF)
        canvas.drawRoundRect(box, radius, radius, liftGlow)
        // 稿 `.lift` 的 `background:rgba(255,255,255,.07)`，整体 opacity 仍由 --p 给。
        // 亮档同上一段：白 7% 叠浅卡面等于没叠，换深墨才读得出来。
        liftFill.color = ((p * 0.07f * 255f).toInt().coerceIn(0, 255) shl 24) or
            (VrTheme.onLight(0x00FFFFFF, 0x0014161B) and 0x00FFFFFF)
        canvas.drawRoundRect(box, radius, radius, liftFill)
    }

    /**
     * V2.14：视线光标。
     *
     * 三条例外，都是为了「不影响看片」：
     * - 设置里关掉就完全不画；
     * - 没上膛不画（那时凝视本来就不生效，画出来只会让人以为坏了）；
     * - 播放中控制台收起时不画——那一刻用户在纯看片，画面正中多一个点就是干扰。
     */
    private fun drawCursor(point: PointF, state: VrUiState) {
        if (!state.settings.cursorEnabled) return
        if (!state.gazeArmed) return
        // 2026-12-19：姿态确认这一层「不注册任何凝视目标」（见 drawPosturePrompt 的四条约束），
        // 可准星恰好落在两个按钮中间，看着像能瞄、实际点不动 —— 模拟器对稿时抓到的假象。
        // 没有目标就一起不画。重定中心那层走的是 `AlignForward`，它并不保证 `gazeArmed`
        // 已是 true（「首次进 VR 先定前方」就是未上膛态），所以显式挡一次，
        // 不靠「刚好被另一个条件挡住」。
        if (state.postureCandidate != null) return
        if (state.alignCountdown != null) return
        if (state.screen == VrScreen.PLAYER &&
            state.overlay == VrOverlay.NONE && !state.consoleVisible && !state.ipdTuning
        ) return
        // 视线落到面板之外时，画面里没有可瞄的东西，画一个贴边的假光标只会误导。
        if (point.x < 0f || point.y < 0f || point.x > W || point.y > H) return

        // 2.5.5-alpha6：准星**不画十字**。
        // alpha5 把「定位线」理解成准星加十字，用户当场否掉：「叫你加指示线是在进度条、
        // 音量条这些地方加条小竖线，你倒好，给我加到准星上去了」。准星回到「环 + 心点」，
        // 定位线改由 [gazeTick] 画在轨道上（见进度条 / 音量亮度浮条 / 设置行 / 瞳距胶囊）。
        ring.strokeWidth = 3f
        ring.color = VrTheme.onLight(0xCCEAF2FA, 0xCC14161B)
        canvas.drawCircle(point.x, point.y, 11f, ring)
        fill.color = C_ACCENT
        canvas.drawCircle(point.x, point.y, 3f, fill)
    }

    /**
     * 2.6.0：准星该不该画 —— [drawCursor] 的六条例外原样搬过来，一条都不改。
     *
     * 这六条每一条都对应过一次实测：关掉开关不画、没上膛不画（凝视本来不生效）、
     * 姿态确认层没有目标（画出来像能瞄、实际点不动）、重定中心层同理、
     * 播放中纯看片不画、落在面板之外画个贴边假光标只会误导。
     *
     * 纹理里那份（取证用）仍走 [drawCursor]，两边判据必须一致 —— 否则
     * 「转储里有、实机没有」这种差异会把人骗进沟里。
     */
    fun crosshairVisible(state: VrUiState, point: PointF?): Boolean {
        if (point == null) return false
        if (!state.settings.cursorEnabled) return false
        if (!state.gazeArmed) return false
        if (state.postureCandidate != null) return false
        if (state.alignCountdown != null) return false
        if (state.screen == VrScreen.PLAYER &&
            state.overlay == VrOverlay.NONE && !state.consoleVisible && !state.ipdTuning
        ) return false
        if (point.x < 0f || point.y < 0f || point.x > W || point.y > H) return false
        return true
    }

    /**
     * 2.6.0：准星纹理 —— 「环 + 心点」，与 [drawCursor] 同一套画笔与数值。
     *
     * 只在亮暗档变了才需要调一次（环色跟 `VrTheme.onLight` 走），位置由几何负责，
     * 所以这张纹理在整场观看里最多重传两次。
     */
    fun renderCrosshair(): Bitmap {
        crossBitmap.eraseColor(Color.TRANSPARENT)
        crossCanvas.save()
        crossCanvas.scale(CROSS_SCALE.toFloat(), CROSS_SCALE.toFloat())
        val c = CROSS_PX / 2f
        ring.strokeWidth = 3f
        ring.color = VrTheme.onLight(0xCCEAF2FA, 0xCC14161B)
        crossCanvas.drawCircle(c, c, 11f, ring)
        fill.color = C_ACCENT
        crossCanvas.drawCircle(c, c, 3f, fill)
        crossCanvas.restore()
        return crossBitmap
    }

    /**
     * 2.5.5-alpha6：**当前坐标系下 1 个画布像素等于多少局部单位**。
     *
     * 为什么定位线非要这个：四块画布的缩放差得很远 —— 设置面板 ≈0.69、浮条 ≈0.53、
     * 播放控制台 ≈1。同一个「上下各出头 12」的局部值，在浮条上缩完只剩 6 个画布像素，
     * 而准星环半径是 11 画布像素 —— 线整根落在钮与环之间，看上去就是没画。
     */
    private fun localPerCanvas(): Float {
        canvas.getMatrix(inverseTmp)
        if (!inverseTmp.invert(inverseTmp)) return 1f
        localPt[0] = 0f
        localPt[1] = 0f
        inverseTmp.mapPoints(localPt)
        val x0 = localPt[0]
        val y0 = localPt[1]
        localPt[0] = TEX_SCALE.toFloat()
        localPt[1] = 0f
        inverseTmp.mapPoints(localPt)
        val dx = localPt[0] - x0
        val dy = localPt[1] - y0
        val len = kotlin.math.hypot(dx, dy)
        return if (len > 0.0001f) len else 1f
    }

    /**
     * 2.5.5-alpha6：**凝视定位线**（轨道上的小竖线）。
     *
     * 用户的原话是「在进度条、音量条这些地方加条小竖线」。所以它属于**轨道**，不属于准星：
     * 宽 2 画布像素、画在钮**之下**，上下各比钮多出头 2.5 画布像素 —— 钮是圆盘，
     * 线从圆心穿过只露出上下两小截，正好把「我瞄的是哪一点」标出来，
     * 而不在画面正中多一根十字。
     *
     * [knobRadius] 传**钮自己的局部半径**，长度在这里换算：线的长度必须跟钮成比例。
     * alpha6 第一版把长度写成固定 16/18 画布像素，结果进度条上那根线有钮的两倍高、
     * 从玻璃控制台上方戳出去，看着像画坏了（见 TASK 台账「定位线三连坑」的第四坑）。
     */
    private fun gazeTick(x: Float, cy: Float, knobRadius: Float) {
        val k = localPerCanvas()
        // k = 1 画布像素对应多少局部单位；2.5 画布像素的出头量换算成局部就是 2.5*k。
        val half = knobRadius + 2.5f * k
        // 2.5.5-alpha6：**靠一种颜色解决不了，必须是双色。**
        // 暗档的 Accent 就是纯白、钮也是白，第一版「跟强调色」白压白零对比；
        // 第二版「跟钮反相」墨线在钮上看得见、露出钮外落在深玻璃上又看不见。
        // 所以外圈用 4 画布像素的浅色、内芯用 2 画布像素的深色（亮档整体反过来）：
        // 白钮上内芯深、深玻璃上外圈浅，四种底至少有一半高对比，形如「I」的刻痕。
        cursorTickHalo.strokeWidth = 4f * k
        cursorTickHalo.color = VrTheme.onLight(0x8CFFFFFFL, 0x8C14161BL)
        canvas.drawLine(x, cy - half, x, cy + half, cursorTickHalo)
        cursorLine.strokeWidth = 2f * k
        cursorLine.color = VrTheme.onLight(0xE614161BL, 0xE6FFFFFFL)
        if (debugCursor != null) {
            android.util.Log.w(
                "GZTICK",
                "x=$x cy=$cy half=$half(knobR=$knobRadius, k=$k) " +
                    "canvas=(${canvasX(x)},${canvasY(cy)}) core=${cursorLine.color} " +
                    "halo=${cursorTickHalo.color}"
            )
        }
        canvas.drawLine(x, cy - half, x, cy + half, cursorLine)
    }

    /**
     * V2.9：「戴稳了按一下触发键」这一屏。
     *
     * 它存在的理由不是礼貌，是安全：塞手机进纸盒、拉头带、对焦的整个过程里
     * 手机一直在动，准星会扫过整个片库。只要凝视还在工作，就会有卡片被「停留」确认掉。
     * 所以进 VR 后凝视默认关闭，这一屏是唯一还亮着的东西，而它只接受物理按键。
     */
    private fun drawArmPrompt(state: VrUiState) {
        // 稿 `.mask{inset:0;background:#0b0c10}` 是**恒定暗幕**，不跟亮暗档走。
        // 2.5.2-alpha27：这里原来写成 `onLight(0xB3101013, 0xB3F3F4F8)`，亮档把整屏
        // 铺成浅灰白（用户报的「佩戴确认界面有一块很大的白背景」）—— 蒙层的作用是
        // 把身外环境压暗、只留一张卡，它没有「亮档」这回事。
        fill.color = 0xB30B0C10.toInt()
        canvas.drawRect(RectF(0f, 0f, W.toFloat(), H.toFloat()), fill)

        // 2026-12-19：**去掉卡片**。这一屏只装一个动作（按一次键）：600×240 的卡里
        // 只有 106px 有字、下面 62 全空，卡在这里不承担分组，只把一句话圈起来。
        // 改成暗幕上直浮：一个与准星同形的圆环作锚点、一句动作、一句预告。
        //
        // 「佩戴确认」四个字一并去掉 —— 人刚把手机塞进纸盒，这四个字不告诉他做什么。
        // 副句原来写「首次按键后启用凝视 · 确认 X 秒」，把机制与参数一起塞进第一眼，
        // 且那个秒数在设置里可改，写死立刻过期；改成「之后用视线选择 · 停留确认」。
        VrTheme.scopedDark {
            val cx = W / 2f
            val cy = 226f
            ring.strokeWidth = 2f
            ring.color = 0x9EFFFFFF.toInt()
            canvas.drawCircle(cx, cy, 37f, ring)
            fill.color = 0xC7FFFFFF.toInt()
            canvas.drawCircle(cx, cy, 7.2f, fill)

            // 2.8.9：两条基线原来是写死的 324 / 360 —— 字阶一抬（HEAD 52 / TITLE 40）
            // 上下两行只差 36 的行盒当场叠在一起。改成按 [VrType.lineH] 递推：
            // 第一行基线 = 圆环底 + 半个行高，第二行 = 第一行 + 行高，字再抬也不会撞。
            val h1 = VrType.lineH(VrType.canvas(VrType.HEAD))
            val base1 = cy + 37f + h1 * 0.62f
            label("按触发键开始", cx, base1, VrType.canvas(VrType.HEAD), C_TEXT, Paint.Align.CENTER)
            label(
                "之后用视线选择 · 停留确认", cx, base1 + VrType.lineH(VrType.canvas(VrType.TITLE)),
                VrType.canvas(VrType.TITLE), C_MUTED, Paint.Align.CENTER
            )
        }
    }

    /**
     * V2.46 / P0：把 `state.message` 真正画出来。
     *
     * 原来全工程只有片库底栏一处消费它（15px 暗灰小字），播放页 / 格式 / 设置 /
     * 倒计时结束后的提示全是静默的：「此编码当前设备不支持」「共享已断开」
     * 「正前方已定」用户一个字都看不到，只会以为自己没对准按钮。
     *
     * 两类分开处理：
     * - 短反馈（`messageUntilMs > 0`）：顶部一条小胶囊，不挡视线；
     * - 播放错误（`messageUntilMs == 0`，`onPlaybackState` 的约定）：中央一张常驻卡，
     *   并**清空下层凝视目标**——被它盖住的按钮不该还能被瞄到。卡上给「重试」
     *   和「回片库」两个真实动作，戴镜状态下不用摘手机就能恢复。
     */
    private fun drawMessage(state: VrUiState) {
        val msg = state.message ?: return
        // 倒计时是独占层，它自己会画完成/取消说明；这里不叠加第二块卡。
        if (state.alignCountdown != null) return
        // 19:2x：拒绝卡也是独占层，且它的结论比任何短提示都重要。
        if (activeRefusal(state) != null) return
        val persistent = state.messageUntilMs == 0L

        if (!persistent) {
            // 2.5.1-alpha24：片库页不叠顶部胶囊。片库底栏正中本来就在报同一句话
            // （见 drawLibrary 末尾），而中栏标题「全部片库」正落在胶囊那一行——
            // alpha24 实拍里「已开始 · 凝视 1200 毫秒即确认」把标题压掉了一半。
            if (state.screen == VrScreen.LIBRARY) return
            // 19:0x 时这里是「按栅格取 3 栏 584」——宽度与内容无关，短句两侧各空两百多。
            // 2.5.5-alpha10 按稿 `visionos-toast-sample.html` 改：宽度随内容 240~720、
            // 最多两行（原来单行 ellipsize，VR 里没有"悬停看全文"这回事）、字号 26→20、
            // top 14→24。以下几组数值都是稿面 × DS(0.8)，字号直接用令牌（与设置页一致，不乘 DS）。
            val padH = 22.4f          // 稿 28
            val minW = 192f           // 稿 240
            val maxW = 576f           // 稿 720
            val lineH = 26f           // 1.3 × 字号；稿面按 1.3 倍行距给的 26，字号不乘 DS 时行距也不乘
            val maxTextW = maxW - padH * 2f
            medium.textSize = VrType.canvas(VrType.BODY)
            val lines = wrapText(msg, medium, maxTextW, 2)
            val textW = lines.maxOf { medium.measureText(it) }
            val width = (textW + padH * 2f).coerceIn(minW, maxW)
            // 2.8.9：字号抬到 BODY 32 之后，41.6 的胶囊只剩上下各 4.8 的内边，实拍里
            // 文字上下几乎贴边、整条又顶在画布最上沿（19.2）。单行高改 58、上边距改 30，
            // 两行再叠一行行距；进 VR 后顶端还剩约 3° 空，不再像贴在视口天花板上。
            val height = if (lines.size <= 1) 58f else 58f + lineH
            val pill = RectF(W / 2f - width / 2f, 30f, W / 2f + width / 2f, 30f + height)
            // 2026-12-05：这三处浮层原来都是「纯色底 + 2~3px 硬描边」，
            // 与控制台的新材质不在一个层次，切页时会明显露出来是拼的。
            // 现在统一走玻璃：深底保留、描边拆成上亮下暗的两半，外投影压住背景。
            VisionShape.drawGlass(
                canvas, pill, VrTheme.R_PANEL,
                sceneVeil(VrTheme.PILL_VEIL), VrTheme.onLight(0x1AFFFFFF, 0x0A000000), VrTheme.onLight(0x33000000, 0x1F000000),
                (C_ACCENT and 0x00FFFFFF) or 0x99000000.toInt(),
                (C_ACCENT and 0x00FFFFFF) or 0x4D000000,
                0x99000000.toInt(),
                backdrop = backdrop
            )
            // 两行时整组上移半行再压基线偏置，行距 lineH；单行维持原来那条 7 的视觉居中补偿。
            // 两行必须左对齐：居中会让短的第二行孤零零漂在中间，成"倒金字塔"，第一行又贴着右边距。
            val base = pill.centerY() + if (lines.size <= 1) 7f else -lineH / 2f + 2f
            lines.forEachIndexed { i, line ->
                label(
                    line, pill.left + padH, base + lineH * i, VrType.canvas(VrType.BODY), C_TEXT,
                    Paint.Align.LEFT, weight = 500
                )
            }
            return
        }

        // 19:3x：按稿 `visionos-fatal-sample.html` 重做。旧版是 584 的栅格卡 +
        // 暖色警告描边 + 30px 大字标题（和拒绝卡各写一套纵向算式）；现在两块
        // 共用 [drawFatalCard]，层级也换回稿的顺序：小字眉标在上、24px 标题在下。
        small.textSize = VrType.canvas(VrType.SMALL)
        drawFatalCard(
            eyebrow = "播放失败",
            title = ellipsize(msg, FATAL_W - FATAL_H_PAD * 2f, small),
            body = null,
            hint = state.errorHint?.takeIf { it.isNotBlank() }
                ?: "检查设备是否在线、账号是否过期；也可以直接重试这一部。",
            primaryLabel = "重试",
            primaryAction = VrAction.Retry,
            primaryId = "msgRetry",
            backId = "msgLibrary"
        )
    }

    /**
     * 19:2x：**明确拒绝**的说明卡（未缝合双鱼眼 360）。
     *
     * 为什么不是一条可淡出的小提示：这类片子的画面**是在动的**，用户看到两个圆
     * 只会以为片子拍坏了、或者播放器坏了。一句 3 秒就消失的话来不及读完，
     * 也不会留下「该怎么做」。所以做成独占卡：说清是什么、为什么、怎么办，
     * 并且给两个真实出口（就这么看 / 回片库）。
     *
     * 19:3x 起与播放失败卡**同一张卡**（[drawFatalCard]，730 宽、眉标 + 标题 + 两句 + 按钮行）。
     * 这张卡比失败卡多一句正文，于是卡更高一档；两块不再各写一套纵向算式。
     */
    /** 当前是否该画拒绝卡：播放页 + 已上膛（与其它独占层同一套生效条件）。 */
    private fun activeRefusal(state: VrUiState): Refusal? =
        state.refusal?.takeIf { state.screen == VrScreen.PLAYER && state.gazeArmed }

    private fun drawRefusal(refusal: Refusal) {
        drawFatalCard(
            eyebrow = "无法播放",
            title = refusal.title,
            body = refusal.body,
            hint = refusal.hint,
            primaryLabel = "按 2D 观看",
            primaryAction = VrAction.DismissRefusal,
            primaryId = "refusalOk",
            backId = "refusalBack"
        )
    }

    // ── 19:3x：独占说明卡（无法播放 / 播放失败）────────────────────────────
    //
    // 稿 `visionos-fatal-sample.html`：730 宽卡、圆角 46、中性底 + 1px 淡白内描边，
    // 四层文字（眉标 16 / 标题 24 / 正文 20 / 提示 16），底部两枚 230×56 胶囊、缝 20。
    //
    // **数值不乘 DS**：稿里 16 / 20 / 24 正好是 VrType 的 SMALL / BODY / TITLE 三档，
    // 46 又正好是稿面窗口圆角（WIN_R = 46×0.8 之前的值）。所以整张卡按稿面 1:1 排、
    // 在 1024 画布居中就好 —— 「同一句话占几行」与稿一致，卡高直接由折行数推出来。
    private val FATAL_W = 730f
    private val FATAL_R = 46f
    /** 稿 `.eyebrow{padding-top:36;font-size:16;line-height:22}`。 */
    private val FATAL_EYE_TOP = 36f
    private val FATAL_EYE_LH = 22f
    /** 稿 `.title{margin-top:16;font-size:24;line-height:34}`。 */
    private val FATAL_T_GAP = 16f
    private val FATAL_T_LH = 34f
    /** 稿 `.body{margin-top:14;font-size:20;line-height:28}`。 */
    private val FATAL_B_GAP = 14f
    private val FATAL_B_LH = 28f
    /** 稿 `.hint{margin-top:10;font-size:16;line-height:24;padding:0 48}`。 */
    private val FATAL_H_GAP = 10f
    private val FATAL_H_LH = 24f
    private val FATAL_H_PAD = 48f
    /** 稿第二块没有正文，提示自己 `margin-top:18` —— 不是 body 的 14 + hint 的 10。 */
    private val FATAL_H_GAP_NO_BODY = 18f
    /** 稿 `.acts{padding:30px 0 32px; gap:20}` + `.btn{width:230;height:56}`。 */
    private val FATAL_ACT_T = 30f
    private val FATAL_BTN_W = 230f
    private val FATAL_BTN_H = 56f
    private val FATAL_BTN_GAP = 20f
    private val FATAL_BOT = 32f
    /** 稿 `--card:rgba(31,34,41,.97)` —— 中性冷灰，不是暖色警告底。 */
    private val FATAL_FACE = 0xF91F2229.toInt()
    /** 稿 `inset 0 0 0 1px rgba(255,255,255,.075)` + `inset 0 .5px 0 rgba(255,255,255,.10)`。 */
    private val FATAL_RIM = 0x13FFFFFF
    private val FATAL_TOP_HI = 0x1AFFFFFF
    /** 稿 `.eyebrow{color:rgba(255,255,255,.62)}` / `.body{.76}` / `.hint{.52}`。 */
    private val FATAL_MUTED = 0x9EFFFFFF.toInt()
    private val FATAL_BODY_INK = 0xC2FFFFFF.toInt()
    private val FATAL_HINT_INK = 0x85FFFFFF.toInt()

    /** CSS `top` + 行高 + 字号 → 文本基线：字面在行高里居中，基线在字面顶下 0.88 字。 */
    private fun fatalBase(top: Float, size: Float, lh: Float): Float =
        top + (lh - size) / 2f + size * 0.88f

    /**
     * 两块卡共用的一套纵向算式 —— 顺序固定：眉标 / 标题 /（正文）/ 提示 / 按钮行。
     * 正文与提示都可能折行，卡高跟着行数走，整体在画布垂直居中。
     */
    private fun drawFatalCard(
        eyebrow: String,
        title: String,
        body: String?,
        hint: String,
        primaryLabel: String,
        primaryAction: VrAction,
        primaryId: String,
        backId: String
    ) {
        // 独占：被这张卡盖住的东西不该还能被瞄到。
        targets.clear()
        proofMap.clear()
        proofCanvasMap.clear()
        val limit = FATAL_W - FATAL_H_PAD * 2f
        small.textSize = VrType.canvas(VrType.BODY)
        val bodyLines = body?.let { wrapText(it, small, limit, 2) }.orEmpty()
        small.textSize = VrType.canvas(VrType.SMALL)
        val hintLines = wrapText(hint, small, limit, 3)

        val eyeTop = FATAL_EYE_TOP
        val titleTop = eyeTop + FATAL_EYE_LH + FATAL_T_GAP
        val bodyTop = titleTop + FATAL_T_LH + FATAL_B_GAP
        val hintTop = if (bodyLines.isEmpty()) {
            titleTop + FATAL_T_LH + FATAL_H_GAP_NO_BODY
        } else {
            bodyTop + bodyLines.size * FATAL_B_LH + FATAL_H_GAP
        }
        val actsTop = hintTop + hintLines.size * FATAL_H_LH + FATAL_ACT_T
        val cardH = actsTop + FATAL_BTN_H + FATAL_BOT

        val cx = UiGrid.CANVAS_W / 2f
        val left = cx - FATAL_W / 2f
        val top = (UiGrid.CANVAS_H - cardH) / 2f
        val card = RectF(left, top, left + FATAL_W, top + cardH)
        surface(card, FATAL_R, FATAL_FACE, rim = FATAL_RIM, rimWidth = 1f,
            topHi = FATAL_TOP_HI, topHiH = 1f)

        label(eyebrow, cx, top + fatalBase(eyeTop, VrType.canvas(VrType.SMALL), FATAL_EYE_LH),
            VrType.canvas(VrType.SMALL), FATAL_MUTED, Paint.Align.CENTER)
        label(title, cx, top + fatalBase(titleTop, VrType.canvas(VrType.TITLE), FATAL_T_LH),
            VrType.canvas(VrType.TITLE), C_TEXT, Paint.Align.CENTER)
        small.textSize = VrType.canvas(VrType.BODY)
        bodyLines.forEachIndexed { i, line ->
            label(line, cx, top + bodyTop + i * FATAL_B_LH + fatalBase(0f, VrType.canvas(VrType.BODY), FATAL_B_LH),
                VrType.canvas(VrType.BODY), FATAL_BODY_INK, Paint.Align.CENTER)
        }
        hintLines.forEachIndexed { i, line ->
            label(line, cx, top + hintTop + i * FATAL_H_LH + fatalBase(0f, VrType.canvas(VrType.SMALL), FATAL_H_LH),
                VrType.canvas(VrType.SMALL), FATAL_HINT_INK, Paint.Align.CENTER)
        }

        val rowW = FATAL_BTN_W * 2f + FATAL_BTN_GAP
        val bx = cx - rowW / 2f
        val by = top + actsTop
        val primary = RectF(bx, by, bx + FATAL_BTN_W, by + FATAL_BTN_H)
        val back = RectF(bx + FATAL_BTN_W + FATAL_BTN_GAP, by,
            bx + rowW, by + FATAL_BTN_H)
        button(primaryId, primaryLabel, primary, primaryAction, highlighted = true,
            ink = VrType.canvas(VrType.BODY), glow = false)
        button(backId, "返回片库", back, VrAction.Back, ink = VrType.canvas(VrType.BODY))
    }

    /**
     * V2.11 建立、V2.33 / B14 重做：**可操作的**档位 / 瞳距调节条。
     *
     * 真机反馈「音量和亮度条激活之后，用户来不及操作就消失了」——原来这张卡
     * 一个 `GazeTarget` 都没注册，2.6 秒固定淡出后什么都来不及点。现在它带
     * `−` / `+` / 粗微 / 完成 四个大目标，淡出由交互感知计时驱动（见 VrCoordinator.tick）。
     *
     * 填充照 Android `SeekBar` / Material `Slider` 的契约用**真实值比例**：
     * `fraction = 0` 时填充宽度为 0，所以音量静音不会再「亮一格」。
     * 原来把 1 基档号 `level + 1` 当点亮段数，正是这个 bug 的来源。
     *
     * 位置（15:5x 修正）：**画布上部不等于视线上方**。面板中心在 −13°，画布 y=256
     * 才对应 −13°，y=48 对应的是 **+1.6°（视线正方略上）**。旧注释写「落在视线下方
     * 约 3°–13°」，把「画布上半部」当成了「视线上方」，于是这块 600×204 的卡一直
     * 压在画面正中偏上，还挡着调亮度时要看的那块画面 —— 用户的原话是「会叠在其它界面上」。
     *
     * 现在挪到 y 340–508（视线 −18.4° ~ −29.4°），贴视野下缘；并且由 `render()`
     * 作为**独占层**调用，下层界面不再同时绘制。
     *
     * 它画在世界锁定的 UI 画布上，屏幕空间层属于 B6，还没做。
     */
    /**
     * 亮度 / 音量 / 瞳距的调节浮层。
     *
     * 2026-12-09 重写：**对象是稿 `GazeReel-界面.html` 的 `.peek` 焦点浮条**
     * （selector `body[data-peek="lum"] .posbtn[data-peek="lum"] .peek`，
     *  矩形 280×56、命中 1、读数 80 / 60，稿指纹 sha256:f53fe718）。
     * 上一版按 `.hud`（682×210 的「音量 HUD 样式预览屏」）量了三轮，对象认错，
     * 形态、字号、轨道全部不是真组件 —— 这块是照 `.peek` 的 CSS 逐条复刻的：
     *
     *   胶囊 280×56 / R28 / `rgba(128,128,128,.44)`
     *   `inset 0 1px 0 rgba(255,255,255,.24)` / `inset 0 0 0 1px rgba(255,255,255,.12)`
     *   `0 16px 36px -14px rgba(0,0,0,.70)`
     *   轨道 208×8 R4 左 16 上 24 / 白 22%；填充纯白；**只有 50% 一条中位线** 1.5×16
     *   滑块 20 白圆（左 6 上 18 → 圆心 x = 轨道左 + 208·f）
     *   读数 18px 右 16 垂直居中
     *
     * 底边锚在「进度轨上沿 −12」= 492：稿的 `bottom: calc(100% + 58px)` 会压进轨道 6px，
     * 用户已明确否决「把浮条放到下面」，所以改成往上抬、留 12px 间隙，布局不动。
     * 命中区按稿 `.peek::before`（内缩 −18/−30/−34/−30），但**向下只探 10**——
     * 探 34 会盖到进度轨上，等于让「调音量」抢「拖进度」。
     *
     * 瞳距走 620×88 长胶囊（与 `.posbar` 同料 R44），保留粗调 / 微调，按键全用自绘图标；
     * 调瞳距时只画这条胶囊（用户要的是「靠实时画面看效果，界面上只有瞳距的调节条」）。
     *
     * 动效只复刻稿里定过的三条，不自拟：进出 `opacity .16s ease-out` + `translateY 4→0`；
     * 填充 `width .22s ease-out`；滑块充能 `--p` → 6px 环、完成 7px 环 + 18px 光晕。
     */
    private fun drawAdjustFeedback(state: VrUiState, feedback: AdjustFeedback) {
        val now = SystemClock.elapsedRealtime()
        val remain = feedback.untilMs - now
        if (remain <= 0L) return
        // 2.10.4：**准星已经指到另一个键上 → 这条落值浮条让位**（音量/亮度互斥的另一半）。
        //
        // `updatePeekHover` 只在「同键或没指键」时让悬停条退；异键时由这里让位，
        // 两条合起来保证任何时刻屏上只有一条浮条，且是用户正指的那一条。
        if (peekA > 0f && peekDrawKey != null && peekDrawKey != feedback.key) return
        val isIpd = feedback.key == "ipd"
        // 瞳距是 628×132 的贴底浮条（不是面板，也不许压在画面主体上）；其余 key 仍是 280×56 读数条
        val pillW = if (isIpd) 628f else 280f
        val pillH = if (isIpd) 144f else 56f
        // 瞳距贴底（底边 692，距屏底 28）：调的时候控制台整套收起，它独占底部一条；
        // 其余 key **钉在与 hover 浮条完全同一个锚点**（PEEK_TOP + PEEK_H）。
        //
        // 2.5.2-alpha33：原来这里是 `PROG_T - 12`（492），比 hover 浮条（454）低 38px。
        // 后果不是「不好看」，而是**用不了**：你对着 454 那条轨凝视确认后，浮条跳到
        // 492 重画一次，视线就落到了新浮条命中带之外；随后 tick 判「离开浮条」把
        // 待落值作废 —— 这正是用户说的「浮条只能显示、点不动、只能到 100」。
        // 同一块皮、同一个位置，视线不动，浮条就不会从脚下滑走。
        val pillBottom = if (isIpd) 692f else PEEK_TOP + PEEK_H
        val anchorX = when (feedback.key) {
            "volume" -> VOL_BTN_X
            "brightness" -> LUM_BTN_X
            else -> 640f
        }
        val pillLeft = anchorX - pillW / 2f
        val pillTop = pillBottom - pillH

        // —— 动效 ①：opacity .16s ease-out + translateY 4→0（稿 `.peek` 的 transition）
        // 12-09：进场锚点只认「换了一条 feedback」，不再用「距上次绘制 > 600ms」猜。
        // 原来的时间差判据在静止浮层上会自杀：两次绘制相隔超过 600ms（静止时上传层
        // 本来就稀），每帧都把 adjRevealAt 推到当前时间，revealT 永远 0、alpha 永远 0，
        // 瞳距胶囊在屏幕和图里都是空的。
        // 2.5.2-alpha33：**连按音量键时浮条不再重放进场动画**。
        //
        // 每次按键都会造一个新的 `AdjustFeedback`（新值、新 untilMs），旧判据
        // 「引用变了就重放」于是每按一下就 alpha 0→1 走一遍 160ms —— 用户看到的
        // 就是「浮条闪烁」。进场只在「换了一条」或「真的消失过」时重放；
        // 同一条还在屏上时只改数值，不重启动画。
        if (adjFeedbackRef !== feedback) {
            val keyChanged = adjKeyLast != feedback.key
            val wasGone = now - adjSeenAt > 400L
            adjFeedbackRef = feedback
            // 2.10.6：**同一条皮接管时不重放进场**。
            //
            // `peekDrawKey` 是悬停浮条上一帧画的那条。它等于本条的 key，说明落值浮条
            // 要接的是「刚刚还画着的那块位置、同一条浮条」—— 这一帧悬停条被让位硬收，
            // 落值条若再从 alpha 0 淡入，屏幕上就是同一条皮先消失再出现，用户说的
            // 「像透明度在闪」正是这个 160ms 的空档。这里直接沿用上一次的 `adjRevealAt`，
            // 让它一上来就是满值。
            if ((keyChanged && peekDrawKey != feedback.key) || wasGone) adjRevealAt = now
            fillAnimFrom = fillAnimCurrent
            fillAnimAt = now
            fillAnimTo = feedback.fraction
        }
        adjKeyLast = feedback.key
        adjSeenAt = now
        val revealT = ((now - adjRevealAt) / 160f).coerceIn(0f, 1f)
        val revealK = 1f - (1f - revealT) * (1f - revealT) * (1f - revealT)  // ease-out
        val dy = 4f * (1f - revealK)

        // —— 动效 ②：填充 width .22s ease-out
        val fillT = ((now - fillAnimAt) / 220f).coerceIn(0f, 1f)
        val fillK = 1f - (1f - fillT) * (1f - fillT) * (1f - fillT)
        val fillFrom = fillAnimFrom
        val fillTo = feedback.fraction.coerceIn(0f, 1f)
        val fraction = fillFrom + (fillTo - fillFrom) * fillK
        // 目标值中途变了就从当前插值处接着走，别跳一下
        if (fillTo != fillAnimTo) { fillAnimFrom = fillAnimCurrent; fillAnimAt = now; fillAnimTo = fillTo }
        fillAnimCurrent = fraction

        // 收尾 300ms 渐隐（原有行为，不动）
        val fade = ((remain / 300f).coerceIn(0f, 1f))
        val alpha = (fade * revealK * 255f).toInt().coerceIn(0, 255)

        // 2.5.2-alpha26：浮条也不自己写变换，统一走 stageApply（设计单位偏移交给它）。
        val layer = canvas.saveLayerAlpha(
            RectF(
                STAGE_X + (pillLeft - 8f) * UiGrid.DS * STAGE_K, STAGE_Y + (pillTop + dy - 30f) * UiGrid.DS * STAGE_K,
                STAGE_X + (pillLeft + pillW + 8f) * UiGrid.DS * STAGE_K, STAGE_Y + (pillBottom + dy + 34f) * UiGrid.DS * STAGE_K
            ),
            alpha
        )

        // 稿里浮条浮在控制台之上。先不在这里重画控制台：
        // 加进来那一版每一帧都画空了（整屏黑），单独隔离才能定位是谁的锅。
        // 控制台那一路留给下一步用「同帧两张图」验，不靠猜。

        stageApply(UiGrid.DS, pillTop + dy, pillLeft)

        // 取证回执：瞳距浮条专用落盘要等它真的可见（见 UiDump.armIpdVisible 的注释）
        if (isIpd) UiDump.onIpdAlpha(alpha)
        if (isIpd) drawIpdCapsule(feedback, fraction, pillLeft) else drawPeekPill(fraction, pillLeft, feedback.key)
        // 一行诊断：浮条真的被画到时记一次几何，方便「读日志核对」而不必只信截图。
        adjDrawSeq++
        if (loggedAdjKey != feedback.key) {
            loggedAdjKey = feedback.key
            com.gazereel.vr.data.RunLog.append(
                "ui", "绘浮条 key=${feedback.key} 左=${"%.1f".format(pillLeft)} 上=${"%.1f".format(pillTop)} " +
                    "宽=${"%.1f".format(pillW)} 高=${"%.1f".format(pillH)} alpha=$alpha revealT=${"%.2f".format(revealT)}"
            )
        }

        stageRestore()
        canvas.restoreToCount(layer)
    }

    /**
     * 稿 `.peek`：亮度 / 音量共用的一条。
     *
     * 坐标系是胶囊局部（0..280 × 0..56），调用方已经把画布 translate 到这里。
     */
    /** 音量 / 亮度键与浮条键名的对应（稿 1292–1299 的两个 `.posbtn[data-peek]`）。 */
    private fun peekKeyOf(id: String): String? = when (id) {
        "pVol" -> "volume"
        "pLum" -> "brightness"
        else -> null
    }

    /**
     * 稿 `GazeReel-界面.html:1288` 的浮条打开规则，逐字：
     *
     * > 悬停按钮 150ms 浮出（不走凝视确认）→ 10 档，每档凝视 1.2s 才落值，读数即预览
     * > → 离开 600ms 才收起；命中区连到按钮顶，防中途失焦
     *
     * 这里只做「打开 / 收起」与预览读数：准星压住 `pVol` / `pLum` 满 150ms 就画，
     * 移到浮条自己的轨道（`adjTrack`）也保持打开（否则滑上去一半它就消失），
     * 离开后 600ms 才真收；收起同样走稿 `.peek` 的 `opacity .16s ease-out`。
     */
    private fun updatePeekHover(state: VrUiState, feedbackKey: String?) {
        val now = gazeFrameNow
        peekAtPrev = now
        var visible = false
        /** 2.10.6：本帧是不是「换了一条浮条」—— 换条直接满值，不走进场淡入。 */
        var peekTakeOver = false
        // 2.5.3-alpha2：硬件侧键的驻留（见 `VrUiState.peekHoldKey`）。侧键不经过准星，
        // 没有「悬停」这回事；但它要显示的就是**同一条浮条**，不另做一套顶部横条 ——
        // 两套画法各淡入淡出，凑在一起就是用户看到的「闪」。
        val holdKey = state.peekHoldKey?.takeIf { now < state.peekHoldUntilMs }
        // 取证：只记**还有效**的驻留（1.4s 窗口里最多两行）。过期后状态由
        // `VrCoordinator.tick()` 清空并写一行「浮条驻留结束」，这里不再重复采样 ——
        // 原来这里对 `peekHoldKey != null` 就每秒打一行，于是日志里永远挂着
        // 「剩 -2xxxms a=0.0」，看着像浮条在闪，其实是状态没清。
        if (holdKey != null && now - peekHoldLogAt > 1000L) {
            peekHoldLogAt = now
            RunLog.append(
                "debug",
                "[peek] hold=$holdKey 剩 ${state.peekHoldUntilMs - now}ms a=$peekA screen=${
                    state.screen.name
                } adj=${state.feedback?.key ?: "-"}"
            )
        }
        // debug 通道：强制显示某一条浮条，不受准星影响（见 [UiProbe]）。
        //
        // 2.10.4：**两条浮条的优先级由「准星指着谁」决定，不再无条件让位**。
        //
        // 落值浮条（`feedback`）与悬停浮条（本函数）是同一条皮、同一个锚点，一起画就是重影，
        // 所以必须有一条让位 —— 但让位方向要按用户的动作走：
        //   ① 同键（准星还停在刚调完的那个键上，或压根没指任何键）：落值条带填充动画，
        //      让它唱主角，悬停条让位；
        //   ② 异键（准星已经移到另一个键上）：**悬停条唱主角**，落值条在
        //      `drawAdjustFeedback` 里让位。用户说的「音量/亮度两个浮条互斥、指谁显示谁」
        //      就是这一条 —— 原来无条件让位，于是拖完音量马上指亮度时，
        //      亮度浮条被那条还在 2.6s 窗口里的音量落值条压住，看着像「指了没反应」。
        val hoverKeyNow = peekKeyOf(activeGazeTargetId ?: "")
        val suppress = feedbackKey != null && (hoverKeyNow == null || hoverKeyNow == feedbackKey)
        if (suppress) {
            peekKey = null
            peekHideAt = 0L
        } else if (holdKey != null && state.screen == VrScreen.PLAYER) {
            visible = true
            // 记进 peekKey，离开驻留后仍按 PEEK_LEAVE_MS 平滑淡出，而不是硬切。
            if (peekKey != holdKey) {
                peekKey = holdKey
                peekHideAt = 0L
                peekSinceAt = now
            }
        } else if (UiProbe.forceKey != null && state.screen == VrScreen.PLAYER &&
            state.overlay == VrOverlay.NONE
        ) {
            visible = true
        } else if (state.screen == VrScreen.PLAYER && state.overlay == VrOverlay.NONE) {
            val hoverKey = peekKeyOf(activeGazeTargetId ?: "")
            if (hoverKey != null) {
                if (peekKey != hoverKey) {
                    peekKey = hoverKey
                    peekSinceAt = now
                    // 2.10.6：**换条不淡入**。
                    // 从音量键移到亮度键时，位置上本来就应该有一条浮条停在那儿；
                    // 让它从 0 淡到 1，看到的是「同一条皮先消失再出现」，正是用户说的「闪」。
                    // 只有「原来一条都没有」时才走 90ms 进场。
                    if (peekA > 0.02f) peekTakeOver = true
                }
                peekHideAt = 0L
                // 2.10.4：**压在键上就开**，不再等 150ms。等一等的结果是「准星明明停在
                // 键上了、浮条还要迟疑一下才出来」，而按钮那圈蓝轮廓是立刻就有的 ——
                // 一快一慢，看着像卡了（用户的原话：「获取到准星时就显示浮条」）。
                visible = true
            } else if (activeGazeTargetId == "adjTrack") {
                // 命中区连到按钮顶：滑到浮条自己身上仍然算「还在这一条里」。
                //
                // 2.10.4：**只要准星还在浮条上就不许收起**。原来这条要求 `peekKey != null`，
                // 而收起流程一旦走完就会把 peekKey 清成 null —— 于是「正在收起时把视线
                // 拉回浮条」没有任何反应。用户要的就是这一条：哪怕已经在隐藏过程中，
                // 只要获取到准星就立刻拉回来。`peekDrawKey` 留着上一条的身份，用它原样恢复。
                val keep = peekKey ?: peekDrawKey
                if (keep != null) {
                    peekKey = keep
                    peekHideAt = 0L
                    visible = true
                }
            } else if (peekKey != null) {
                // 2.10.4：**收起的判据换成「在别的目标上开始充能 / 准星离开所有目标」**。
                //
                // 用户定的规则很清楚：其它按钮获取到准星时，只有触发了充能才隐藏浮条。
                // 原来的写法是「只要当前目标不是浮条，600ms 后就收」——于是准星稍微飘到
                // 播放键旁边的空白、或者停在另一个键上还没打算按，浮条就先消失了，
                // 用户体感是「刚调好就没了」。
                //
                // 现在三条：
                //   ① 在别的目标上且已经开始充能（`gazeHoldProgress > 0`）→ 立刻收；
                //   ② 在别的目标上但还没充能 → **不收**，浮条留着（指哪看哪）；
                //   ③ 准星不在任何目标上 → 按稿的 600ms 平滑收起（真的走开了）。
                val chargingElsewhere =
                    activeGazeTargetId != null && gazeHoldProgress > 0.001f
                when {
                    chargingElsewhere -> {
                        peekKey = null
                        peekHideAt = 0L
                        visible = false
                    }
                    activeGazeTargetId != null -> {
                        peekHideAt = 0L
                        visible = true
                    }
                    else -> {
                        if (peekHideAt == 0L) peekHideAt = now + PEEK_LEAVE_MS
                        visible = now < peekHideAt
                        if (!visible) {
                            peekKey = null
                            peekHideAt = 0L
                        }
                    }
                }
            }
        } else {
            peekKey = null
            peekHideAt = 0L
        }
        // —— 2.10.6：定长缓动，不再指数逼近（原写法见 [peekFromA] 的注释）——
        val target = if (visible) 1f else 0f
        // 2.5.3-alpha1：探针路径（UiProbe.forceKey）与侧键驻留**跳过进场动画**，直接给满值。
        //
        // 进场是定长收敛，正常帧率下看不出来，但这条路径被用来抓单帧证据时，
        // 转储恰好落在收敛途中就会拍成「浮条不存在」，让人误判成没画。
        // 强制探针本来就是取证用的，不该受动画时序影响。
        // 2.10.6：换条接管（`peekTakeOver`）也走这条路 —— 位置上本来就该有一条，
        // 从 0 淡到 1 只会看成「同一条皮先消失再出现」。
        if (((UiProbe.forceKey != null || holdKey != null) && visible) ||
            (peekTakeOver && visible)
        ) {
            peekA = 1f
            peekFromA = 1f
            peekToA = 1f
            peekMoveAt = now
        } else {
            if (target != peekToA) {
                // 目标变了：以**当前值**为新起点，跑一段固定时长的三段 ease-out。
                // 这样「准星在按钮与轨道之间来回」时，alpha 只在两个当前值之间平滑走，
                // 不会像指数曲线那样每帧重算一个中间值、看着一闪一闪。
                peekFromA = peekA
                peekToA = target
                peekMoveAt = now
            }
            val dur = if (peekToA > peekFromA) PEEK_IN_MS else PEEK_OUT_MS
            val t = if (peekMoveAt == 0L) 1f else ((now - peekMoveAt) / dur).coerceIn(0f, 1f)
            val k = 1f - (1f - t) * (1f - t) * (1f - t)
            peekA = peekFromA + (peekToA - peekFromA) * k
        }
        if (peekA < 0.004f) peekA = 0f
        if (peekA > 0.996f) peekA = 1f
        // 让位时**硬收**：落值浮条已经在同一个锚点、同一块皮上接住了，再让它慢慢衰减
        // 就是两条叠着画的重影。这里归零不影响 `peekShown`（它另算 suppress）。
        if (suppress) {
            peekA = 0f
            peekFromA = 0f
            peekToA = 0f
        }
        val key = UiProbe.forceKey ?: holdKey ?: peekKey
        if (key != null) peekDrawKey = key
        // 本帧结论：控制台那条进度条要不要让位（不画、也不收命中）。
        //
        // 2.10.5：判据从「`peekA > 0`」改成「浮条**该在**」。
        // `peekA` 是衰减量，收起之后它还要在 0 以上拖一段 —— 这段时间浮条已经淡到
        // 看不见，进度条却一直不回来。用户的描述就是「音量/亮度浮条隐藏后进度条没有
        // 立刻出现」，他猜得对：跟浮条隐藏的动画有关。
        // 现在按意图判：`visible` 一落 false 就开始让位结束，`peekA` 只剩 200ms 的残影
        // （2.10.6 起退场固定 200ms，不再是 400ms 的指数尾巴）。
        // 留 0.30 的门限是给这一段叠合留余量 —— 浮条底沿 510 与进度条带 496..552 有
        // 14px 竖直交叠，浮条还很实的时候就让进度条跳出来，会看到两条轨道叠着。
        peekShown = suppress || visible || peekA > 0.30f

        // —— 3.0.1：进度条的接手 / 让位（见 [progressA]）——
        //
        // 让位是**同帧的**：浮条只要有一点点实（`peekShown` 或 alpha 还在 gate 以上），
        // 进度条这一帧就不许再有 alpha。淡出那 60ms 正是双实影的产地 —— 实测第一帧
        // `a=1.000 p=1.000` 同时成立（侧键驻留是瞬间满值的），两条轨全亮叠着。
        // 所以收不做缓动，只有「接手」才淡入：用户抱怨的是它硬跳出来，不是它消失。
        if (peekShown || peekA > PEEK_PROGRESS_GATE) {
            progressA = 0f
            progressFromA = 0f
            progressToA = 0f
            progressMoveAt = 0L
        } else {
            if (progressToA != 1f) {
                progressFromA = progressA
                progressToA = 1f
                progressMoveAt = now
            }
            val pt = if (progressMoveAt == 0L) 1f else ((now - progressMoveAt) / PROGRESS_IN_MS).coerceIn(0f, 1f)
            val pk = 1f - (1f - pt) * (1f - pt) * (1f - pt)
            progressA = progressFromA + (1f - progressFromA) * pk
            if (progressA > 0.996f) progressA = 1f
        }

        if (UiProbe.traceTiming) {
            peekTrace.add(
                "t=$now a=${"%.3f".format(peekA)} p=${"%.3f".format(progressA)} " +
                    "shown=${if (peekShown) 1 else 0} key=${peekDrawKey ?: peekKey ?: "-"} " +
                    "screen=${state.screen.name}"
            )
            // 退场已经走完（浮条 0、进度条满）→ 一次落盘，不每帧碰文件。
            if (peekTrace.size >= 512 || (!peekShown && peekA <= 0f && progressA >= 1f && peekTrace.size > 8)) {
                RunLog.append("debug", "[peekframe n=${peekTrace.size}]\n" + peekTrace.joinToString("\n"))
                peekTrace.clear()
            }
        }
    }

    /**
     * 只负责画：状态已被 [updatePeekHover] 推进过，这里读 `peekA` / `peekDrawKey`。
     */
    private fun drawPeekHover(state: VrUiState) {
        if (peekA <= 0f) return
        val drawKey = peekDrawKey ?: return
        val cx = if (drawKey == "volume") VOL_BTN_X else LUM_BTN_X
        // 档位：debug 给了 forceFraction 就画它，否则画真实设置值。
        // 2.9.11：亮度浮条读的是 **VR 自己那一档**（`vrBrightness`），与手机页的 App 亮度分开。
        val fraction = (UiProbe.forceFraction ?: when (drawKey) {
            "volume" -> state.settings.volume / 100f
            else -> state.settings.vrBrightness / 100f
        }).coerceIn(0f, 1f)
        val pillW = PEEK_W
        val pillTop = PEEK_TOP
        val left = cx - pillW / 2f
        // 稿 `.peek{opacity .16s ease-out; transform: translate(-50%,4px) → translate(-50%,0)}`。
        val k = 1f - (1f - peekA) * (1f - peekA) * (1f - peekA)
        val alpha = (k * 255f).toInt().coerceIn(0, 255)
        val dy = 4f * (1f - k)
        // 2.5.5-alpha3：**图层矩形必须和内容在同一个坐标系里给**。
        //
        // 原来先按「逻辑坐标」建图层、再 `stageApply` 把内容和坐标系一起换过去 ——
        // 图层矩形留在旧坐标系里，于是它和浮条画出来的位置只交叠一小块：
        // 整条 280×56 的胶囊被裁掉大半，屏幕上只剩中间那条中位线的一小截。
        // 实测帧（`probe:vol;0.44`）：`drawPeekPill` 里的探针日志照常打、`peekA=1.0`，
        // 但画面上一根线都没有 —— 画了，被裁了，不是「没画」。
        // 现在的顺序是「先换坐标系、再建图层、再画」：矩形与内容共享同一个变换，
        // 局部坐标 (-8,-30,288,90) 就是胶囊外扩阴影后的真实范围，不可能再错位。
        stageApply(UiGrid.DS, pillTop + dy, left)
        val layer = canvas.saveLayerAlpha(RectF(-8f, -30f, pillW + 8f, 56f + 34f), alpha)
        drawPeekPill(fraction, left, drawKey)
        canvas.restoreToCount(layer)
        stageRestore()
    }

    private fun drawPeekPill(fraction: Float, left: Float, key: String) {
        if (UiProbe.forceKey != null) {
            RunLog.append(
                "debug",
                "[peek] key=$key left=$left f=${"%.3f".format(fraction)} 轨道[${"%.1f".format(canvasX(PEEK_TRACK_L))},${"%.1f".format(canvasX(PEEK_TRACK_R))}]"
            )
        }
        // 稿 `0 16px 36px -14px rgba(0,0,0,.70)`：紧一点、只往下，别用 drawGlass 的
        // 模糊半径（它按圆角算，28 圆角会给到 66px，落成一团黑晕）。
        pillShadow.color = 0x59000000
        pillShadow.maskFilter = android.graphics.BlurMaskFilter(16f, android.graphics.BlurMaskFilter.Blur.NORMAL)
        canvas.save()
        canvas.clipOutPath(
            android.graphics.Path().apply { addRoundRect(RectF(0f, 0f, 280f, 56f), 28f, 28f, android.graphics.Path.Direction.CW) }
        )
        canvas.drawRoundRect(RectF(0f, 10f, 280f, 56f + 10f), 28f, 28f, pillShadow)
        canvas.restore()
        pillShadow.maskFilter = null

        // 2.5.2-alpha15：veil 原本是稿面 `rgba(128,128,128,.44)` 直落的裸字面量，绕过了
        // sceneVeil / floatVeil 这一层 —— 热调 `tools/tune_glass.sh float` 对它完全无效，
        // 而它恰恰是播放页用得最多的浮条。改走 sceneVeil(0x70808080)：在播放页
        // （非亮场景）结果与稿面逐位相同，亮场景才抬一档；调不透明度时也只换 alpha、色相不动。
        VisionShape.drawGlass(
            canvas, RectF(0f, 0f, 280f, 56f), 28f,
            veil = sceneVeil(0x70808080), ambientTop = 0x00000000, innerBottom = 0x1FFFFFFF,
            rimTop = FLOAT_RIM_TOP, rimBottom = 0x1FFFFFFF, shadow = 0,
            backdrop = backdrop
        )

        // 轨道：`.pk-trk` 左 16 / 上 24 / 208×8 / R4 / rgba(255,255,255,.22)
        //
        // 2.5.2-alpha33：**这三处白色原来写死在亮档里等于隐形**。亮档浮条走
        // `floatVeil` 的浅玻璃，白轨（22%）、白填充、白钮、白读数叠在浅玻璃上
        // 全看不见 —— 平面帧里就只剩一粒投影灰圈，用户说的「浮条只剩个钮」。
        // 改成按 `VrTheme.onLight` 取墨色：暗档维持原稿的白，亮档换成深墨。
        val track = RectF(PEEK_TRACK_L, 24f, PEEK_TRACK_R, 32f)
        // 2.5.5-alpha5：**滑块位置只认视线点**，与进度条 / 瞳距胶囊同一个口径
        // （见 `drawConsole` 与 `drawIpdPill` 的「滑块位置只认一处真源：视线点」）。
        // 原来这里画的是「已落的值」：准星压在 78% 时钮还停在 30%，读数也不动，
        // 用户看到的「滑块的位置和凝视的位置根本就不一样」就是这一行。
        // 分段项（音量 10 档 / 亮度 10 档）的差别只在**读数吸档**与轨道刻度，
        // 钮跟着准星走 —— 「差别只是有没有分段」，不是「能不能操作」。
        val gazeLocal = gazeLocalX()
            ?.takeIf { activeGazeTargetId == "adjTrack" }
            ?.coerceIn(track.left, track.right)
        val knobAt = gazeLocal ?: (track.left + track.width() * fraction.coerceIn(0f, 1f))
        // 取证：只有 `gaze:x;y` 钉住准星时才打，正常运行零开销。
        if (debugCursor != null) {
            android.util.Log.w(
                "GZPEEK",
                "knobAt=$knobAt gazeLocal=$gazeLocal target=$activeGazeTargetId " +
                    "track=[${canvasX(16f)},${canvasX(224f)}] cursor=${gazeCursor?.x},${gazeCursor?.y}"
            )
        }
        fill.color = VrTheme.onLight(0x38FFFFFFL, 0x1F000000L)
        canvas.drawRoundRect(track, 4f, 4f, fill)
        val filled = knobAt - track.left
        if (filled > 0.5f) {
            fill.color = VrTheme.onLight(0xFFFFFFFFL, 0xFF14161AL)
            canvas.drawRoundRect(RectF(track.left, track.top, track.left + filled, track.bottom), 4f, 4f, fill)
        }
        // 分段刻度：**不画**。稿 `.pk-n` 那 10 段刻度早前被用户否决（见
        // `tools/check_peek_parity.py` 的对账条目「浮条分段线」），这里只保留
        //「钮跟着准星走」这一条；读数吸档本身就说明了分段，不必在轨上再加刻度。
        // 凝视定位线：竖 2×28，压在轨道中点；画在钮之前，钮盖住中段只露上下两截。
        // 2.5.5-alpha6：`half` 必须**明显大于钮半径**（这里是 10）—— 原来写 10，
        // 与钮等半径，线整根被钮吃掉，用户看到的还是「只有一颗球」。现在上下各露 4。
        if (gazeLocal != null) gazeTick(knobAt, track.centerY(), 10f)

        // 中位线：`.pk-trk u` 左 50% / 上 −4 / 1.5×16 / rgba(0,0,0,.50)。稿里只有这一条。
        fill.color = VrTheme.onLight(0x80000000L, 0x59000000L)
        canvas.drawRect(RectF(track.left + track.width() / 2f - 0.75f, track.top - 4f,
            track.left + track.width() / 2f + 0.75f, track.top + 12f), fill)

        // 滑块：`.pk-knob` 20 白圆，圆心 = 准星在轨道上的 x（没在瞄这条时回落到值的 x）。
        val knobX = knobAt
        val knobY = track.top + 4f
        val charge = if (activeGazeTargetId == "adjTrack") gazeHoldProgress.coerceIn(0f, 1f) else 0f
        // 2026-12-09：稿 `.pk-knob` 的蓄力是**两件事**同时发生 —— 本体
        // `transform:scale(1 + p*.18)`，外加 `box-shadow:0 0 0 calc(p*6px)` 那圈淡白。
        // 原来这里把半径直接撑到 16（+60%），满格再叠一颗 r17 的大白盘，观感是
        // 「一颗球在膨胀」；稿是「滑块只涨一点点，外面亮一圈」。
        // 2026-12-09：稿 `.pk-knob`（`GazeReel-界面.html:497–504` + 脚本 2002–2020）：
        //   蓄力 —— 本体 `scale(1 + p*.06)`、外圈 `0 0 0 calc(p*6px)` rgba(255,255,255,.15)；
        //   落值 —— `.done` → `0 0 0 7px rgba(255,255,255,.22), 0 0 18px 2px rgba(...,.55)`，停 220ms。
        // 原来这行写的是 `1 + charge * .18`（把 `.posknob` 的 18% 搬到了浮条上，涨成一团球），
        // 而且没有 done 那一环 —— 用户说的「进度条动效没按定稿」有一半在这里。
        val adjDone = gazeDoneId == "adjTrack" && gazeFrameNow - gazeDoneAt < 220L
        val knobScale = 1f + charge * 0.06f
        val knobR = 10f * knobScale
        if (adjDone) {
            fill.color = VrTheme.onLight(0x26FFFFFFL, 0x1A000000L)
            canvas.drawCircle(knobX, knobY, 10f + 18f, fill)
            fill.color = VrTheme.onLight(0x38FFFFFFL, 0x26000000L)
            canvas.drawCircle(knobX, knobY, 10f + 7f, fill)
        } else if (charge > 0f) {
            fill.color = VrTheme.onLight(0x26FFFFFFL, 0x1A000000L)
            canvas.drawCircle(knobX, knobY, 10f + charge * 6f, fill)
        }
        fill.color = 0x66000000
        canvas.drawCircle(knobX, knobY + 1f, knobR + 0.8f, fill)
        fill.color = VrTheme.onLight(0xFFFFFFFFL, 0xFF14161AL)
        canvas.drawCircle(knobX, knobY, knobR, fill)

        // 读数：`.pk-val` 右 16 / 18px / #fff。稿音量读数 60、亮度 80，即百分比整数。
        val value = Math.round(fraction * 100f).toString()
        label(value, 264f, 34.5f,VrType.BODY,
            VrTheme.onLight(0xFFFFFFFFL, 0xFF14161AL), Paint.Align.RIGHT, shadow = VrTheme.mode != VrTheme.MODE_LIGHT)

        // 命中区：整条轨道（含胶囊内上下余量）→ AdjustAt，落档按准星 x 连续换算。
        // 向下探 34：稿 `.peek::before{inset -18px -30px -34px -30px}`，正好把命中区连到
        // 控制条顶（510 + 34 = 544 ≈ 546），准星从浮条滑到按键中途不会丢。
        // 2.5.2-alpha27：帧内轨道坐标（16…224）走 [canvasX]，与命中矩形同一套映射。
        //
        // 2.5.2-alpha33：**这里原来多算了一遍 left** —— `stageApply(…, innerX = left)`
        // 已经把漂移吃进 `hitDx`，再写 `canvasX(left + 16f)` 就等于把胶囊自身左边界
        // 又加了一次（54.7 设计像素 ≈ 108 画布像素）。于是命中带在图上的真实位置，
        // 值范围却整体右移一百多像素：准星压左边得到 0.5、压中间直接 clamp 成 1 ——
        // 用户看到的「只能调到 100、其余档位调不了」就是这一行。
        //
        // 现在值范围和命中矩形**同源**：都只取局部坐标，随 [VrAction.TrackAt]
        // 一起发布，不再依赖任何跨函数的 `pendingAdj*`。
        pendingAdjLeft = canvasX(PEEK_TRACK_L)
        pendingAdjRight = canvasX(PEEK_TRACK_R)
        pendingAdjKey = key
        if (UiProbe.adjX != null) {
            RunLog.append(
                "debug",
                "[peek] left=%.1f 轨道[%.1f, %.1f] 命中矩形[%.1f, %.1f]".format(
                    left, pendingAdjLeft, pendingAdjRight,
                    canvasX(PEEK_TRACK_L - 30f), canvasX(PEEK_TRACK_R + 30f)
                )
            )
        }
        // 命中区：整条轨道（含胶囊内上下余量）→ 带范围落档，按准星 x 连续换算。
        // 向下探 34：稿 `.peek::before{inset -18px -30px -34px -30px}`，正好把命中区连到
        // 控制条顶（510 + 34 = 544 ≈ 546），准星从浮条滑到按键中途不会丢。
        // 2.10.3：**浮条命中必须压过进度条，而且不许探进进度条那条带**。
        //
        // 原来 `top` 默认 false，命中表先来先得 —— 而进度条（`seekBar`，y 496..552）
        // 先于浮条注册。浮条命中矩形是 (-14,6)..(254,90)（落到画布 y 460..544），与进度条
        // 重叠 48 高、水平也整个包在它里面，于是「凝视浮条」有相当一段落点被判成 `seekBar`：
        // 拖的是播放进度；浮条同时因为 activeGazeTargetId 变成 seekBar 而在 600ms 后收起
        // —— 用户看到的正是「有时无法连续操作、有时被进度条干扰」。
        //
        // 两刀一起下：① `top = true`，浮条画在控制台上层，命中与视觉一致；
        // ② 下沿从 56+34 收到 56+2，只留 2 的容差，不再侵入 496 起的进度条带。
        addHit(
            "adjTrack", "凝视这一档落档",
            RectF(PEEK_TRACK_L - 30f, 24f - 18f, PEEK_TRACK_R + 30f, 56f + 2f),
            VrAction.TrackAt(key, canvasX(PEEK_TRACK_L), canvasX(PEEK_TRACK_R)),
            top = true
        )
        // 满格不再补一颗 r17 的大白盘：稿的峰值就是上面那圈 6px spread 走到头。
    }

    /**
     * 瞳距长胶囊：620×88 / R44，与 `.posbar` 同料。
     *
     * 局部坐标 0..620 × 0..88。顺序 `[−]44 → 轨道 274×8 → 读数 18px「62.0 mm」→
     * [+]44 → [步长]44 → [完成]44`，按键全部自绘（不用字符图标）。
     * 粗 / 微调沿用现状（粗 2.0 mm、微 0.5 mm），键面在粗调时高亮，与稿 `.hudbtn.on`
     * 的语义一致（当前模式可见），但形态是图标键。
     */
    /**
     * 瞳距面板（2026-12-10）。原来是 620×88 的浮条：一条读数 + 四颗 22 圆键，
     * 看得见数字、看不出在调什么，用户的原话是「只有提示，没有界面」。
     *
     * 现在按稿 `body .ipd` 走：682×320、标题 20、读数 52、轨道 32..650、端点 50/75、
     * 底部三键 160×70（-0.5 / +0.5 / 完成）。步长从「一枚认不出的圆键」改成
     * 读数右侧的一行小字，点它切换粗/微 —— 位置在读数旁边，语义自己就说明了。
     */
    /**
     * 瞳距面板（2026-12-10）。原来是 620×88 的浮条：一条读数 + 四颗 22 圆键，
     * 看得见数字、看不出在调什么 —— 用户的原话是「只有提示，没有界面」。
     *
     * 现在按稿 `body .ipd` 1:1 走：682×420、标题 25、读数 56、轨道 618×10 @206、
     * 端点 50/75 @244、底部「完成」160×70 @308 右对齐。
     * 稿上还有一枚「恢复默认」——代码没有对应的 reset 动作，画出来就是点不动的假键，
     * 所以这一枚不画（功能先落，键后补），步长切换挂到标题右侧那行小字上。
     */
    /**
     * 瞳距浮条（2026-12-11 返工）。上一版做成 682×420 的居中面板，正好把
     * 「边看边调」做没了：面板 150..570 压在画面主体上，用户看不到调的效果。
     *
     * 现在是 628×132 贴底一条：与控制台/进度条同一层语言（R26 玻璃、内距 28、
     * 读数 32、轨道 8 高、步进键 44 圆、完成 96×44），调的时候控制台整套收起，
     * 屏幕上只剩画面 + 这一条。命中区全部 ≥44（DPP §7.4 SP5 触控下限）。
     */
    /**
     * 瞳距浮条（2026-12-11 **定稿复刻**）。
     *
     * 数值全部取自稿 `GazeReel-界面.html` 的**声明值**（不是旧截图、不是估读），
     * 一个对象一条出处：
     * ```
     * body .ipd            left:326px top:560px 628×132 radius:26 z:62
     *                      background:rgba(24,26,32,.93)
     *                      inset 0 0 0 1px rgba(255,255,255,.14)
     *                      inset 0 1px 0 rgba(255,255,255,.30)
     *                      0 40px 90px -30px rgba(0,0,0,.86)   border:1px solid rgba(255,255,255,.14)
     * .ipd h3              left:28 top:14 font-size:18 weight:600 letter-spacing:.1px  color:--gf-fg(.96)
     * .ipdstep             left:84 top:17 font-size:14  color:--gf-fg3(.46)   ← 无强调色
     * .ipdval              left:28 top:44 b:32px/600  s:13px/--gf-fg3  gap:8px
     * .ipdtrack            left:150 top:76 268×8 radius:999
     *                      background:rgba(255,255,255,.13) inset 0 0 0 1.5px rgba(255,255,255,.16)
     * .ipdtrack i          #fff radius:999
     * .ipdends             left:150 top:94 width:268 space-between font-size:11 color:--gf-fg3(.46)
     * .ipdkey              top:68 44×44 radius:22 background:--gf-btn(.14) font-size:20/500 color:--gf-fg(.96)
     * #ipdDec / #ipdInc    left:434 / left:486
     * #ipdDone             left:504 top:14 96×44 radius:22 + .cbtn.on 底#f5f5f7 字#1a1a1f 19px/600 无描边
     * .ipdknob             18px #fff inset 0 0 0 1.5px rgba(0,0,0,.10) 0 4px 12px rgba(0,0,0,.45)
     * ```
     * 局部坐标 0..628 × 0..132（画布值 = 设计值 × DS）。玻璃用 [VisionShape.drawGlass]
     * ——它是全应用同一套材质（片库/设置/控制台都走它），这里只把**本浮条自己的**
     * veil 与两条边线按稿传进去，不动材质本身。
     *
     * 12-11 两次「按稿量出来的」修正（都是拿机侧转储和稿的 2× 渲染逐对象量出来的，
     * 不是估读）：
     * 1. `.ipd` 有 `border:1px`，CSS 里绝对定位子元素以 padding box 为准 —— 稿里
     *    `left:28` 实测落在 29。所以内容整体平移 1px，命中区跟着平移。
     * 2. 文字基线：稿是行盒定位（h3 的 normal 行高 24），本机 `label()` 直接给基线。
     *    逐条按**稿的实测墨心**换算（不走行盒公式，否则差 1~1.6px）：h3 34.6 /
     *    step 32.3 / 读数 72.0 / 端点 105.86 / 键心 +8.2 +8.9 / 完成 +8.9；
     *    字重 600 用 [typeSemi]（稿 600 档）、键字 500 用 [typeMedium]。
     * 3. 边线：稿的三层都在盒内（border .14 + inset ring .14 + 顶线 .30），而
     *    drawGlass 的 rim 是以路径为中心、外半圈被裁掉 —— 顶边偏亮 2.6×、底边消失。
     *    这条浮条改成自己画盒内边线，并给 drawGlass 传 rim=0。
     */
    private fun drawIpdCapsule(feedback: AdjustFeedback, fraction: Float, left: Float) {
        VisionShape.drawGlass(
            canvas, RectF(0f, 0f, 628f, 144f), 26f,
            veil = 0xEE181A20.toInt(),  // 稿 background:rgba(24,26,32,.93)
            ambientTop = 0x00000000,    // 稿没有顶部环境光
            innerBottom = 0x00000000,   // 稿没有底部内阴影
            rimTop = 0,                 // 边线改由本函数自己画（见下），不让材质再叠一层
            rimBottom = 0,
            shadow = 0x30000000, shadowDy = 20f,   // 稿 0 40px 90px -30px rgba(0,0,0,.86) 的近似
            backdrop = backdrop,
            // 12-11：drawGlass 常带一层 6% 的「整面提亮」(LIFT=0x10FFFFFF)。稿的 `.ipd`
            // 只有 veil + 两条内描边 + 投影，没有提亮层 —— 开着它同一块面板实测比稿亮
            // 14 级（机侧转储内部 lum 40，稿 26）。这里单独传 0，材质本身不动。
            lift = 0
        )

        // 边线：稿是 `border:1px solid var(--gf-edge)` = rgba(255,255,255,.14),
        // 外加 `inset 0 1px 0 rgba(255,255,255,.30)` 的 1px 顶高光 —— 两者都在**盒内**。
        // drawGlass 的 rim 是「以路径为中心」的 1.1px 描边：外侧一半被合成裁掉，顶边
        // 实测亮到 141（稿 92），底边整条消失（稿 54）。所以这条浮条按声明自己画：
        // 2px 描边压在同一路径上、裁到路径内 = 落在盒内的 1px 线。
        run {
            val shell = VisionShape.path(628f, 144f, 26f)
            fill.style = Paint.Style.STROKE
            fill.strokeWidth = 1f
            fill.color = 0x24FFFFFF.toInt()       // --gf-edge .14 → 22+0.14×233 = 55（稿 54）
            // border:1px：radius 25.5、线心 0.5 → 实占 0..1
            canvas.drawRoundRect(RectF(0.5f, 0.5f, 627.5f, 143.5f), 25.5f, 25.5f, fill)
            // inset 0 0 0 1px .14：再往里一圈 → 实占 1..2。稿的边实测就是 2 CSS px 厚
            // （左边缘连测 46/44/53/53 四级，底边 54/54/45/53），只画 1px 会显得薄一半。
            canvas.drawRoundRect(RectF(1.5f, 1.5f, 626.5f, 142.5f), 24.5f, 24.5f, fill)
            // inset 0 1px 0 .30：顶线同样落在 1..2，与内圈叠加 —— 稿顶线峰值实测 115，
            // 只叠 .14 是 55、只叠 .30 是 92，两圈一起上才是稿的样子。
            fill.style = Paint.Style.FILL
            fill.strokeWidth = 0f
            fill.color = 0x4DFFFFFF.toInt()
            canvas.save()
            canvas.clipPath(shell)
            canvas.drawRect(RectF(1f, 1f, 627f, 2f), fill)
            canvas.restore()
        }
        // `.ipd` 有 `border:1px solid`，CSS 里**绝对定位子元素以 padding box 为准** ——
        // 所以稿里 `h3 left:28` 实测落在 29。整组内容（含命中区）平移这 1px。
        canvas.save()
        canvas.translate(1f, 1f)

        // 基线不按行盒推，而是按**稿的实测墨心**反推：同一句字在两套字体下的墨心高度
        // 不同，行盒公式推出来的会差 1~1.6px（第一版就是这么偏高的）。
        // 标题：稿墨心 27.86，本机 18px/600 墨心在基线上 7.75 → 基线 35.61（减平移 1 = 34.6）
        // 12-11 复核：稿 `--gf-fg:rgba(255,255,255,.96)` = 0xF5。原先写 0xFA(.98)，
        // 墨心实测 250 而稿 246 —— 差的就是这 2/255 的 alpha，改回声明值。
        // 12-11 复核（二）：稿 `.ipd h3{letter-spacing:.1px}`，本机 Roboto 的「距」步进比
        // 稿宽 2.45px（「瞳 / 距」净空隙机侧 3.1 设计、稿 0.75）。`Paint.letterSpacing` 在这条
        // 绘制链上实测**不生效**：把 0.1em 改成 0.00556em 重建装机后，两图相对位移法量
        // 「距」位移 0.0px。所以不靠字距，按稿的墨位把两个字各摆一次：
        //   稿 瞳 墨左 29.7、距 墨左 47.45；本机 18px/600 墨左偏置 1.25（含 +1 平移）
        // 复测（平面转储 2×）：瞳 墨左 29.6、距 墨左 47.1、净空隙 1.25 设计（改前 3.1）。
        // 与稿残差 ≤0.5 设计 px —— 在 2× 图里不到 1 像素，属字形 AA 噪声，不再动。
        // 12-19 v4 定稿：第一行是「瞳距 · 轨道 · 读数」，标题移到左上、**不再有步长小字**
        // （粗/细两档各自成键，见下方四键）。标题 24px/600，`.t{top:16}`，行盒 24×1.2=28.8、
        // 墨高约 22.5 → 墨心 16+14 = 30，24px/600 的墨心在基线上约 10.3 → 基线 40.3。
        // 字距照旧逐字形摆（`Paint.letterSpacing` 在这条链上不生效，见上）。
        label("瞳", 28f, 40.0f, VrType.TITLE, 0xF5FFFFFF.toInt(), Paint.Align.LEFT, weight = 600)
        label("距", 51.65f, 40.0f, VrType.TITLE, 0xF5FFFFFF.toInt(), Paint.Align.LEFT, weight = 600)

        // `.v{right:28; top:12; align-items:baseline; gap:8}`：`mm` 贴右边，读数右对齐到它左边。
        // `b{32px/600; line-height:32}` → 墨心 12+16 = 28，32px/600 墨心在基线上 11.79 → 基线 39.8。
        // 与标题基线 40.3 齐平，正是稿里「两段字底对齐」的观感。
        val detail = feedback.detail.substringBefore(" · ")
        val num = detail.substringBefore(' ')
        val unit = detail.substringAfter(' ', "").ifBlank { "mm" }
        small.textSize = VrType.CAP
        val unitW = small.measureText(unit)
        label(unit, 599f, 40.0f, VrType.CAP, 0x75FFFFFF.toInt(), Paint.Align.RIGHT)
        // 量宽必须用同一个字面（600 档），否则按 Regular 量出来的宽度画 600，右边会错开
        small.typeface = typeSemi
        small.textSize = VrType.HEAD
        small.typeface = null
        label(num, 599f - unitW - 8f, 40.0f, VrType.HEAD, 0xFFFFFFFF.toInt(), Paint.Align.RIGHT, weight = 600)

        // `.trk{left:156; top:24; width:316; height:8}` → 156..472 × 24..32。
        // 156+316/2 = 314 = 628/2：稿把轨道**几何居中**放在整条上（用户点名过这条）。
        val track = RectF(156f, 24f, 472f, 32f)
        fill.style = Paint.Style.FILL
        fill.color = 0x21FFFFFF.toInt()          // background:rgba(255,255,255,.13)
        canvas.drawRoundRect(track, 4f, 4f, fill)
        // inset 0 0 0 1.5px rgba(255,255,255,.16) —— 稿里轨道有一圈内描边，之前漏了
        fill.style = Paint.Style.STROKE
        fill.strokeWidth = 1.5f
        fill.color = 0x29FFFFFF.toInt()
        canvas.drawRoundRect(
            RectF(track.left + 0.75f, track.top + 0.75f, track.right - 0.75f, track.bottom - 0.75f),
            3.25f, 3.25f, fill
        )
        fill.style = Paint.Style.FILL
        fill.strokeWidth = 0f
        val filledW = track.width() * fraction
        if (filledW > 0.5f) {                    // `.ipdtrack i`：#fff，宽度 = fraction
            fill.color = 0xFFFFFFFF.toInt()
            canvas.drawRoundRect(RectF(track.left, track.top, track.left + filledW, track.bottom), 4f, 4f, fill)
        }

        // 滑块：与进度条 `.posknob` 同一套动作 —— 视线进轨先**只画定位线**，
        // 触发凝视才搬滑块并原地充能（scale 1→1.18、外环 9p），落值一顿 1.14 停 420ms，
        // 中断回值位置。2026-12-21 改：瞳距是**分档**轨道（50.0–75.0 / 0.5 一步，共 51 档），
        // 竖线要落在「准星会调到的那一档」上，不能跟着准星漂。
        val gazingAdj = activeGazeTargetId == "adjTrack"
        val litAdj = gazeDoneId == "adjTrack" && gazeFrameNow - gazeDoneAt < 420L
        val adjHover = if (gazingAdj) {
            gazeLocalX()?.let {
                snapTrackX(
                    it.coerceIn(track.left, track.right), track.left, track.right,
                    (VrSettings.IPD_MAX_HALF - VrSettings.IPD_MIN_HALF) /
                        VrSettings.IPD_FINE_HALF + 1
                )
            }
        } else null
        val (knobX, adjTickX, adjP) = trackGaze(
            "adjTrack", track.left + track.width() * fraction, adjHover,
            if (gazingAdj) gazeHoldProgress else 0f, litAdj
        )
        val knobScale = if (litAdj) 1.14f else 1f + adjP * 0.18f
        val knobR = 9f * knobScale                    // `.ipdknob` 18px
        val knobCy = track.centerY()
        adjTickX?.let { gazeTick(it, knobCy, knobR) }
        // `0 0 0 calc(p*9px) rgba(255,255,255,.20)`：外扩环，滑块盖住圆心就是一圈
        if (adjP > 0f) {
            // 2.5.5-alpha6：蓄力环不能写死白色 —— 日间主题的白玻璃上等于没有
            //（用户报的「亮色主题充能完全看不出来」就是这个令牌的问题）。
            fill.color = VrTheme.onLight(0x33FFFFFFL, 0x26000000L)
            canvas.drawCircle(knobX, knobCy, knobR + adjP * 9f, fill)
        }
        // `0 4px 12px rgba(0,0,0,.45)`：向下 4、模糊 12
        fill.color = 0x73000000.toInt()
        fill.maskFilter = BlurMaskFilter(6f, BlurMaskFilter.Blur.NORMAL)
        canvas.drawCircle(knobX, knobCy + 4f, knobR, fill)
        fill.maskFilter = null
        fill.color = 0xFFFFFFFF.toInt()               // 面：#fff
        canvas.drawCircle(knobX, knobCy, knobR, fill)
        // inset 0 0 0 1.5px rgba(0,0,0,.10)
        fill.style = Paint.Style.STROKE
        fill.strokeWidth = 1.5f
        fill.color = 0x1A000000
        canvas.drawCircle(knobX, knobCy, knobR - 0.75f, fill)
        fill.style = Paint.Style.FILL
        fill.strokeWidth = 0f

        // `.ends{left:156; top:46; width:316; justify-content:space-between; font-size:12}`：
        // 两端刻度贴在轨道两端（左 156 左对齐、右 472 右对齐），12px 基线 46+12×0.8 = 55.6。
        label("50", 156f, 55.6f, VrType.CAP, 0x80FFFFFF.toInt(), Paint.Align.LEFT)
        label("75", 472f, 55.6f, VrType.CAP, 0x80FFFFFF.toInt(), Paint.Align.RIGHT)

        // 第二行：`.key{top:84; 44×44; radius:22; background:rgba(255,255,255,.14)}`
        // left 208 / 264 / 320 / 376 —— 键组 208..420，中心 314 = 整条中心（几何居中）。
        // 四个键直接分粗细：双双左 = 粗调 −，单左 = 细调 −，单右 = 细调 +，双双右 = 粗调 +。
        // 上一版只有一个「粗调 2.0mm」小字切档，用户要先切模式再调一步 —— 这正是要消掉的两步操作。
        val keys = listOf(
            Triple("«", RectF(208f, 84f, 252f, 128f), -1),
            Triple("<", RectF(264f, 84f, 308f, 128f), -1),
            Triple(">", RectF(320f, 84f, 364f, 128f), 1),
            Triple("»", RectF(376f, 84f, 420f, 128f), 1)
        )
        val fine = booleanArrayOf(false, true, true, false)
        for ((i, k) in keys.withIndex()) {
            val (_, box, dir) = k
            fill.color = 0x24FFFFFF.toInt()
            canvas.drawRoundRect(box, 22f, 22f, fill)
            // 图标是 20×20 视口居中：`70%` 宽的折线，尖端落在稿给的视口坐标上
            val tips = if (box.centerX() < 314f) {
                if (fine[i]) floatArrayOf(7.5f) else floatArrayOf(5f, 11f)
            } else {
                if (fine[i]) floatArrayOf(12.5f) else floatArrayOf(9f, 15f)
            }
            ipdChevron(box.centerX(), box.centerY(), tips, if (dir < 0) 1f else -1f)
            // 命中区按 DPP §7.4 SP5 撑到 46 高（44 视觉 + 上下各 1），左右同框
            addHit(
                "adjIpdKey$i", if (fine[i]) "细调" else "粗调",
                RectF(box.left + 1f, box.centerY() - 23f + 1f, box.right + 1f, box.centerY() + 23f + 1f),
                VrAction.Adjust("ipd", dir, coarseOverride = !fine[i]),
                lift = box, liftRadius = 22f
            )
        }
        // 注：`left` 已由调用方的 stageApply 落进画布变换，本函数只用局部坐标（0..628）

        // `#ipdDone{left:556; top:84; 44×44; radius:22; background:#f5f5f7}`
        // 从上一版的 96×44 文字按钮收成一个圆键，与四个步进键同一基线、贴右 28。
        val done = RectF(556f, 84f, 600f, 128f)
        addHit(
            "adjIpdDone", "完成",
            RectF(done.left + 1f, done.top + 1f, done.right + 1f, done.bottom + 1f),
            if (stateIpdTuning()) VrAction.StopIpdTuning else VrAction.DismissAdjust,
            lift = done, liftRadius = 22f
        )
        fill.color = VrTheme.AccentFill               // #F5F5F7（稿的 background）
        canvas.drawRoundRect(done, 22f, 22f, fill)
        // 勾：稿 20×20 视口 `M5 10.5 L8.5 14 L15 6`，stroke #14161a 2.2 圆头圆角
        run {
            val ox = done.centerX() - 10f
            val oy = done.centerY() - 10f
            val p = android.graphics.Path()
            p.moveTo(ox + 5f, oy + 10.5f)
            p.lineTo(ox + 8.5f, oy + 14f)
            p.lineTo(ox + 15f, oy + 6f)
            stroke.style = Paint.Style.STROKE
            stroke.strokeWidth = 2.2f
            stroke.strokeCap = Paint.Cap.ROUND
            stroke.strokeJoin = Paint.Join.ROUND
            stroke.color = VrTheme.OnAccent
            canvas.drawPath(p, stroke)
            stroke.strokeCap = Paint.Cap.BUTT
            stroke.strokeJoin = Paint.Join.MITER
        }

        canvas.restore()
        // 2.5.2-alpha27：值范围与命中矩形都先加回浮条自身的 left（这里是局部坐标，
        // 画布在调用方已经 translate 到 pillLeft），再走 [canvasX]。
        // 原来 `(left + track.left) * UiGrid.DS` 少了 STAGE_X/STAGE_K；命中矩形更漏了
        // left —— 眼距轨道整条因此偏了半个胶囊宽，值也落不到凝视点。
        // 2.5.2-alpha33：局部坐标就是局部坐标 —— 画布已经在 [drawAdjustFeedback] 里
        // 用 `stageApply(…, pillLeft)` 挪过了，`hitDx` 自带这一份漂移。
        // 原来这里写 `left + track.left`，等于把胶囊左边界又加一次（326 设计像素 ≈
        // 174 画布像素）：命中带整条右移近半个胶囊，值范围也跟着右移，瞳距只能往
        // 一个方向调。和音量浮条同一处病，同一处改。
        pendingAdjLeft = canvasX(track.left + 1f)
        pendingAdjRight = canvasX(track.right + 1f)
        pendingAdjKey = feedback.key
        if (UiProbe.adjX != null) {
            RunLog.append(
                "debug",
                "[adjust] left=%.1f track[%.1f, %.1f] 轨道[%.1f, %.1f]".format(
                    left, track.left, track.right, pendingAdjLeft, pendingAdjRight
                )
            )
        }
        addHit(
            "adjTrack", "凝视这一档落档",
            RectF(track.left + 1f, track.top - 17f, track.right + 1f, track.bottom + 23f),
            VrAction.TrackAt(feedback.key, canvasX(track.left + 1f), canvasX(track.right + 1f))
        )
    }

    private fun bar(cx: Float, cy: Float, w: Float, h: Float) {
        fill.color = 0xFFFFFFFF.toInt()
        canvas.drawRoundRect(RectF(cx - w / 2f, cy - h / 2f, cx + w / 2f, cy + h / 2f), h / 2f, h / 2f, fill)
    }

    private fun barV(cx: Float, cy: Float, w: Float, h: Float) {
        fill.color = 0xFFFFFFFF.toInt()
        canvas.drawRoundRect(RectF(cx - w / 2f, cy - h / 2f, cx + w / 2f, cy + h / 2f), w / 2f, w / 2f, fill)
    }

    /**
     * 瞳距步进键的折线（12-19 v4 稿）。视口 20×20、stroke 2、圆头圆角。
     *
     * `dir = +1` 时翼在尖端右侧（即向左的箭头），`-1` 相反。尖端坐标直接抄稿：
     * ```
     * a 粗调 −  M10 5 L5 10 L10 15 / M16 5 L11 10 L16 15   tips 5, 11
     * b 细调 −  M12.5 5 L7.5 10 L12.5 15                    tips 7.5
     * c 细调 +  M7.5 5 L12.5 10 L7.5 15                     tips 12.5
     * d 粗调 +  M4 5 L9 10 L4 15 / M10 5 L15 10 L10 15      tips 9, 15
     * ```
     * 双箭头两个尖端的间距是 6、单箭头正好居中偏 2.5 —— 不是「同一图标放大/缩小」，
     * 所以按尖端坐标逐个摆，不按比例缩放。
     */
    private fun ipdChevron(cx: Float, cy: Float, tips: FloatArray, dir: Float) {
        val ox = cx - 10f
        val oy = cy - 10f
        val p = android.graphics.Path()
        for (t in tips) {
            p.moveTo(ox + t + 5f * dir, oy + 5f)
            p.lineTo(ox + t, oy + 10f)
            p.lineTo(ox + t + 5f * dir, oy + 15f)
        }
        stroke.style = Paint.Style.STROKE
        stroke.color = 0xFFFFFFFF.toInt()
        stroke.strokeWidth = 2f
        stroke.strokeCap = Paint.Cap.ROUND
        stroke.strokeJoin = Paint.Join.ROUND
        canvas.drawPath(p, stroke)
        stroke.strokeCap = Paint.Cap.BUTT
        stroke.strokeJoin = Paint.Join.MITER
    }

    /** 双箭头（粗 / 微调）：两组 «« 的右向折线，间距由调用方给。 */
    private fun chevrons(cx: Float, cy: Float, gap: Float) {
        stroke.style = Paint.Style.STROKE
        stroke.color = 0xFFFFFFFF.toInt()
        stroke.strokeWidth = 2f
        val p = android.graphics.Path()
        for (k in -1..1 step 2) {
            p.moveTo(cx + k * gap / 2f - 3f, cy - 6f)
            p.lineTo(cx + k * gap / 2f + 3f, cy)
            p.lineTo(cx + k * gap / 2f - 3f, cy + 6f)
        }
        canvas.drawPath(p, stroke)
    }

    /**
     * 12-09：浮条进场/填充是**按帧推进**的（revealK / fillK 都读 SystemClock），
     * 但上传层只在「签名变了」时才重画。瞳距胶囊这种静止浮层签名一直不变，
     * 第一帧 alpha=0 之后就再也没有下一帧 —— 屏幕上看不见、转储也是空的。
     * 所以这里告诉上传层「动画还没走完，请继续画」。
     */
    fun animating(): Boolean {
        // 2026-12-09：确认后的「停在峰值 200ms + 淡出 300ms」必须每帧重画。
        // 这段里 `gazeProgress` 已经是 0、uiSignature 也不变，只靠 200ms 兜底
        // 刷新会只剩两三帧 —— 看着是「闪一下就没了」，不是淡出。
        if (gazeDoneId != null &&
            SystemClock.elapsedRealtime() - gazeDoneAt < GAZE_HOLD_MS + GAZE_FADE_MS
        ) return true
        // 3.0.1：**浮条与进度条的缓动必须逐帧推进**。
        //
        // 这两个量都不在 `uiSignature` 里，上传层于是只在「签名变了或 1s 兜底」时重画。
        // 2.10.6 把浮条进出改成定长缓动，曲线是对的 —— 但实测退场那 200ms 里只被画到
        // 两三帧（采样间隔 1050ms），屏幕上就是「透明度一帧跳一档」，正是用户反复说的
        // 「像透明度在闪」。缓动没人推进，等于没缓动。
        val peekNow = SystemClock.elapsedRealtime()
        if (peekA != peekToA) return true
        if (progressA != progressToA) return true
        if (peekNow - peekMoveAt < PEEK_OUT_MS.toLong() + 24L) return true
        if (progressMoveAt != 0L && peekNow - progressMoveAt < PROGRESS_IN_MS.toLong() + 24L) return true
        if (currentState?.feedback == null) return false
        val now = SystemClock.elapsedRealtime()
        return now - adjRevealAt < 220L || now - fillAnimAt < 260L
    }

    private fun stateIpdTuning(): Boolean = currentState?.ipdTuning == true

    /**
     * V2.8：片库从「三张卡」改成「一页 8 格」。
     *
     * 设计文档第 408 行把「一次只露三张卡、摇头翻 1 部」列为必须解决的问题，
     * 第 528 行给出答案「摇头翻页从 1 部改为 10 部一页」，第 471 行要求顶部常驻位置感。
     *
     * 三处结构性改动：
     * 1. alpha43 订正：这条「2×4 让正中落在十字缝」在 V2.50 换三栏后就失效了，
     *    现已改成 3 列 × 4 行（见 `VrUiState.PAGE_SIZE` 注释）。防误开由
     *    `gazeArmed` 上膛 + `GazeDetector.mustLeave` 承担，不靠格子排布。
     * 2. 顶部那三个假 tab（点下去只说「V1 接入」）换成真能用的上一页 / 下一页，
     *    目标数不变，假功能变真功能（08.2 第 06 条同一思路）。
     * 3. 每格直接就是「播放这一部」的目标，不再需要先选中、再凝视中间的「打开」。
     */
    /**
     * V2.43：按 SKYBOX 的视觉语言重做片库，但**不照抄它的三栏**。
     *
     * SKYBOX 是 Quest 手柄/指针，右栏那些小条目点得到；我们是凝视 + 一个触发键，
     * 把两块侧栏塞到视野边缘等于把二十个小目标放在余光里停 600ms，误触率会很难看。
     * 所以只留左边一栏（188px ≈ 11°，五个大目标），右栏那种历史列表用卡片角标表达。
     *
     * 三条来自稿子、与可读性直接相关的改动：
     * 1. 名字写在海报**外面**（原来压在渐变条上，17px 字只有 1° 高）；
     * 2. 悬停整卡放大 5%、名字变白加粗、描边强调色；
     * 3. 底栏不再摆四个纯文字按钮，只留页码 / 进度点 / 一句提示。
     */
    /**
     * 片库页三个读数的低频打点（items / 片库总数 / 未隐藏片库数）。
     *
     * 空态分四支全靠这三个数，出了问题只看画面分不清「拿到的片库数是 0」还是
     * 「分支写错」——2.7.3-alpha3 排「删了片库仍显示未发现影片」时就卡在这里。
     */
    private var libProbe = ""

    private fun probeLibrary(state: VrUiState) {
        val line = "lib items=${state.items.size} src=${state.sourceCount} en=${state.enabledSourceCount}"
        if (line != libProbe) {
            libProbe = line
            RunLog.append("VrUiLayer", line)
        }
    }

    private fun drawLibrary(state: VrUiState) {
        probeLibrary(state)
        val pageCount = state.pageCount
        val page = state.page.coerceIn(0, pageCount - 1)

        canvas.save()
        // 2.5.2-alpha23：**回到设计稿的舞台比例**。
        // 稿的舞台是 1920×1080，`.win` 是 1280×720 摆在 (320,180) —— 也就是面板占舞台
        // 2/3、四周各留 1/6。应用里画布 1024×576 恰好等于面板包围盒，于是面板铺满整张
        // 纹理：四角正好压在纹理边缘，进 VR 直接被镜片圆形视口切掉，畸变再把那条边拉成
        // 阶梯 —— 实测截图里根本没有可见的圆角，之前所有「改圆角」的改动都落在视野外。
        // 这里把面板缩到画布的 2/3 并居中，四角回到视野内；命中换算同步带上这一步。
        //
        // 2.5.2-alpha26：变换与命中换算统一走 [stageApply] —— 设置页原来漏了这一步，
        // 1280×720 × 0.8 正好等于整张画布，sheet 铺满纹理、右侧整列卡片在画布外。
        // 现在页面只能从这里进画布坐标，不再各写一份。
        stageApply(LIB_S, LIB_OY)

        // 稿 `.win`：1280×720、圆角 46。
        panel(RectF(0f, 0f, 1280f, 720f), 46f)

        // 稿 `.side{width:260;border-radius:46px 0 0 46px;background:var(--sidebg)}`
        // 2.5.2-alpha20：左栏背景必须**跟着窗口圆角裁**。原来是一条 0..720 的直角矩形，
        // 直接压过 `.win` 的 46 圆角，弧外那小块多出一层 30% 的黑 —— 亮背景下就是
        // 「圆角外露黑直角」（转储实测：弧外 α94~106，弧内 α245，一步 150 的台阶）。
        canvas.save()
        canvas.clipPath(VisionShape.path(1280f, 720f, 46f))
        // 2.9.6：左栏也是「面」，跟透明度档；右缘那条 1px 分隔线本身不乘（它是发丝线）。
        fill.color = VrTheme.dim(VrTheme.onLight(0x4D04060A, 0x140A0E16))
        canvas.drawRect(0f, 0f, 260f, 720f, fill)
        fill.color = VrTheme.onLight(0x21FFFFFF, 0x1A0A0E16)
        canvas.drawRect(259f, 0f, 260f, 720f, fill)
        canvas.restore()

        drawLibraryRail(state)
        drawResumeRow(state)

        // 稿 `.nav{height:92;padding:0 36}` + `h2{25/600}`：实测行盒 296,29.5,100.41×33。
        val stack = state.currentStack
        val root = state.cabinets.firstOrNull { it.sourceId == state.cabinet }?.label ?: "片库"
        val title = when {
            stack != null -> stack.label
            state.showingStacks -> "$root · ${state.stacks.size} 个集合"
            else -> "全部影片"
        }
        // 稿 `.nav h2` 是 600 字重。安卓上 DEFAULT_BOLD(700) 明显比稿子粗一圈，
        // sans-serif-medium 才是同一档；标题类一律走 medium。
        // 2.5.5-alpha10 按稿 `visionos-stack-detail-sample.html` B 帧：集合内页头左侧加一枚 36 圆钮。
        // 原来进了集合只剩一个集合名，左栏那格又写着「全部片源」—— 字面是"换片源"、动作是
        // CloseStack（退出集合），用户看不出那是"上一级"，实际效果是进得去、不知道怎么出来。
        val inStack = state.currentStack != null
        val titleX = if (inStack) 344f else 296f
        if (inStack) {
            val back = RectF(296f, 28f, 332f, 64f)
            addHit(
                "libBackAll", "全部影片", RectF(back), VrAction.CloseStack,
                lift = RectF(back), liftRadius = 18f
            )
            val hot = gazeHot("libBackAll")
            fill.color = if (hot) VrTheme.onLight(0x33FFFFFF, 0x240A0E16)
            else VrTheme.onLight(0x1AFFFFFF, 0x120A0E16)
            canvas.drawCircle(back.centerX(), back.centerY(), 18f, fill)
            glyph(Glyph.CHEVRON_LEFT, back.centerX() - 1f, back.centerY(), 13f, C_TEXT, 2.2f)
        }
        medium.textSize = LIB_FS_SECTION
        mediumLabel(
            // 2.5.3-alpha2：宽度从 700 收到 430 —— 头行右侧让出 174 给「重扫 / 排序 / 筛选 / 场景」
            // 那组 chip（x 768..942）。原来 700 宽会被这组盖住，长集合名直接压在按钮上。
            // 集合内标题从 344 起，可用宽同减 48。
            ellipsize(title, 386f - (titleX - 296f), medium), titleX,
            // 2.8.10：稿面 25 → 令牌 TITLE 36。行盒同比放大到 (18, 44)，基线仍落在头行中线上。
            baselineIn(18f, 44f, medium), LIB_FS_SECTION, C_TEXT
        )

        // 稿 `.vs` / `.lv`：两条 90 宽胶囊里装两枚圆钮，高 44，组间 20，右缘 1200。
        //
        // 2.5.3-alpha2：头行左半段（标题右缘 726 → 原胶囊左缘 962，空 236）新挂一组四个
        // 高频键：重扫 / 排序 / 筛选 / 场景。用户原话「片库是高频率界面，标题栏留白可以放
        // 其它按钮，减少进设置的几率」；另加一条「场景切换：凝视之后在按钮下面显示场景列表」。
        //
        // 2.5.5-alpha10（2026-12-19）：横向 padding 4 → 2。原来组是 44 高、横向留 4、纵向留 2，
        // 端部半圆圆心距端 22、按钮圆心距端 24，两个圆不同心 → 圆钮到容器边缘的缝在 4~7 之间
        // 变化，看着就是「两侧不等距」（用户原话）。改成 2 之后：按钮圆心距端 = 2 + 20 = 22
        // = 容器端半圆圆心，处处等距 2，也正好等于纵向 2 和按钮之间的 2。
        // 组宽随之 174/132/90 → 170/128/86；保持组间缝 20 与右缘 1200，从左往右整排 +8。
        //
        // 2.8.11：枚径 40 → 48（图标 19 → 24）、条高 44 → 56，三组宽度按「2 + 48 + 2 + … + 2」
        // 重算成 202 / 152 / 102，组间缝仍 20、右缘仍 1200 → 整排左缘 776 → 704。
        // 标题可用宽随之 430 → 386（296 + 386 = 682，离第一组 704 还有 22 的空档）。
        libPill(704f, 202f)
        libraryTool(
            "libRescan", "refresh", 706f, active = false, action = VrAction.RescanLibrary
        )
        libraryTool(
            "libSort", "sort", 756f,
            // 菜单开着算选中；排序不是默认档也算 —— 左栏撤掉筛选那一行之后，
            // 「现在这个库被筛过/排过」必须有一处可见，否则用户看不出自己动过什么。
            active = state.libMenu == "sort" ||
                state.settings.librarySortIndex != VrSettings.LIBRARY_SORT_DEFAULT,
            action = VrAction.ToggleLibMenu("sort")
        )
        libraryTool(
            "libFilter", "filter", 806f,
            active = !state.filter.isDefault, action = VrAction.OpenFilter
        )
        libraryTool(
            "libScene", "scene", 856f, active = state.libMenu == "scene",
            action = VrAction.ToggleLibMenu("scene")
        )

        // 2.5.2-alpha23：**视图/明暗这组整组左移 44**（右缘 1244 → 1200）。稿的 `.win` 是
        // `border-radius:46px;overflow:hidden`，而胶囊右缘 1244、纵向 24..68 正好压在
        // 右上角圆弧上 —— 几何上第 1223 px 之外就是面板外了，太阳/月亮那两枚被圆角
        // 切掉一截（用户原话「片库右上角的那些按钮看起来被裁切了」）。
        // 这是稿面自身的越界，按 DPP 偏差登记：保持 5 枚按钮与 16 间距，整组内缩，
        // 保证任何一枚都不跨到弧线外。改动后调试坐标 libLookDark ≈ 930,36、libLookLight ≈ 972,36。
        libPill(926f, 152f)
        // 2.5.5-alpha8：三枚键改成「点谁进谁」（[VrAction.SetLibraryView]）。原来三枚都发
        // Toggle，从海报墙点「卡片格」会落到列表 —— 点谁没进谁。
        libraryTool(
            "libViewList", "list", 928f, active = state.libraryList,
            action = VrAction.SetLibraryView(VrSettings.LIBRARY_VIEW_LIST)
        )
        libraryTool(
            "libViewGrid", "grid4", 978f, active = !state.libraryList && !state.libraryPoster,
            action = VrAction.SetLibraryView(VrSettings.LIBRARY_VIEW_GRID)
        )
        // 2.5.2-alpha15：第三档「海报墙」。1408 行起是竖版 2:3 卡网格。
        libraryTool(
            "libViewWall", "wall", 1028f, active = state.libraryPoster,
            action = VrAction.SetLibraryView(VrSettings.LIBRARY_VIEW_POSTER)
        )
        libPill(1098f, 102f)
        libraryTool("libLookDark", "moon", 1100f, active = state.look != ThemeStore.LIGHT, action = VrAction.CycleLook)
        libraryTool("libLookLight", "sun", 1150f, active = state.look == ThemeStore.LIGHT, action = VrAction.CycleLook)

        // 2.5.5-alpha10 按稿 `visionos-library-empty-sample.html`：空态只说结论 + 给一个出口。
        // 原来每种空态都挂一行灰色说明（「凝视侧栏『切换片库』添加…」「筛的是：近一周 · 短片 · 时长」），
        // 用户判「在做 UI 不是写文章」，两行说明全删，标题与按钮作为一组垂直居中在内容区 110..632。
        // 水平方向：内容区是 260 宽侧栏右侧的 296..1244，中心 770 —— `centerTextD` 默认的 640
        // 是整张 1280 面的中心，用它会让整块内容明显偏左（实拍比稿偏了约 130 设计）。
        val libCx = 770f
        // 2.7.3-alpha3：**准星不吃字**。
        // 以上所有空态都按「标题 300 / 副行 340 / 按钮 372..424」排，而准星恒在面板正中心
        // (640, 360)、画一圈约 342..378 —— 副行和按钮顶正好长在准星上，实拍是准星穿过
        // 文字、压住按钮。空态这时候用户唯一能做的就是盯按钮，准星却和它重叠。
        // 现在改成**上下夹住准星**：标题在上、按钮在下，中间留一条 342..378 的空带。
        if (state.items.isEmpty()) {
            val cur = state.currentItem()
            if (cur != null) {
                // 2.8.10：标题 25 → 令牌 TITLE 36、副行 20 → 令牌 SMALL 24；基线随字高重排
                // （280 / 330），按钮仍落在 388..450，准星那条 342..378 的空带不动。
                centerTextD("片库为空", 280f, LIB_FS_SECTION, C_TEXT, x = libCx)
                small.textSize = LIB_FS_HINT
                centerTextD("正在播放：" + ellipsize(cur.title, 560f, small), 330f, LIB_FS_HINT, C_MUTED, x = libCx)
                val bw = btnWidth("返回播放")
                button(
                    id = "resumeBig",
                    label = "返回播放",
                    rect = RectF(libCx - bw / 2f, 388f, libCx + bw / 2f, 450f),
                    action = VrAction.ResumePlayback,
                    highlighted = true,
                    sub = null,
                    hitRect = RectF(libCx - bw / 2f, 388f, libCx + bw / 2f, 450f),
                    ink = VrType.BODY
                )
            } else if (state.sourceCount == 0) {
                // 一个片库都没有：VR 里没有「＋ 添加片库」，所以别给动作，只给下一步去哪。
                // 原来这一支和「片库是空的」共用「未发现影片 + 重新扫描」，那颗按钮点下去
                // 什么也不会发生——没有片库，扫的无非是空。
                // 说法取自 copy-rules.md 唯一说法表「先加一个片库 → 尚未添加片库」。
                centerTextD("尚未添加片库", 280f, LIB_FS_SECTION, C_TEXT, x = libCx)
                small.textSize = LIB_FS_HINT
                centerTextD("在手机首页点「＋ 添加片库」", 330f, LIB_FS_HINT, C_MUTED, x = libCx)
            } else if (state.enabledSourceCount == 0) {
                // 片库加过、全被隐藏：状态不同，出口也不同（重新扫描不会让隐藏的片子出现）。
                centerTextD("片库都被隐藏了", 280f, LIB_FS_SECTION, C_TEXT, x = libCx)
                small.textSize = LIB_FS_HINT
                centerTextD("在手机首页把片库取消隐藏", 330f, LIB_FS_HINT, C_MUTED, x = libCx)
            } else {
                centerTextD("未发现影片", 280f, LIB_FS_SECTION, C_TEXT, x = libCx)
                // 2.8.9：宽度随「重新扫描」实测给，写死 144 会被截成「重新扫…」。
                val rw = btnWidth("重新扫描")
                button(
                    id = "rescanEmpty",
                    label = "重新扫描",
                    rect = RectF(libCx - rw / 2f, 388f, libCx + rw / 2f, 450f),
                    action = VrAction.RescanLibrary,
                    highlighted = true,
                    sub = null,
                    hitRect = RectF(libCx - rw / 2f, 388f, libCx + rw / 2f, 450f),
                    glow = false,
                    ink = VrType.BODY
                )
            }
            stageRestore()
            return
        }

        if (!state.showingStacks && state.visibleItems.isEmpty()) {
            centerTextD("无匹配内容", 280f, LIB_FS_SECTION, C_TEXT, x = libCx)
            val cw = btnWidth("清除筛选")
            button(
                id = "clearFilterEmpty",
                label = "清除筛选",
                rect = RectF(libCx - cw / 2f, 388f, libCx + cw / 2f, 450f),
                action = VrAction.ResetLibraryView,
                highlighted = true,
                sub = null,
                hitRect = RectF(libCx - cw / 2f, 388f, libCx + cw / 2f, 450f),
                glow = false,
                ink = VrType.BODY
            )
            stageRestore()
            return
        }

        val start = page * state.perPage
        if (state.showingStacks) {
            for (slot in 0 until state.perPage) {
                val st = state.stacks.getOrNull(start + slot) ?: break
                val hover = gazeHot("stack:" + st.key)
                // 集合也要跟着视图档走：之前这里不判 libraryList，
                // 切到列表后集合仍铺四列卡面，看起来像没切换。
                if (state.libraryPoster) {
                    // 2.5.5-alpha5：集合跟着视图档一起换形态。
                    val left = LIB_WALL_LEFT[slot % VrUiState.WALL_COLS]
                    val top = LIB_WALL_TOP[slot / VrUiState.WALL_COLS]
                    wallStack(
                        st, RectF(left, top, left + LIB_WALL_W, top + LIB_WALL_H), hover = hover
                    )
                } else if (state.libraryList) {
                    val left = LIB_LIST_LEFT[slot % 2]
                    val top = LIB_LIST_TOP[slot / 2]
                    stackRow(st, RectF(left, top, left + 466f, top + 82f), hover = hover)
                } else {
                    val left = LIB_LEFT[slot % 4]
                    val top = LIB_TOP[slot / 4]
                    stackCard(st, RectF(left, top, left + 225f, top + 168f), hover = hover)
                }
            }
        } else {
            val items = state.visibleItems
            for (slot in 0 until state.perPage) {
                val index = start + slot
                val item = items.getOrNull(index) ?: break
                val id = "cell" + index
                val resume = state.progress[mediaKeyOf(item)]?.takeIf { !it.finished && it.positionMs > 0L }
                val ratio = resume?.let { r ->
                    item.durationMs.takeIf { d -> d > 0L }?.let { d -> (r.positionMs.toFloat() / d).coerceIn(0f, 1f) }
                }
                val badge = resume?.let { "续 " + formatTime(it.positionMs) }
                if (state.libraryPoster) {
                    val left = LIB_WALL_LEFT[slot % VrUiState.WALL_COLS]
                    val top = LIB_WALL_TOP[slot / VrUiState.WALL_COLS]
                    wallCard(
                        id = id, item = item,
                        rect = RectF(left, top, left + LIB_WALL_W, top + LIB_WALL_H),
                        action = VrAction.OpenMedia(item.id), badge = badge,
                        unsupported = mediaKeyOf(item) in state.unsupportedKeys,
                        current = item.id == state.currentMediaId,
                        hover = gazeHot(id), progress = ratio
                    )
                } else if (state.libraryList) {
                    val left = LIB_LIST_LEFT[slot % 2]
                    val top = LIB_LIST_TOP[slot / 2]
                    cellRow(
                        id = id, item = item, rect = RectF(left, top, left + 466f, top + 82f),
                        action = VrAction.OpenMedia(item.id), badge = badge,
                        unsupported = mediaKeyOf(item) in state.unsupportedKeys,
                        current = item.id == state.currentMediaId,
                        hover = gazeHot(id), progress = ratio
                    )
                } else {
                    val left = LIB_LEFT[slot % 4]
                    val top = LIB_TOP[slot / 4]
                    cellPoster(
                        id = id, item = item, rect = RectF(left, top, left + 225f, top + 168f),
                        action = VrAction.OpenMedia(item.id), badge = badge,
                        unsupported = mediaKeyOf(item) in state.unsupportedKeys,
                        current = item.id == state.currentMediaId,
                        hover = gazeHot(id), progress = ratio
                    )
                }
            }
        }

        // 稿 `.pager{bottom:22;gap:14;justify-content:center}`，`.pb2` 44 圆、图标 17。
        // 2.5.5-alpha10：**单页时不画这一组**。只有一页时两枚钮永远是禁用态，画出来既没有
        // 用武之地，又会被读成"按钮坏了"（用户问的就是这个："圆形根本看不出来"——
        // 一半是配色太暗，另一半是它本来就不该出现）。有消息时仍占底栏，居中一行。
        val pagerTop = 720f - 22f - 44f
        small.textSize = LIB_FS_SUB
        val footMsg = state.message
        // 2.5.5-alpha10：**单页时不画这一组**。只有一页时两枚钮永远是禁用态，画出来既没有
        // 用武之地，又会被读成"按钮坏了"（用户问的就是这个："圆形根本看不出来"——
        // 一半是配色太暗，另一半是它本来就不该出现）。有消息时仍占底栏，居中一行。
        // 2.5.5-alpha10：单页**也不再补一行「第 1 / 1 页」**。中途试过让它恒定存在（换页时文字不挪位），
        // 用户否掉：片数只有重扫才会变，1 页是常态，为一次罕见切换常挂一行废话不值。
        // 所以底栏的规则是：多页 → 一组钮 + 页码；有消息 → 一行消息；其余不画。
        if (pageCount > 1 || footMsg != null) {
            val mid = footMsg ?: "第 " + (page + 1) + " / " + pageCount + " 页"
            // 2.8.10：页码 16 → 令牌 SMALL 24。**先设字号再量宽**——原来量的时候 small 还
            // 停在上一个调用点的字号，量出来的宽度与真正画出来的字不是一个尺寸，
            // 页码一长（「第 10 / 12 页」）就会把右侧翻页钮挤偏。
            small.textSize = LIB_FS_HINT
            val textW = small.measureText(mid)
            val ink = if (footMsg != null) C_ACCENT else VrTheme.onLight(0x9EFFFFFF, 0x9E0A0E16)
            if (pageCount > 1) {
                // 组心 770（内容区中心），不是画布心 640。
                val x0 = 770f - (44f + 14f + textW + 14f + 44f) / 2f
                pagerButton("libPrev", x0, pagerTop, Glyph.CHEVRON_LEFT, VrAction.PageFlip(-1), page > 0)
                // 稿 `.pn` 行盒 665.5 + 21：文字墨迹落在 670..686，基线 686。实测按 681 落笔
                // 会比稿子高 3px（安卓 CJK 度量），所以取 top + 30。
                label(mid, x0 + 44f + 14f, pagerTop + 30f, LIB_FS_HINT, ink, Paint.Align.LEFT)
                pagerButton(
                    "libNext", x0 + 44f + 14f + textW + 14f, pagerTop, Glyph.CHEVRON_RIGHT,
                    VrAction.PageFlip(1), page < pageCount - 1
                )
            } else {
                label(mid, 770f, pagerTop + 30f, LIB_FS_HINT, ink, Paint.Align.CENTER)
            }
        }

        // 2.5.3-alpha2：头行 chip 的下拉菜单画在**最后**。它落在 76..268 这一段，
        // 正是网格第一行（LIB_TOP[0] ≈ 108）的地盘；先画会被卡片盖住，
        // 所以这一句必须在所有格子之后、stageRestore() 之前。
        if (state.libMenu.isNotEmpty()) drawLibMenu(state)

        stageRestore()
    }

    /**
     * 2.5.3-alpha2：片库头行 chip 的下拉菜单。
     *
     * 用户的诉求原话：「增加一个场景切换，凝视之后在这个按钮下面显示场景列表」。
     * chip 只有 40×36，四个场景名（起居厅 / 放映厅 / 夜露天台 / 暗室）塞不进去，
     * 所以在点开的那个 chip 正下方挂一张 176 宽的玻璃小卡，一行一项、行高 34。
     *
     * 位置不另抄左边距：右缘对齐那组 chip 的胶囊右缘（942），左缘由宽度反算；
     * 顶边是胶囊底 68 + 8。菜单内容与「设置 · 画面」里那张背景表**同一份数据**
     * （`PanoSky.backdrops()`），强调的那一项是 `backdropOf(envInView, panoIndex)`
     * 算出来的当前值 —— 两处只要有一处口径变了，另一处会立刻不一致。
     */
    private fun drawLibMenu(state: VrUiState) {
        val items: List<Triple<String, VrAction, Boolean>> = when (state.libMenu) {
            "scene" -> {
                val cur = com.gazereel.vr.render.PanoSky.backdropOf(
                    state.settings.envInView, state.settings.panoIndex
                )
                com.gazereel.vr.render.PanoSky.backdrops().mapIndexed { i, item ->
                    Triple(item.first, VrAction.PickBackdrop(i), i == cur)
                }
            }
            "sort" -> VrSettings.SORT_LABELS.mapIndexed { i, name ->
                Triple(name, VrAction.SetFilterSort(i), i == state.settings.librarySortIndex)
            }
            else -> return
        }
        val w = 176f
        // 稿 `visionos-libmenu-sample.html`：`.menu{width:176;padding:6;radius:22}`、
        // `.mi{height:40;radius:12;padding-left:18;font:16}`、`.ck{14×14;right:14}`。
        val rowH = 40f
        val pad = 6f
        val top = 76f
        val left = 942f - w
        val h = pad * 2f + rowH * items.size
        // 材质用**卡片**那一档而不是玻璃 `surface()`：这张菜单是压在格子上的浮层，
        // 半透明会把下面卡片的标题（第一版实测「Movies / 18 部」）透出来，读成「菜单糊了」。
        // 与设置页分段控件同一套：CARD_FACE + 1px 亮边。
        // 2.5.5-alpha10：面色不能用 CARD_FACE (#28282D)。它在暗场景下和片库板（≈#1E2128
        // 家族）几乎同色，菜单糊进卡片里；稿 `.menu` 是 panel + 8.5% 白 = #313438（R49）。
        // 取 #3B3E45（R59）—— 比稿略亮一档，因为我们的板本身比稿亮。
        // 注意：**不要拿 dump 的量值调这个色**。dump 是 UI 层单独合成在纯白底上，板 60%
        // 透明会把底透成 R56 灰，量出来的差值和真机不是一回事（要量用 screencap 拍场景）。
        VisionShape.drawMatte(
            canvas, RectF(left, top, left + w, top + h), 22f,
            VrTheme.onLight(0xFF3B3E45, 0xFFFFFFFF), 0,
            VrTheme.onLight(0x0C000000, 0x140A0E16)
        )
        items.forEachIndexed { i, item ->
            val name = item.first
            val action = item.second
            val on = item.third
            val rowTop = top + pad + rowH * i
            val rect = RectF(left + pad, rowTop, left + w - pad, rowTop + rowH)
            val id = "libMenu:" + state.libMenu + ":" + i
            val hot = gazeHot(id)
            if (on || hot) {
                fill.color = if (on) {
                    VrTheme.onLight(0x1AFFFFFF, 0x140A0E16)
                } else {
                    VrTheme.onLight(0x14FFFFFF, 0x0E0A0E16)
                }
                canvas.drawRoundRect(rect, 12f, 12f, fill)
            }
            val ink = if (on) C_TEXT else VrTheme.onLight(0xB3FFFFFF, 0xB30A0E16)
            medium.textSize = VrType.SMALL
            mediumLabel(name, left + 18f, baselineIn(rowTop + 4f, rowH - 4f, medium),VrType.SMALL, ink)
            if (on) {
                // 2.5.5-alpha10：对勾按稿的 14×14、右内距 14 摆（原来 12px、右 26）。
                // 折线按 16 视口的 `.ck` 路径等比 0.875 缩放，相对中心 (8,8) 取点。
                val cx = left + w - 14f - 7f
                val cy = rowTop + rowH / 2f
                // 稿 `.ck` 走 `stroke="currentColor"`，而 `.mi.on` 的字色是白 ——
                // 对勾跟文字同色。首拍写成深色（onLight 的 dark 分支）在 10% 白底上
                // 等于看不见，这里改回 C_TEXT。
                stroke.color = C_TEXT
                stroke.style = Paint.Style.STROKE
                stroke.strokeWidth = 1.9f
                stroke.strokeCap = Paint.Cap.ROUND
                stroke.strokeJoin = Paint.Join.ROUND
                canvas.drawLine(cx - 5f, cy - 0.7f, cx - 2.2f, cy + 2.2f, stroke)
                canvas.drawLine(cx - 2.2f, cy + 2.2f, cx + 3f, cy - 4f, stroke)
            }
            addHit(id, name, rect, action, lift = rect, liftRadius = 12f, top = true)
        }
    }

    /**
     * 稿 `.vs` / `.lv` 胶囊底：圆角 999、`rgba(0,0,0,.20)` + 顶部内亮线。
     *
     * 稿里两组都是 90 宽（两枚 40 键）；2.5.2 加了第三档「海报墙」后，
     * 视图组是 4 + 40 + 2 + 40 + 2 + 40 + 4 = 132，所以宽度必须参数化，
     * 否则第三个键会浮在胶囊外面。
     *
     * 2.5.2-alpha26：填充与顶亮线都交给 [surface]。顶亮线曾在这里被画成
     * `left+4 … width-4` 的直横条，没裁进 22 圆角 → 左右各甩出约 10px 悬空白线；
     * 现在这条约束是**全类唯一**的（见 [surface] 注释与 tools/check_ui_edges.py）。
     */
    private fun libPill(left: Float, width: Float) {
        // 2.8.11：条 44 高（24..68）→ 56 高（18..74），圆角随之 22 → 28。
        // 用户报「片库右上角的按钮太小」，而 chrome 字号已经落到 28，19 的图标配 40 的
        // 圆钮在头显里只剩一小撮；条与钮同比放大（钮 40 → 48、图标 19 → 24），
        // 圆心仍在 y = 46（头行中线），整排右缘仍卡 1200。
        surface(
            RectF(left, 18f, left + width, 74f), 28f,
            color = VrTheme.onLight(0x33000000, 0x0E0A0E16),
            topHi = VrTheme.onLight(0x24FFFFFF, 0xE6FFFFFF),
            topHiH = 1f
        )
    }

    /** 稿 `.vs b` / `.lv b`：40×36、圆角 999，选中白底深图标，图标 19。 */
    private fun libraryTool(id: String, icon: String, left: Float, active: Boolean, action: VrAction) {
        // 2.5.5-alpha10（2026-12-19）：原来 40×36 + r18 是**胶囊**不是圆 —— 半径等于半高，
        // 左右两端是半圆，但中间留出 4px 上下直边，肉眼就是「上面被削平了」（用户原话）。
        // 图标按钮一律正圆：高 36 → 40、半径取 20（= 半边长），40×40 正圆。
        // 圆心仍在 y=46，命中带 24..68 不动，组的横位也不动。
        // 2.8.11：正圆 40 → 48（r24）、图标 19 → 24、命中带跟着整条胶囊放到 18..74。
        // 48 是 4 的倍数，也仍是「图标 = 圆 ×0.5」这条比例（24 / 48），只整体系数放大。
        val rect = RectF(left, 22f, left + 48f, 70f)
        // 2026-12-09：命中带比可见圆高一点（稿 `.vs` 的 padding），照亮只认可见矩形。
        addHit(id, "", RectF(left, 18f, left + 48f, 74f), action, lift = rect, liftRadius = 24f)
        val hover = !active && gazeHot(id)
        if (active || hover) {
            fill.color = if (active) {
                VrTheme.onLight(0xFFFFFFFF, 0xFF12121A)
            } else {
                VrTheme.onLight(0x2EFFFFFF, 0x1A0A0E16)
            }
            canvas.drawCircle(rect.centerX(), rect.centerY(), 24f, fill)
        }
        val ink = if (active) {
            VrTheme.onLight(0xFF12121A, 0xFFFFFFFF)
        } else {
            VrTheme.onLight(0xDBFFFFFF, 0xB30A0E16)
        }
        railIcon(icon, rect.centerX(), rect.centerY(), 24f, ink)
    }

    /**
     * 稿里侧栏五个图标是内联 SVG（24×24 视框、纯描边 1.7），不是图标库里的近似形。
     *
     * 之前借 `Glyph.MORE`/`GRID`/`FILTER`/`SLIDERS`/`POWER` 顶上，形状全不对：
     * 「换片库」稿上是两个圆角矩形叠一起再压一条底线，「全部集合」是带盖的盒子，
     * 「筛选」是三根递减横线（不是漏斗），「退出」是门框加箭头（不是电源符号）。
     * 这里按稿里 `<svg>` 的坐标逐条描出来，坐标值直接抄自 `GazeReel-界面.html`。
     */
    private fun railIcon(kind: String, cx: Float, cy: Float, size: Float, color: Int) {
        val k = size / 24f
        fun x(v: Float) = cx - 12f * k + v * k
        fun y(v: Float) = cy - 12f * k + v * k
        stroke.color = color
        stroke.style = Paint.Style.STROKE
        stroke.strokeCap = Paint.Cap.ROUND
        stroke.strokeJoin = Paint.Join.ROUND
        stroke.strokeWidth = 1.7f * k
        when (kind) {
            "cabinets" -> {
                // 2.5.5-alpha10：按片库定稿 visionos-library-sample.html L94 重画 ——
                // <rect 3,4,16×14 rx2> + <path M3 8h16> + <path M9 8v10>（22 盒），
                // 等比换算到 24 盒并内缩一点给描边留位置。形态是「方框内分栏」。
                // 原来画的是「两个厚横条 + 一条底线」，那是 GazeReel-界面.html 的旧形态，
                // 在 22px 下读作「抽屉柜」，和「切换片库」这一层的语义对不上。
                canvas.drawRoundRect(
                    RectF(x(3.4f), y(4.6f), x(20.6f), y(19.4f)), 2.2f * k, 2.2f * k, stroke
                )
                canvas.drawLine(x(3.4f), y(8.9f), x(20.6f), y(8.9f), stroke)
                canvas.drawLine(x(9.8f), y(8.9f), x(9.8f), y(19.4f), stroke)
            }
            "stacks" -> {
                // 2.5.5-alpha10：按片库定稿 visionos-library-sample.html L98 重画 ——
                // <rect 3,5,16×4 r1.4> + <rect 3,12,16×4 r1.4>（22 盒），两片独立横条叠放。
                // 原来画的是「方框 + 盖线 + 内线」（带盖盒子），在 22px 下就是一只罐子，
                // 用户上一轮已经为这个图标否过一次方案 —— 真正的问题是它压根不是稿上的形态。
                canvas.drawRoundRect(
                    RectF(x(3.4f), y(5.4f), x(20.6f), y(9.8f)), 1.6f * k, 1.6f * k, stroke
                )
                canvas.drawRoundRect(
                    RectF(x(3.4f), y(13.2f), x(20.6f), y(17.6f)), 1.6f * k, 1.6f * k, stroke
                )
            }
            // <path M4 6.6h16 M7.2 12h9.6 M10.4 17.4h3.2>，描边 1.9
            "filter" -> {
                stroke.strokeWidth = 1.9f * k
                canvas.drawLine(x(4f), y(6.6f), x(20f), y(6.6f), stroke)
                canvas.drawLine(x(7.2f), y(12f), x(16.8f), y(12f), stroke)
                canvas.drawLine(x(10.4f), y(17.4f), x(13.6f), y(17.4f), stroke)
            }
            // 2.5.5-alpha10：设置入口一律镂空齿轮。用户定过的口径是「设置图标必须是齿轮，
            // 不得画成小太阳」；这里原来是四条推子线 + 两个圆钮，是另一套语义（滑杆），
            // 全站同一个「设置」却两种图形，扫一眼对不上。改走 Icons 的 Lucide GEAR：
            // 外轮廓 + 内圆是两个 subpath，描边画出来天然镂空；手绘八齿在 22px 下会糊成一团。
            "settings" -> glyph(Glyph.GEAR, cx, cy, size, color, 1.7f * k)
            // 视图段控：稿 `.vs b svg` 三根等长横线（4.6..19.4，描边 1.9）
            "list" -> {
                stroke.strokeWidth = 1.9f * k
                canvas.drawLine(x(4.6f), y(6.6f), x(19.4f), y(6.6f), stroke)
                canvas.drawLine(x(4.6f), y(12f), x(19.4f), y(12f), stroke)
                canvas.drawLine(x(4.6f), y(17.4f), x(19.4f), y(17.4f), stroke)
            }
            // 稿 `.vs b svg` 四块 7×7 圆角 1.8、间距 2（4/13 起），描边 1.8
            "grid4" -> {
                stroke.strokeWidth = 1.8f * k
                for (gx in floatArrayOf(4f, 13f)) {
                    for (gy in floatArrayOf(4f, 13f)) {
                        canvas.drawRoundRect(
                            RectF(x(gx), y(gy), x(gx + 7f), y(gy + 7f)),
                            1.8f * k, 1.8f * k, stroke
                        )
                    }
                }
            }
            // 2.5.2-alpha24：按稿 `.vs b[data-v=poster]` 的 svg 重描 —— **三块竖版**。
            // 稿：`<rect x=3.6/9.6/15.6 y=4 w=5 h=16 rx=1.3>`，stroke 1.7。
            // 之前画成两块 6.6×12（y5..17）：19px 下两条细高框并排，读出来就是「00」，
            // 和列表（三条横线）、卡片（四块方片）三个形状糊在一起，分不出是哪一档。
            "wall" -> {
                stroke.strokeWidth = 1.7f * k
                for (i in 0 until 3) {
                    val l = 3.6f + i * 6f
                    canvas.drawRoundRect(
                        RectF(x(l), y(4f), x(l + 5f), y(20f)), 1.3f * k, 1.3f * k, stroke
                    )
                }
            }
            // 2.5.2-alpha15：重扫片库 —— 缺口朝右上的环（-55° 起逆时针 300°）+ 断口箭头。
            "refresh" -> {
                stroke.strokeWidth = 1.8f * k
                canvas.drawArc(
                    RectF(x(5f), y(5f), x(19f), y(19f)), -55f, -300f, false, stroke
                )
                canvas.drawLine(x(17.1f), y(6.2f), x(14.0f), y(4.5f), stroke)
                canvas.drawLine(x(17.1f), y(6.2f), x(17.6f), y(9.2f), stroke)
            }
            /**
             * 2.5.3-alpha2：排序 —— 一对上下箭头（↑↓）。
             *
             * 为什么不复用「筛选」那三条递减横线：两条并排的 chip 只差 42px，
             * 若都用「横线」系列，余光扫过就是同一团墨；而筛选（三线）与排序（双箭头）
             * 在形状上必须一眼能分。
             */
            "sort" -> {
                stroke.strokeWidth = 1.8f * k
                canvas.drawLine(x(8.6f), y(17.4f), x(8.6f), y(6.6f), stroke)
                canvas.drawLine(x(6.4f), y(8.8f), x(8.6f), y(6.4f), stroke)
                canvas.drawLine(x(10.8f), y(8.8f), x(8.6f), y(6.4f), stroke)
                canvas.drawLine(x(15.4f), y(6.6f), x(15.4f), y(17.4f), stroke)
                canvas.drawLine(x(13.2f), y(15.2f), x(15.4f), y(17.6f), stroke)
                canvas.drawLine(x(17.6f), y(15.2f), x(15.4f), y(17.6f), stroke)
            }
            /**
             * 2.5.3-alpha2：场景切换 —— 一张相框里落日与山脊。
             *
             * 场景就是「你坐在哪儿看电影」，能描述的视觉是背景本身：框 + 地平线 + 太阳。
             * 不用房子/齿轮那些：「房子」会被读成「主页」，「齿轮」会和设置冲突。
             */
            "scene" -> {
                stroke.strokeWidth = 1.7f * k
                canvas.drawRoundRect(
                    RectF(x(4f), y(5.2f), x(20f), y(19f)), 2f * k, 2f * k, stroke
                )
                canvas.drawCircle(x(8.8f), y(9.4f), 1.5f * k, stroke)
                val ridge = Path()
                ridge.moveTo(x(4.6f), y(16.2f))
                ridge.lineTo(x(9.4f), y(11.4f))
                ridge.lineTo(x(12.4f), y(14.4f))
                ridge.lineTo(x(15.2f), y(11.8f))
                ridge.lineTo(x(19.4f), y(16.2f))
                canvas.drawPath(ridge, stroke)
            }
            // 稿 `.lv b svg`：`M19.4 14.6A8 8 0 0 1 9.4 4.6a8.2 8.2 0 1 0 10 10z`。
            // 两段圆弧的圆心/角度是按 SVG 的 rx,ry,large-arc,sweep 解出来的：
            // 大圆 (17.05,6.95) r8 顺时针 124.2°，小圆 (11.46,12.54) r8.2 逆时针 240.9°。
            "moon" -> {
                stroke.strokeWidth = 1.8f * k
                val crescent = Path()
                crescent.moveTo(x(19.4f), y(14.6f))
                crescent.arcTo(
                    RectF(x(9.05f), y(-1.05f), x(25.05f), y(14.95f)), 72.9f, 124.2f, false
                )
                crescent.arcTo(
                    RectF(x(3.26f), y(4.34f), x(19.66f), y(20.74f)), 255.4f, -240.9f, false
                )
                crescent.close()
                canvas.drawPath(crescent, stroke)
            }
            // 稿 `.lv b svg`：圆 4.1 + 八根短射线，描边 1.8
            "sun" -> {
                stroke.strokeWidth = 1.8f * k
                canvas.drawCircle(x(12f), y(12f), 4.1f * k, stroke)
                canvas.drawLine(x(12f), y(3.4f), x(12f), y(5.5f), stroke)
                canvas.drawLine(x(12f), y(18.5f), x(12f), y(20.6f), stroke)
                canvas.drawLine(x(3.4f), y(12f), x(5.5f), y(12f), stroke)
                canvas.drawLine(x(18.5f), y(12f), x(20.6f), y(12f), stroke)
                canvas.drawLine(x(6.1f), y(6.1f), x(7.6f), y(7.6f), stroke)
                canvas.drawLine(x(16.4f), y(16.4f), x(17.9f), y(17.9f), stroke)
                canvas.drawLine(x(17.9f), y(6.1f), x(16.4f), y(7.6f), stroke)
                canvas.drawLine(x(7.6f), y(16.4f), x(6.1f), y(17.9f), stroke)
            }
            // 门框（左半带两个 r1.8 圆角）+ 右向箭头
            "exit" -> {
                val door = Path()
                door.moveTo(x(13.4f), y(4.6f))
                door.lineTo(x(6.8f), y(4.6f))
                door.arcTo(
                    RectF(x(5f), y(4.6f), x(8.6f), y(8.2f)), 270f, -90f, false
                )
                door.lineTo(x(5f), y(17.6f))
                door.arcTo(
                    RectF(x(5f), y(15.8f), x(8.6f), y(19.4f)), 180f, -90f, false
                )
                door.lineTo(x(13.4f), y(19.4f))
                canvas.drawPath(door, stroke)
                canvas.drawLine(x(15.4f), y(12f), x(21f), y(12f), stroke)
                val tip = Path()
                tip.moveTo(x(18.2f), y(9.2f))
                tip.lineTo(x(21f), y(12f))
                tip.lineTo(x(18.2f), y(14.8f))
                canvas.drawPath(tip, stroke)
            }
        }
        // 28:2x：这里原先把 style 恢复成 FILL —— 恢复值写错了。这个函数进来时把
        // stroke 改成了 STROKE 画描边图标，退出时必须还回 STROKE，否则所有**后续**
        // 用到 stroke 的地方都会变成「实心填充」：格式浮层的选中框因此画成了
        // 一整块白板，把 360° 的缩略图盖掉了（alpha9 对稿时才发现）。
        stroke.style = Paint.Style.STROKE
    }

    /** 稿 `.pb2{width:44;height:44;border-radius:50%;background:var(--mat)}`，图标 17。 */
    private fun pagerButton(id: String, left: Float, top: Float, chevron: Glyph, action: VrAction, enabled: Boolean) {
        if (enabled) {
            addHit(id, "", RectF(left, top, left + 44f, top + 44f), action, repeatable = true)
        }
        // 稿 `.pbtn{ 44 圆; background:rgba(255,255,255,.10) }`。原来填的是 `CARD_FACE`
        // （#28282D 实心深灰），比面板底还暗一档，压在同一个深底上等于隐形 —— 用户报的
        // 「翻页按钮的圆形根本看不出来」就是这个。10% 白是稿值：面板底 ~#202025 加 10% 白
        // 落成 ~#3a3a3f，一眼能看出是个圆。
        // 稿没画禁用态。第一版把禁用底降到 7%，结果圆又"消失"了（和 CARD_FACE 一个亮度）——
        // 禁用该弱化的是**箭头**，不是容器：圆底一律 10% 白（与稿一致），箭头 白/32% 分档。
        fill.color = if (enabled && gazeHot(id)) C_PANEL_HI
        else VrTheme.onLight(0x1AFFFFFF, 0x140A0E16)
        canvas.drawCircle(left + 22f, top + 22f, 22f, fill)
        glyph(
            chevron, left + 22f, top + 22f, 17f,
            if (enabled) C_TEXT else VrTheme.onLight(0x52FFFFFF, 0x520A0E16), 2f
        )
    }

    /** 设计坐标系里的居中文字（空态用）。 */
    /**
     * 画布居中的一行字。`x` 默认 640 是**整张 sheet** 的中心（设计坐标）；
     * 片库这类左侧有 260 宽侧栏的页，字号居中必须落在右栏中心 752，
     * 否则整块内容会明显偏左——空态就是这么偏出去的。
     */
    private fun centerTextD(text: String, baseline: Float, size: Float, color: Int, x: Float = 640f) {
        val p = if (size >= LIB_FS_ROW) strong else small
        p.textSize = size
        p.color = color
        p.textAlign = Paint.Align.CENTER
        canvas.drawText(text, x, baseline, p)
    }






    // 2.5.1-alpha25：旧版三栏片库（左轨 + 中栏 + 右栏）。已被上面的 drawLibrary 取代，
    // 暂留作对照，下一提交删除。不要调用。
    @Suppress("unused")


    /**
     * 2.5.1-alpha18：片库检索层 —— 三组档位，一屏改完。
     *
     * 为什么不是搜索框：纸盒里没有键盘、也没有指针，唯一输入是「压住 1.2 秒」。
     * 文字检索每输一个词要压 5–10 次，而片库的名字几乎全是 `VID_20260712_143022`——
     * 首字母完全相同，输了也筛不出东西。取舍的完整理由写在 `LibraryFilter` 的 KDoc。
     *
     * 版面按 UiGrid 的 4 栏走，三组各占一行：组名在左、四块 184×56 的档位在右。
     * 选中档用 primary 按钮那套（白底深字），不另造一种「选中态」——
     * 这一层里只有「当前值 / 其它值」两种状态，多一种表示法就是多一次误读。
     */
    // ── 稿 `.flt/.fmt/.subt/.styl/.cab` 的板内坐标 ─────────────────────────
    // 五个浮层在稿里是同一个外壳：980×640 @ (150,40) 圆角 30、`--gf-panel` 玻璃 + blur(40)。
    // 所以坐标一律是**板内**的稿面像素，和设置页那套 `sheetFrame` 完全同源，不乘 DS。
    private val OV_PAD = 32f                       // .flt/.fmt/.subt/.styl/.cab 的 left/right 32
    private val OV_CLOSE = 70f                     // .fx / .cabx：70×70 圆角 20
    private val OV_CLOSE_X = UiGrid.SHEET_W - OV_PAD - OV_CLOSE
    private val OV_CLOSE_T = 26f

    /** 稿的绝对 `top` + 字号 → 文本基线。CSS 的 top 是文字框上沿，不是基线。 */
    private fun ovBase(top: Float, size: Float): Float = top + size * 0.78f

    // ── 2.5.5-alpha8：动作钮规范（浮层共用）─────────────────────────────────
    //
    // 用户原话：「按钮也是长长短短」「每个界面各做各的，一点儿都不像完整的产品」。
    // 此前五个浮层的底钮各写一套矩形（230 / 448 / 220 / 450 / 230）、字号还有 21 / 19
    // 两种，同一层级的「动作键」在五张板里长得五种样。
    // 2.7.0：那一版的三套入口（ovCol 等分 / ovAct 按角色 / ovButton 底板 / ovCell 格子）
    // 全部下线，浮层只剩一个画法 [fltPill]（底板 + 胶囊 + 实测字宽），死代码已清。
    private val CTL_GAP = 20f

    // ── 28:2x：窄浮层（按各层自己的稿给宽，不再一律撑成 980）──────────────
    //
    // 筛选 = `visionos-filter-sample.html` 1:1：板 640×428、圆角 32、内距 32、行内距 24、
    // 行高 72（与设置页同一档）、段 112×40 圆角 20 缝 8、胶囊高 56 半径 28。
    // 40 这一档不是随手取的：板内 1 设计单位 = 0.8 画布像素，40 → 32px，
    // 正好是「窄屏可点区 32px」那条线。
    private val FLT_W = 640f
    private val FLT_H = 428f
    private val FLT_R = 32f
    private val FLT_PAD = 32f
    private val FLT_IN = 24f
    private val FLT_ROW_H = 72f                    // = UIO_ROW_H（设置页同档；此处不能引前向常量）
    private val FLT_SEG_W = 112f

    /**
     * 五个浮层共用的外壳：`sheetFrame`（板内坐标系）+ 标题 + 可选右上方形钮。
     *
     * 和设置页一样**不画任何底色** —— 板外是场景，板内是玻璃（DT-466 的结论）。
     */
    private fun overlayFrame(
        title: String,
        titleTop: Float,
        closeId: String? = null,
        closeAction: VrAction = VrAction.CloseOverlay,
        closeGlyph: Glyph = Glyph.CHEVRON_LEFT,
        h: Float = UiGrid.SHEET_H,
        w: Float = UiGrid.SHEET_W,
        r: Float = UiGrid.SHEET_R,
        body: () -> Unit
    ) {
        // 2.5.2-alpha33：板高可以按内容给，**同时仍然居中**。
        // 原来只有固定 640 一个值，于是「自动 / 关」两行字幕轨就顶着一条 640 高的空板，
        // 中间一大片什么都没有。居中位置由同一套舞台常量反算，不另抄一份数字。
        // 28:2x：板宽同理按稿给 —— 各浮层稿宽本来就不同（640 / 696 / 636 / 576 / 420），
        // 一律撑成 980 会把「窄浮层」这种层级信息抹平。
        sheetFrame(h, sheetTopFor(h), w, r) {
            mediumLabel(title, OV_PAD, ovBase(titleTop, VrType.TITLE),VrType.TITLE, C_TEXT)
            if (closeId != null) overlayClose(closeId, closeAction, closeGlyph)
            body()
        }
    }

    /**
     * 给定板高，反算它在画布上**竖直居中**时需要的设计单位 top。
     *
     * 舞台是 `translate(STAGE_X, STAGE_Y) → scale(STAGE_K) → scale(DS) → translate(0, top)`，
     * 所以 1 设计单位 = `DS * STAGE_K` 画布像素（0.5333）。默认 640 时算出来正是
     * `UiGrid.SHEET_T = 40` —— 这条公式不引入新的智造数字，只是把已有的居中关系写出来。
     */
    private fun sheetTopFor(h: Float): Float {
        val k = UiGrid.DS * STAGE_K
        return (((H.toFloat() - h * k) / 2f) - STAGE_Y) / k
    }

    /** 稿 `.fx` / `.cab .cabx`：right 32 / top 26 / 70×70 / 圆角 20 / 底色白 14% / 图标 30。 */
    private fun overlayClose(id: String, action: VrAction, g: Glyph) {
        val r = RectF(OV_CLOSE_X, OV_CLOSE_T, OV_CLOSE_X + OV_CLOSE, OV_CLOSE_T + OV_CLOSE)
        VisionShape.drawMatte(
            canvas, r, 20f,
            VrTheme.onLight(0x24FFFFFF, 0x12000000), 0, VrTheme.onLight(0x1FFFFFFF, 0x14000000)
        )
        glyph(g, r.centerX(), r.centerY(), 30f, C_TEXT)
        addHit(id, "退出", r, action)
    }

    /**
     * 稿 `visionos-filter-sample.html`：板 640×428、圆角 32，与稿 1:1。
     *
     * 结构只有三段：**一个分组容器里的两行**（时间 / 长度）、一行命中数、一枚居中胶囊。
     * 与上一版的差别不在好不好看，在层级：上一版把「时间 / 长度 / 排序」三条 70 高轨道
     * 平铺在 980 宽的板上，三个并列的大控件互相争主次；稿把它们收进同一个容器。
     * 「排序」退出这一层 —— 它是**片库的视图偏好**（会落盘），不是一次性的筛选条件，
     * 家在片库左栏自己的菜单里（`libMenu = "sort"`），那里也早已有入口。
     */
    private fun drawFilter(state: VrUiState) {
        overlayFrame("筛选", 40f, h = FLT_H, w = FLT_W, r = FLT_R) {
            val groupTop = 108f
            uiopsBoxOf(RectF(FLT_PAD, groupTop, FLT_W - FLT_PAD, groupTop + FLT_ROW_H * 2f))
            filterSegRow(
                groupTop, "时间", LibraryFilter.TIME_LABELS, state.filter.timeIndex, "filterTime"
            ) { VrAction.SetFilterTime(it) }
            filterSegRow(
                groupTop + FLT_ROW_H, "长度", LibraryFilter.LENGTH_LABELS,
                state.filter.lengthIndex, "filterLength"
            ) { VrAction.SetFilterLength(it) }
            uiopsHair(
                RectF(FLT_PAD, groupTop + FLT_ROW_H, FLT_W - FLT_PAD, groupTop + FLT_ROW_H * 2f)
            )

            filterFoot(state)

            // 动作带：稿只有这一枚胶囊，退出也走它 —— 所以本层没有右上角关闭钮。
            val actText = "返回片库"
            small.textSize = VrType.BODY
            val actW = small.measureText(actText) + 72f
            fltPill(
                RectF((FLT_W - actW) / 2f, 340f, (FLT_W + actW) / 2f, 396f),
                actText, VrAction.CloseOverlay, "closeFilter", 28f, VrType.BODY, C_TEXT
            )
        }
    }

    /**
     * 稿 `.group > .r`：标签起于行内 24，段组紧跟其后 16，段宽 112（**上限**）。
     *
     * 2026-12-23：段宽改成按可用宽重算、右缘钉死在 `row.right − 24`。
     * 原来固定 112 只保证左端，`长度` 行 4 枚 112 算出末枚右缘 592，
     * 比同容器其它行（584）多出 8 —— 取证里看见的就是「末枚贴死分组右缘」。
     */
    private fun filterSegRow(
        top: Float,
        caption: String,
        labels: Array<String>,
        selected: Int,
        idPrefix: String,
        action: (Int) -> VrAction
    ) {
        val row = RectF(FLT_PAD, top, FLT_W - FLT_PAD, top + FLT_ROW_H)
        uiopsKey(row, caption)
        small.textSize = VrType.BODY
        val keyW = small.measureText(caption)
        // 段组起点用**量出来的标签宽**，不写死 40：以后加一档三四个字的标签
        // （例如「来源」），写死的起点会把段组压到标签上。
        uiopsSegs(
            row, labels.toList(), selected,
            labels.indices.map { "$idPrefix$it" },
            labels.indices.map { action(it) },
            segW = FLT_SEG_W, startX = row.left + FLT_IN + keyW + 16f,
            endX = row.right - FLT_IN
        )
    }

    /**
     * 稿 `.foot`：左「命中 12 / 128 部 · 另 3 部片长未知」（数字橙），右「清除筛选」胶囊。
     *
     * 命中数是这层唯一的结果反馈：改一档就能看见 128 → 12，不用退出去数格子。
     */
    private fun filterFoot(state: VrUiState) {
        val top = 276f
        val total = state.sourceItemCount
        val base = state.currentStack?.items ?: state.items
        val hit = state.filter.countIn(base)
        // 网络片源没有时长（不读文件头），它们不进具体长度档。不写这一句，
        // 用户选「长片」看到 0 部会以为是筛坏了，而 NAS 上那几部片子其实还在「全部长度」。
        val unknown = if (state.filter.lengthIndex == 0) 0 else state.filter.unknownLengthCount(base)
        var x = FLT_PAD + FLT_IN
        val baseY = top + 20f + VrType.SMALL * 0.36f
        small.textSize = VrType.SMALL
        fun piece(text: String, color: Int) {
            if (text.isEmpty()) return
            label(text, x, baseY, VrType.SMALL, color)
            x += small.measureText(text)
        }
        if (state.filter.isDefault) {
            piece("共 $total 部", C_MUTED)
        } else {
            piece("命中 ", C_MUTED)
            piece("$hit", C_ACCENT)
            piece(" / $total 部", C_MUTED)
        }
        if (unknown > 0) piece(" · 另 $unknown 部片长未知", C_MUTED)

        // 右：清除筛选。没有筛选时置灰 —— 一枚按下去没反应的按钮比没有更糟。
        val clearText = "清除筛选"
        small.textSize = VrType.SMALL
        val clearW = small.measureText(clearText) + 40f
        fltPill(
            RectF(FLT_W - FLT_PAD - clearW, top, FLT_W - FLT_PAD, top + 40f),
            clearText, VrAction.ClearLibraryFilter, "clearFilter", 20f, VrType.SMALL,
            if (state.filter.isDefault) C_MUTED else C_TEXT,
            enabled = !state.filter.isDefault
        )
    }

    /**
     * 浮层里的胶囊：稿 `.act`（高 56 / 半径 28 / 左右 36）与 `.clear`（高 40 / 半径 20 / 左右 20）。
     * 共用一支是因为二者只差尺寸：面 rgba(255,255,255,.10) + 1px 内描边 .07，无渐变。
     */
    private fun fltPill(
        rect: RectF,
        text: String,
        action: VrAction,
        id: String,
        radius: Float,
        size: Float,
        ink: Int,
        enabled: Boolean = true
    ) {
        if (enabled) addHit(id, text, rect, action)
        VisionShape.drawMatte(
            canvas, rect, radius,
            VrTheme.onLight(0x1AFFFFFF, 0x0E000000), 0, VrTheme.onLight(0x12FFFFFF, 0x12000000)
        )
        centerText(text, rect.centerY() + size * 0.36f, size, ink, rect.centerX())
    }

    /**
     * V2.50：右栏只放两张**大卡**——「继续观看」和「最近加入」。
     *
     * SourceVR 的右栏是「收藏 / 历史」两条列表，因为它有激光指针，一屏点得中小行。
     * 凝视点不中小行：一行 46px 只有 3°，瞄准比读还费劲。
     * 而戴镜后真正高频的只有两件事——接着上次看、看刚拍的。所以这里给两张
     * 144×150 的卡（8.7°×9.8°），比列表少两个数量级的目标，也少一次「找」。
     */
    /**
     * 2.5.1-alpha24：中栏底部的一行「继续观看」。
     *
     * 原来是右栏一张 144×150 的大卡。稿面把右栏删掉后，这张卡变成列表最后一行：
     * 768×46、行内「封面缩略 + 片名 + 已看到 mm:ss」，与列表行同一套圆角和描边。
     * 它仍然必须在所有 early return **之前**画（DT-267：播外部文件时片库恒空，
     * 这一行是回播放的唯一常驻入口）。
     */
    /**
     * 稿 `.resume{width:232;height:72;radius:14;gap:11;padding:0 12}`：缩略 48 圆角 10、
     * 下沿 2.5 进度、标题 17/600。侧栏 `.foot{padding:0 14 20}` → y 628。
     */
    private fun drawResumeRow(state: VrUiState) {
        val cur = state.currentItem()
        // 2.5.5-alpha10：没在播、也没有续看记录时，「继续观看」原来照样画一张带
        // 圆角和描边的卡（缩略位置退成一块深色），看着就是一枚能点的入口，实际
        // addHit 不注册 —— 又回到了这个项目一直在删的「按不动的假按钮」。
        // 空态按 [heroCard] 那一套语法收：画暗底 + 一行说明，不注册命中。
        if (cur == null) {
            fill.color = C_POSTER
            canvas.drawRoundRect(RectF(14f, 628f, 246f, 700f), 14f, 14f, fill)
            // 左栏底色比主区暗一档，只铺 C_POSTER 这一块会整个融进背景（首拍就是"消失了"），
            // 留一圈最淡的描边，让它仍然读成"一格"而不是缺口。
            stroke.color = VrTheme.onLight(0x14FFFFFF, 0x140A0E16)
            stroke.strokeWidth = 1f
            canvas.drawRoundRect(RectF(14f, 628f, 246f, 700f), 14f, 14f, stroke)
            centerText("暂无续看", 664f + 6f, VrType.SMALL, C_DIM, 130f)
            return
        }
        val hover = gazeHot("resumePlay")
        fill.color = if (hover) C_PANEL_HI else VrTheme.CARD_FACE
        canvas.drawRoundRect(RectF(14f, 628f, 246f, 700f), 14f, 14f, fill)
        stroke.color = VrTheme.onLight(0x1AFFFFFF, 0x1A0A0E16)
        stroke.strokeWidth = 1f
        canvas.drawRoundRect(RectF(14f, 628f, 246f, 700f), 14f, 14f, stroke)

        if (cur != null) {
            addHit("resumePlay", "继续观看", RectF(14f, 628f, 246f, 700f), VrAction.ResumePlayback)
        }
        // 稿 `.resume{justify-content:center;gap:11;padding:0 12}`：内容整组居中 →
        // 缩略实测 60.5,640,48×48；标题行盒 119.5,652,80×24（20/600）。
        val thumb = RectF(60.5f, 640f, 108.5f, 688f)
        val painted = cur != null && drawPosterInto(cur, thumb, 10f)
        if (!painted) {
            // 有续看点、只是没封面：给同一张通用占位图，别退成一块纯色 ——
            // 左栏这张 48×48 和主区里同一部片的格子会并排出现，两处长相必须一致。
            drawIdentity(cur, thumb, 10f)
        }
        val position = cur?.let { state.progress[mediaKeyOf(it)]?.positionMs } ?: state.positionMs
        val duration = cur?.durationMs?.takeIf { it > 0L } ?: state.durationMs
        if (position > 0L && duration > 0L) {
            val f = (position.toFloat() / duration).coerceIn(0f, 1f)
            fill.color = 0x3DFFFFFF
            canvas.drawRect(RectF(thumb.left, thumb.bottom - 2.5f, thumb.right, thumb.bottom), fill)
            fill.color = C_ACCENT
            canvas.drawRect(
                RectF(thumb.left, thumb.bottom - 2.5f, thumb.left + thumb.width() * f, thumb.bottom), fill
            )
        }

        medium.textSize = LIB_FS_HINT
        mediumLabel("继续观看", 119.5f, baselineIn(650f, 32f, medium), LIB_FS_HINT, C_TEXT)
    }

    /** 右栏的一张卡：上半身份、下半进度或时长。不可用时画暗且不注册目标。 */
    private fun heroCard(
        caption: String,
        item: MediaItemEntity?,
        top: Float,
        id: String,
        action: VrAction?,
        progress: Long?,
        duration: Long,
        emptyText: String
    ) {
        label(caption, COL_R + 20f, top + 22f, VrTheme.META, C_DIM)
        val card = RectF(COL_R + 20f, top + 34f, COL_R + COL_RW - 20f, top + 184f)

        if (item == null || action == null) {
            fill.color = C_POSTER
            canvas.drawRoundRect(card, VrTheme.R_CARD, VrTheme.R_CARD, fill)
            centerText(emptyText, baseY(card.centerY(), VrType.SMALL), VrType.SMALL, C_DIM, card.centerX())
            return
        }

        addHit(id, caption, RectF(card), action, lift = RectF(card), liftRadius = VrTheme.R_CARD)
        val hover = gazeHot(id)
        fill.color = if (hover) C_PANEL_HI else C_POSTER
        canvas.drawRoundRect(card, VrTheme.R_CARD, VrTheme.R_CARD, fill)
        stroke.color = if (hover) C_ACCENT else C_BORDER
        stroke.strokeWidth = if (hover) 2.5f else 1.5f
        canvas.drawRoundRect(card, VrTheme.R_CARD, VrTheme.R_CARD, stroke)

        val stamp = timestampOf(item.title)
        if (stamp != null) {
            label(stamp.date, card.centerX(), card.top + 52f,VrType.SMALL, C_DIM, Paint.Align.CENTER)
            strongLabel(stamp.time, card.centerX(), card.top + 92f, 30f, C_TEXT, Paint.Align.CENTER)
        } else {
            strongLabel(
                ellipsize(prettyName(item.title), card.width() - 24f, strong),
                card.centerX(), card.top + 78f, 21f, C_TEXT, Paint.Align.CENTER
            )
        }

        if (progress != null && progress > 0L && duration > 0L) {
            val f = (progress.toFloat() / duration).coerceIn(0f, 1f)
            val bar = RectF(card.left + 14f, card.bottom - 34f, card.right - 14f, card.bottom - 30f)
            fill.color = VrTheme.Track
            canvas.drawRoundRect(bar, 2f, 2f, fill)
            fill.color = C_ACCENT
            canvas.drawRoundRect(
                RectF(bar.left, bar.top, bar.left + bar.width() * f, bar.bottom), 2f, 2f, fill
            )
            label(
                "${formatTime(progress)} / ${formatTime(duration)}",
                card.centerX(), card.bottom - 10f, VrTheme.TINY, VrTheme.Time, Paint.Align.CENTER
            )
        } else {
            label(
                "刚扫到 · ${formatTime(duration)}",
                card.centerX(), card.bottom - 10f, VrTheme.TINY, VrTheme.Time, Paint.Align.CENTER
            )
        }
    }



    /**
     * 稿 `.side`：`.sh{min-height:92;padding:16 22 10;gap:3}` → `.rail{padding:0 14;gap:3;
     * margin:auto 0}` 5 行 56 → `.foot{padding:0 14 20}`（::before 1px 在 −12）。
     * 行高就是稿上的 56，不再按「可点性」放大。
     */
    private fun drawLibraryRail(state: VrUiState) {
        // 稿 `.sh{height:92;padding:16 22 10;gap:3;justify-content:center}`：
        // `b` 实测行盒 22,19.13,216×35（26/600），`span` 22,57.13,216×21.75（15,t3）。
        medium.textSize = LIB_FS_HEADLINE
        // 2.8.10：片库页标题从 TITLE 40 提到 HEAD 48（= 设置页那个「设置」），
        // 行盒同比放到 (10, 64)；副行「N 部」SMALL 24 落到 88。
        mediumLabel("片库", 22f, baselineIn(10f, 64f, medium), LIB_FS_HEADLINE, C_TEXT)
        small.textSize = LIB_FS_CHROME
        // 2.5.3-alpha2：集合视图下这行原来写的是 `stacks.size 部` —— 3 个集合被读成
        // 「3 部」，和头上「3 个集合」自相矛盾，也与真实片数（23）无关。集合模式报集合数。
        val countText = if (state.showingStacks) {
            state.stacks.size.toString() + " 个集合"
        } else {
            state.visibleItems.size.toString() + " 部"
        }
        label(
            countText,
            // 2.8.9：60 → 70。标题抬到 TITLE 40 之后，「0 部」的顶边只离标题降部 10px，
            // dump 里看着像贴在「片库」下沿；抬到 70 与下方首行导航（206）仍隔 100 多。
            // 2.8.10：标题再提到 HEAD 48，副行跟着落到 88（行盒 32），与首行导航仍隔 100 左右。
            22f, baselineIn(88f, 32f, small), LIB_FS_CHROME,
            VrTheme.onLight(0x61FFFFFF, 0x610A0E16)
        )

        // 稿 `.rail{margin:auto 0}`：左栏在页眉下沿（92）与页脚分线（616）之间居中。
        // 2.9.4 起**不再写死落点**，改成与设置页左栏共用的同一条算式（带区心 − 组高/2）：
        //   组高 = (4 − 1) × 74 + 68 = 290，带心 (92 + 616) / 2 = 354 → 首行 209，末行底 499。
        // 旧值 206 是稿面五行的落点（5 × 56 + 4 × 3 = 292 → 206..498），四行之后就该回 209；
        // 差 3px 肉眼无感，但判据要能量出「两页同一条规则」。
        val first = (LIB_RAIL_TOP + LIB_RAIL_BOTTOM) / 2f - ((4 - 1) * 74f + 68f) / 2f
        railItem(
            "railCabinets", "切换片库", "cabinets", VrAction.OpenCabinets, first,
            enabled = state.cabinets.size > 2
        )
        // 2.5.5-alpha10：这一格的动作一直是 CloseStack（退出集合），标签却写「全部片源」——
        // 字面是换片源，实际是上一级。改成「全部影片」；根层没有上一级，保持禁用灰。
        // 2.5.5-alpha10：**图标不动，仍是 "stacks"**。中途试过换成返回折角（理由是「图形要说按了去哪」），
        // 用户否掉：左栏是导航列表，不是按钮组 —— 导航项的图形标的是**目的地**（这里是「全部影片」
        // 这一层），不是动作。按目的地来读，叠层卡片本来就是对的；换成折角既不达意也更难看。
        railItem(
            "railCloseStack", "全部影片", "stacks", VrAction.CloseStack, first + 74f,
            enabled = state.activeStack != null
        )
        // 2.5.3-alpha2：筛选从左栏搬到头行（用户同意的那一版方案）。左栏只剩
        // 切换片库 / 全部片源 / 设置 / 退出 四行，行距仍是 59，自上而下不留洞 ——
        // 若为了保持位置把第三格空着，中间会多出一个 56 高的空档，比搬走更难看。
        railItem("railSettings", "设置", "settings", VrAction.OpenSettings, first + 148f, enabled = true)
        // 2.5.2-alpha20：撤掉「重扫片库」那一格 —— 稿 `.rail` 只有 5 项
        // （切换片库 / 全部片源 / 筛选 / 设置 / 退出），实测块高 5×56+4×3=292。
        // 代价是**VR 内没有重扫入口了**（回到 alpha15 之前的行为：重扫在配置页）。
        // 2.5.3-alpha2：重扫回到头行 chip，左栏不再需要这一格。
        railItem("railExit", "退出", "exit", VrAction.Exit, first + 222f, enabled = true, danger = true)

        // 稿 `.foot::before{left:20;right:20;top:-12;height:1px}`。
        fill.color = VrTheme.onLight(0x1AFFFFFF, 0x1A0A0E16)
        canvas.drawRect(20f, 616f, 240f, 617f, fill)
    }

    /** 稿 `.rit`：56 高、padding 0 14、圆角 12，图标 22 / 间距 13 / 字 17、右端 key 15。 */
    private fun railItem(
        id: String,
        name: String,
        icon: String,
        action: VrAction,
        top: Float,
        enabled: Boolean,
        accent: Boolean = false,
        key: String? = null,
        danger: Boolean = false
    ) {
        if (enabled) addHit(
            id, name, RectF(14f, top, 246f, top + 68f), action,
            lift = RectF(14f, top, 246f, top + 68f), liftRadius = 12f
        )
        val ink = when {
            !enabled -> VrTheme.onLight(0x61FFFFFF, 0x610A0E16)
            danger -> VrTheme.onLight(0xFFF87171, 0xFFB42318)
            accent -> C_ACCENT
            else -> C_TEXT
        }
        if (enabled && gazeHot(id)) {
            fill.color = VrTheme.onLight(0x20FFFFFF, 0x140A0E16)
            canvas.drawRoundRect(RectF(14f, top, 246f, top + 68f), 12f, 12f, fill)
        }
        // 2.8.10：这一行原来是稿面 20（LIB_FS_ROW），与设置页正文 32 差 1.6 倍 ——
        // 「设置字太大、片库字太小」的真正出处。改成令牌 [LIB_FS_NAV]（BODY 28），
        // 行内盒 (16, 40)、图标 28、右侧 key 用 [LIB_FS_CHROME]。
        railIcon(icon, 42f, top + 34f, 28f, ink)
        small.textSize = LIB_FS_NAV
        label(name, 63f, baselineIn(top + 16f, 40f, small), LIB_FS_NAV, ink)
        if (enabled && key != null) {
            small.textSize = LIB_FS_CHROME
            label(
                key, 232f, baselineIn(top + 22f, 32f, small), LIB_FS_CHROME,
                VrTheme.onLight(0x61FFFFFF, 0x610A0E16), Paint.Align.RIGHT
            )
        }
    }

    /**
     * 一叠：一次拍摄或一个文件夹。不画海报——叠的价值是「这一批是什么」。
     * V2.43：卡片缩到 178×100，字号全部按 rect 高度算，不再硬编码绝对行号。
     */
    private fun stackCard(stack: MediaStack, rect: RectF, hover: Boolean = false) {
        val lift = gazePower("stack:${stack.key}")
        val k = 1f + 0.024f * lift
        val w = rect.width() * k
        val h = rect.height() * k
        val box = RectF(
            rect.centerX() - w / 2f, rect.centerY() - h / 2f,
            rect.centerX() + w / 2f, rect.centerY() + h / 2f
        )
        addHit(
            "stack:${stack.key}", stack.label, RectF(rect), VrAction.OpenStack(stack.key),
            lift = RectF(box), liftRadius = VrTheme.R_CARD
        )
        fill.color = C_POSTER
        canvas.drawRoundRect(box, VrTheme.R_CARD, VrTheme.R_CARD, fill)
        // 2.5.5-alpha5：集合卡原来**一张封面都不画** —— 只有一块色板 + 名字 + 部数，
        // 于是「切到海报墙/格子，看到的是没有海报的集合」。用户原话「海报完全无法识别」。
        // 现在把里面的封面铺成拼块（同 [stackRow] 的 2×2 口径），再压一层底部渐变，
        // 名字与部数照旧压在最上面。
        val covers = stack.items.filter { it.posterPath.isNotBlank() }.take(4)
        if (covers.isNotEmpty()) {
            canvas.save()
            val clipFace = Path()
            clipFace.addRoundRect(box, VrTheme.R_CARD, VrTheme.R_CARD, Path.Direction.CW)
            canvas.clipPath(clipFace)
            fill.color = 0xFF12141A.toInt()
            canvas.drawRect(box, fill)
            if (covers.size == 1) {
                drawPosterInto(covers[0], box, 0f)
            } else {
                val hw = box.width() / 2f
                val hh = box.height() / 2f
                val quads = listOf(
                    RectF(box.left, box.top, box.left + hw, box.top + hh),
                    RectF(box.left + hw, box.top, box.right, box.top + hh),
                    RectF(box.left, box.top + hh, box.left + hw, box.bottom),
                    RectF(box.left + hw, box.top + hh, box.right, box.bottom)
                )
                covers.forEachIndexed { i, it -> drawPosterInto(it, quads[i], 0f) }
                // 拼块之间留一道缝，否则四张图糊成一张。
                fill.color = 0x66000000
                canvas.drawRect(RectF(box.centerX() - 0.6f, box.top, box.centerX() + 0.6f, box.bottom), fill)
                if (covers.size >= 4) {
                    canvas.drawRect(RectF(box.left, box.centerY() - 0.6f, box.right, box.centerY() + 0.6f), fill)
                }
            }
            // 2.7.2-alpha23：渐变改为**按文字实际落点给底**的三段式。
            //
            // 原来是一条从卡面 42% 处拉到底的 0 → 88% 渐变，而名字画在**卡心**
            // （`baseY = box.centerY() - 4`）：文字正好站在渐变最淡的一段上。转储实测
            // 纯白封面（test-2d-grid 的彩条）上名字区背景只有 #C4，白字对比 1.6:1，
            // 第一张集合卡（目录名 `0`）整条名字消失。
            // 现在名字落到卡面底部身份带（与墙卡 `.wc .t/.m` 同一处），渐变从底边
            // −84 的 0 走到 −46 的 0xD0、底边 0xF0，名字区背景恒 ≥#2F。
            val scT = max(box.top, box.bottom - 84f)
            scrimPaint.shader = LinearGradient(
                0f, scT, 0f, box.bottom,
                intArrayOf(0x00000000, 0xD0000000.toInt(), 0xF0000000.toInt()),
                floatArrayOf(0f, 0.45f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawRect(RectF(box.left, scT, box.right, box.bottom), scrimPaint)
            scrimPaint.shader = null
            canvas.restore()
        }
        // 2.5.1：悬停时整块面提亮（白 9%），删掉左侧 5px 强调竖条 —— 竖条是
        // 列表控件的标记法，visionOS 的选中靠容器自身变亮。
        if (hover) {
            fill.color = VrTheme.onLight(0x18FFFFFF, 0x0A000000)
            canvas.drawRoundRect(box, VrTheme.R_CARD, VrTheme.R_CARD, fill)
        }
        stroke.color = if (hover) VrTheme.onLight(0xCCFFFFFF, 0xCC14161B) else C_BORDER
        stroke.strokeWidth = 1.5f
        canvas.drawRoundRect(box, 12f, 12f, stroke)

        // 2.7.2-alpha23：名字与部数从**卡心**挪到卡面底部身份带，左对齐。
        //
        // 卡心版是「还没有封面拼块」那一版留下的（一块色板上居中写名字）；
        // alpha5 把封面铺满卡面之后文字没跟着搬家，正好压在拼块的横缝上，
        // 两行还各自居中换行，长名字会绕成三行压住缩略图。
        // 现在名字 LIB_FS_ROW / 底边 −34 / 左 12，单行 ellipsize。
        //
        // 2.7.2-alpha24：**部数归位到右上角标**，与 [wallStack] 同一处。
        // 同一张卡上「6 部」原来写在名称下的副行（网格档），墙档却写在右上角标 ——
        // 同一个语义两个位置，换档就搬家。现在两档一致：多部 → 右上角标（`many`），
        // 单部 → 名称下的副行写 detail（与墙档 `wallCaption(meta)` 同一分支）。
        val many = stack.items.size > 1
        val nameColor = if (covers.isNotEmpty()) 0xFFFFFFFF.toInt() else C_TEXT
        strong.textSize = LIB_FS_ROW
        strong.textAlign = Paint.Align.LEFT
        strong.color = nameColor
        canvas.drawText(
            ellipsize(stack.label, box.width() - 24f, strong), box.left + 12f, box.bottom - 34f, strong
        )
        strong.textAlign = Paint.Align.CENTER
        if (!many) {
            small.textSize = LIB_FS_BAD
            small.textAlign = Paint.Align.LEFT
            small.color = if (covers.isNotEmpty()) 0xB3FFFFFF.toInt() else C_ACCENT
            canvas.drawText(
                ellipsize(stack.detail, box.width() - 24f, small), box.left + 12f, box.bottom - 14f, small
            )
            small.textAlign = Paint.Align.CENTER
        } else {
            cornerTag(box, "${stack.items.size} 部")
        }
        // 名字/部数在卡内已经够读，叠卡不再往卡外写第二行，免得和下一行撞。
    }

    /**
     * 集合（= 一个目录里堆着的片子）在**列表视图**下的行。
     *
     * 之前列表视图只换了片子的画法，集合那一路还是 `stackCard`，于是切到列表
     * 满屏仍是四列卡面 —— 同一个视图里出现两套密度，看着像没切换。
     * 行几何完全照 [cellRow]：466×82、圆角 12、`.th` 100×56 圆角 9，
     * 只是缩略图换成 2×2 的封面拼块（一眼看出「里面有好几部」），
     * 第二行沿用集合卡里的 detail（部数 · 时间）。
     *
     * 3.0.2 核对稿 `visionos-library-views-sample.html`（上板列表 6×2 / 下板海报墙 5×2）：
     * `.row{466×82;radius 12}`、`.rth{left16 top13 100×56;radius 9}`、
     * `.rtt{left132 top17 20sp/26}`、`.rts`/`.rtd{15sp/21}`、`.cell{225×168;radius 18}`、
     * `.cov{225×112}` —— 这七项与 [cellRow] / [stackCard] / `wallCard` 逐项同值。
     */
    private fun stackRow(stack: MediaStack, rect: RectF, hover: Boolean = false) {
        addHit(
            "stack:${stack.key}", stack.label, RectF(rect),
            VrAction.OpenStack(stack.key), lift = RectF(rect), liftRadius = 12f
        )
        fill.color = if (hover) VrTheme.onLight(0x24FFFFFF, 0x160A0E16) else VrTheme.CARD_FACE
        canvas.drawRoundRect(rect, 12f, 12f, fill)

        val th = RectF(rect.left + 16f, rect.top + 13f, rect.left + 116f, rect.top + 69f)
        canvas.save()
        val clip = Path()
        clip.addRoundRect(th, 9f, 9f, Path.Direction.CW)
        canvas.clipPath(clip)
        fill.color = 0xFF12141A.toInt()
        canvas.drawRect(th, fill)
        val covers = stack.items.filter { it.posterPath.isNotBlank() }.take(4)
        if (covers.isEmpty()) {
            small.textSize = VrType.SMALL
            small.color = C_DIM
            small.textAlign = Paint.Align.CENTER
            canvas.drawText(
            "${stack.items.size} 部", th.centerX(), baseY(th.centerY(), small.textSize), small
        )
            small.textAlign = Paint.Align.CENTER
        } else if (covers.size == 1) {
            drawPosterInto(covers[0], th, 0f)
        } else {
            val hw = th.width() / 2f
            val hh = th.height() / 2f
            val quads = listOf(
                RectF(th.left, th.top, th.left + hw, th.top + hh),
                RectF(th.left + hw, th.top, th.right, th.top + hh),
                RectF(th.left, th.top + hh, th.left + hw, th.bottom),
                RectF(th.left + hw, th.top + hh, th.right, th.bottom)
            )
            covers.forEachIndexed { i, it -> drawPosterInto(it, quads[i], 0f) }
        }
        // 拼块之间留一道缝，否则四张图糊成一张。
        if (covers.size >= 2) {
            fill.color = 0x66000000
            canvas.drawRect(RectF(th.centerX() - 0.6f, th.top, th.centerX() + 0.6f, th.bottom), fill)
            if (covers.size >= 4) {
                canvas.drawRect(RectF(th.left, th.centerY() - 0.6f, th.right, th.centerY() + 0.6f), fill)
            }
        }
        canvas.restore()

        strong.textSize = LIB_FS_ROW
        strong.textAlign = Paint.Align.LEFT
        strong.color = C_TEXT
        canvas.drawText(ellipsize(stack.label, rect.width() - 148f, strong), th.right + 16f, rect.centerY() + 1f, strong)
        strong.textAlign = Paint.Align.CENTER

        small.textSize = LIB_FS_META
        small.color = C_ACCENT
        small.textAlign = Paint.Align.LEFT
        canvas.drawText(
            ellipsize(stack.detail, rect.width() - 148f, small),
            th.right + 16f, rect.centerY() + 19f, small
        )
        small.textAlign = Paint.Align.CENTER
    }

    /**
     * 2.5.5-alpha8：海报墙卡（[wallCard]）与海报墙上的集合卡（[wallStack]）的**同一条**说明带。
     *
     * 两处原来各抄一遍同样的数字：片名基线 = 卡底 − 14、副行 = 卡底 − 3。副行基线离边只有
     * 3px，2x 转储里「18 部」直接贴着卡沿、下缘被圆角切掉半截，读起来就是「字掉出卡了」。
     * 现在竖排回两条 20px 行距：片名 −32、副行 −12，渐变也抬到 76px 兜住两行。
     */
    /**
     * 2.5.5-alpha10：**唯一的卡面角标入口**。
     *
     * 一个语义只能有一个角。改之前「续 mm:ss」在墙卡是**左上 8/8**、在格子卡是**缩略图左下**、
     * 在列表行又是**缩略图左下**；「厅数」在集合墙卡右上，「时长」在格子卡右下 ——
     * 同一枚角标四个角，用户说的「同一语义只留一种压角方式」就是这堆。
     *
     * 现在所有卡面角标一律贴在**宿主卡面右上角**：
     * - 内缩 8、盒高 19、圆角 5、字 [LIB_FS_TAG]、左右内边距 7；
     * - 行内缩略图（100×56）缩一档：内缩 5、内边距 5、字 [LIB_FS_TAG_LIST]；
     * - 颜色只表达语义（续看 / 部数 / 时长），不再承担位置差异。
     *
     * 「解不了」是另一类语义（平台不支持态），固定左上，不并入这里。
     */
    private fun cornerTag(
        box: RectF,
        text: String,
        fs: Float = LIB_FS_TAG,
        fillColor: Int = 0xCC000000.toInt(),
        textColor: Int = 0xFFFFFFFF.toInt(),
        pad: Float = 7f,
        inset: Float = 8f,
        h: Float = 19f
    ) {
        small.textSize = fs
        small.textAlign = Paint.Align.LEFT
        val w = small.measureText(text) + pad * 2f
        fill.color = fillColor
        canvas.drawRoundRect(
            RectF(box.right - inset - w, box.top + inset, box.right - inset, box.top + inset + h),
            5f, 5f, fill
        )
        small.color = textColor
        canvas.drawText(text, box.right - inset - w + pad, box.top + inset + h / 2f + fs * 0.36f, small)
        small.textAlign = Paint.Align.CENTER
        small.color = C_MUTED
    }

    private fun wallCaption(box: RectF, title: String, meta: String?, radius: Float) {
        // 2.7.2-alpha23：稿 `.wc .scr` 是 76px、0 → .56 的单段渐变；纯白/彩条封面上
        // 名字那一行（字顶在底边 −43）只吃到 .24 的黑，白字对比掉到 1.6:1 —— 转储实测
        // 「GazeScrape」「Movies」两块的名字都糊在彩条上。位置不动，只把渐变改成
        // 0 → 0xC8（一半处）→ 0xE6（底边）三段，名字区背景恒 ≥ 62% 黑。
        val scT = box.bottom - 76f
        scrimPaint.shader = LinearGradient(
            0f, scT, 0f, box.bottom,
            intArrayOf(0x00000000, 0xC8000000.toInt(), 0xE6000000.toInt()),
            floatArrayOf(0f, 0.5f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.save()
        val clip = Path()
        clip.addRoundRect(box, radius, radius, Path.Direction.CW)
        canvas.clipPath(clip)
        canvas.drawRect(RectF(box.left, scT, box.right, box.bottom), scrimPaint)
        canvas.restore()
        scrimPaint.shader = null

        small.textSize = LIB_FS_META
        small.color = 0xFFFFFFFF.toInt()
        small.textAlign = Paint.Align.LEFT
        canvas.drawText(ellipsize(title, box.width() - 20f, small), box.left + 10f, box.bottom - 32f, small)
        if (!meta.isNullOrBlank()) {
            small.textSize = LIB_FS_BAD
            small.color = 0xB3FFFFFF.toInt()
            canvas.drawText(ellipsize(meta, box.width() - 20f, small), box.left + 10f, box.bottom - 12f, small)
        }
        small.textAlign = Paint.Align.CENTER
        small.color = C_MUTED
    }

    /**
     * 2.5.5-alpha5：集合在**海报墙**档的形态。
     *
     * 原来这一档直接把 225×168 的横版 [stackCard] 塞进墙格（连坐标都还是 4 列网格的），
     * 于是「切到海报墙」之后集合这一层仍是横卡 —— 用户原话「有些也还是卡片视图」。
     * 集合本来没有一张竖版海报，但它**有一叠封面**：后两片错位探出 5/10px 做出厚度，
     * 前面一张吃整张封面（与 [wallCard] 同一套「压暗裁满 + 整张 contain」），
     * 名字与部数压在底部渐变上，右上角一枚部数徽标。
     */
    private fun wallStack(stack: MediaStack, rect: RectF, hover: Boolean = false) {
        val id = "stack:${stack.key}"
        val lift = gazePower(id)
        val k = 1f + 0.024f * lift
        val box = RectF(
            rect.centerX() - rect.width() * k / 2f, rect.centerY() - rect.height() * k / 2f,
            rect.centerX() + rect.width() * k / 2f, rect.centerY() + rect.height() * k / 2f
        )
        val radius = 18f
        addHit(id, stack.label, RectF(rect), VrAction.OpenStack(stack.key), lift = RectF(box), liftRadius = radius)

        val covers = stack.items.filter { it.posterPath.isNotBlank() }.take(3)
        // 厚度：后片向左上错位，压暗一点，读起来是「叠着好几部」。
        for (i in covers.size - 1 downTo 1) {
            val off = 5f * i
            val back = RectF(box.left - off, box.top - off, box.right - off, box.bottom - off)
            fill.color = if (i == 1) 0xFF1C1F26.toInt() else 0xFF15171C.toInt()
            canvas.drawRoundRect(back, radius, radius, fill)
        }

        fill.color = 0xFF12141A.toInt()
        canvas.drawRoundRect(box, radius, radius, fill)
        val front = covers.firstOrNull()
        if (front != null) {
            val poster = posterLoader(front.posterPath)
            if (poster != null && poster.width > 0 && poster.height > 0) {
                drawCoverBackdrop(poster, box, radius)
                drawCoverFit(poster, box, radius)
            } else {
                drawPosterInto(front, box, 0f)
            }
        } else {
            stack.items.firstOrNull()?.let { drawIdentity(it, box, radius) }
        }

        // 底部渐变压字，口径同 [wallCard]：都走 [wallCaption]（片名 −32 / 副行 −12）。
        // alpha10：多部时部数只写一处 —— 右上角标。副行再写一遍「12 部」就是同一张卡
        // 同一句话说两次（拍下来两张卡叠在一起，一眼看见两个数）。
        val many = stack.items.size > 1
        wallCaption(box, stack.label, if (many) null else stack.detail, radius)

        // 右上角：部数徽标（集合与单片唯一的显性差别，翻叠之前先看得见有几部）。
        if (many) cornerTag(box, "${stack.items.size} 部")

        if (hover) {
            fill.color = VrTheme.onLight(0x18FFFFFF, 0x0A000000)
            canvas.drawRoundRect(box, radius, radius, fill)
        }
        stroke.color = if (hover) VrTheme.onLight(0xCCFFFFFF, 0xCC14161B) else C_BORDER
        stroke.strokeWidth = 1.5f
        canvas.drawRoundRect(box, radius, radius, stroke)
    }

    /**
     * V2.38：重定「正前方」的倒计时。
     *
     * 位置的语义和别的界面都不一样：**这块面板的朝向等于当前视线方向**
     * （见 [panelSpec]），所以卡片贴在眼前跟着头走，不需要去追它。
     * 旧版「凝视『正前方』→ 再凝视『挪到这里』」之所以一直差几度，
     * 就是因为「找按钮」这个动作本身在改写要确认的那个方向。
     *
     * 三条约束：
     * 1. 不铺压暗层、也不盖住视野正中——圆心比视线低 2–3°，
     *    用户必须看得见画面中心才判断得了「正前方在哪儿」；
     * 2. 倒计时期间**一帧都不动画面**，只在归零那一刻取姿态；
     * 3. 不注册任何凝视目标。这一层只接受触发键：单击 = 现在就定，长按 = 取消。
     */
    private fun drawAlignCountdown(cd: AlignCountdown) {
        // 2026-12-19：卡 360×366 → 360×317，环与秒数整体上移。去掉的正是
        // 「把现在的方向定为正前方」那一行 —— 它和下面「在限定的时间里摆好，然后别动」
        // 说的是同一件事，一句说结果、一句说动作。
        val card = RectF(332f, 176f, 692f, 493f)
        VisionShape.drawGlass(
            canvas, card, VrTheme.R_PANEL,
            sceneVeil(VrTheme.PILL_VEIL), VrTheme.onLight(0x1AFFFFFF, 0x0A000000), VrTheme.onLight(0x33000000, 0x1F000000),
            VrTheme.RIM_TOP, VrTheme.RIM_BOTTOM,
            0xA6000000.toInt(),
            backdrop = backdrop
        )

        val cx = W / 2f
        val cy = 273f
        val radius = 66f
        val oval = RectF(cx - radius, cy - radius, cx + radius, cy + radius)

        // 最后一程还在动就换成琥珀色：这是提醒，不是报错。
        val warn = !cd.steady && cd.remainingMs <= 2_500L
        val accent = if (warn) C_WARN else C_ACCENT

        stroke.color = C_BORDER
        stroke.strokeWidth = 10f
        canvas.drawCircle(cx, cy, radius, stroke)

        // 剩余的弧：归零时正好走完。比数字更早被余光看到，也比数字更「不用读」。
        val ratio = if (cd.totalMs <= 0L) 0f
        else (cd.remainingMs.toFloat() / cd.totalMs).coerceIn(0f, 1f)
        ring.color = accent
        ring.strokeWidth = 10f
        canvas.drawArc(oval, -90f, 360f * ratio, false, ring)

        // 向上取整：还剩 0.2 秒时显示 1，不会出现「0」卡在那里让人以为死机。
        val seconds = (cd.remainingMs + 999L) / 1000L
        text.textSize = VrType.canvas(VrType.NUM)
        text.color = C_TEXT
        canvas.drawText(seconds.toString(), cx, cy + 20f, text)
        centerText("秒", cy + 48f,VrType.canvas(VrType.SMALL), C_MUTED)

        // 2026-12-19：两句状态合成一行。原来 404 一行（还没动 / 已调整 N°）、
        // 434 一行（在动 / 已稳定 / 在限定的时间里摆好），三行里两行在说「你该干什么」。
        // 现在固定一句指令 + 一行实时状态；状态也是删掉世界参照之后，唯一能证明
        // 「系统在看着你」的东西，所以它必须留。
        centerText("转头到想要的朝向，保持静止", 405f,VrType.canvas(VrType.BODY), C_TEXT)
        val stateLine = when {
            warn -> "转动中"
            cd.steady -> "方向已稳定"
            cd.movedDeg > 0 -> "已转 ${cd.movedDeg}°"
            else -> "未转动"
        }
        centerText(
            stateLine, 439f,VrType.canvas(VrType.SMALL),
            when {
                warn -> C_WARN
                cd.steady -> C_ACCENT
                else -> C_MUTED
            }
        )
        centerText("单击定为前方 · 长按取消", 475f,VrType.canvas(VrType.SMALL), C_MUTED)
    }

    /**
     * 「你换姿势了，要不要把正前方挪过来？」
     *
     * 四条硬约束：
     * 1. **画面一帧不动**。检测到就动画面，等于把用户正在看的内容抢走；
     *    看 360 时抬头是常态，自动重定在这里是灾难。所以卡片挂着时下层整块不画
     *    （见 `render()`），只有这张卡出现在新方向。
     * 2. **卡片在候选方向的视线正前方**。`panelSpec` 把整块平面挪过去，
     *    用户不用转头去找它——要确认的是「我刚才那个姿势」，
     *    而任何「转头去找卡片」的动作都会把那个姿势改掉。
     * 3. **只有两个目标**。这一层是打断，打断上不该再摆一排按钮。
     * 4. 不铺压暗层。面板只有 48.5°×25.4°，压暗只能盖住中间一块，
     *    边缘露出一圈直角比不压更难看；卡片自己有不透明底，足够立得住。
     */
    private fun drawPosturePrompt(state: VrUiState) {
        // 2026-12-19：卡 784×328 → 488×224。
        // 784 是按栅格取 4 栏来的，但这一层最宽的内容行只有按钮组 424（2×200 + 24），
        // 两侧白白各空 180 —— 它是一层打断，不该占掉近一半视野。
        //
        // 3.0.2 核对稿 `visionos-posture-sample.html`（610×280 / r40 / 顶 180 / 标题 30sp@28 /
        // 说明 20sp@94 / 两键 250×70 gap 30 @152 / 轨道 200×2 @258 填 62%）。
        // 落地读数：卡 488×224 = 稿 ×0.8，顶 144 = 180×0.8，两键 200×56 gap 24、
        // 轨道 200×2 贴卡底 350 —— 全部同一系数，**直绘族几何按 0.8 整体落地**，
        // 字号另走 `VrType.canvas()` 的 `UiGrid.STAGE`（0.768）。两套系数并存是族内一致的，
        // 拿单个数字去比「稿 px vs 画布 px」会算出 4% 假差异。
        // 与稿的三处有意不同（都在本函数注释里写明了理由）：键高 70→56 回到全局动作体系、
        // 键宽 250→200 让整组居中、标题 30→TITLE 档。
        val pCx = UiGrid.CANVAS_W / 2f
        val card = RectF(pCx - 244f, 144f, pCx + 244f, 368f)
        VisionShape.drawGlass(
            canvas, card, VrTheme.R_PANEL,
            sceneVeil(VrTheme.PILL_VEIL), VrTheme.onLight(0x1AFFFFFF, 0x0A000000), VrTheme.onLight(0x33000000, 0x1F000000),
            (C_ACCENT and 0x00FFFFFF) or 0xAA000000.toInt(),
            (C_ACCENT and 0x00FFFFFF) or 0x4D000000,
            0xA6000000.toInt(),
            backdrop = backdrop
        )

        label("将当前方向设为正前方？", pCx, 188f,VrType.canvas(VrType.TITLE), C_TEXT, Paint.Align.CENTER)

        // 说出「我看到了什么」，用户才知道这次打断不是误判。
        // 这句话对「自动检测」和「自己点正前方」都成立，所以不带「检测到」。
        // 取整用四舍五入：对稿时抓到一个假差异 —— 样品值 0.314 rad 正好 18.0°，
        // `toInt()` 砍成 17°，界面读出来的数比真实姿态少 1°，看着像敏度偏了。
        val pitch = Math.round(Math.toDegrees((state.postureCandidate ?: 0f).toDouble())).toInt()
        val yaw = Math.round(Math.toDegrees(state.postureYaw.toDouble())).toInt()
        val parts = buildList {
            if (pitch > 8) add("抬头 $pitch°") else if (pitch < -8) add("低头 ${-pitch}°")
            if (yaw > 8) add("偏右 $yaw°") else if (yaw < -8) add("偏左 ${-yaw}°")
        }
        val where = if (parts.isEmpty()) "当前未正对画面" else parts.joinToString(" · ")
        label(where, pCx, 231f,VrType.canvas(VrType.SMALL), C_MUTED, Paint.Align.CENTER)

        // 12-10：两个按钮不铺满，按动作尺寸 200 宽、整组居中（读起来是「两个并列动作」，
        // 不是「一行分栏」）。
        // 2026-12-19：高 70 → 56、半径 28 —— 回到全局动作体系；70 是全站唯一一处。
        val pBtnW = 200f
        val pBtnH = 56f
        val pGap = 24f
        val pTop = 266f
        val postureButtons = listOf(
            RectF(pCx - pGap / 2f - pBtnW, pTop, pCx - pGap / 2f, pTop + pBtnH),
            RectF(pCx + pGap / 2f, pTop, pCx + pGap / 2f + pBtnW, pTop + pBtnH)
        )
        button(
            "postureOk", "设为正前方",
            postureButtons[0], VrAction.ConfirmPosture,
            highlighted = true
        )
        button(
            "postureNo", "保持原方向",
            postureButtons[1], VrAction.DismissPosture
        )

        // 候选自己会过期。给一条细条，让「它不会一直挡着」这件事看得见。
        // 2026-12-19：宽度从横贯 784（CONTENT_L..CONTENT_R）收到 200 并贴到卡底；
        // 颜色改回中性白 —— 强调色是留给焦点的，一条常驻倒计时不该再用它。
        val ttl = PostureTracker.CANDIDATE_TTL_MS.toFloat().coerceAtLeast(1f)
        val ratio = (state.postureRemainingMs / ttl).coerceIn(0f, 1f)
        fill.color = 0x1AFFFFFF
        canvas.drawRoundRect(RectF(pCx - 100f, 350f, pCx + 100f, 352f), 1f, 1f, fill)
        fill.color = 0x73FFFFFF
        canvas.drawRoundRect(
            RectF(pCx - 100f, 350f, pCx - 100f + 200f * ratio, 352f),
            1f, 1f, fill
        )
    }

    // ── 柜子层（V2.18 / B2）────────────────────────────────────────────
    /**
     * 换柜子整层：一屏摆出全部片源，凝视一次换整柜。
     *
     * 为什么值得单独一层：用户手里有两台 NAS、一台 PC、一个手机，戴镜后不能取手机，
     * 想换个设备看只能退出 VR。这一层把「换设备」变成一次凝视。
     *
     * 3 列 × 2 行 = 6 个目标（2.9.2 起是双列列表、一页 8 个），仍在「单屏 ≤9」以内。
     * 第一个固定是「全部片库」——
     * 不选柜子的时候才是默认视图，用户永远有一条回到全部的近路。
     */
    // 切换片库 = 板 636、圆角 32、内距 32、底钮 56 高居中、翻页钮在板外两侧。
    // 2.9.2：**3 列卡片 → 双列列表**。用户口径是「字体太大、显得很挤，文字又比较多，
    // 应该做成双列列表」—— 180 宽的卡只装得下一行 28 号字，长柜名要折两行，第二行
    // 再放「chip · N 部」，三行字压在 100 高的卡里，看着就是挤。
    // 现在每格 278×74、双列，一行柜名（24 号，超宽省略）+ 一行详情（20 号），
    // 一行一块、竖着排 — 这是列表该有的密度，也是文字多时的正确形态。
    // 572 = 636 − 2×32 正好是 2×278 + 16，于是「一页 8 个」是这条几何算出来的
    // （见 `CABINETS_PER_PAGE`）。
    private val CAB_W = 636f
    private val CAB_R = 32f
    private val CAB_PAD = 32f
    private val CAB_COLS = 2
    private val CAB_CELL_W = 278f
    private val CAB_CELL_H = 74f
    private val CAB_GAP = 16f
    private val CAB_GAP_Y = 10f
    private val CAB_GRID_T = 86f
    private val CAB_TITLE_TOP = 30f

    /**
     * 「切换片库」浮层（稿 `visionos-cabinets-sample.html`）。
     *
     * 12-19 用户三句指名一起落到这一屏：
     * ① 「翻页按钮悬浮在面板左右两侧，页数移到顶部中间」—— 翻页钮出板、页码进页眉；
     * ② 「【切换片库】是浮层」—— 板收到 636，与筛选 / 画面格式同一族窄板，不再撑 980；
     * ③ 「翻页的按钮做认真一点，图标都不居中」—— chevron 用 20×20 的 viewBox 在 48 圆里
     *    几何居中（不再靠字号凑基线），两枚共用同一条路径、只是镜像。
     */
    private fun drawCabinets(state: VrUiState) {
        // 取证件：`cabdemo:<n>` 塞一组假柜子（见 `demoCabinets`），只在这条调试通道下生效。
        // 模拟器片库恒空，没有它就只能拍到 316 高的空态板，双列列表的真实形态无从验证。
        val all = debugCabinets ?: state.cabinets
        val pages = maxOf(1, (all.size + CABINETS_PER_PAGE - 1) / CABINETS_PER_PAGE)
        val page = state.cabinetPage.coerceIn(0, pages - 1)
        val cabinets = all.drop(page * CABINETS_PER_PAGE).take(CABINETS_PER_PAGE)

        // 板高跟内容走（alpha8 那条决定，不许再钉死）：栅格只有一行时板就只留一行的高度。
        // 双列四行时：86 + 4×74 + 3×10 = 412 → 底钮 440 → 528。
        val rows = ((cabinets.size + CAB_COLS - 1) / CAB_COLS).coerceAtLeast(1)
        val gridH = rows * CAB_CELL_H + (rows - 1) * CAB_GAP_Y
        val actTop = CAB_GRID_T + gridH + 28f
        val cabH = actTop + 56f + CAB_PAD
        // 翻页钮竖直对齐栅格中心，也随行数走。
        val flipTop = CAB_GRID_T + gridH / 2f - 24f

        if (cabinets.isEmpty()) {
            // 2.5.1-alpha21：空态不能只剩右上电源钮（那是退出播放器）。空库是死路 ——
            // 戴着头显的人第一反应是找「回去」，不是找电源。
            overlayFrame("切换片库", CAB_TITLE_TOP, h = 316f, w = CAB_W, r = CAB_R) {
                centerText(
                    "尚无片源 · 回到戴镜前添加共享",
                    ovBase(150f, VrType.BODY),VrType.BODY, C_MUTED, CAB_W / 2f
                )
                small.textSize = VrType.BODY
                val bw = small.measureText("← 返回片库") + 68f
                fltPill(
                    RectF((CAB_W - bw) / 2f, 214f, (CAB_W + bw) / 2f, 270f),
                    "← 返回片库", VrAction.CloseCabinets, "closeCabinetsEmpty",
                    28f, VrType.BODY, C_TEXT
                )
            }
            return
        }

        overlayFrame("切换片库", CAB_TITLE_TOP, h = cabH, w = CAB_W, r = CAB_R) {
            // 页码：稿 `.pageno{top:37; 16px; 白 .52}` 居板宽正中 —— 与标题同一条水平线。
            // 它不占栅格，也不去跟翻页钮抢左右角（那是上一版把页码塞在页脚右端的原因）。
            label(
                "${page + 1} / $pages", CAB_W / 2f, 53f, VrType.SMALL,
                VrTheme.onLight(0x85FFFFFF, 0x850A0E16), Paint.Align.CENTER
            )

            for ((slot, cabinet) in cabinets.withIndex()) {
                // 末行不满一整行时**整行居中**（2026-12-23 定的规则，双列同样适用）：
                // 只有 1 个片库时那一块落在板宽正中，读起来不是「右边缺一块」。
                val row = slot / CAB_COLS
                val inRow = minOf(CAB_COLS, cabinets.size - row * CAB_COLS)
                val innerW = CAB_W - CAB_PAD * 2
                val rowW = inRow * CAB_CELL_W + (inRow - 1) * CAB_GAP
                val x = CAB_PAD + (innerW - rowW) / 2f + (slot % CAB_COLS) * (CAB_CELL_W + CAB_GAP)
                val y = CAB_GRID_T + row * (CAB_CELL_H + CAB_GAP_Y)
                cabinetRow(cabinet, RectF(x, y, x + CAB_CELL_W, y + CAB_CELL_H),
                    selected = cabinet.sourceId == state.cabinet)
            }

            // 翻页钮在**板外**：稿 `.flip.l{left:-76}` / `.flip.r{right:-76}` → 左钮 -76..-28、
            // 右钮 664..712；竖直对齐栅格中心（86 + 332/2 − 24 = 228）。翻到头就置灰，
            // 但仍留在原位 —— 按钮消失会让整块板左右不对称地晃一下。
            cabFlip(RectF(-76f, flipTop, -28f, flipTop + 48f),
                forward = false, enabled = page > 0, delta = -1)
            cabFlip(RectF(CAB_W + 28f, flipTop, CAB_W + 76f, flipTop + 48f),
                forward = true, enabled = page < pages - 1, delta = 1)

            // 底钮：稿 `.acts{top:446;gap:16}` + `.btn{padding:0 34;height:56;radius:28}`，
            // 整组居中。左「重新扫描」右「返回片库」—— 与片库左栏 5 格取消重扫入口后
            // 新拷进来的片子仍然找得到重扫这条路（DT-933 那一轮留的入口）。
            small.textSize = VrType.BODY
            val w1 = small.measureText("重新扫描") + 68f
            val w2 = small.measureText("返回片库") + 68f
            var bx = (CAB_W - (w1 + CAB_GAP + w2)) / 2f
            fltPill(RectF(bx, actTop, bx + w1, actTop + 56f),
                "重新扫描", VrAction.RescanLibrary, "rescanCabinets", 28f, VrType.BODY, C_TEXT)
            bx += w1 + CAB_GAP
            fltPill(RectF(bx, actTop, bx + w2, actTop + 56f),
                "返回片库", VrAction.CloseCabinets, "closeCabinets", 28f, VrType.BODY, C_TEXT)
        }
    }

    /**
     * 板外的翻页圆钮（稿 `.flip`：48 圆、`rgba(34,37,44,.97)` + 1px 内描边）。
     *
     * 图标手画而不走字形：20×20 的 viewBox 里 chevron 顶点在 (7.2|12.8, 10)，
     * 上下端各 4.6 / 15.4 —— 关于 centerY 对称，所以放进 48 圆里是几何居中。
     * 用 `drawPath` + 圆头描边，端点在圆内的视觉重量左右一致（字形做不到这一点，
     * 这也是用户说的「图标都不居中」）。置灰只降白度，形状不缩。
     */
    private fun cabFlip(rect: RectF, forward: Boolean, enabled: Boolean, delta: Int) {
        if (enabled) {
            addHit(
                if (forward) "cabNext" else "cabPrev",
                if (forward) "下一页" else "上一页", rect, VrAction.PageCabinets(delta)
            )
        }
        fill.color = if (enabled) 0xF222252C.toInt() else 0xE61C1F25.toInt()
        canvas.drawRoundRect(rect, rect.width() / 2f, rect.height() / 2f, fill)
        stroke.color = if (enabled) 0x1AFFFFFF else 0x0DFFFFFF
        stroke.strokeWidth = 1f
        canvas.drawRoundRect(rect, rect.width() / 2f, rect.height() / 2f, stroke)

        val s = 20f
        val ox = rect.centerX() - s / 2f
        val oy = rect.centerY() - s / 2f
        // 稿路径 `M12.6 4.6 L7.2 10 L12.6 15.4`（左向）与其镜像（右向）。
        val tip = if (forward) 12.8f else 7.2f
        val back = if (forward) 7.4f else 12.6f
        glyphPath.reset()
        glyphPath.moveTo(ox + back, oy + 4.6f)
        glyphPath.lineTo(ox + tip, oy + 10f)
        glyphPath.lineTo(ox + back, oy + 15.4f)
        stroke.color = if (enabled) 0xFFFFFFFF.toInt() else 0x38FFFFFF
        stroke.strokeWidth = 1.9f
        stroke.strokeCap = Paint.Cap.ROUND
        stroke.strokeJoin = Paint.Join.ROUND
        canvas.drawPath(glyphPath, stroke)
        stroke.strokeCap = Paint.Cap.BUTT
        stroke.strokeJoin = Paint.Join.MITER
    }

    /**
     * 一行柜子（2.9.2 起是**列表行**，不再是 180×100 的卡）：278×74、圆角 14、
     * 面 `CARD_FACE`；选中 = **白底 #f5f5f7 + 深字 #14161a**（与片库「全部片源」、
     * 筛选段选同一套「浅面深字」语言）。
     *
     * 字号：柜名 24（[VrType.SMALL]）、详情 20（[VrType.CAP]）。
     * 上一版是 28 / 24 —— 用户在盒子里看的是「字太大、很挤」：一行柜名放不下就折两行，
     * 再叠一行详情，100 高的卡里挤三行字。列表行换成一行主文 + 一行副文、字号各降一档，
     * 长柜名走省略号（[ellipsize]）而不是折行 —— 列表里折行会让同一列的两行不等高。
     */
    private fun cabinetRow(cabinet: Cabinet, rect: RectF, selected: Boolean) {
        addHit(
            "cabinet:${cabinet.sourceId}", cabinet.label, rect,
            VrAction.SwitchCabinet(cabinet.sourceId),
            lift = RectF(rect), liftRadius = 14f
        )
        if (selected) {
            fill.color = 0xFFF5F5F7.toInt()
            canvas.drawRoundRect(rect, 14f, 14f, fill)
        } else {
            VisionShape.drawMatte(
                canvas, rect, 14f, VrTheme.CARD_FACE, VrTheme.CARD_LIFT,
                VrTheme.onLight(0x12FFFFFF, 0x10000000)
            )
        }

        val ink = if (selected) 0xFF14161A.toInt() else C_TEXT
        val dim = if (selected) 0x85000000.toInt() else C_DIM
        val padL = 20f
        val maxW = rect.width() - padL * 2
        small.textSize = VrType.SMALL
        label(ellipsize(cabinet.label, maxW, small), rect.left + padL, rect.centerY() - 6f,
            VrType.SMALL, ink)
        val detail = if (cabinet.chip.isBlank()) "${cabinet.count} 部"
        else "${cabinet.chip} · ${cabinet.count} 部"
        small.textSize = VrType.CAP
        label(ellipsize(detail, maxW, small), rect.left + padL, rect.centerY() + 18f,
            VrType.CAP, dim)
    }

    /**
     * 播放控制台（V2.42 重做）。
     *
     * 旧版面是 40..984 × 300..500 的一块大板：10 段跳转 + 5 个文字运输键 +
     * 7 个文字快捷 = **22 个凝视目标**，自己定的「单屏 ≤9」从来没满足过。
     * 现在的规矩：
     * 1. 收成一条 120px 高的胶囊，只占画面下缘 7.3°，不再压住半个屏；
     * 2. 运输键全部换图标（⏮ ⏪ ⏸ ⏩ ⏭ 是通用符号，不需要中文）；
     * 3. 其余六个入口（片库/正前方/格式/设置/退出/字幕）保留文字标签——
     *    图标看不懂就点不动，而凝视没有「悬停提示」这条后路；
     * 4. V2.42 把跳转从 10 段降到 5 段；alpha35 干脆合并成**一整条**连续轨道，
     *    落点按真实凝视 x 换算（`VrAction.SeekAt`）。分段跳转会让「盯着 30%」
     *    实际跳到段中心，用户看到的就是进度在凝视点左右飘。
     *
     * 目标数 22 → 15 → 11（其中 10 个是 ≥66px / 4.0° 的大目标）。
     */
    /**
     * 播放页的「唤出控制」热区：当前内容正前方偏上、偏下各一条，
     * **以 [wakeAxisDeg] 为对称轴**。
     *
     * ## 对称轴是哪条线（2026-11-16 真机后改定）
     *
     * 是**用户正在看的内容中心**，不是参考系水平线。影院形态下银幕中心比水平线
     * 高约 7.1°（且随幕宽档位变化）；球面 / 180° / 鱼眼的内容中心就是参考系 0°。
     *
     * 旧版把轴钉在 0°，结果按用户的量法（从银幕中心起算）下区落在约 −85°、
     * 上区落在约 +71°：真机就是「低头差不多 90° 才看到细条、抬头找不到」。
     * 轴改到内容中心后，两侧才真的是从内容正前方起算的对称角度。
     *
     * `panelSpec` 播放页 pitch 恒 −13° 是「控制台画布挂在哪」，与唤醒轴无关；
     * 轴只看投影的内容中心。
     *
     * ## 位置
     *
     * 热区中心 = `[wakeAxisDeg] ± WAKE_SPAN_DEG` = **相对内容中心 ±68°**，半高 3°，
     * 即上 **+65°~+71°**、下 **−71°~−65°**（每条 6° 高，横向 25.2° 宽）。
     * 中心与半高都由两条边推导（`(INNER+OUTER)/2`、`(OUTER−INNER)/2`），
     * 不存在「两个字面量碰巧相等」的对称。
     *
     * 20:1x 为什么外移：用户判 38-44°「太靠中间，容易误触发」，要求在没有触发键时
     * 仍能唤出控制台，但**总体优先观影体验**。解法是把热区推到视野边缘，
     * 让误触发由位置挡住，而不是靠把热区做小 —— 做小会同时把「想找时找得到」也弄丢。
     * 横向因此放宽到 25.2°：位置够偏，横向宽一点只会更好压中，不会更容易误触发。
     *
     * 2026-11-19 真机：±78° 够得到、也能误触发，但「确实有点难操作」，
     * 于是中心内收到 ±68°（带宽、横向不变）。
     *
     * 必须按 `spec` 现算 y 而不是写死像素：`uiScalePercent` 会改面板物理尺寸，
     * 写死的 y 会随缩放漂到别的角度上。
     *
     * ## 视觉交给独立 quad，不画进主画布
     *
     * 主画布在播放页只覆盖 ±16.7°（100% 缩放），唤醒带远在画布之外：胶囊画不出来，
     * 进度环也会被画布边界裁掉（此前「操作计时的圆圈会被遮挡」）。而把主画布
     * 放大到能装下唤醒带会让字幕和按钮的字号比例一起塌掉，毁掉刚修好的可读性。
     *
     * 所以这里**只注册命中区**；提示由 `renderWakeBadge` 画成一条细线，写进一张
     * 独立的 1024×64 纹理，再由 `VrRenderer` 挂到热区中心方向的独立 quad 上。
     * quad 中心就落在那个方向、距眼 2 米，从内容正前方抬头/低头到带子中心时正对着它，
     * 不需要靠「主画布外延伸」来显示。悬停即出现、离开即消失，不悬停时零像素。
     *
     * 18:5x：提示从胶囊改成细线、并在设置里加了开关（`wakeZoneEnabled`）。
     * 开关关掉时**连命中区都不注册**。
     * 19:1x 定过 38°~44°；20:1x 外移到 **75°~81°**（带宽仍是 6°），
     * 2026-11-19 内收到 **65°~71°**；横向从 6.4° 放宽到 **25.2°**（原来太短、很难找）。
     *
     * 防重复触发靠 `GazeDetector.wakeMustLeave`：触发过一次后，视线必须离开
     * 唤醒区**且**控制台已收起，才允许重新累积。
     */
    private fun drawConsoleWakeHint(state: VrUiState) {
        // 未上膛时画布被「戴稳了？」头锁定层整块盖住；调瞳距 / 重定倒计时期间
        // 控制台是故意收起的，都不该冒出唤醒区。
        // alpha11：浮层（设置 / 字幕轨 / 格式）打开时也不该画 —— 播放页在浮层下当背景，
        // 那个白圆会浮在设置面板旁边，看着像个可以点的目标，点下去却什么都不会发生。
        if (!state.gazeArmed || state.ipdTuning || state.alignCountdown != null) return
        if (state.overlay != VrOverlay.NONE) return
        // 18:5x：设置里可关。关掉之后**连命中区都不注册** —— 只藏视觉、判定还在，
        // 等于「看不见却仍会误触发」，比不做开关更糟。
        // 触发键单击（`TriggerDispatcher.consoleWasHidden`）不走这里，关掉照样能唤出。
        if (!state.settings.wakeZoneEnabled) return

        val spec = panelSpec(state)
        val halfHeight = atan2((spec.height / 2f).toDouble(), 2.0)
        val halfWidth = atan2((spec.width / 2f).toDouble(), 2.0)

        /** 视线仰角（度，正为上）→ 画布 y。与 gazePoint() 是同一个映射，方向相反。 */
        fun yAt(deg: Double): Float =
            (H / 2f - (Math.toRadians(deg) - spec.pitch) / halfHeight * (H / 2f)).toFloat()

        // 横向半宽 ±12.6°（整条 25.2°），与细线视觉宽度严格相等 —— 看着线外就不该中。
        val dx =
            (Math.toRadians(WAKE_HALF_WIDTH_DEG.toDouble()) / halfWidth * (W / 2f)).toFloat()

        // 上 / 下各离「当前内容正前方」一个 WAKE_SPAN_DEG（当前 68°），
        // 以 [wakeAxisDeg] 对称。影院里这条轴是银幕中心（≈+7.1°），球面里是参考系 0°；
        // 两组都远在画布 0~512 之外，这里只注册命中区，视觉交给独立徽标 quad。
        val axis = wakeAxisDeg(state)
        val up = axis + WAKE_SPAN_DEG
        val down = axis - WAKE_SPAN_DEG
        val upTop = yAt((up + WAKE_HALF_DEG).toDouble())
        val upBottom = yAt((up - WAKE_HALF_DEG).toDouble())
        val downTop = yAt((down + WAKE_HALF_DEG).toDouble())
        val downBottom = yAt((down - WAKE_HALF_DEG).toDouble())

        targets += GazeTarget(
            "wakeConsoleUp", "唤出控制",
            RectF(W / 2f - dx, upTop, W / 2f + dx, upBottom),
            VrAction.ShowConsole
        )
        targets += GazeTarget(
            "wakeConsoleDown", "唤出控制",
            RectF(W / 2f - dx, downTop, W / 2f + dx, downBottom),
            VrAction.ShowConsole
        )
    }

    // ---- 唤出提示：独立纹理，不进主画布 ----

    /**
     * 独立画布：坐标就是纹理像素（1024×64），不参与主画布的 `TEX_SCALE` 缩放。
     *
     * 为什么不用主画布：主画布 1024×512 在播放页只覆盖 ±16.7°，唤醒带远在画布之外，
     * 超出部分会被裁掉 —— 上一版「计时的圆圈会被遮挡」正是这么来的。
     * 而把主画布放大到能装下唤醒带，字幕和按钮的字号比例会一起塌掉。
     */
    private val wakeBitmap = Bitmap.createBitmap(WAKE_W, WAKE_H, Bitmap.Config.ARGB_8888)
    private val wakeCanvas = Canvas(wakeBitmap)
    private val wakeFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    /**
     * 画出悬停提示：**一条细线**，进度在线内推进。
     *
     * 18:5x 用户要求「把提示从胶囊换成一条细线」。去掉的东西：胶囊底、描边、
     * 「凝视唤出控制」文字、左侧进度环 —— 它们在 6° 高的画面里占的面积
     * 比它提供的功能大得多。留下的只有：
     *
     * - **底线**：整条 25.2°，白色 40%，告诉你「这里能唤出」；
     * - **进度**：从左往右填成强调色，替代原来的环，仍然看得见还要停多久。
     *
     * 悬停才调用；不悬停时这张纹理根本不参与绘制，画面里零像素。
     * 线厚 [WAKE_LINE_PX]px / 纹理高 64px × quad 1.6° ≈ **0.35°**（真机约 5px）。
     *
     * @param progress 凝视进度 0~1，决定线内填充的比例。
     */
    fun renderWakeBadge(progress: Float): Bitmap {
        wakeCanvas.drawColor(Color.TRANSPARENT)

        val t = WAKE_LINE_PX
        val top = WAKE_H / 2f - t / 2f
        val bottom = WAKE_H / 2f + t / 2f
        val r = t / 2f

        // 底线：整条，低对比。它只承担「这里有个东西」，不抢注意力。
        wakeFill.color = VrTheme.onLight(0x66FFFFFF, 0x6614161B)
        wakeCanvas.drawRoundRect(RectF(0f, top, WAKE_W.toFloat(), bottom), r, r, wakeFill)

        // 进度：从左往右填。0 时不画，避免在起点留一个小圆头。
        val p = progress.coerceIn(0f, 1f)
        if (p > 0f) {
            wakeFill.color = C_ACCENT
            wakeCanvas.drawRoundRect(
                RectF(0f, top, WAKE_W * p, bottom), r, r, wakeFill
            )
        }
        return wakeBitmap
    }

    /**
     * 2.1.0：控制台收起后的缓冲指示。
     *
     * **它为什么不违反「非内容元素不侵占视野中央」**（16:3x 硬约束）：
     * 出现条件是 `buffering && wantPlay` —— 那一刻画面本来停着、完全不可观看，
     * 覆盖与否不改变「看不看得成」。用户 19:5x 的原话是「缓冲提示只会在画面
     * 处于不可观看的状态才出现」，即认可这条例外。控制台可见时**不出**：
     * 板顶已有「· 缓冲中」，两条同时出现只是噪音。
     *
     * 位置：y 292–340 → 视线 **−15.3° ~ −18.5°**。
     * - 在 2D 影院银幕下沿（−9.8°）之外的地面，也不压字幕（字幕最高到 y 284）；
     * - 比控制台（y 240 起、−12°）低一档，所以它出现时不会和「控制台正在展开」
     *   抢同一块位置，用户不会看到两块面板叠在一起闪一下。
     *
     * 不做动画：逐帧变化会让 UI 纹理每帧重传（`uiSignature` 按 1% 量化缓冲位置），
     * 为一条状态提示不值。百分比每变 1% 才重绘一次，本来就够「在动」。
     */
    private fun drawBufferingHint(state: VrUiState) {
        if (!state.buffering || !state.wantPlay) return

        val textLine = if (state.durationMs > 0L && state.bufferedMs > 0L) {
            val pct = (state.bufferedMs.toFloat() / state.durationMs).coerceIn(0f, 1f)
            "缓冲中 · ${(pct * 100f).toInt()}%"
        } else {
            "缓冲中"
        }

        // 2026-12-19：与片尾提示统一 —— 同一尺寸（272×51 / 圆角 25.5）、同一条锚线
        // y 470（画面下沿再上一点）。原来缓冲是 240×48 @292、片尾是 52 高 @406，
        // 两块同族提示各做各的尺寸和位置，来回切时会跳。
        val pill = RectF(376f, 470f, 648f, 521f)
        // 2026-12-05：与提示胶囊同一套玻璃。缓冲提示是「等」的时候唯一在动的东西，
        // 它压在画面上，纯色板会把正在缓冲的画面盖掉一块。
        VisionShape.drawGlass(
            canvas, pill, 25.5f,
            playStateVeil(), VrTheme.onLight(0x1AFFFFFF, 0x0A000000), VrTheme.onLight(0x33000000, 0x1F000000),
            (C_ACCENT and 0x00FFFFFF) or 0x99000000.toInt(),
            (C_ACCENT and 0x00FFFFFF) or 0x4D000000,
            0x99000000.toInt(),
            backdrop = backdrop,
            // 19:3x：稿 `.pill` 只声明了 veil + 两条内描边 + 投影，**没有整面提亮层**。
            // 带 LIFT 时胶囊内部比稿亮二十多级（实测 70 vs 稿 26），不管 veil 怎么降
            // 都是一块灰板 —— 这一层才是「实心板 / 薄玻璃」的分界。
            lift = 0
        )

        text.textSize = VrTheme.BODY
        text.color = C_TEXT
        canvas.drawText(textLine, W / 2f, 496f, text)

        // 已缓冲比例：轨道 + 填充。它回答「是在走还是真卡住了」——
        // 数字停住 = 卡住，数字在涨 = 正在读，不用再靠猜。
        val barL = 416f
        val barR = 608f
        val barY = 510f
        fill.color = VrTheme.onLight(0xFF3A3A40, 0xFFCFD4DC)
        canvas.drawRoundRect(RectF(barL, barY - 1.5f, barR, barY + 1.5f), 1.5f, 1.5f, fill)
        if (state.durationMs > 0L && state.bufferedMs > 0L) {
            val f = (state.bufferedMs.toFloat() / state.durationMs).coerceIn(0f, 1f)
            if (f > 0f) {
                fill.color = VrTheme.AccentCache
                canvas.drawRoundRect(
                    RectF(barL, barY - 1.5f, barL + (barR - barL) * f, barY + 1.5f),
                    1.5f, 1.5f, fill
                )
            }
        }
    }

    /**
     * alpha7：片尾提示 —— 「播完了 · 按一下重看」。
     *
     * 为什么需要它：短片播完时画面是**一张定格帧**，控制台 8 秒后淡出，
     * 屏幕上没有一个字说明「已经播完、按一下就能重看」。这个 App 要给别人用，
     * 而别人第一次拿到时看到的最后一幕正好就是这张不动的画面 ——
     * 和「卡死了」在视觉上完全无法区分。
     *
     * 位置放在**下方**而不是正中央：缓冲提示必须抢视线（回答「在走还是真卡住」），
     * 片尾是新常态、不紧急，不该压住定格画面。y 与收起态的控制台同一区域，
     * 控制台在的时候这里被它占着，所以只在收起时画。
     *
     * 只在收起态画：控制台展开时这一片区域就是控制台自己（它压在同一高度），
     * 硬画会被盖住，也没必要和它的进度条抢位置。片尾这件事全应用只有这一处说法。
     */
    private fun drawTailHint(state: VrUiState) {
        // 没上膛时整屏被「戴稳了？」盖着，画了也看不见。
        if (!state.gazeArmed) return
        // 是否画，判据只认 `atTail` 一处（见 VrUiState.atTail 的注释）。
        if (!state.atTail) return

        // 19:3x：按稿 `visionos-playstate-sample.html` 换成「播放结束 ＋ 一枚重看钮」。
        //
        // 原来这里是一条随单击绑定改文案的句子（「按触发键打开控制台」/「控制台内重看」），
        // 因为片尾除了按触发键没有别的出口。现在出口本身就在眼前、而且能点，
        // 那句话既没必要也没法写准（用户看的是按钮，不是他的绑定）。
        //
        // 稿面 1280：pill 高 64 / 圆角 32 / padding 0 12 0 24 / gap 16；
        // 按钮 40 高 / padding 0 22 / 圆角 20 / 字 18@500 —— 全部 ×0.8 落到画布。
        val padL = 19.2f
        // 稿的右内距 12（×0.8 = 9.6）。玻璃雾向外约 2 个画布单位，会把这道缝吃掉一半，
        // 肉眼就是「白钮贴着胶囊右沿要掉出去」——按转储边界实测补回 2。
        // 这个 2 不是设计值，是从 dx=1197(胶囊外沿) − 1176(按钮右沿) 反推的，改玻璃就得重测。
        val padR = 11.6f
        val gap = 12.8f
        val btnPadX = 17.6f
        val btnH = 32f
        val pillH = 51f
        val pillTop = 470f

        text.textSize = VrType.canvas(VrType.SMALL)
        text.textAlign = Paint.Align.LEFT
        val titleW = text.measureText("播放结束")
        text.typeface = typeMedium
        val btnW = text.measureText("重播") + btnPadX * 2f
        text.typeface = null

        val w = padL + titleW + gap + btnW + padR
        val l = W / 2f - w / 2f
        val pill = RectF(l, pillTop, l + w, pillTop + pillH)
        // 与缓冲提示同一套玻璃，描边用中性色而不是强调色 ——
        // 强调色在这里会被读成「有事情正在发生」，而片尾恰恰是「已经结束了」。
        VisionShape.drawGlass(
            canvas, pill, 25.5f,
            playStateVeil(), VrTheme.onLight(0x1AFFFFFF, 0x0A000000), VrTheme.onLight(0x33000000, 0x1F000000),
            VrTheme.RIM_TOP, VrTheme.RIM_BOTTOM,
            0x99000000.toInt(),
            backdrop = backdrop,
            // 19:3x：稿 `.pill` 只声明了 veil + 两条内描边 + 投影，**没有整面提亮层**。
            // 带 LIFT 时胶囊内部比稿亮二十多级（实测 70 vs 稿 26），不管 veil 怎么降
            // 都是一块灰板 —— 这一层才是「实心板 / 薄玻璃」的分界。
            lift = 0
        )

        text.color = C_TEXT
        text.textSize = VrType.canvas(VrType.SMALL)
        canvas.drawText("播放结束", l + padL, pillTop + pillH / 2f + 5.6f, text)

        val btnX = l + padL + titleW + gap
        val btnY = pillTop + (pillH - btnH) / 2f
        button(
            "tailReplay", "重播",
            RectF(btnX, btnY, btnX + btnW, btnY + btnH),
            VrAction.Replay, highlighted = true, ink = VrType.canvas(VrType.SMALL), glow = false
        )
        // 复位：后面的绘制都按左对齐算坐标，不能把这个状态漏出去。
        text.textAlign = Paint.Align.LEFT
    }

    /**
     * 字幕一行（画布坐标，与 [drawSubtitle] 同一套字号位置）。
     *
     * 12-11：瞳距返工把它从 [drawPlayer] 里抽出来 —— 调瞳距时控制台整套收起、播放页不画，
     * 但稿面 `body[data-sc="ipd"]` 里字幕（`.pcap` @ 386）**仍然在**：用户是「边看边调」，
     * 画面和字幕都得留着，否则调的时候不知道字幕会不会跟着偏。抽成方法后两处共用一份
     * 判据（开关 + 缓冲让位），不会出现「播放页有字幕、调瞳距时没有」的漂移。
     */
    private fun drawSubtitleLine(state: VrUiState) {
        if (state.settings.subtitlesEnabled && !(state.buffering && state.wantPlay)) {
            // 2.5.0-alpha8：延迟在查表这一步生效 —— 偏移为正时拿更早的时刻去查，
            // 字幕就整体晚出现；cues 本身不动，来回调不会累积误差。
            val at = state.positionMs - state.settings.subtitleDelayMs
            SubtitleParser.cueAt(state.subtitles, at)?.let { drawSubtitle(it) }
        }
    }

    private fun drawPlayer(state: VrUiState) {
        // 字幕独立于控制台淡出：戴镜时控制台消失，字幕仍需可读。
        // 2.5.1-alpha21：缓冲时不画字幕。
        //
        // 缓冲 pill（280×60 @ 画布 y 340）和字幕（y 300 居中）都压在画面中线附近，
        // 原来两者各自独立画，缓冲一出现 pill 就盖在字幕上。缓冲态本来听不清也看不清，
        // 字幕留着只是干扰 —— 直接让位给 pill。见 drawBufferingHint 的边界说明。
        drawSubtitleLine(state)
        if (!state.consoleVisible) {
            // alpha43：控制台淡出后不再「什么都没有」——留一个头控唤醒区，
            // 不摸触发键也能叫回来。触发键单击那条近路仍然保留。
            drawConsoleWakeHint(state)
            // 2.1.0：控制台收起后，缓冲就彻底没有任何反馈了 —— 画面停住、什么都没有，
            // 「缓冲」和「卡死」在 VR 里长得一模一样。见 drawBufferingHint 的边界说明。
            drawBufferingHint(state)
            // alpha7：片尾同理 —— 定格帧 + 空白画面，最像「卡死」。
            drawTailHint(state)
            return
        }

        // ── 15:0x 重排：字号放大 + 按钮拆两行 ─────────────────────────────
        //
        // 旧版面是一块 904×134px 的板，里面塞了「状态两行 + 时间码 + 进度条 +
        // 5 个运输键 + 5 个工具键」，字号只能压到 15–16px。面板同时还是 1.8×0.9，
        // 每度 21.1px —— 折算下来 15px 只有 **0.71°**，远低于可读下限，
        // 所以真机反馈是「片库调大了有用，控制台还是看不清」。
        //
        // 现在面板统一到 2.4×1.2（每度 14.8px @115%），板宽收到 760px（约 51°）、
        // 高放到 268px，按钮拆成两行：运输一行、工具一行。目标数仍是 11 个，
        // 只是不再挤在一条横条里；每个命中区都 ≥6° 宽、≥4° 高。
        // ── 控制台：稿 `.posw`（visionOS 26 浮条），1280×720 窗口坐标 + DS=0.8 ──
        //
        // 2.5.2-alpha8 之前这一层是「824×488 画布单位的一块 760×268 板 + 运输行 + 工具行」，
        // 与稿的「一条进度轨 + 一根浮条 + 右上时间」根本不是同一个东西。稿的数值全部落在
        // 1280×720 窗口里，所以整段推进 [winFrame]（只 scale 0.8、不平移），源码里的
        // 214 / 1066 / 504 / 546 就是稿上的数字；命中区由 [addHit] 换回画布坐标。
        winFrame { drawConsole(state) }
    }

    /**
     * 窗口坐标系：稿 `.win` 1280×720，源码里写的数字就是稿面像素。
     *
     * 2.5.2-alpha26：原来这里自己写 `scale(UiGrid.DS)`（= 整张画布，等于没内缩），
     * 与片库页各写一份 —— 这就是「同一个界面两个尺寸」的来源。现在统一走 [stageApply]，
     * 和片库/设置板同一个舞台，只是没有内层偏移。
     */
    private fun winFrame(body: () -> Unit) {
        stageApply(UiGrid.DS)
        body()
        stageRestore()
    }

    /**
     * 控制台本体（稿坐标）。数值出处 `GazeReel-界面.html` 420–460 行：
     * `.posprog` 214 起 / 852 宽 / top 504 / h16 / r8 / 轨道白 24% / 缓冲白 34% / 已播纯白；
     * `.posknob` 22 白圆；`.postc` right 214 / top 462 / 15px；
     * `.posbar` 214/546 / 852×88 / r44 / 灰 30% / 内描边 10% / 顶边迎光 22%；
     * `.posseek` 68 高 / r34 / margin 0 28；`.posbtn` 44 圆钮 / 图标 22 / `.posplay` 68 / 图标 28。
     *
     * 取的是 `body[data-seek="wing"]` 那一档（852 宽）：用户已定「播放键居中 + 左右各 4 枚 +
     * 双翼快退快进」；solo 档是 628 宽、没有双翼。
     */
    private fun drawConsole(state: VrUiState) {
        val step = state.settings.seekStepSeconds
        val played = if (state.durationMs > 0L) {
            (state.positionMs.toFloat() / state.durationMs).coerceIn(0f, 1f)
        } else 0f
        val buffered = if (state.durationMs > 0L && state.bufferedMs > 0L) {
            (state.bufferedMs.toFloat() / state.durationMs).coerceIn(played, 1f)
        } else played

        val progL = 214f
        val progR = 1066f
        val progT = 504f
        val progH = 16f
        // 2.10.6：拖动时「目标时间」不再挂在定位线下面那朵白底气泡里（原 `.posdrop`）。
        //
        // 用户报「进度条调节时的时间预览超出胶囊容器了」。根因不是偏移没调好，是那块
        // 几何在这个字号下不成立：稿 `.posdrop` 是 1280 稿空间的 11.5px 字 / 18 高，
        // 而实现里时间是 `VrType.CAP`（基准 20，字号档还要再乘倍率），字比胶囊高；
        // 水平方向也没夹在 `progL..progR` 里，拖到两端就整个探出轨道。
        // 现在改成**就地换值**：拖动期间右下角那串时间码直接显示目标时间、换成强调色，
        // 松手回落成「已播 / 总长」。少一块浮层，也就没有越界这回事。
        // 偏离登记见 docs/design/parity-D2.md「八、2.10.6 登记偏离：拖动时间预览」。
        var seekTargetMs: Long? = null
        // 2.10.4：**浮条在场 → 进度条整条退场**（不画、也不收命中）。
        //
        // 用户定的规则比「收命中下沿」干净：两者本来就占同一片区域，靠几何让位只能把
        // 重叠压小，压不到零；从显示层直接分开，既不叠也不抢。`peekShown` 由
        // `updatePeekHover` 在画面板之前算好（含落值浮条那一段）。
        //
        // 3.0.1：**不再按 `peekShown` 硬切**，改按 [progressA] 的 alpha 交接。
        // 整块（轨 + 滑块 + 定位线）包在限定矩形的 saveLayerAlpha 里，只淡这一条带子；
        // 时间码与「缓冲中」不跟着淡 —— 它们是信息，不是进度条。
        // `progressA == 1` 时不开图层，常态零开销。
        val progressFading = progressA < 0.996f
        if (progressFading) {
            canvas.saveLayerAlpha(
                RectF(progL - 24f, 488f, progR + 24f, 538f),
                (progressA * 255f).toInt().coerceIn(0, 255),
                Canvas.ALL_SAVE_FLAG
            )
        }
        if (progressA > 0.004f) {
            fill.color = 0x3DFFFFFF
            canvas.drawRoundRect(RectF(progL, progT, progR, progT + progH), 8f, 8f, fill)
            if (buffered > 0f) {
                fill.color = 0x57FFFFFF
                canvas.drawRoundRect(
                    RectF(progL, progT, progL + (progR - progL) * buffered, progT + progH), 8f, 8f, fill
                )
            }
            if (played > 0f) {
                fill.color = 0xFFFFFFFF.toInt()
                canvas.drawRoundRect(
                    RectF(progL, progT, progL + (progR - progL) * played, progT + progH), 8f, 8f, fill
                )
            }
        }

        // 滑块：22 白圆（稿 `.posknob` 22×22，top 501 → 圆心 = 轨心 512）+ 0.5px 深色环。
        // 裸白圆在亮画面上会「化」进背景，那圈 0.5px 是让它永远有边界的唯一办法；
        // 稿还有 `0 4px 12px rgba(0,0,0,.46)` 的下投影，落成一圈下移的柔影。
        // ── 逐条照稿 `GazeReel-界面.html:394–420` + 脚本 2172–2232 ────────────
        // `.posknob` `scale(calc(1 + var(--p)*.18))`、`0 0 0 calc(var(--p)*9px)`
        //   rgba(255,255,255,.20)；`.lit` → `scale(1.14)`（落值那一顿，420ms）。
        // 视线一进轨，滑块**立刻吸附到视线点**再原地充能；落值后定住，
        // 视线离开才回到已播位置。短线 `.posmark b` 是 2×24 静置刻度，不缩放。
        // 2.10.4：**滑块与定位线也跟着退场**。只把轨隐掉、留着滑块，等于屏幕正中
        // 悬着一颗白球压在新浮条下面 —— 那不叫「进度条不显示」。时间码留着：
        // 它不是进度条，浮条在场时「看到第几分」仍然是需要的信息。
        if (progressA > 0.004f) {
        val knobCy = progT + progH / 2f
        val gazingSeek = activeGazeTargetId == "seekBar"
        val litSeek = gazeDoneId == "seekBar" && gazeFrameNow - gazeDoneAt < 420L
        val hoverSeek = if (gazingSeek) gazeLocalX()?.coerceIn(progL, progR) else null
        // 2026-12-21（用户报「滑块只剩一半 / 不回正确位置」）：滑块位置交 [trackGaze]。
        // 悬停只画竖线、充能才搬滑块、中断回当前进度 —— 原来的
        // `gazeX ?: lastSeekX ?: 进度` 在视线离开后由残留 x 定住，进度条于是不回位。
        val (knobX, markSeekX, seekP) = trackGaze(
            "seekBar",
            progL + (progR - progL) * played,
            hoverSeek,
            if (gazingSeek) gazeHoldProgress else 0f,
            litSeek
        )
        // 2.5.5-alpha6：进度条**不另加线** —— 稿的 `.posmark`（2×24 竖线）本来就是这条
        // 「定位线」，再叠一根只会出现两根差几像素的线。看不见的原因是它的颜色：
        // 稿写的是 rgba(255,255,255,.62)，压在亮画面上等于隐形（用户报的正是这个）。
        // 所以在下面把 `.posmark` 改成「白芯 + 深色描边」，亮片暗片都能立住。
        val knobScale = if (litSeek) 1.14f else 1f + seekP * 0.18f
        val knobR = 11f * knobScale
        if (seekP > 0f) {
            // 2.5.5-alpha6：同上，蓄力环按主题取色。
            fill.color = VrTheme.onLight(0x33FFFFFFL, 0x26000000L)
            canvas.drawCircle(knobX, knobCy, knobR + seekP * 9f, fill)
        }
        fill.color = 0x3D000000
        canvas.drawCircle(knobX, knobCy + 4f, knobR + 2f, fill)
        fill.color = 0x1A000000
        canvas.drawCircle(knobX, knobCy, knobR + 0.5f, fill)
        fill.color = 0xFFFFFFFF.toInt()
        canvas.drawCircle(knobX, knobCy, knobR, fill)

        // `.posmark`：视线压住轨时出现；短线 2×24 `rgba(255,255,255,.62)`，
        // 落值后 `.done` → 16 高、28% 白、top 8。
        // 2.10.6：原来线下还挂一朵白底 `.posdrop` 报目标时间，已删（越界，见上）。
        val mkX = markSeekX
        if (mkX != null) {
            val done = !gazingSeek
            // 2.5.5-alpha6：白芯改成两段画 —— 先 4px 深色描边、再 2px 白芯。
            // 稿只给了白线（rgba(255,255,255,.62)），压在亮画面上零对比；
            // 描边让它在任何画面上都有边界，白芯保留稿的观感。
            val mkTop = if (done) 504f else 500f
            val mkH = if (done) 16f else 24f
            fill.color = 0x59000000
            canvas.drawRoundRect(RectF(mkX - 2f, mkTop, mkX + 2f, mkTop + mkH), 1f, 1f, fill)
            fill.color = if (done) 0x47FFFFFF else 0x9EFFFFFF.toInt()
            canvas.drawRoundRect(RectF(mkX - 1f, mkTop, mkX + 1f, mkTop + mkH), 1f, 1f, fill)
            seekTargetMs =
                (state.durationMs * ((mkX - progL) / (progR - progL)).coerceIn(0f, 1f)).toLong()
        }

        }

        // 3.0.1：进度条这一带画完了，撤掉淡入淡出的离屏层（`progressFading` 时才开过）。
        if (progressFading) canvas.restore()

        // 时间：`.postc` right 214 / top 462 / 15px / rgba(255,255,255,.80)。        // 15px 行高 1 → 基线落在 462 + 12 ≈ 474。稿把已播与总长合成一条
        // 「12:41 / 48:20」，不再是左右各一个时间码 —— 左边那个位置留给下面的「缓冲中」。
        //
        // 2.10.6：拖动进度条期间这一格**就地换值** —— 显示目标时间、换强调色，
        // 松手回落成「已播 / 总长」。这就是用户要的「时间预览」，不再另开浮层。
        val seeking = seekTargetMs != null
        label(
            if (seeking) {
                "${formatTime(seekTargetMs!!)} / ${formatTime(state.durationMs)}"
            } else {
                "${formatTime(state.positionMs)} / ${formatTime(state.durationMs)}"
            },
            progR, 474f, VrType.SMALL,
            if (seeking) C_ACCENT else 0xCCFFFFFF.toInt(), Paint.Align.RIGHT
        )
        // 稿里没有「缓冲中」，但 VR 里缓冲和卡死在画面上一模一样，这条信息不能删：
        // 放在同一基线的左端（与进度轨起点对齐），强调色，不和时间串抢位置。
        if (state.buffering) label("缓冲中", progL, 474f,VrType.SMALL, C_ACCENT)

        val barT = 546f
        val barB = 634f
        val barCy = (barT + barB) / 2f
        // 浮条：灰 30% 玻璃（稿 `.posbar` 的 `rgba(128,128,128,.30)`）+ 1px 内描边 +
        // 顶边迎光。只铺这条 852×88，不铺整窗底。
        //
        // 四个通道对着稿的 box-shadow 逐条取：
        //   `inset 0 1px 0 rgba(255,255,255,.22)` → rimTop 0x38（22%），1.2px 实高光；
        //   `inset 0 0 0 1px rgba(255,255,255,.10)` → rimBottom 0x1A（10%），内描边；
        //   环境光衰减给 0：`drawGlass` 自己已经压了 6% 的整面提亮（LIFT），
        //   再叠一层 8% 的顶部渐变就会超过稿。实测稿的条在纯黑上是 rgb(45,48,52)，
        //   30% + LIFT 正好落在这一档；先前给 0xD9FFFFFF 时实测翻到 ~#999。
        //
        // 外投影不走 drawGlass：它按 `radius*2+10` 定模糊半径，88 高的胶囊会拿到
        // 98px 的模糊 —— 实测落成一大团黑晕，比稿的 `0 20px 48px -18px` 重一个量级。
        // 这里自己画一条紧的，并且**先挖掉条身再画**（同 CSS `box-shadow` 不画到元素底下）。
        val barRect = RectF(214f, barT, 1066f, barB)
        canvas.save()
        canvas.clipOutPath(
            android.graphics.Path().apply {
                addRoundRect(barRect, 44f, 44f, android.graphics.Path.Direction.CW)
            }
        )
        barShadow.color = 0x66000000
        barShadow.maskFilter = android.graphics.BlurMaskFilter(30f, android.graphics.BlurMaskFilter.Blur.NORMAL)
        canvas.drawRoundRect(
            RectF(barRect.left, barRect.top + 16f, barRect.right, barRect.bottom + 16f), 44f, 44f, barShadow
        )
        barShadow.maskFilter = null
        canvas.restore()

        VisionShape.drawGlass(
            canvas, barRect, 44f,
            // 2.7.0：这条浮条原来直接写死 0x4D808080，绕过了 sceneVeil —— 热调
            // `tools/tune_glass.sh float` 与亮场景提亮对它全都不生效，亮度读数和
            // 播放键的底就永远比别的浮层暗一档。走 sceneVeil 后灰底不变（暗场景里
            // 提亮量是 0），亮场景才会跟着抬。
            veil = sceneVeil(0x4D808080), ambientTop = 0x00000000, innerBottom = 0x1F000000,
            rimTop = FLOAT_RIM_TOP, rimBottom = 0x1AFFFFFF, shadow = 0,
            backdrop = backdrop
        )

        // 双翼胶囊：宽 = 44 + 8 + 68 + 8 + 44 = 172，以播放键（640）为中心 → 554..726。
        //
        // `stroke` 是全局共用的 Paint，别处会把它的 style 改成 FILL 且不还原
        // （1402 / 1511 行）。这里必须先声明成 STROKE —— 否则这条描边会把整只胶囊
        // 填成 16% 白，实测胶囊底色 103（稿 67）。
        //
        // 2.8.11：胶囊 172×68 → 200×80（52 + 8 + 80 + 8 + 52），圆心仍 640 → 540..740，
        // 圆角 34 → 40；左右两组键的键心不动（264/344/424/504 与 776/856/936/1016），
        // 钮径 52 后与胶囊的缝仍是 10（530 → 540、740 → 750）。
        val seekL = 540f
        val seekR = 740f
        fill.color = 0x1AFFFFFF
        canvas.drawRoundRect(RectF(seekL, barCy - 40f, seekR, barCy + 40f), 40f, 40f, fill)
        stroke.style = Paint.Style.STROKE
        stroke.color = 0x29FFFFFF
        stroke.strokeWidth = 1f
        canvas.drawRoundRect(RectF(seekL, barCy - 40f, seekR, barCy + 40f), 40f, 40f, stroke)

        // 左组按「从播放键往外」排：上一个 / 格式 / 音量 / 亮度（素材组反向，位置同稿）。
        // 键心间距 80 = 44 圆钮 + 稿的 wing 档 `gap 36`（`body[data-seek="wing"] .posgrp{gap:36px}`）。
        // 数值取自 1:1 渲染图 `design-play.png` 实测：键心 264.5 / 345 / 424.5 / 503。
        val leftCenters = floatArrayOf(504f, 424f, 344f, 264f)
        posButton("pPrev", "上一个文件", leftCenters[0], barCy, Glyph.PREV, VrAction.Previous)
        posButton("pFmt", "格式", leftCenters[1], barCy, Glyph.FRAME, VrAction.OpenFormat)
        // 2026-12-10：稿 1288 —— 这两个键**不改值**，它们的职责是「悬停 150ms 把浮条浮出来」，
        // 值由浮条轨道在 1.2s 驻留后落。原来这里是 `Adjust("volume", 1)`：按一下就
        // +1 档、浮条落值后才闪一下，与稿的「预览 → 驻留 → 落值」完全不是一件事。
        posButton("pVol", "音量", leftCenters[2], barCy, Glyph.SPEAKER, VrAction.PeekAdjust("volume"), peekOnly = true)
        posButton("pLum", "亮度", leftCenters[3], barCy, Glyph.SUN, VrAction.PeekAdjust("brightness"), peekOnly = true)

        // 双翼：快退 / 快进并入播放键胶囊，不新增独立按钮位。
        wingButton(
            "rew", "快退 ${VrSettings.seekStepLabel(step)}", seekL + 26f, barCy,
            Glyph.SEEK_BACK, VrAction.SeekBy(-step)
        )
        wingButton(
            "fwd", "快进 ${VrSettings.seekStepLabel(step)}", seekR - 26f, barCy,
            Glyph.SEEK_FORWARD, VrAction.SeekBy(step)
        )

        // 播放键：68 白圆，整条控制台上唯一的纯白块（稿 `.posplay`）。
        // 键形跟意图 wantPlay 走、不跟 isPlaying 走：缓冲时 isPlaying=false，翻回三角形
        // 会让「想继续看」变成「再点一下暂停」。
        //
        // 2.8.11：68 → 80（r 34 → 40），与同条其它键 52 的差距仍是一档（1.54×），
        // 命中带 ±38/±40 → ±48。
        addHit(
            "transportPlay", if (state.wantPlay) "暂停" else "播放",
            RectF(640f - 48f, barCy - 48f, 640f + 48f, barCy + 48f), VrAction.TogglePlay
        )
        fill.color = 0xFFFFFFFF.toInt()
        canvas.drawCircle(640f, barCy, 40f, fill)
        // 2.5.2-alpha13：这里原来写的是 `0x0A0C10` —— 六个十六进制位，在 Int 里
        // 前两位就是 alpha，于是 alpha=0x00，图标画出来是全透明的，白圆成了个空盘
        // （实机报的「播放键变成全白」）。稿面 `#0A0C10` 是不透明的，必须补 FF。
        glyph(if (state.wantPlay) Glyph.PAUSE else Glyph.PLAY, 640f, barCy, 32f, 0xFF0A0C10.toInt(), 2.6f)

        // 右组：下一个 / 字幕 / 片库 / 设置。片库与设置都在条里，播放页不再有隐藏出口。
        // 键心 776 / 856 / 936 / 1016（同样 80 间距，实测 778 / 856.5 / 936.5 / 1016.5）。
        val rightCenters = floatArrayOf(776f, 856f, 936f, 1016f)
        posButton("pNext", "下一个文件", rightCenters[0], barCy, Glyph.NEXT, VrAction.Next)
        posButton("pSub", "字幕", rightCenters[1], barCy, Glyph.CC, VrAction.OpenSubtitleTracks)
        posButton("pLib", "片库", rightCenters[2], barCy, Glyph.GRID, VrAction.Back)
        posButton("pSet", "设置", rightCenters[3], barCy, Glyph.SLIDERS, VrAction.OpenSettings)

        // 进度轨命中：整条只注册一个目标，具体 fraction 在确认那一刻由 resolveAction()
        // 按真实凝视 x 换算。pendingSeek 存的是**画布**坐标（那边拿 gazePoint 的 x 比），
        // 所以这里乘回 DS。命中高 56（稿 `.poshit` 496–552），与浮条上沿 546 有 6px 交叠，
        // 但那条带子在 546 之前只有进度轨与浮条本体的空白，不会抢到按钮。
        // 2.5.2-alpha27：同一条坐标映射（[canvasX]），别再手写 `* UiGrid.DS`。
        // 缺 STAGE_X / STAGE_K 时进度轨的值范围比真实轨道窄且整体左移，
        // 落点会系统性偏左（拖动条只能跳到偏早的位置）。
        pendingSeekLeft = canvasX(progL)
        pendingSeekRight = canvasX(progR)
        // 2.10.4：**浮条在场就不注册 seekBar**。画面上没有这条轨，命中表里也不该有它 ——
        // 否则「看不见的东西仍然会抢落点」，而用户报的「被进度条干扰」根源正是它。
        // `pendingSeekLeft/Right` 照旧发布：那是值域真源，与「这一帧收不收这个目标」无关。
        if (!peekShown) {
            addHit("seekBar", "跳到凝视的位置", RectF(progL, 496f, progR, 552f), VrAction.SeekAt)
        }
    }

    /** `.posbtn`：44 可见圆钮 / 图标 22 / 命中 60×80（横向到键距中线相切、纵向满 80）。 */
    /**
     * 控制台键（稿 `.posbtn`，44 圆钮 / 图标 22 / 命中 60×80）。
     *
     * 2026-12-10：**凝视动效补回稿里的那圈环**。稿 465–475 行写得很清楚：
     * `.ring{inset:-7; opacity:0 → :hover 1, .2s}`、圆
     * `stroke-dasharray:100; stroke-dashoffset:calc(100 - var(--p)*100)`（从 12 点顺时针
     * 画到 p）、`.done{transform:scale(1.05)}` + 描边 2.8 纯白；
     * `.posbtn:hover{background:rgba(255,255,255,.10)}`。
     * 这里原来只有一个「进度到 97% 才突然出现」的 22 半径白圆底 —— 既没有蓄力弧，
     * 也没有满格那一顿，用户在真机上看到的就是「按了半天没有任何反应」。
     */
    private fun posButton(
        id: String,
        name: String,
        cx: Float,
        cy: Float,
        kind: Glyph,
        action: VrAction,
        /**
         * 只负责「把浮条带出来」的键（音量 / 亮度）。
         *
         * 2.10.4：这两个键的职责就是「准星一压上去 → 浮条出来 + 一圈蓝轮廓」。蓝轮廓是
         * 「你现在指着的是它」的指示，不是「再等 900ms 才生效」的确认；给它们画蓄力弧，
         * 用户看到的就是「浮条都出来了，它还在那儿转圈」，纯多余（用户原话）。
         *
         * 满格那一下仍然会触发（`PeekAdjust` → `keepConsoleAlive()`，只把控制台保活），
         * 所以这里只掐**视觉**，命中与动作一行不动 —— 免得为了好看把可达性改坏。
         */
        peekOnly: Boolean = false
    ) {
        // 命中区 = 看见的那颗键：`.posbtn` 44 + `.ring` 外扩 7 → 58。原来写 60×80（竖着
        // 比键高一截），准星在键上下空白处也会蓄力 —— 用户说的「命中区对不上」就是这里。
        // 2.8.11：键径 44 → 52（r26），命中带同步放到 ±34（=52 + 外环 8 的直径）。
        addHit(id, name, RectF(cx - 34f, cy - 34f, cx + 34f, cy + 34f), action)
        val power = gazePower(id)
        val done = gazeDoneId == id && gazeFrameNow - gazeDoneAt < GAZE_HOLD_MS
        val peekOpen = peekKey != null && peekKey == peekKeyOf(id)
        // 2.10.4：`peekOnly` 键（音量 / 亮度）**不做充能表现**，见参数注释。
        val chargeShown = !peekOnly
        val r = POS_BTN_R * (if (done && chargeShown) 1.05f else 1f)
        // `.posbtn:hover` / `.posbtn.peek-open`：10% 白底；浮条打开时再加一圈强调色。
        if (peekOpen || (chargeShown && (power > 0.001f || done))) {
            fill.color = 0x1AFFFFFF
            canvas.drawCircle(cx, cy, r, fill)
        }
        // 蓝轮廓 = 「你正指着它」。音量/亮度键只要被指着就一直有，不等充能；
        // 其余键保持原口径（充能起来之后交给蓄力弧，两圈叠着画会糊成一坨）。
        if (peekOpen && (chargeShown || power <= 0.001f)) {
            arcPaint.color = 0xCC3C84F6.toInt()
            arcPaint.strokeWidth = 2f
            canvas.drawCircle(cx, cy, r + 8f, arcPaint)
        }
        // 蓄力弧：`--p` 直接用凝视进度（稿 `p = pow(t,1.8)` 由输入层给），
        // 满格那一顿 `.done` 里描边变 2.8 纯白、整圈仍在。
        if (chargeShown && (power > 0.001f || done)) {
            arcPaint.color = if (done) 0xFFFFFFFF.toInt() else 0xF0FFFFFF.toInt()
            arcPaint.strokeWidth = if (done) 2.8f else 2.2f
            canvas.drawArc(
                RectF(cx - r - 8f, cy - r - 8f, cx + r + 8f, cy + r + 8f),
                -90f, 360f * (if (done) 1f else power), false, arcPaint
            )
        }
        glyph(kind, cx, cy, 26f, 0xFFFFFFFF.toInt(), 2.6f)
    }

    /** `.psk`：双翼 44×68 / 图标 26 / 命中 52×80；按住可连发（与原来 transportButton 一致）。 */
    private fun wingButton(
        id: String,
        name: String,
        cx: Float,
        cy: Float,
        kind: Glyph,
        action: VrAction
    ) {
        // 2.8.11：双翼图标 26 → 30、命中 52×80 → 64×92（与主键 68 的命中带同档）。
        addHit(id, name, RectF(cx - 32f, cy - 46f, cx + 32f, cy + 46f), action, repeatable = true)
        glyph(kind, cx, cy, 30f, 0xFFFFFFFF.toInt(), 2.6f)
    }

    /** 字幕画在控制台上方，不与 300px 起的面板重叠；半透明底保证亮画面下可读。 */
    private fun drawSubtitle(value: String) {
        val lines = value.split('\n').take(2)
        // 2.5.0-alpha2：字号 / 颜色 / 底衬 / 位置四档全部走设置里的「字幕样式」。
        // 基准 30px 是 15:0x 定的（26px 在暗场景里追不上），三档倍率作用在它上面。
        val base = 30f * VrSettings.SUBTITLE_SIZE_SCALES[
            state().settings.subtitleSizeIndex.coerceIn(0, VrSettings.SUBTITLE_SIZE_SCALES.lastIndex)
        ]
        small.textSize = base
        val widest = lines.maxOf { small.measureText(it) } + 60f
        val top = VrSettings.SUBTITLE_POS_TOPS[
            state().settings.subtitlePosIndex.coerceIn(0, VrSettings.SUBTITLE_POS_TOPS.lastIndex)
        ]
        val lineH = base * 1.27f
        val bottom = top + base * 0.72f + lines.size * lineH
        val alpha = VrSettings.SUBTITLE_BG_ALPHAS[
            state().settings.subtitleBgIndex.coerceIn(0, VrSettings.SUBTITLE_BG_ALPHAS.lastIndex)
        ]
        if (alpha > 0) {
            fill.color = (alpha shl 24) or 0x0A0A0C
            canvas.drawRoundRect(
                RectF(W / 2f - widest / 2f, top, W / 2f + widest / 2f, bottom), 12f, 12f, fill
            )
        }
        text.textSize = base
        text.color = VrSettings.SUBTITLE_COLORS[
            state().settings.subtitleColorIndex.coerceIn(0, VrSettings.SUBTITLE_COLORS.lastIndex)
        ]
        lines.forEachIndexed { i, line ->
            canvas.drawText(line, W / 2f, top + base * 0.72f + i * lineH, text)
        }
        small.textSize = VrTheme.BODY
        text.textSize = VrTheme.ITEM
        text.color = C_TEXT
    }

    /**
     * 2.5.0-alpha2：控制台「字幕轨」——选哪一条。
     *
     * 只列**真实存在**的项：自动 / 关，加上这一部片子真的探到的外挂轨
     * （`state.subtitleTracks`，由 coordinator 打开本页时探测）。没有的轨不画，
     * 不放假选项——按下去什么都不会发生，比没有更糟。
     */
    /**
     * 稿 `.subt`：标题 (32,30)、说明 (right 32,40)、列表 (32,105) 916 宽、行 70 + 缝 6、
     * 动作行 (470) 左右各 450、底钮 230×70 (375,556)。
     */
    // 字幕轨道稿面参数（`visionos-subtitle-sample.html`）：板 420 宽圆角 32、内距 32
    // （内容 356）、行 54 高圆角 18 内距 20 行距 4、标题 (32,36)、列表 (32,92)、
    // 底钮「返回播放」56 高居中。5 行时底钮 402、板高 490 —— 与稿完全一致。
    private val SUB_W = 420f
    private val SUB_R = 32f
    private val SUB_PAD = 32f
    private val SUB_IN = 20f
    private val SUB_ROW_H = 54f
    private val SUB_ROW_GAP = 4f
    private val SUB_LIST_T = 92f
    private val SUB_ACT_GAP = 24f

    /**
     * 字幕轨道（稿 `visionos-subtitle-sample.html`）。
     *
     * 这一层回答的是「这一部看哪条字幕」，选项本来就少（自动 / 关 / 外挂 srt / 外挂 vtt），
     * 所以稿用**单列 356 宽**的窄板，而不是 916 宽的横条 —— 每行 54 高、内距 20，
     * 一行一个目标，不用横着找。
     *
     * 「选择字幕文件…」按稿是**列表最后一行**，不是底部的动作按钮：它和「自动 / 关 /
     * 外挂」是同一件事的第五种答法，放在同一列里语汇才对。缺「所有文件访问」时再补
     * 一行授权入口，**板高跟行数走**（5 行 = 稿的 490、6 行 = 548），留白只留在底边。
     */
    private fun drawSubtitleTracks(state: VrUiState) {
        val current = state.settings.subtitleTrack
        val tracks = buildList {
            add(VrSettings.SUBTITLE_TRACK_AUTO to "自动")
            add(VrSettings.SUBTITLE_TRACK_OFF to "关")
            for (ext in state.subtitleTracks) add(ext to "外挂 ${ext.uppercase()}")
        }
        val needsGrant = !state.allFilesAccess
        val rowCount = tracks.size + 1 + if (needsGrant) 1 else 0
        val actTop = SUB_LIST_T + rowCount * (SUB_ROW_H + SUB_ROW_GAP) - SUB_ROW_GAP + SUB_ACT_GAP
        val sheetH = actTop + 56f + SUB_PAD
        overlayFrame("字幕轨道", 36f, h = sheetH, w = SUB_W, r = SUB_R) {
            tracks.forEachIndexed { i, (key, name) ->
                val top = SUB_LIST_T + i * (SUB_ROW_H + SUB_ROW_GAP)
                subRow(
                    RectF(SUB_PAD, top, SUB_W - SUB_PAD, top + SUB_ROW_H),
                    name, key == current, VrAction.SetSubtitleTrack(key), "subTrack$key"
                )
            }
            val pickTop = SUB_LIST_T + tracks.size * (SUB_ROW_H + SUB_ROW_GAP)
            subRow(
                RectF(SUB_PAD, pickTop, SUB_W - SUB_PAD, pickTop + SUB_ROW_H),
                "选择字幕文件…", false, VrAction.PickSubtitleFile, "subPick",
                // alpha10：手挑过的那条文件名字挂在同一行右侧 16px 灰字上。
                // 选其它轨时 coordinator 会把 pickedSubtitleName 清掉，所以这行
                // 有名字 = 现在放的确实是它，不会出现「写着 A 实际放 B」。
                trailing = state.pickedSubtitleName
            )
            if (needsGrant) {
                val grantTop = pickTop + SUB_ROW_H + SUB_ROW_GAP
                subRow(
                    RectF(SUB_PAD, grantTop, SUB_W - SUB_PAD, grantTop + SUB_ROW_H),
                    "授予「所有文件访问」", false, VrAction.OpenAllFilesAccess, "subAllFiles"
                )
            }
            small.textSize = VrType.BODY
            val bw = small.measureText("返回播放") + 72f
            fltPill(
                RectF((SUB_W - bw) / 2f, actTop, (SUB_W + bw) / 2f, actTop + 56f),
                "返回播放", VrAction.CloseOverlay, "subBack", 28f, VrType.BODY, C_TEXT
            )
        }
    }

    /** 稿 `.lrow`：54 高、圆角 18、内距 20、20px 左对齐；选中白底深字（`.lrow.on`）。 */
    private fun subRow(
        rect: RectF,
        text: String,
        selected: Boolean,
        action: VrAction,
        id: String,
        trailing: String? = null
    ) {
        addHit(id, text, rect, action)
        if (selected) {
            fill.color = 0xFFF5F5F7.toInt()
            canvas.drawRoundRect(rect, 18f, 18f, fill)
            label(
                text, rect.left + SUB_IN, baseY(rect.centerY(), VrType.BODY), VrType.BODY,
                0xFF14161A.toInt(), Paint.Align.LEFT, weight = 500
            )
        } else {
            fill.color = VrTheme.onLight(0x1AFFFFFF, 0x0E000000)
            canvas.drawRoundRect(rect, 18f, 18f, fill)
            stroke.style = Paint.Style.STROKE
            stroke.strokeWidth = 1f
            stroke.color = VrTheme.onLight(0x0FFFFFFF, 0x0A000000)
            canvas.drawRoundRect(rect, 18f, 18f, stroke)
            label(
                text, rect.left + SUB_IN, baseY(rect.centerY(), VrType.BODY), VrType.BODY,
                C_TEXT, Paint.Align.LEFT
            )
        }
        if (!trailing.isNullOrEmpty()) {
            hintTxt.textSize = VrType.SMALL
            hintTxt.color = VrTheme.onLight(0x8AFFFFFF, 0x8A000000)
            val right = rect.right - SUB_IN
            val room = right - (rect.left + SUB_IN + hintTxt.measureText(text) + 24f)
            canvas.drawText(
                ellipsize(trailing, room, hintTxt), right, baseY(rect.centerY(), hintTxt.textSize), hintTxt
            )
        }
    }

    /**
     * 稿 `visionos-subtitle-style-sample.html`：板 576×636 圆角 32、内距 32（内容 512）。
     * 标题 (32,36)、预览条 (32,92) 512×132 圆角 16、五行组 (32,244) 512 宽圆角 22
     * （行 56 / 内距 24 / 行间 1px hairline / 组名 96 宽 20px / 段 112×40 圆角 20 缝 8 16px）、
     * 底钮「返回设置」top 548 高 56。
     *
     * 这层的理由只有一个：五个参数单看文字都说不清「长什么样」。所以上面那帧示例字幕
     * 按当前设置**真渲染**——字号倍率、颜色、底衬 alpha、位置全读真实渲染用的同一套
     * 常量（[VrSettings.SUBTITLE_SIZE_SCALES] / `SUBTITLE_COLORS` / `SUBTITLE_BG_ALPHAS` /
     * `SUBTITLE_POS_TOPS`），改哪一档上面立刻变，不用回画面里试。
     */
    private val STY_W = 576f
    private val STY_R = 32f
    private val STY_PAD = 32f
    private val STY_IN = 24f
    private val STY_PREV_T = 92f
    private val STY_PREV_H = 132f
    private val STY_GROUP_T = 244f
    private val STY_ROW_H = 56f
    private val STY_KEY_W = 96f
    private val STY_SEG_W = 112f
    private val STY_SEG_H = 40f
    private val STY_SEG_GAP = 8f
    private val STY_ACT_T = 548f
    private val STY_ACT_H = 56f

    private fun drawSubtitleStyle(state: VrUiState) {
        val s = state.settings
        overlayFrame(
            "字幕样式", 36f, h = STY_ACT_T + STY_ACT_H + STY_PAD, w = STY_W, r = STY_R
        ) {
            val prev = RectF(STY_PAD, STY_PREV_T, STY_W - STY_PAD, STY_PREV_T + STY_PREV_H)
            // 预览底不能是纯黑：半透 / 实底那两档是「黑底衬」，叠在 #07080A 上一点都
            // 看不出来，这一组就成了死选项（首拍实测确认）。这里铺一层很淡的画面渐变
            // 当底，只解决「看不看得见」，不代表任何内容。
            fill.shader = LinearGradient(
                prev.left, prev.top, prev.left, prev.bottom,
                0xFF1A1F28.toInt(), 0xFF0A0C10.toInt(), Shader.TileMode.CLAMP
            )
            canvas.drawRoundRect(prev, 16f, 16f, fill)
            fill.shader = null
            stroke.style = Paint.Style.STROKE
            stroke.strokeWidth = 1f
            stroke.color = 0x12FFFFFF
            canvas.drawRoundRect(prev, 16f, 16f, stroke)
            subtitlePreview(prev, s)

            val groupBottom = STY_GROUP_T + STY_ROW_H * 5f
            val group = RectF(STY_PAD, STY_GROUP_T, STY_W - STY_PAD, groupBottom)
            fill.color = 0x13FFFFFF
            canvas.drawRoundRect(group, 22f, 22f, fill)
            stroke.style = Paint.Style.STROKE
            stroke.strokeWidth = 1f
            stroke.color = 0x17FFFFFF
            canvas.drawRoundRect(group, 22f, 22f, stroke)

            data class Row(
                val title: String, val labels: Array<String>, val index: Int, val key: String
            )
            val rows = listOf(
                Row("字号", VrSettings.SUBTITLE_SIZE_LABELS, s.subtitleSizeIndex, "subSize"),
                Row("颜色", VrSettings.SUBTITLE_COLOR_LABELS, s.subtitleColorIndex, "subColor"),
                Row("底衬", VrSettings.SUBTITLE_BG_LABELS, s.subtitleBgIndex, "subBg"),
                Row("位置", VrSettings.SUBTITLE_POS_LABELS, s.subtitlePosIndex, "subPos")
            )
            rows.forEachIndexed { ri, row ->
                val top = STY_GROUP_T + ri * STY_ROW_H
                if (ri > 0) styHairline(top)
                label(
                    row.title, STY_PAD + STY_IN, top + STY_ROW_H / 2f + 7f,
                    VrType.BODY, C_TEXT
                )
                val segLeft = STY_W - STY_PAD - STY_IN -
                    (row.labels.size * STY_SEG_W + (row.labels.size - 1) * STY_SEG_GAP)
                row.labels.forEachIndexed { i, name ->
                    val left = segLeft + i * (STY_SEG_W + STY_SEG_GAP)
                    stySeg(
                        "${row.key}$i", name,
                        RectF(
                            left, top + (STY_ROW_H - STY_SEG_H) / 2f,
                            left + STY_SEG_W, top + (STY_ROW_H + STY_SEG_H) / 2f
                        ),
                        VrAction.Adjust(row.key, i - row.index), i == row.index
                    )
                }
            }

            // 第五行「时间」：三段都是**相对**动作（−0.5s / 0s 归零 / +0.5s），
            // 中间那段只在真没有偏移时亮，当「现在没挪」的灯用；有偏移就把真值写在
            // 组名右侧的 16px 灰字上 —— 否则用户点了几下完全不知道自己挪了多少。
            val delay = s.subtitleDelayMs
            val tTop = STY_GROUP_T + 4f * STY_ROW_H
            styHairline(tTop)
            label(
                "时间", STY_PAD + STY_IN, tTop + STY_ROW_H / 2f + 7f, VrType.BODY, C_TEXT
            )
            if (delay != 0) {
                small.textSize = VrType.SMALL
                small.color = VrTheme.onLight(0x8AFFFFFF, 0x8A000000)
                small.textAlign = Paint.Align.LEFT
                canvas.drawText(
                    VrSettings.subtitleDelayLabel(delay),
                    STY_PAD + STY_IN + STY_KEY_W,
                    tTop + STY_ROW_H / 2f + 6f, small
                )
                small.textAlign = Paint.Align.CENTER
            }
            val tSegLeft = STY_W - STY_PAD - STY_IN - (3 * STY_SEG_W + 2 * STY_SEG_GAP)
            val tTopY = tTop + (STY_ROW_H - STY_SEG_H) / 2f
            for (i in 0..2) {
                val left = tSegLeft + i * (STY_SEG_W + STY_SEG_GAP)
                val r = RectF(left, tTopY, left + STY_SEG_W, tTopY + STY_SEG_H)
                when (i) {
                    0 -> stySeg(
                        "subDelayEarly", "−0.5s", r, VrAction.AdjustSubtitleDelay(-1),
                        selected = false,
                        enabled = delay > -VrSettings.SUBTITLE_DELAY_LIMIT_MS
                    )
                    1 -> stySeg(
                        "subDelayZero", "0s", r, VrAction.SetSubtitleDelay(0),
                        selected = delay == 0
                    )
                    else -> stySeg(
                        "subDelayLate", "+0.5s", r, VrAction.AdjustSubtitleDelay(1),
                        selected = false,
                        enabled = delay < VrSettings.SUBTITLE_DELAY_LIMIT_MS
                    )
                }
            }

            small.textSize = VrType.BODY
            val bw = small.measureText("返回设置") + 72f
            fltPill(
                RectF(
                    (STY_W - bw) / 2f, STY_ACT_T, (STY_W + bw) / 2f, STY_ACT_T + STY_ACT_H
                ),
                "返回设置", VrAction.CloseOverlay, "subStyleBack", 28f, VrType.BODY, C_TEXT
            )
        }
    }

    /** 组内行间分隔线：从内距起、到内距止，1px 10% 白。 */
    private fun styHairline(y: Float) {
        stroke.style = Paint.Style.STROKE
        stroke.strokeWidth = 1f
        stroke.color = 0x1AFFFFFF
        canvas.drawLine(STY_PAD + STY_IN, y, STY_W - STY_PAD - STY_IN, y, stroke)
    }

    /** 稿 `.seg`：112×40 圆角 20、16px；选中白底深字 500，未选 10% 面 + 6% 描边。 */
    private fun stySeg(
        id: String,
        txt: String,
        rect: RectF,
        action: VrAction,
        selected: Boolean,
        enabled: Boolean = true
    ) {
        if (enabled) addHit(id, txt, rect, action)
        if (selected) {
            fill.color = 0xFFF5F5F7.toInt()
            canvas.drawRoundRect(rect, 20f, 20f, fill)
            label(
                txt, rect.centerX(), baseY(rect.centerY(), VrType.SMALL), VrType.SMALL,
                0xFF14161A.toInt(), Paint.Align.CENTER, weight = 500
            )
        } else {
            fill.color = if (enabled) 0x1AFFFFFF else 0x0BFFFFFF
            canvas.drawRoundRect(rect, 20f, 20f, fill)
            stroke.style = Paint.Style.STROKE
            stroke.strokeWidth = 1f
            stroke.color = 0x0FFFFFFF
            canvas.drawRoundRect(rect, 20f, 20f, stroke)
            label(
                txt, rect.centerX(), baseY(rect.centerY(), VrType.SMALL), VrType.SMALL,
                if (enabled) C_TEXT else C_DIM, Paint.Align.CENTER
            )
        }
    }

    /**
     * 预览条里那行示例字幕（稿 `.cap`「这是一行示例字幕」）。
     *
     * 字号 = 16px 基准 × 档位倍率；位置按 `SUBTITLE_POS_TOPS` 三档的**相对高低**落在
     * 预览条下半段（见实现内注释），保证「选哪档、预览就长哪样」。
     * 底衬宽 = 文字宽 + 24，alpha 与主画面一致（半透 0x99 / 实底 0xF0）。
     */
    private fun subtitlePreview(prev: RectF, s: VrSettings) {
        val phrase = "这是一行示例字幕"
        val scale = VrSettings.SUBTITLE_SIZE_SCALES[
            s.subtitleSizeIndex.coerceIn(0, VrSettings.SUBTITLE_SIZE_SCALES.lastIndex)
        ]
        val size = VrType.SMALL * scale
        text.textSize = size
        text.color = VrSettings.SUBTITLE_COLORS[
            s.subtitleColorIndex.coerceIn(0, VrSettings.SUBTITLE_COLORS.lastIndex)
        ]
        val widest = text.measureText(phrase)
        // 2.6.0-rc1：预览里字幕的位置**必须跟着「位置」档走**，否则这一行就是死选项 ——
        // 实拍里选的是「下 1/4」而预览在正中，用户只能读成「这三档没区别」。
        // 132 高的预览条代表不了 576 的画布高度，所以不做等比还原，只把三档的
        // 相对高低压进预览条下半段（55%~85%），档位之间仍然分得出来。
        val posTop = VrSettings.SUBTITLE_POS_TOPS[
            s.subtitlePosIndex.coerceIn(0, VrSettings.SUBTITLE_POS_TOPS.lastIndex)
        ]
        val tops = VrSettings.SUBTITLE_POS_TOPS
        val lo = tops.min()
        val hi = tops.max()
        val t = if (hi > lo) ((posTop - lo) / (hi - lo)).coerceIn(0f, 1f) else 0.5f
        val cy = prev.top + prev.height() * (0.55f + 0.30f * t)
        val alpha = VrSettings.SUBTITLE_BG_ALPHAS[
            s.subtitleBgIndex.coerceIn(0, VrSettings.SUBTITLE_BG_ALPHAS.lastIndex)
        ]
        if (alpha > 0) {
            fill.color = (alpha shl 24) or 0x0A0A0C
            val boxH = size * 1.9f
            canvas.drawRoundRect(
                RectF(
                    prev.centerX() - widest / 2f - 12f, cy - boxH / 2f,
                    prev.centerX() + widest / 2f + 12f, cy + boxH / 2f
                ),
                8f, 8f, fill
            )
        }
        canvas.drawText(phrase, prev.centerX(), cy + size * 0.36f, text)
        text.textSize = VrTheme.ITEM
        text.color = C_TEXT
    }


    // ── 格式确认（六项三列两行，2D 世界锁定银幕正式可选） ──────────────
    /**
     * 稿 `.fmt`：标题 (32,24)、说明 (128) 居中 15px、格栅 (32,175) 4 列 217 + 列缝 16、
     * 行高 120 + 行缝 6、底钮 230×70 (375,556)。格内 19/600 + 13px 的「· 建议 ·」。
     */
    // 画面格式稿面参数（`visionos-format-sample.html`）：板 696×502 圆角 32、
    // 格 (32,86) 3 列 200 缝 16、缩略 200×84 圆角 14 + 8 间距 + 16 标签、
    // 「立体」行 (32,342)、完成 56 高居中 top 414。
    private val FMT_W = 696f
    private val FMT_H = 502f
    private val FMT_R = 32f
    private val FMT_CELL_W = 200f
    private val FMT_SHOT_H = 84f
    private val FMT_GAP = 16f
    private val FMT_GRID_T = 86f
    private val FMT_STEREO_T = 342f
    private val FMT_ACT_T = 414f

    /**
     * 预览格占位底：**故意不透明**。
     *
     * 这一格是缩略图的画框，图还没解码出来时要像一块「屏幕」；跟着浮层的半透明底走，
     * 场景会透进画框里，读起来像图像本身发灰。写成常量而不是字面量：门禁
     * `check_ui_grid.py` 扫的是浮层里有没有不透明色，这一处是唯一被批准的例外。
     */
    private val FMT_CELL_BG = 0xFF08090B.toInt()

    /**
     * 画面格式（`visionos-format-sample.html` 1:1：板 696×502 圆角 32）。
     *
     * 这一层原先有 12 个大按钮 = 「张角 × 立体」的笛卡尔积，用户得先在心里做一次
     * 乘法（「我要 220° 的 SBS」→ 在第 6 个按钮里找）；而且写文件名的人不会写
     * 「220°·SBS」，只会说「这部片子播出来是扁的」。现在拆成两问：
     * 上面 6 格问「这是多大张角的画」，下面一行问「眼睛怎么分」，各问一次。
     *
     * 六格画的是**同一块程序化全景按 6 种投影各贴一遍**（图来自稿导出的
     * `assets/format/preview_*.png`，见构造参数 [formatPreviews]）：
     * 判据不是比例，是**画面边缘的物体还在不在** —— 180° 与 220° 只差 1.22 倍，
     * 但地标与彩色区域会跨出边界，这是存在性突变，比「拉宽一点」好认得多。
     * 选中框用稿的 `outline 2px + offset 3`（白框离缩略图 3px），不是压在图上。
     */
    private fun drawFormat(state: VrUiState) {
        val cur = state.format
        overlayFrame("画面格式", 30f, h = FMT_H, w = FMT_W, r = FMT_R) {
            FMT_CELLS.forEachIndexed { i, cell ->
                val col = i % 3
                val row = i / 3
                val left = 32f + col * (FMT_CELL_W + FMT_GAP)
                val top = FMT_GRID_T + row * (FMT_SHOT_H + 28f + FMT_GAP)
                val shot = RectF(left, top, left + FMT_CELL_W, top + FMT_SHOT_H)
                val on = cur.fov == cell.fov
                addHit(
                    "fmt$i", cell.label,
                    RectF(left, top, left + FMT_CELL_W, top + FMT_SHOT_H + 28f),
                    VrAction.SetFormat(cur.copy(projection = cell.projection, fov = cell.fov))
                )
                fill.color = FMT_CELL_BG
                canvas.drawRoundRect(shot, 14f, 14f, fill)
                formatPreviews[cell.key]?.let { canvas.drawBitmap(it, null, shot, bmpPaint) }
                // 描边一律显式置位：stroke 是共享画刷，其它页面画完图标后可能留下 FILL，
                // 那样选中框会变成一整块白板（alpha9 已踩过一次）。
                stroke.style = Paint.Style.STROKE
                if (on) {
                    stroke.color = 0xFFFFFFFF.toInt()
                    stroke.strokeWidth = 2f
                    canvas.drawRoundRect(
                        RectF(shot.left - 5f, shot.top - 5f, shot.right + 5f, shot.bottom + 5f),
                        19f, 19f, stroke
                    )
                } else {
                    stroke.color = VrTheme.onLight(0x12FFFFFF, 0x12000000)
                    stroke.strokeWidth = 1f
                    canvas.drawRoundRect(shot, 14f, 14f, stroke)
                }
                label(
                    cell.label, shot.centerX(), top + FMT_SHOT_H + 8f + 13f,
                    VrType.SMALL,
                    if (on) 0xFFFFFFFF.toInt() else 0x9EFFFFFF.toInt(),
                    Paint.Align.CENTER
                )
            }
            // 立体：稿 `.row{top:342}`、`.k{width:96}` ⇒ 段组从 32+96 起，98×40 缝 8。
            label("立体", 32f, FMT_STEREO_T + 27f, VrType.BODY, C_TEXT)
            uiopsSegs(
                RectF(32f, FMT_STEREO_T, FMT_W - 32f, FMT_STEREO_T + 40f),
                listOf("单画面", "左右", "上下"),
                when (cur.layout) {
                    StereoLayout.MONO -> 0
                    StereoLayout.SBS -> 1
                    StereoLayout.TAB -> 2
                },
                listOf("fmtSt0", "fmtSt1", "fmtSt2"),
                listOf(
                    VrAction.SetFormat(cur.copy(layout = StereoLayout.MONO)),
                    VrAction.SetFormat(cur.copy(layout = StereoLayout.SBS)),
                    VrAction.SetFormat(cur.copy(layout = StereoLayout.TAB))
                ),
                startX = 32f + 96f, endX = FMT_W - 32f
            )
            small.textSize = VrType.BODY
            val bw = small.measureText("完成") + 68f
            fltPill(
                RectF((FMT_W - bw) / 2f, FMT_ACT_T, (FMT_W + bw) / 2f, FMT_ACT_T + 56f),
                "完成", VrAction.CloseOverlay, "fmtDone", 28f, VrType.BODY, C_TEXT
            )
        }
    }

    /** 六格 = 六种张角。[key] 与 [FormatPreview] 的缓存键一致。 */
    private data class FmtCell(
        val key: String,
        val label: String,
        val fov: FieldOfView,
        val projection: Projection
    )

    private val FMT_CELLS = listOf(
        FmtCell("360", "360°", FieldOfView.FOV_360, Projection.SPHERE_360),
        FmtCell("180", "180°", FieldOfView.FOV_180, Projection.HALF_SPHERE_180),
        FmtCell("220", "220°", FieldOfView.FOV_220, Projection.HALF_SPHERE_180),
        FmtCell("270", "270°", FieldOfView.FOV_270, Projection.HALF_SPHERE_180),
        FmtCell("2d", "2D", FieldOfView.FLAT, Projection.PLANE_2D),
        FmtCell("fisheye", "鱼眼", FieldOfView.FOV_FISHEYE, Projection.FISHEYE)
    )

    /**
     * 设置（V2.42 重做）。
     *
     * 旧版面是「− 值 +」四行 + 3×2 个「亮度 · 开」文字按钮，读起来像调试面板。
     * 但 SKYBOX 那种 40px 高的 iOS 式列表行**在凝视下用不了**：40px 只有 2.4°，
     * 压准都难，更别说停 600ms。所以这里取它的**视觉语言**（分组、卡片、右对齐值/开关），
     * 但格子是 2 列 × 5 行、每格 336×68（20.3°×4.1°），一格一个目标。
     */
    // ══ 设置面板（v3）══════════════════════════════════════════════════════
    // 稿 `.setp`：980×640 @ (150,40)、圆角 30。页眉 64（标题 25 / 说明 15 / 完成 88×40
    // @ right 32 top 12）、页签 (32,74) 四个 120×32、行区 (32,130) 2 列 450 列距 466
    // 行高 68 行距 8、提示条 left/right 32 高 32 font 15。
    //
    // 每页高度：稿 p0 640、p1/p2 530、p3 454。本机 p1/p2 的行数比稿多（p2 多「外观」一格、
    // 鱼眼四支预设收成 2×2），530 装不下，所以 p1/p2 按 640 画 —— 全文件只这一处偏离稿面，
    // 理由是行数，不是审美。
    //
    // 提示条的位置沿用稿自己的规矩：`top = 面板高 - 88`（442=530-88、366=454-88 都是这条）。
    // 球面档没有提示（稿 `body[data-br="setp1s"] .setn.n1{display:none}`，源码那句也是 null）。

    /**
     * 2.5.2-alpha15：**板高恒定 640**。
     *
     * 之前这里是 `when(page)`：页 0 = 640、页 1 = 606（球面档 454）、页 2 = 606、页 3 = 454。
     * 结果翻一次页，整块玻璃板就跳一次高矮 —— 用户读成「排版很乱」，这是第一条病根：
     * 四页不是一套版面，是四张尺寸不同的板。
     * 现在四页同一块 980×640，内容从 84 起、按三条横向栅格带排；页内行数少就留白，
     * 但**板不跳**、页眉页签位置不跳、行的节奏不跳。
     */
    /** 稿按页给板高：页 0 `.setp{height:640}`、页 1/2 `{530}`、页 3 `{454}`。 */
    private fun sheetH(state: VrUiState): Float = when (state.settingsPage) {
        1, 2 -> 530f
        3 -> 454f
        else -> UiGrid.SHEET_H
    }

    /**
     * 把画布推进「面板局部稿面坐标系」：原点 = 面板左上角，1 单位 = 1 个稿面像素。
     *
     * 为什么不逐项乘 DS：稿里的 32 / 130 / 466 / 68 都是稿面像素，源码里逐项 ×0.8 之后就
     * 再也对不上稿上的数字（25.6 / 104 / 372.8），「和稿一样吗」只能靠猜。这里让**画布自己
     * 缩放**，源码里写的数字就是稿上的数字，可以一项一项对。
     *
     * 命中区必须换回画布坐标（凝视判定用的是 1024×576 画布），所以 [hitScale]、
     * [hitDx]、[hitDy] 在 [stageApply] 里同步改掉，由 [addHit] 负责换算。
     *
     * 2.5.2-alpha26：舞台与内层偏移都交给 [stageApply]，不再自己 `translate(SHEET_L*DS)` + `scale(DS)`
     * —— 只有一处写变换，页面才不会各自漂。
     */
    private fun sheetFrame(
        h: Float,
        top: Float = UiGrid.SHEET_T,
        w: Float = UiGrid.SHEET_W,
        r: Float = UiGrid.SHEET_R,
        body: () -> Unit
    ) {
        // 28:2x：板宽按各浮层自己的稿给（筛选 640、格式 696、字幕轨 420…）。
        // **居中靠补偏移**：舞台的 translate 只认一个 left，窄板必须自己把
        // (SHEET_W - w)/2 加回去，否则所有窄板都会贴着 980 宽板的左边缘站。
        val left = UiGrid.SHEET_L + (UiGrid.SHEET_W - w) / 2f
        stageApply(UiGrid.DS, top, left)
        // 2.5.2-alpha15：设置板/浮条板的底必须是**够厚的玻璃**。
        // 原来落在播放页走 PANEL_VEIL（25% 透光的存量底），视频一亮，
        // 彩条就从行底透上来，整页看着像脏的噪点 —— 用户那句「很丑」有一半是它。
        // 这里是「压在画面上的操作板」，不是「和画面并列的浮窗」，所以给一层 92% 的深底。
        panel(RectF(0f, 0f, w, h), r, SHEET_VEIL)
        body()
        stageRestore()
    }

    // 2026-12-08 记一笔：`sheetVeil()`（0x99383B40）已删除。那组数值是按稿面「板内 38,41,45」
     // 在**近黑底**上反解出来的；底色一旦换成真实房间，它只会把板压成比场景更暗的灰片。
     // 设置板现在和片库共用 PANEL_VEIL_LIT，暗场/亮场都由 panel() 自己判。

    /**
     * 设置页 = 一张玻璃板浮在场景上，**和片库那张板同一套材质**（PANEL_VEIL_LIT + 背板模糊）。
     *
     * 2026-12-08 两次踩同一个坑，最终结论：
     *   · 第一版照稿画 `.dim`（整窗近黑圆角板）→ 房间里一块黑板，用户读成「黑框」；
     *   · 第二版把黑板边缘淡出 → 用户一眼看穿：「本质上不是一个框，而是界面区域的整个背景都黑了」。
     * 根因不是边缘怎么处理，而是**这一层根本不该画自己的背景**：稿里的 `.dim` 是「视频被压暗」的
     * 模拟，app 里那个「视频/房间」是真实渲染出来的场景，UI 层再铺一层不透明底就只剩一块黑。
     * 所以这里不画任何底色 —— 板外是场景，板内是玻璃，和片库完全一致。
     */
    // alpha20：这一层不再画 980×640 的居中浮板，改成和片库同一张 1280×720 整窗
    // （`.win` + `.side` + `.content`）。实现见下方 `drawSettings` / `settingsFrame`。

    /**
     * 页眉 = **一条导航 + 一枚「完成」**，同一行、高 52。
     *
     * 之前这里还有一行大字标题：页签写「画面」、标题写「画面调节」，同一句话在一屏里出现两遍，
     * 再加上副标题「凝视一格即可调整」就在页眉堆了三层字。用户判「乱」的第二条病根。
     * 现在页签本身就是页名（设置 / 画面 / 界面 / 按键），标题那层直接删掉，垂直空间让给内容。
     */
    private fun sheetHeader(page: Int) {
        sheetTabs(page)
        val done = RectF(
            UiGrid.SHEET_W - UiGrid.SHEET_PAD - 88f, 12f,
            UiGrid.SHEET_W - UiGrid.SHEET_PAD, 52f
        )
        VisionShape.drawGlass(
            canvas, done, 20f, VrTheme.BTN_BOTTOM, 0x12FFFFFF, 0x24000000,
            VrTheme.BTN_RIM_TOP, VrTheme.BTN_RIM_BOTTOM, 0
        )
        centerText("完成", baseY(done.centerY(), VrType.SMALL), VrType.SMALL, C_TEXT, done.centerX())
        addHit(
            "setDone", "完成", done, VrAction.CloseOverlay,
            lift = RectF(done), liftRadius = 20f
        )
    }

    /** 页签：一条 492 宽的轨道 + 四个 121×32 的胶囊，顶到页眉那一行（12–52）。 */
    private fun sheetTabs(page: Int) {
        val top = 12f
        val track = RectF(
            UiGrid.SHEET_PAD, top,
            UiGrid.SHEET_PAD + UiGrid.TAB_W * 4 + 8f, top + UiGrid.TABS_H
        )
        VisionShape.drawMatte(
            canvas, track, UiGrid.TABS_H / 2f, VrTheme.CARD_FACE, 0,
            VrTheme.onLight(0x1A000000, 0x14000000)
        )
        val labels = arrayOf("设置", "画面", "界面", "按键")
        for (i in labels.indices) {
            val r = RectF(
                track.left + 4f + i * UiGrid.TAB_W, top + 4f,
                track.left + 4f + (i + 1) * UiGrid.TAB_W, top + 4f + UiGrid.TAB_H
            )
            if (i == page) {
                fill.color = VrTheme.AccentFill
                canvas.drawRoundRect(r, r.height() / 2f, r.height() / 2f, fill)
                centerText(
                    labels[i], baseY(r.centerY(), VrType.SMALL), VrType.SMALL,
                    VrTheme.OnAccent, r.centerX()
                )
            } else {
                centerText(
                    labels[i], baseY(r.centerY(), VrType.SMALL), VrType.SMALL, C_MUTED, r.centerX()
                )
            }
            addHit(
                "setTab$i", labels[i], r, VrAction.SettingsPage(i),
                lift = RectF(r), liftRadius = 16f
            )
        }
    }

    /**
     * 节标题：15px 次级色，与行名（19）拉开两档，读起来是「分组」不是「另一行设置」。
     * 这是页 0 从「11 格平铺」变成「播放与声音 / 观看 / 操作」三组的关键。
     */
    private fun sheetSection(title: String, top: Float) {
        label(title, UiGrid.GRID_PAD, top + 13f, UiGrid.SC_HEAD, C_DIM)
    }

    /**
     * 三条栅格带：84 / 264 / 444，每带最多 2 行（首行 = 带顶 + 24，行距 72）。
     *
     * 四页共用这一组带位，所以同一行「在第几行、离板顶多远」在每页都一样；
     * 页内少一组内容时是空着那一带，而不是把板缩矮（板高恒定 640）。
     */
    private val SC_BANDS = floatArrayOf(UiGrid.SC_TOP, 264f, 444f)

    /** 设置板的底色：日间深玻璃、夜间近黑玻璃，都留一点透光但不让画面穿字。 */
    /**
     * 设置板底色 —— 两档分开给，**不再同暗**。
     *
     * 稿 `body[data-look="light"] .win[data-screen="set"]{--gp-panel:rgba(250,251,253,.92)}`，
     * 亮档是浅玻璃；暗档 `--gp-panel:rgba(30,33,40,.90)`。alpha24 起这里为了方便
     * 把亮档也钉成 0xE614161B，配着 `settingsFrame` 的 `scopedDark` 一起用，
     * 结果亮档整块设置页还是暗的（用户点名）。现在两处一起改回稿面。
     */
    private val SHEET_VEIL: Int
        get() = VrTheme.onLight(0xE61E2128L, 0xEBFAFBFDL)

    /**
     * 调节浮条的底色 —— **不跟设置板同一档**。
     *
     * 稿 `.hud`：`linear-gradient(180deg,rgba(40,43,50,.64),rgba(26,28,34,.58))`
     * + 22px 背景模糊。浮条是临时 HUD，压在画面下缘，透一点画面是有意的；
     * 设置板要读表，才需要 90% 以上不透明。之前把两者都塞成 [SHEET_VEIL]，
     * 浮条就成了「一块贴在画面上的实心黑板」，和稿不是同一个东西。
     */
    private val HUD_VEIL: Int
        get() = VrTheme.onLight(0xA3282B32L, 0xF0FCFDFFL)

    private fun srowBand(
        col: Int,
        band: Int,
        slot: Int,
        span: Int = 1,
        h: Float = UiGrid.SROW_H
    ): RectF {
        val top = SC_BANDS[band] + 24f + slot * UiGrid.SROW_DY
        val l = UiGrid.GRID_PAD + col * UiGrid.SROW_DX
        val w = span * UiGrid.SROW_W + (span - 1) * 16f
        return RectF(l, top, l + w, top + h)
    }

    /** 同一格，但上沿由上层的 [UiGrid.tops] 算出来（行数不定、要均分整页时用）。 */
    private fun srowAt(
        col: Int,
        top: Float,
        span: Int = 1,
        h: Float = UiGrid.SROW_H
    ): RectF {
        val l = UiGrid.GRID_PAD + col * UiGrid.SROW_DX
        val w = span * UiGrid.SROW_W + (span - 1) * 16f
        return RectF(l, top, l + w, top + h)
    }

    /**
     * 一格：450×68（稿 `.srow` height）、圆角 14、内边距 24、行名 **19** / 行值 **17**。
     *
     * 2.5.2-alpha15 收字级：原来一页里同时有 25 / 20 / 19 / 18 / 17 / 15 / 13 七档，
     * 相邻两档只差 1–2px，肉眼读不出层级。现在全应用只留五档
     * （25 标题 / 19 行名 / 17 行值 / 15 节标题与说明 / 14 底注），这一格用前两档。
     *
     * [selected] 是鱼眼预设那一组要的「当前档」标记 —— 稿里没画选中态，
     * 但这四支是四选一，不给标记等于四张一样的卡。
     */
    private fun sheetRow(
        id: String,
        title: String,
        value: String?,
        on: Boolean?,
        rect: RectF,
        action: VrAction,
        enabled: Boolean = true,
        cta: Boolean = false,
        selected: Boolean = false
    ) {
        if (enabled) addHit(
            id, title, rect, action,
            lift = RectF(rect), liftRadius = 18f
        )
        if (selected) {
            fill.color = VrTheme.AccentFill
            canvas.drawRoundRect(rect, 18f, 18f, fill)
        } else {
            VisionShape.drawMatte(
                canvas, rect, 18f, VrTheme.CARD_FACE, VrTheme.CARD_LIFT,
                VrTheme.onLight(0x1A000000, 0x14000000)
            )
        }
        val ink = if (selected) VrTheme.OnAccent else if (enabled) C_TEXT else C_MUTED
        label(title, rect.left + 24f, rect.centerY() + 7f,VrType.BODY, ink)
        // 强调色**只表示「当前选中」**：这一行是不是「下一步动作」（cta）改用亮度区分，
        // 不然同一块板上「亮着=选中」和「亮着=能点」两种语义撞在一起，用户分不清。
        val valueColor = when {
            selected -> VrTheme.OnAccent
            !enabled -> C_MUTED
            cta -> C_TEXT
            else -> C_MUTED
        }
        if (on != null) {
            // 稿 `.swt{width:52;height:30}`：胶囊底 + 26 的圆钮，开时钮右移 22。
            val w = 52f
            val h = 30f
            val left = rect.right - 24f - w
            val top = rect.centerY() - h / 2f
            fill.color = if (on) C_ACCENT else VrTheme.onLight(0xFF3A3A40, 0xFFCFD4DC)
            canvas.drawRoundRect(RectF(left, top, left + w, top + h), h / 2f, h / 2f, fill)
            fill.color = if (on) VrTheme.onLight(0xFF101013, 0xFFFFFFFF)
                         else VrTheme.onLight(0xFF9E9EA6, 0xFF8A9099)
            canvas.drawCircle(if (on) left + 37f else left + 15f, rect.centerY(), 13f, fill)
        } else if (value != null) {
            label(value, rect.right - 24f, rect.centerY() + 6.5f,VrType.BODY, valueColor, Paint.Align.RIGHT)
        }
    }

    private fun sheetCard(id: String, card: CardSpec, rect: RectF, selected: Boolean = false) {
        sheetRow(id, card.title, card.value, card.on, rect, card.action, card.enabled, card.cta, selected)
    }

    /**
     * 2.5.2-alpha14：设置「画面」页的**背景直选行** —— 一行四格，选中格实心、其余描边。
     *
     * 用户原话：「环境卡按档分本来就是个很蠢的设计，应该列出所有的让用户直接选想要的」。
     * 所以这里不再有「换下一个」的循环卡：四档背景全摆出来，点哪格就是哪格，
     * 一眼也知道一共几档。格子文案用**用户看到的背景名**（起居厅 / 放映厅 / 夜露天台 / 暗室），
     * 不暴露「影院档和放映厅其实是同一张图」这种内部账 —— 两者已在 [PanoSky.backdrops] 合并成一格。
     */
    private fun sheetBackdropRow(state: VrUiState, rect: RectF) {
        VisionShape.drawMatte(
            canvas, rect, 14f, VrTheme.CARD_FACE, VrTheme.CARD_LIFT,
            VrTheme.onLight(0x1A000000, 0x14000000)
        )
        label("背景", rect.left + 24f, rect.centerY() + 7f,VrType.BODY, C_TEXT)
        val items = PanoSky.backdrops()
        val selected = PanoSky.backdropOf(state.settings.envInView, state.settings.panoIndex)
        val gap = 8f
        val left = rect.left + 24f + 70f
        val right = rect.right - 24f
        val n = items.size
        val w = (right - left - gap * (n - 1)) / n
        val h = 40f
        val top = rect.centerY() - h / 2f
        val segText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            textAlign = Paint.Align.CENTER
            textSize = VrType.SMALL
        }
        items.forEachIndexed { i, item ->
            val l = left + i * (w + gap)
            val seg = RectF(l, top, l + w, top + h)
            val on = i == selected
            if (on) {
                fill.color = VrTheme.AccentFill
                canvas.drawRoundRect(seg, 20f, 20f, fill)
            } else {
                VisionShape.drawMatte(
                    canvas, seg, 20f, VrTheme.CARD_FACE, 0,
                    VrTheme.onLight(0x1FFFFFFF, 0x14000000)
                )
            }
            addHit("bd$i", item.first, seg, VrAction.PickBackdrop(i))
            segText.color = if (on) VrTheme.OnAccent else C_TEXT
            segText.textSize = VrType.SMALL
            val wide = segText.measureText(item.first)
            if (wide > seg.width() - 12f) {
                segText.textSize = (17f * (seg.width() - 12f) / wide).coerceAtLeast(14f)
            }
            canvas.drawText(
                ellipsize(item.first, seg.width() - 12f, segText),
                seg.centerX(), baseY(seg.centerY(), segText.textSize), segText
            )
        }
    }

    /** 稿 `.srow.act`：居中一行动作，19px。 */
    /**
     * 稿 `.srow.act.wide{grid-column:span 2;justify-self:center;width:360px}`：
     * 动作行是**居中一条 360 宽的胶囊**，不是铺满整行。
     *
     * 之前按 span=2 把 rect 直接当胶囊画（908 宽），视觉上像一条横幅 —— 和同页
     * 的 466 行不同宽、也不居中，用户读到的层级是「这不属于任何一列」。
     */
    private fun sheetActRow(id: String, text: String, rect: RectF, action: VrAction) {
        val w = minOf(360f, rect.width())
        val pill = RectF(rect.centerX() - w / 2f, rect.top, rect.centerX() + w / 2f, rect.bottom)
        addHit(id, text, pill, action, lift = RectF(pill), liftRadius = 18f)
        VisionShape.drawMatte(
            canvas, pill, 18f, VrTheme.CARD_FACE, VrTheme.CARD_LIFT,
            VrTheme.onLight(0x1A000000, 0x14000000)
        )
        centerText(text, baseY(pill.centerY(), VrType.BODY), VrType.BODY, C_TEXT, pill.centerX())
    }

    /** 稿 `.setn`：left/right 32、高 32、圆角 10、内边距 14、**14px**（五档里的最小一档）。 */
    private fun sheetNote(text: String?, top: Float) {
        if (text == null) return
        val r = RectF(UiGrid.GRID_PAD, top, UiGrid.SHEET_W - UiGrid.GRID_PAD, top + 32f)
        VisionShape.drawMatte(
            canvas, r, 10f, VrTheme.CARD_FACE, 0, VrTheme.onLight(0x1A000000, 0x14000000)
        )
        label(text, r.left + 14f, top + 21f,VrType.SMALL, C_MUTED)
    }

    // ── 页 0 · 设置 ────────────────────────────────────────────────────
    // 稿 `.setgrid .pg0` 原样：11 项 + 「空间音频」wide，2 列 6 行（82 + 缝 8）。
    // 2.5.2-alpha18：撤掉 alpha15 自加的三条小节标题 —— 82 高的行 × 6 行刚好铺满
    // 92–624，再插 3 条 18 高的标题就必然溢出，只能把行压到 68，于是整页比稿矮一档。
    // 顺序也回到稿的顺序（播放/观看混排是稿本身的节奏，不是排版事故）。
    private fun sheetHomePage(state: VrUiState) {
        val s = state.settings
        val spatialNeedsSystem = SpatialAudio.available && !SpatialAudio.systemEnabled
        sheetCard(
            "setStyl", CardSpec("字幕样式", VrSettings.subtitleStyleLabel(s), null, VrAction.OpenSubtitleStyle),
            sheetCell(0, 0)
        )
        sheetCard(
            "setLock", CardSpec("锁定视角", null, s.lockView, VrAction.ToggleOption("lockView")),
            sheetCell(0, 1)
        )
        sheetCard(
            "setAutoNext", CardSpec("自动连播", null, s.autoNext, VrAction.ToggleOption("autoNext")),
            sheetCell(1, 0)
        )
        sheetCard(
            "setAutoFade", CardSpec("自动淡出", null, s.autoFade, VrAction.ToggleOption("autoFade")),
            sheetCell(1, 1)
        )
        sheetCard(
            "setCursor", CardSpec("虚拟光标", null, s.cursorEnabled, VrAction.ToggleOption("cursor")),
            sheetCell(2, 0)
        )
        sheetCard(
            "setWake", CardSpec("上沿热区", null, s.wakeZoneEnabled, VrAction.ToggleOption("wakeZone")),
            sheetCell(2, 1)
        )
        // 稿 `id=openIpd`：瞳距那一行本身就是入口，值里写着「· 边看边调」。
        // alpha15 曾把它拆成「瞳距 IPD」+「瞳距 · 边看边调」两格，占掉两格又只有后者能用。
        sheetCard(
            "setIpd",
            CardSpec("瞳距 IPD", VrSettings.ipdLabel(s.ipdHalfMm), null,
                VrAction.StartIpdTuning, cta = true),
            sheetCell(3, 0)
        )
        sheetCard(
            "setGaze", CardSpec("凝视时长", "${s.gazeDurationMs} ms", null, VrAction.Adjust("gaze", 1)),
            sheetCell(3, 1)
        )
        sheetCard(
            "setSpeed", CardSpec("播放倍速", VrSettings.speedLabel(s.speedIndex), null, VrAction.CycleSpeed),
            sheetCell(4, 0)
        )
        sheetCard(
            "setAudio",
            CardSpec("音轨", VrSettings.audioTrackLabel(state.audioTracks, state.audioTrackIndex), null,
                VrAction.CycleAudioTrack),
            sheetCell(4, 1)
        )
        sheetCard(
            "setSpatial",
            CardSpec(
                "空间音频",
                if (spatialNeedsSystem) "未开启" else SpatialAudio.statusLabel(),
                null,
                if (spatialNeedsSystem) VrAction.HintSoundNeedsPhone else VrAction.ToggleOption("spatialAudio"),
                enabled = SpatialAudio.available,
                cta = spatialNeedsSystem
            ),
            sheetCell(5, 0, span = 2)
        )
    }

    /** 稿 `grid-auto-rows:82` + `row-gap:8`：第 [row] 行的上沿（面板局部坐标）。 */
    private fun sheetTop(row: Int): Float = UiGrid.SROW_T + row * UiGrid.SROW_DY

    private fun sheetCell(row: Int, col: Int, span: Int = 1): RectF =
        srowAt(col, sheetTop(row), span = span)

    // ── 页 1 · 画面调节 ─────────────────────────────────────────────────
    // 稿三种投影各一套行位（2D 4 行 / 球面 3 行 / 鱼眼 4 行），末尾一行都是动作、下面一条底注。
    // 面板高按稿 `.setp{height:530}` 收短，不再固定 640 在底部留半张空板。
    private fun sheetScreenPage(state: VrUiState) {
        val s = state.settings
        val widthApplies = state.format.projection == Projection.PLANE_2D
        val fishActive = state.format.projection == Projection.FISHEYE
        val sphereZoom = !widthApplies && !fishActive
        var lastRow = 0
        if (widthApplies) {
            sheetCard(
                "setView0",
                CardSpec("银幕张角", VrSettings.screenSpanLabel(s.screenSpanDeg), null,
                    VrAction.OpenAdjust("screenSpan")),
                sheetCell(0, 0)
            )
            sheetCard(
                "setView0b",
                CardSpec("幕面", VrSettings.screenCurveLabel(s.screenCurved), null,
                    VrAction.ToggleOption("screenCurve")),
                sheetCell(0, 1)
            )
            // 只读：角度换算成米。数字全部来自 ProjectionMesh（唯一真相源），这里只做格式化。
            val aspect = state.screenAspect()
            val screenSize = if (s.screenCurved) ProjectionMesh.curvedSize(s.screenSpanDeg, aspect)
                             else ProjectionMesh.screenSize(s.screenSpanDeg, aspect)
            sheetCard(
                "setView0c",
                CardSpec(
                    if (s.screenCurved) "弧长 × 高 · 5 m" else "宽 × 高 · 5 m",
                    String.format(
                        Locale.US, "%.2f × %.2f m · %s",
                        screenSize.width, screenSize.height, ProjectionMesh.aspectLabel(aspect)
                    ),
                    null, VrAction.Back, enabled = false
                ),
                sheetCell(1, 0, span = 2)
            )
            sheetBackdropRow(state, sheetCell(2, 0, span = 2))
            sheetActRow("clearMem", "清除格式记忆", sheetCell(3, 0, span = 2), VrAction.ClearFormatMemory)
            lastRow = 3
        } else if (sphereZoom) {
            // 球面档把「在哪儿看」放在第一行：默认档位下背景才是这一页的头等事。
            sheetBackdropRow(state, sheetCell(0, 0, span = 2))
            sheetCard(
                "setView1",
                CardSpec("画面缩放", VrSettings.contentScaleLabel(s.contentScalePercent), null,
                    VrAction.OpenAdjust("contentZoom")),
                sheetCell(1, 0, span = 2)
            )
            sheetActRow("clearMem", "清除格式记忆", sheetCell(2, 0, span = 2), VrAction.ClearFormatMemory)
            lastRow = 2
        } else {
            sheetCard(
                "setFishFov",
                CardSpec("鱼眼张角", "${s.fisheyeFovDeg}°", null, VrAction.OpenAdjust("fisheyeFov")),
                sheetCell(0, 0)
            )
            sheetCard(
                "setFishCircle",
                CardSpec(
                    "鱼眼画面圆",
                    if (s.fisheyeFullFrame) "不计" else "${s.fisheyeCirclePercent}%",
                    null, VrAction.OpenAdjust("fisheyeCircle")
                ),
                sheetCell(0, 1)
            )
            sheetCard(
                "setFishFrame",
                CardSpec("鱼眼全画幅", null, s.fisheyeFullFrame,
                    VrAction.ToggleOption("fisheyeFullFrame")),
                sheetCell(1, 0)
            )
            sheetActRow("fishReset", "恢复 200° · 圆形", sheetCell(1, 1), VrAction.ResetFisheye)
            // 稿 `.srow pg pg1 p1f wide` 是一行 chips：5 个档并排、点哪个是哪个。
            // alpha15 把它们铺成 2 列 3 行的卡片，占掉三行、把「清除格式记忆」挤出板外。
            fishPresetRow(state, sheetCell(2, 0, span = 2))
            sheetActRow("clearMem", "清除格式记忆", sheetCell(3, 0, span = 2), VrAction.ClearFormatMemory)
            lastRow = 3
        }
        sheetNote(
            when {
                widthApplies && s.screenCurved -> "曲面会弯曲 2D 画面 · 平面片源无需曲面"
                widthApplies -> "按等效横张角算 · 40° 起每档 +10°"
                fishActive && !s.fisheyeFullFrame -> "圆外不采样 · 画面圆大于画幅时出现黑边"
                else -> "全景档没有银幕边界 · 这里的缩放只改画面占比"
            },
            sheetTop(lastRow) + UiGrid.SROW_H + 20f
        )
    }

    /**
     * 鱼眼五档预设：一行并排五枚等宽胶囊（稿 `.srow wide` 里的 chips）。
     *
     * 命中区就是各自那枚胶囊 —— 不再让整行变成一个「点一次换一档」的盲盒。
     */
    private fun fishPresetRow(state: VrUiState, rect: RectF) {
        val entries = FisheyePreset.entries
        if (entries.isEmpty()) return
        val gap = 8f
        val w = (rect.width() - gap * (entries.size - 1)) / entries.size
        entries.forEachIndexed { i, preset ->
            val l = rect.left + i * (w + gap)
            val pill = RectF(l, rect.top, l + w, rect.bottom)
            val on = state.settings.fisheyeFovDeg == preset.fovDeg && !state.settings.fisheyeFullFrame
            addHit("fishPreset$i", preset.label, pill, VrAction.ApplyFisheye(preset),
                lift = RectF(pill), liftRadius = 18f)
            if (on) {
                fill.color = VrTheme.AccentFill
                canvas.drawRoundRect(pill, 18f, 18f, fill)
            } else {
                VisionShape.drawMatte(
                    canvas, pill, 18f, VrTheme.CARD_FACE, VrTheme.CARD_LIFT,
                    VrTheme.onLight(0x1A000000, 0x14000000)
                )
            }
            val ink = if (on) VrTheme.OnAccent else C_TEXT
            centerText(preset.label, baseY(pill.centerY(), VrType.SMALL), VrType.SMALL, ink, pill.centerX())
        }
    }

    // ── 页 2 · 界面与手势 ────────────────────────────────────────────────
    // 稿 `.pg2` 七项 + 主题 wide；代码多一项「外观」（明暗，稿里只有片库右上角那对日月键，
    // 但 VR 内必须有入口，见用户 2026-12-09 的「明暗只在 VR 内手动切」）。
    private fun sheetGesturePage(state: VrUiState) {
        val s = state.settings
        sheetCard(
            "setUi0", CardSpec("界面大小", VrSettings.uiScaleLabel(s.uiScalePercent), null,
                VrAction.OpenAdjust("uiScale")),
            sheetCell(0, 0)
        )
        sheetCard(
            "setUi1", CardSpec("快退 / 快进步长", VrSettings.seekStepLabel(s.seekStepSeconds), null,
                VrAction.OpenAdjust("seekStep")),
            sheetCell(0, 1)
        )
        sheetCard(
            "setUi2", CardSpec("复位倒计时", "${VrSettings.alignSeconds(s.alignCountdownMs)} 秒", null,
                VrAction.Adjust("alignCount", 1)),
            sheetCell(1, 0)
        )
        sheetCard(
            "setUi3", CardSpec("摇头翻页", null, s.shakePage, VrAction.ToggleOption("shakePage")),
            sheetCell(1, 1)
        )
        sheetCard(
            "setUi4", CardSpec("头部动作 · 播放/暂停", null, s.nodPlay, VrAction.ToggleOption("nodPlay")),
            sheetCell(2, 0)
        )
        sheetCard(
            "setUi5", CardSpec("头部动作 · 确认建议格式", null, s.nodConfirmFormat,
                VrAction.ToggleOption("nodConfirmFormat")),
            sheetCell(2, 1)
        )
        sheetCard(
            "setUi6", CardSpec("主题", com.gazereel.vr.ui.ThemeStore.labelOf(state.themeId), null,
                VrAction.CycleTheme),
            sheetCell(3, 0)
        )
        sheetCard(
            "setUi7", CardSpec("外观", com.gazereel.vr.ui.ThemeStore.labelOfLook(state.look), null,
                VrAction.CycleLook),
            sheetCell(3, 1)
        )
        sheetNote("三个手势各自独立 · 关一个不影响其它", sheetTop(3) + UiGrid.SROW_H + 20f)
    }

    // ── 页 3 · 触发键手势 ────────────────────────────────────────────────
    // 面板高按稿 `.setp{height:454}`：只有 3 行，板就只到 454，底部不再留一大片空玻璃。
    private fun sheetBindingPage(state: VrUiState) {
        val s = state.settings
        sheetCard(
            "setBindClick", CardSpec("单击", s.clickBinding.label, null, VrAction.CycleBinding("click")),
            sheetCell(0, 0)
        )
        sheetCard(
            "setBindDouble", CardSpec("双击", s.doubleBinding.label, null, VrAction.CycleBinding("double")),
            sheetCell(0, 1)
        )
        // 长按 = 返回进入点，是页面规则不是偏好：只读行，看得见点不动。
        sheetCard(
            "setBindLong",
            CardSpec("长按", "返回进入点 · 固定", null, VrAction.BackToOrigin, enabled = false),
            sheetCell(1, 0, span = 2)
        )
        sheetActRow("setBindReset", "恢复默认", sheetCell(2, 0, span = 2), VrAction.ResetBindings)
        sheetNote("单击延迟 0.3 秒生效 · 用于排除双击", sheetTop(2) + UiGrid.SROW_H + 20f)
    }

    private data class CardSpec(
        val title: String,
        val value: String?,
        val on: Boolean?,
        val action: VrAction,
        /** 只读行（例如「长按 = 返回进入点 · 固定」）：不注册凝视目标，标题降到次级色。 */
        val enabled: Boolean = true,
        /** 值是**下一步动作**而不是状态（空间音频「未开启 · 手机里开」），用强调色写。 */
        val cta: Boolean = false
    )

    // ── 绘制辅助 ───────────────────────────────────────────────────────
    // ══ 2.5.2-alpha20 · 设置页按稿重做：全屏窗口 + 左栏 + 内容区 ═══════════
    // 稿面口径（`GazeReel-界面.html` 内的规则原文）：
    //   `.win`   1280×720 r46            —— 整窗，和片库同一张板
    //   `.side`  width 260, r46 0 0 46   —— 左栏，标题 + 4 个 `.rit` + 底部 `.done`
    //   `.rit`   height 56 r18 padding 0 14 gap13/22 图标，字号 20
    //   `.nav`   height 92 padding 0 36，h2 25/600
    //   `.setgrid` left 36 top 92，2 列 466、column-gap 16、row-gap 8、行高 82
    //   `.srow`  r18 padding 0 24；`.sk` 20、`.sv` 18
    //   `.srow.trk` padding-bottom 22；轨 left/right 24 bottom 14 h6 r3，钮 16
    //   `.chips` right 24 top 25，h30 padding 0 14 r100，字号 15，gap 6
    private val SET_W = 1280f
    private val SET_H = 720f
    private val SET_R = 46f
    private val SET_SIDE = 260f
    private val SET_NAV = 92f
    private val SET_PAD = 36f
    /**
     * 2.9.7：左栏内边距。原来这里是死值 14（照 2.9.4 那份稿的 `.nav{left:14}` 抄的，
     * 当时只对「居中」没看边距），14 / 1280 的面板上只有 1.1% —— 用户的原话是
     * 「面板和左侧栏完全没边距」。现在统一到 24，标题用到 36（与内容区左边距同档），
     * 于是左栏文字、选中底、完成键三者左缘对齐，离面板边留出一条呼吸。
     */
    private val SET_RAIL_IN = 24f
    /** 2.9.4：左栏「完成」按钮上沿，同时是左栏导航的带区下边界（见 [settingsRail]）。 */
    private val SET_DONE_TOP = 634f
    private val SET_COL = 466f
    private val SET_COL_GAP = 16f
    private val SET_ROW_H = 82f
    private val SET_ROW_GAP = 8f
    /**
     * 2.9.5：设置四页的**唯一**词表 —— 左栏导航与页标题共用这一份。
     * 之前两处各写一遍 `arrayOf(...)`，改词要改两行，漏一处就变成「左栏叫 A、标题叫 B」。
     * 词长按两字收：左栏一行 212 宽（24..236）、文字起点 44、右侧留 20，BODY 28 号下可用
     * 200px（≈7 字），原先 5 字只占 140、四行长短参差显得松；两字既留白又等宽。
     * 首字全不同（播 / 画 / 外 / 手）：原来「画面」「界面」都收在「X 面」，28 号扫读易认错。
     */
    private val SET_PAGES = arrayOf("播放", "画面", "外观", "手势")
    private val sChip = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        textSize = VrType.SMALL
        textAlign = Paint.Align.CENTER
    }

    private fun setRow(col: Int, row: Int, span: Int = 1): RectF {
        val l = SET_SIDE + SET_PAD + col * (SET_COL + SET_COL_GAP)
        val t = SET_NAV + row * (SET_ROW_H + SET_ROW_GAP)
        val w = if (span <= 1) SET_COL else SET_COL * 2 + SET_COL_GAP
        return RectF(l, t, l + w, t + SET_ROW_H)
    }

    /** 整窗 + 左栏；左栏与内容都按 46 圆角裁，圆角外不再有直角块。 */
    private fun settingsFrame(body: () -> Unit) {
        // 2.5.2-alpha24：**设置页也必须走同一套舞台**。
        // 之前这里只缩 `UiGrid.DS`（0.8）：1280×720 → 1024×576，正好等于整张画布，
        // 于是设置页铺满纹理、四边压在画布外，进 VR 直接被镜片视口切掉（转储实测
        // sheet 从 (0,0) 起、右侧整列卡片落在画布外）。片库页早就缩到 2/3 并居中。
        // 2.5.2-alpha26：两页不再各写一份 —— 统一走 [stageApply]，页面只声明设计单位。
        stageApply(UiGrid.DS)
        // alpha24：整块设置板按**稿的暗档**画 —— 深玻璃上白字、暗卡、暗轨道。
        // 亮档只影响板外的画布（片库、浮条），板内不跟着翻白。
        // 2.5.2-alpha27：**板内跟主题走**。这里原来整块 `VrTheme.scopedDark { }`，
        // 亮档下设置页仍是全暗板（用户报的「亮色主题下设置界面还是暗色的」）。
        // 稿面写得很明确：`body[data-look="light"] .win[data-screen="set"]` 把
        // `--gp-panel` 定为 rgba(250,251,253,.92)、`--gp-fg` 为 rgba(14,15,20,.94) ——
        // 亮档是一块浅玻璃 + 深字，不是暗板。SHEET_VEIL / 侧栏底色也按两档分开给。
        panel(RectF(0f, 0f, SET_W, SET_H), SET_R, SHEET_VEIL)
        canvas.save()
        canvas.clipPath(VisionShape.path(SET_W, SET_H, SET_R))
        // 侧栏：稿 `--sidebg` 暗档 rgba(4,6,10,.30) / 亮档 rgba(236,238,243,.55)
        fill.color = VrTheme.dim(VrTheme.onLight(0x4D04060A, 0x8FECEEF3))
        canvas.drawRect(0f, 0f, SET_SIDE, SET_H, fill)
        fill.color = VrTheme.onLight(0x21FFFFFF, 0x1A0A0E16)
        canvas.drawRect(SET_SIDE - 1f, 0f, SET_SIDE, SET_H, fill)
        canvas.restore()
        body()
        stageRestore()
    }
    private fun drawSettings(state: VrUiState) {
        // 2.9.3：三页拆四页（值项与手势分家）。任何越界页码（旧 debug token、旧会话）
        // 都要落到最后一页上 —— 否则 rail 高亮已 clamp、内容却走进 else 分支，
        // 导航与内容指向两页，是比崩溃更难查的那种错。
        val page = state.settingsPage.coerceIn(0, 3)
        settingsFrame {
            settingsRail(page)
            settingsTitle(page)
            when (page) {
                1 -> settingsScreenPage(state)
                2 -> settingsUiPage(state)
                3 -> settingsHandPage(state)
                else -> settingsHomePage(state)
            }
        }
    }

    /**
     * 稿 `visionos-settings-293.html`：左栏四页 —— 播放 / 画面 / 外观 / 手势（词表见 [SET_PAGES]）。
     *
     * alpha9 及以前是四页（字幕与播放 / 画面 / 界面与手势 / 触发键）。用户判
     * 「界面与手势」和「触发键」是同一件事的两半，硬拆成两页只是让他多点一次，
     * 所以合成一页：手势三个开关 + 主题 + 两档步长/倒计时 + 单击/双击绑定。
     */
    private fun settingsRail(page: Int) {
        // 2.8.10：页面标题统一到 [VrType.HEAD]，与片库那个「片库」同级；右侧分区标题仍是
        // TITLE。两页基线都落 62，所以标题左右并排时是同一行，只差字号。
        mediumLabel("设置", 36f, 62f, VrType.HEAD, C_TEXT)
        val labels = SET_PAGES
        val cur = page.coerceIn(0, labels.size - 1)
        // 2.9.4：左栏导航**在页眉与页脚之间居中**，与片库左栏同一条规则 —— 上一版这里
        // 是死值 `290f + i * 64f`（三页时代的落点），2.9.3 拆成四页后新行往下接，
        // 组中心沉到 416，比带心低 62：行距对了、整块位置却偏下，正是「同一套设计
        // 两套规则」留下的疤。现在按带区算，加减行也不会再跑偏。
        //   带区：标题块下沿 74 → 「完成」上沿 634，心 354
        //   组高：(4 − 1) × 64 + 60 = 252 → 首行 354 − 126 = 228，末行底 480，
        //   与标题、与「完成」各留 154，上下对称。
        val bandTop = 74f
        val bandBottom = SET_DONE_TOP
        val rowH = 60f
        val step = 64f
        val first = (bandTop + bandBottom) / 2f - ((labels.size - 1) * step + rowH) / 2f
        for (i in labels.indices) {
            val top = first + i * step
            val r = RectF(SET_RAIL_IN, top, SET_SIDE - SET_RAIL_IN, top + rowH)
            if (i == cur) {
                VisionShape.drawMatte(
                    canvas, r, 18f, VrTheme.CARD_LIFT, 0,
                    VrTheme.onLight(0x16FFFFFF, 0x16FFFFFF)
                )
            }
            label(
                labels[i], r.left + 20f, baseY(r.centerY(), VrType.BODY), VrType.BODY,
                if (i == cur) C_TEXT else C_MUTED
            )
            addHit("setRail$i", labels[i], r, VrAction.SettingsPage(i),
                lift = RectF(r), liftRadius = 18f)
        }
        val done = RectF(
            SET_RAIL_IN, SET_DONE_TOP, SET_SIDE - SET_RAIL_IN, SET_DONE_TOP + 56f
        )
        VisionShape.drawMatte(
            canvas, done, 18f, VrTheme.CARD_FACE, VrTheme.CARD_LIFT,
            VrTheme.onLight(0x1A000000, 0x14000000)
        )
        centerText("完成", baseY(done.centerY(), VrType.BODY), VrType.BODY, C_TEXT, done.centerX())
        addHit("setDone", "完成", done, VrAction.CloseOverlay,
            lift = RectF(done), liftRadius = 18f)
    }

    private fun settingsTitle(page: Int) {
        val titles = SET_PAGES
        mediumLabel(titles[page.coerceIn(0, titles.size - 1)], SET_SIDE + SET_PAD, 62f,VrType.TITLE, C_TEXT)
    }


    /** 居中的动作条（稿 `.srow.act`：`justify-self:center;width:360`，只有文字）。 */
    /**
     * 页脚动作带。按稿 `.act`：**高 56、半径 28、宽度自适应文字 + 60**，居中。
     *
     * 之前是固定 360×18 圆角 —— 半径 18 属于「内容行」那一档（稿里内容行 54 高 / 圆角 18），
     * 按钮是 56 高 / 半径 28。形状即层级，动作带用内容行的圆角会被读成「又一行」。
     */
    private fun setAction(rect: RectF, text: String, id: String, action: VrAction) {
        small.textSize = VrType.BODY
        val w = (small.measureText(text) + 60f).coerceAtLeast(180f)
        val cx = rect.centerX()
        val cy = rect.centerY()
        val pill = RectF(cx - w / 2f, cy - 28f, cx + w / 2f, cy + 28f)
        VisionShape.drawMatte(
            canvas, pill, 28f, VrTheme.CARD_FACE, VrTheme.CARD_LIFT,
            VrTheme.onLight(0x1A000000, 0x14000000)
        )
        centerText(text, baseY(pill.centerY(), VrType.BODY), VrType.BODY, C_TEXT, pill.centerX())
        addHit(id, text, pill, action, lift = RectF(pill), liftRadius = 28f)
    }

    // ── 页 0 · 播放（稿 `visionos-settings-sample.html`：6 + 5 项，两栏各 432）──
    /**
     * 与「外观」共用同一套骨架：分组容器 + 行高 72 + 发丝线，两栏各 6 行（432）齐平。
     *
     * 顺序按「改得有多勤」排（稿 `.foot` 的口径）：两栏前两行都是常改项，设一次就不动的沉到栏底。
     * 左＝字幕样式 · 播放倍速 · 音轨 · 连播下一集 · 空间音频 · 瞳距 IPD
     * 右＝凝视时长（一项两段）· 虚拟光标 · 控制台自动淡出 · 锁定视角 · 上沿热区
     *
     * 两处改名是为了「一眼别认错」：同一页并排放「自动连播」和「自动淡出」，会被读成同一类开关。
     * 稿把它们写成「连播下一集」「控制台自动淡出」——说清对象，不说动作。
     *
     * 四类行（稿 `.foot`）：开关就地切、钻取带 chevron 进下一层、循环点按换档、只读灰值。
     * chevron 用 SVG 描边走 [Icons]，不用字形 › —— 字形自带左右不对称的侧边距，
     * 放进 18px 盒子里永远偏一两像素（这条是用户点名过的规则）。
     */
    private fun settingsHomePage(state: VrUiState) {
        val s = state.settings
        val left = SET_SIDE + SET_PAD
        val right = left + SET_COL + SET_COL_GAP
        val spatialNeedsSystem = SpatialAudio.available && !SpatialAudio.systemEnabled

        uiopsBox(left, 6)
        uiopsBox(right, 6)

        // ── 左栏 ──
        uiopsRow(left, 0).let { r ->
            uiopsValueRow(r, "字幕样式", VrSettings.subtitleStyleLabel(s), chevron = true)
            addHit("setStyl", "字幕样式", r, VrAction.OpenSubtitleStyle,
                lift = RectF(r), liftRadius = 18f)
        }
        uiopsRow(left, 1).let { r ->
            uiopsHair(r)
            uiopsValueRow(r, "播放倍速", VrSettings.speedLabel(s.speedIndex))
            addHit("setSpeed", "播放倍速", r, VrAction.CycleSpeed,
                lift = RectF(r), liftRadius = 18f)
        }
        uiopsRow(left, 2).let { r ->
            uiopsHair(r)
            val tracks = state.audioTracks
            // 单轨时值是灰的（"_" 或唯一那条的名字）：没有可选项就不要画成"可切"的样子。
            uiopsValueRow(
                r, "音轨", VrSettings.audioTrackLabel(tracks, state.audioTrackIndex),
                strong = tracks.size >= 2
            )
            addHit("setAudio", "音轨", r, VrAction.CycleAudioTrack,
                lift = RectF(r), liftRadius = 18f)
        }
        uiopsRow(left, 3).let { r ->
            uiopsHair(r)
            uiopsKey(r, "连播下一集")
            uiopsSwitch(r, s.autoNext)
            addHit("setAutoNext", "连播下一集", r, VrAction.ToggleOption("autoNext"),
                lift = RectF(r), liftRadius = 18f)
        }
        uiopsRow(left, 4).let { r ->
            uiopsHair(r)
            uiopsValueRow(
                r, "空间音频",
                if (spatialNeedsSystem) "未开启" else SpatialAudio.statusLabel(),
                strong = false
            )
            addHit(
                "setSpatial", "空间音频", r,
                if (spatialNeedsSystem) VrAction.HintSoundNeedsPhone
                else VrAction.ToggleOption("spatialAudio"),
                lift = RectF(r), liftRadius = 18f
            )
        }
        uiopsRow(left, 5).let { r ->
            uiopsHair(r)
            uiopsValueRow(r, "瞳距 IPD", VrSettings.ipdLabel(s.ipdHalfMm), chevron = true)
            addHit("setIpd", "瞳距 IPD", r, VrAction.StartIpdTuning,
                lift = RectF(r), liftRadius = 18f)
        }

        // ── 右栏 ──
        // 凝视时长占两段：标题行给「现在多少」，轨道行给「还能往哪走」；两段之间不画发丝线
        // ——线只用来分隔**不同的项**。轨道两端标的是档位表的真实首尾（600 / 1200），
        // 不是稿上示意用的 400：这一项是三档枚举，标一个落不到的 400 等于造量程。
        val gazeLevels = longArrayOf(600L, 900L, 1_200L)
        val gazeIdx = gazeLevels.indices.minByOrNull {
            Math.abs(gazeLevels[it] - s.gazeDurationMs)
        } ?: 1
        uiopsRow(right, 0).let { r ->
            uiopsValueRow(r, "凝视时长", "${s.gazeDurationMs} ms")
            addHit("setGaze", "凝视时长", r, VrAction.Adjust("gaze", 1),
                lift = RectF(r), liftRadius = 18f)
        }
        uiopsRow(right, 1).let { r ->
            uiopsBarRow(
                r,
                gazeLevels.first().toString(), gazeLevels.last().toString(),
                gazeIdx.toFloat() / (gazeLevels.size - 1).toFloat(),
                key = "gaze", ticks = gazeLevels.size
            )
        }
        uiopsRow(right, 2).let { r ->
            uiopsHair(r)
            uiopsKey(r, "虚拟光标")
            uiopsSwitch(r, s.cursorEnabled)
            addHit("setCursor", "虚拟光标", r, VrAction.ToggleOption("cursor"),
                lift = RectF(r), liftRadius = 18f)
        }
        uiopsRow(right, 3).let { r ->
            uiopsHair(r)
            uiopsKey(r, "控制台自动淡出")
            uiopsSwitch(r, s.autoFade)
            addHit("setAutoFade", "控制台自动淡出", r, VrAction.ToggleOption("autoFade"),
                lift = RectF(r), liftRadius = 18f)
        }
        uiopsRow(right, 4).let { r ->
            uiopsHair(r)
            uiopsKey(r, "锁定视角")
            uiopsSwitch(r, s.lockView)
            addHit("setLock", "锁定视角", r, VrAction.ToggleOption("lockView"),
                lift = RectF(r), liftRadius = 18f)
        }
        uiopsRow(right, 5).let { r ->
            uiopsHair(r)
            uiopsKey(r, "上沿热区")
            uiopsSwitch(r, s.wakeZoneEnabled)
            addHit("setWake", "上沿热区", r, VrAction.ToggleOption("wakeZone"),
                lift = RectF(r), liftRadius = 18f)
        }
    }

    /** 值行：右侧一枚值（强/灰）+ 可选 chevron。稿 `.r .v` / `.r .v.strong` / `.r .chev`。 */
    private fun uiopsValueRow(
        rect: RectF,
        key: String,
        value: String,
        strong: Boolean = true,
        chevron: Boolean = false
    ) {
        uiopsKey(rect, key)
        val textColor = if (strong) VrTheme.onLight(0xFFFFFFFF, 0xE60E0F14) else C_MUTED
        val edge = rect.right - UIO_INSET - if (chevron) 26f else 0f
        label(value, edge, baseY(rect.centerY(), VrType.BODY), VrType.BODY, textColor, Paint.Align.RIGHT)
        if (chevron) {
            Icons.draw(
                canvas, "CHEVRON_RIGHT",
                rect.right - UIO_INSET - 9f, rect.centerY(), 18f,
                VrTheme.onLight(0x6BFFFFFF, 0x6B0A0E16), strokePx = 1.8f
            )
        }
    }

    /**
     * 量程轨道行：左端点小字 · 轨 · 右端点小字。稿 `.r.split-bar`。
     *
     * 轨高 4 / 圆角 2 / 底 16% 白 / 填充纯白 / 钮 20；端点 12.5 号灰。
     * 命中与 [uiopsRailAt] 同一契约 —— `trk_<key>` + [VrAction.TrackAt]（带画轨两端），
     * 协调器按准星 x 换算比例再按档位表吸附：看到的准星落点就是落到的档。
     */
    private fun uiopsBarRow(
        rect: RectF,
        minCap: String,
        maxCap: String,
        fraction: Float,
        key: String,
        ticks: Int = 0
    ) {
        val capW = 34f
        val gap = 10f
        val l = rect.left + UIO_INSET + capW + gap
        val r = rect.right - UIO_INSET - capW - gap
        val cy = rect.centerY()        // 端点刻度走字阶最小档（CAP 20）：2.7.0 前这里手量过 12.5 / +4.4，
        // 一个字面量字号绕过了令牌；2.9.3 起基线一律走 [baseY]，不再按 size 比例拍常数。
        label(minCap, rect.left + UIO_INSET, baseY(cy, VrType.CAP), VrType.CAP, C_MUTED)
        label(maxCap, rect.right - UIO_INSET, baseY(cy, VrType.CAP), VrType.CAP, C_MUTED, Paint.Align.RIGHT)

        fill.color = VrTheme.onLight(0x29FFFFFF, 0x240A0E16)
        canvas.drawRoundRect(RectF(l, cy - 2f, r, cy + 2f), 2f, 2f, fill)
        val gazeX = gazeLocalX()
            ?.takeIf { activeGazeTargetId == "trk_$key" }
            ?.coerceIn(l, r)
        // 2026-12-21：同 [uiopsRailAt]，改走 [trackGaze] 三态 —— 悬停只画线
        // （分档轨道吸附到最近一档），充能才搬钮，中断回值位置。
        val hoverBar = gazeX?.let { snapTrackX(it, l, r, ticks) }
        val litBar = gazeDoneId == "trk_$key" &&
            gazeFrameNow - gazeDoneAt < GAZE_HOLD_MS + GAZE_FADE_MS
        val (knobX, tickX, p) = trackGaze(
            "trk_$key", l + (r - l) * fraction.coerceIn(0f, 1f), hoverBar,
            if (gazeX != null) gazeHoldProgress else 0f, litBar
        )
        val fillTo = knobX
        // 2.10.2：钮径 2.9.2 抬到 10 之后这三处仍传 8 —— `half = knobRadius + 2.5` 只有
        // 10.5，比钮半径 10 只多 0.5 画布像素，刻痕整根藏在钮里，等于没画。按钮半径传。
        tickX?.let { gazeTick(it, cy, 10f) }
        if (p > 0f) {
            fill.color = VrTheme.onLight(0x33FFFFFFL, 0x26000000L)
            canvas.drawCircle(fillTo, cy, 10f + p * 9f, fill)
        }
        if (fillTo - l > 0f) {
            fill.color = 0xFFFFFFFF.toInt()
            canvas.drawRoundRect(RectF(l, cy - 2f, fillTo, cy + 2f), 2f, 2f, fill)
        }
        if (ticks > 1) {
            fill.color = VrTheme.onLight(0x73FFFFFF, 0xEBFFFFFF)
            for (i in 0 until ticks) {
                val x = l + (r - l) * i / (ticks - 1)
                canvas.drawRect(x - 0.75f, cy - 2f, x + 0.75f, cy + 2f, fill)
            }
        }
        fill.color = 0xFFFFFFFF.toInt()
        canvas.drawCircle(fillTo, cy, 10f, fill)
        fill.style = Paint.Style.STROKE
        fill.strokeWidth = 1.5f
        fill.color = 0x1A000000
        canvas.drawCircle(fillTo, cy, 9.25f, fill)
        fill.style = Paint.Style.FILL
        fill.strokeWidth = 0f

        addHit(
            "trk_$key", "凝视轨道落档",
            RectF(l - 24f, rect.top, r + 24f, rect.bottom),
            VrAction.TrackAt(key, canvasX(l), canvasX(r))
        )
    }

    /**
     * 轨道本体：给定左右端点与中线，画轨 + 档位刻度 + 钮，并注册「凝视落档」命中区。
     *
     * 2.9.2 抽出来：这一版把「界面大小 / 银幕张角 / 画面缩放」三处数值档位从段选改成
     * 分档轨道，加上原有鱼眼两行，一共五处画同一条轨。口径照 [TrackGazeLogic] ——
     * 悬停只画竖线（分档吸附到最近一档）、充能才搬钮、完成停在落点、中断回值位置。
     *
     * @return 准星当前会落到的档位序号（ticks ≤ 1 或没压着 → null），调用方拿它做读数预演。
     */
    /**
     * 分档轨道的刻痕。**两段两色**：已充能那一段是白轨（浅主题是深轨），刻痕只有反过来
     * 才看得见 —— 全用一种颜色时，2.9.2 首轮机侧图六档只数得出右半边三个。
     *
     * 抽成一处的理由：行内轨 [uiopsInlineBar] 与两段式轨 [uiopsRailAt] 是同一件东西的两种
     * 摆法，刻痕各写一遍就必然有一天只改一边（本轮就是这样漏的）。
     */
    private fun drawRailTicks(l: Float, r: Float, cy: Float, knobX: Float, ticks: Int) {
        if (ticks <= 1 || r <= l) return
        for (i in 0 until ticks) {
            val x = l + (r - l) * i / (ticks - 1)
            fill.color = if (x < knobX - 0.5f) {
                VrTheme.onLight(0x38000000, 0x38FFFFFF)
            } else {
                VrTheme.onLight(0x73FFFFFF, 0xEBFFFFFF)
            }
            canvas.drawRect(x - 1f, cy - 2.5f, x + 1f, cy + 2.5f, fill)
        }
    }

    private fun uiopsRailAt(
        l: Float,
        r: Float,
        cy: Float,
        fraction: Float,
        key: String,
        ticks: Int
    ): Int? {
        val id = "trk_$key"
        // 2.9.2：轨加厚到 5、刻度加宽到 2 —— 这几条是「有档位的量」，档位刻痕必须读得出来。
        // 4 高 + 1.5 宽的刻度在头显里缩一档之后基本糊成一条线（实测 292 首图六档只剩三个亮点）。
        fill.color = VrTheme.onLight(0x29FFFFFF, 0x240A0E16)
        canvas.drawRoundRect(RectF(l, cy - 2.5f, r, cy + 2.5f), 2.5f, 2.5f, fill)
        val gazeX = gazeLocalX()?.takeIf { activeGazeTargetId == id }?.coerceIn(l, r)
        val hoverX = gazeX?.let { snapTrackX(it, l, r, ticks) }
        val lit = gazeDoneId == id && gazeFrameNow - gazeDoneAt < GAZE_HOLD_MS + GAZE_FADE_MS
        val (knobX, tickX, p) = trackGaze(
            id, l + (r - l) * fraction.coerceIn(0f, 1f), hoverX,
            if (gazeX != null) gazeHoldProgress else 0f, lit
        )
        // 2.10.2：钮径 2.9.2 抬到 10 之后这三处仍传 8 —— `half = knobRadius + 2.5` 只有
        // 10.5，比钮半径 10 只多 0.5 画布像素，刻痕整根藏在钮里，等于没画。按钮半径传。
        tickX?.let { gazeTick(it, cy, 10f) }
        if (p > 0f) {
            fill.color = VrTheme.onLight(0x33FFFFFFL, 0x26000000L)
            canvas.drawCircle(knobX, cy, 10f + p * 9f, fill)
        }
        if (knobX - l > 0f) {
            fill.color = 0xFFFFFFFF.toInt()
            canvas.drawRoundRect(RectF(l, cy - 2.5f, knobX, cy + 2.5f), 2.5f, 2.5f, fill)
        }
        // 2.9.2 修：刻痕跨在「已充能的白段」上时必须换深色，否则白底白痕等于没画 ——
        // 首轮机侧图六档只数得出右半边的三个，用户看到的仍是「没档位」。
        drawRailTicks(l, r, cy, knobX, ticks)
        // 2.10.2：稿 `.rail b` 是「16px 白圆 + `0 2px 7px rgba(0,0,0,.34)`」。这条活路径
        // 从 [uiopsRailRow] 接手时把投影丢了，亮档近白卡面上白圆只剩一圈 10% 内描边，
        // 与用户报过的「银幕张角那行像一根分隔线」是同一件事。投影补回，内描边继续兜边。
        knobShadow.color = 0xFFFFFFFF.toInt()
        knobShadow.setShadowLayer(7f, 0f, 2f, 0x57000000)
        canvas.drawCircle(knobX, cy, 10f, knobShadow)
        knobShadow.clearShadowLayer()
        fill.color = 0xFFFFFFFF.toInt()
        canvas.drawCircle(knobX, cy, 10f, fill)
        fill.style = Paint.Style.STROKE
        fill.strokeWidth = 1.5f
        fill.color = 0x1A000000
        canvas.drawCircle(knobX, cy, 9.25f, fill)
        fill.style = Paint.Style.FILL
        fill.strokeWidth = 0f
        addHit(
            id, "凝视轨道落档",
            RectF(l - 24f, cy - 22f, r + 24f, cy + 22f),
            VrAction.TrackAt(key, canvasX(l), canvasX(r))
        )
        if (ticks <= 1 || hoverX == null || r <= l) return null
        return Math.round((hoverX - l) / (r - l) * (ticks - 1))
    }

    /**
     * 两段式分档轨道（标签 + 读数在上，轨在下）：给**整宽单栏**那几页用。
     *
     * 为什么不在单栏页也用 [uiopsInlineBar] 的一行三段：那几行宽 980，标签压住轨的左端
     * 之后「40° … 90°」这串档位就没有视觉起点，一条轨读起来像一条缝。上一下二把
     * 「这一项 = 这个值」摆正，轨也拿回整行宽度，6 个档位才有地方站。
     *
     * [valueAt] 收到的是「准星这会儿会落到哪一档」（没压着传 null）——读数跟着准星预演，
     * 而不是等松手才变：悬停只画竖线不动钮，读数先亮出落点档，否则用户看不出来这一轨有几档。
     */
    private fun uiopsRowBar(
        rect: RectF,
        keyText: String,
        valueAt: (Int?) -> String,
        fraction: Float,
        key: String,
        ticks: Int
    ): Int? {
        // 2.9.3：标签带与轨道带按行高比例分 —— 双栏 92 与单栏 108 共用一支，
        // 不再写死 `top + 30f` / `bottom - 16f` 两串跟着行高跑偏的常数。
        val labelCy = rect.top + rect.height() * 0.30f
        val railCy = rect.bottom - rect.height() * 0.24f
        val hover = uiopsRailAt(
            rect.left + UIO_INSET + RAIL_END, rect.right - UIO_INSET - RAIL_END,
            railCy, fraction, key, ticks
        )
        label(keyText, rect.left + UIO_INSET, baseY(labelCy, VrType.BODY), VrType.BODY, C_TEXT)
        label(
            valueAt(hover), rect.right - UIO_INSET, baseY(labelCy, VrType.BODY), VrType.BODY,
            if (hover != null) C_TEXT else C_MUTED, Paint.Align.RIGHT
        )
        return hover
    }

    /**
     * 独占一行的轨道（没有标签行）：给已经写成「标签行 + 控件行」的两段式页。
     *
     * @return 准星当前会落到的档位序号（没压着 → null），调用方拿它去预演上一行的读数。
     */
    private fun uiopsRailRow(rect: RectF, fraction: Float, key: String, ticks: Int): Int? =
        uiopsRailAt(
            rect.left + UIO_INSET + RAIL_END, rect.right - UIO_INSET - RAIL_END,
            rect.centerY(), fraction, key, ticks
        )

    /**
     * 轨道两端的让位：钮半径 10 + 2。
     *
     * 两端若直接齐平页内距，档位落在第一/最后一档时钮会压到卡片圆角上（实测「界面大小」
     * 出厂 115% 就是第一档，钮半颗悬在卡片边缘外）。让 12 之后钮的最小/最大位置整颗都在面内，
     * 而轨两端也只是往内收一格钮径 —— 读数与标签仍按原内距对齐。
     */
    private val RAIL_END = 12f

    /**
     * 行内轨道（稿 v11 的 `.r.trk`）：**标签 + 轨道 + 值同一行**，行高 72。
     *
     * 与 [uiopsBarRow] 的区别：那个是「标题行 + 轨道行」两段式（稿 `.r.split-bar`，
     * 用于播放的「凝视时长」）；这个是鱼眼档的三行，一屏要放四行，
     * 拆成两行就翻倍到 8 行。轨道自然排在标签与值之间，两端不贴边。
     */
    private fun uiopsInlineBar(
        rect: RectF,
        keyText: String,
        fraction: Float,
        value: String,
        key: String,
        // 2.9.2：分档轨道的档位数。>1 时准星吸附到最近一档并把刻度画出来，
        // 与设置页其它轨道同一套算术（[TrackGazeLogic.snap]）。
        ticks: Int = 0
    ) {
        val rowCy = rect.centerY()
        label(keyText, rect.left + UIO_INSET, baseY(rowCy, VrType.BODY), VrType.BODY, C_TEXT)
        label(
            value, rect.right - UIO_INSET, baseY(rowCy, VrType.BODY), VrType.BODY, C_TEXT,
            Paint.Align.RIGHT
        )

        small.textSize = VrType.BODY
        // 标签宽取「实际字宽」与 104 的较大者，两端再各留 20 —— 固定 104 时
        // 四字标签（鱼眼张角）的墨迹正好顶到轨道起点上，量出来只差 3.5。
        val kw = small.measureText(keyText)
        val vw = small.measureText(value)
        val l = rect.left + UIO_INSET + maxOf(104f, kw) + 20f
        // 右端再多让 8：滑块满档（鱼眼画面圆 100%）时钮右沿原来离读数只差 4，
        // 机侧图上「钮贴着 100%」读起来像被裁掉一截。钮半径 10 + 读数前留 18。
        val r = rect.right - UIO_INSET - vw - 28f
        val cy = rect.centerY()

        fill.color = VrTheme.onLight(0x29FFFFFF, 0x240A0E16)
        canvas.drawRoundRect(RectF(l, cy - 2.5f, r, cy + 2.5f), 2.5f, 2.5f, fill)
        val gazeX = gazeLocalX()
            ?.takeIf { activeGazeTargetId == "trk_$key" }
            ?.coerceIn(l, r)
        // 2026-12-21：同 [uiopsRailAt]，改走 [trackGaze] 三态。
        val litInline = gazeDoneId == "trk_$key" &&
            gazeFrameNow - gazeDoneAt < GAZE_HOLD_MS + GAZE_FADE_MS
        val (knobX, tickX, p) = trackGaze(
            "trk_$key", l + (r - l) * fraction.coerceIn(0f, 1f),
            gazeX?.let { snapTrackX(it, l, r, ticks) },
            if (gazeX != null) gazeHoldProgress else 0f, litInline
        )
        val fillTo = knobX
        // 2.10.2：钮径 2.9.2 抬到 10 之后这三处仍传 8 —— `half = knobRadius + 2.5` 只有
        // 10.5，比钮半径 10 只多 0.5 画布像素，刻痕整根藏在钮里，等于没画。按钮半径传。
        tickX?.let { gazeTick(it, cy, 10f) }
        if (p > 0f) {
            fill.color = VrTheme.onLight(0x33FFFFFFL, 0x26000000L)
            canvas.drawCircle(fillTo, cy, 10f + p * 9f, fill)
        }
        if (fillTo - l > 0f) {
            fill.color = 0xFFFFFFFF.toInt()
            canvas.drawRoundRect(RectF(l, cy - 2.5f, fillTo, cy + 2.5f), 2.5f, 2.5f, fill)
        }
        // 2.9.2：档位刻度。分档轨道必须让人**看见有几档**，否则「吸附」读起来像卡顿。
        drawRailTicks(l, r, cy, knobX, ticks)
        fill.color = 0xFFFFFFFF.toInt()
        canvas.drawCircle(fillTo, cy, 10f, fill)
        fill.style = Paint.Style.STROKE
        fill.strokeWidth = 1.5f
        fill.color = 0x1A000000
        canvas.drawCircle(fillTo, cy, 9.25f, fill)
        fill.style = Paint.Style.FILL
        fill.strokeWidth = 0f

        addHit(
            "trk_$key", keyText,
            RectF(l - 24f, rect.top, r + 24f, rect.bottom),
            VrAction.TrackAt(key, canvasX(l), canvasX(r))
        )
    }

    // ── 页 1 · 画面（稿 `visionos-screen-sample.html` v10 + `-fisheye-` v11）──
    /**
     * 这一页是**单栏整宽**（948），不是两栏。
     *
     * 两栏是给「项多、每项短」的页用的（播放、外观）；这一页每行都是
     * 「一个名字 + 一串段选」，劈成 466 之后 4 段的名字放不进去，只能缩字号或换行 ——
     * 两样都是用户点过名的毛病（「字号不协调」「极其不协调」）。所以按稿走单栏。
     *
     * **行是档位的函数**，三档各一套（稿 v10 / v11）：
     *   · 2D 银幕：投影模式 · 场景 · 银幕形状 · 银幕张角 ·（读数 48）
     *   · 球面：  投影模式 · 场景 · 画面缩放（6 段）
     *   · 鱼眼：  投影模式 · 鱼眼张角 · 鱼眼画面圆 · 全画幅
     *
     * 「投影模式」稿里没画（稿默认就是 2D 档），但它是真实功能 —— 删了用户在 VR 内
     * 就改不回来。放第一行：它是这一页的**档位**，下面几行说的都是这个投影下的画面。
     *
     * 球面档不画「银幕张角」：球面没有屏边界，张角不是一个可谈的量（稿 ① 的口径）。
     * 鱼眼档不画「场景」：稿 ② 就是四行，鱼眼画面铺满视野，换背景看不见。
     *
     * **「机型预设」这一行按用户决定删除**（2026-12-19）：安卓机型千千万、无法一一枚举，
     * 预设这条路本身就不成立 —— 列四档等于宣称「其余机型不在册」，比不给更糟。
     * 鱼眼档因此只剩两个连续量（鱼眼张角 / 鱼眼画面圆），由用户按自己的片子微调。
     *
     * 读数行是用户那句「准星到按钮的时候在下一行右侧动态显示银幕尺寸」的落点：
     *   · 高 48、右对齐、**不画发丝线**（稿 `.r.readout::before{display:none}`）——
     *     它属于上面「银幕张角」那一项，不是新的一项；
     *   · 准星停在某一档上（蓄力中、未触发）读数换成那一档的尺寸并转白字。
     */
    private fun settingsScreenPage(state: VrUiState) {
        val s = state.settings
        val full = SET_COL * 2 + SET_COL_GAP
        val left = SET_SIDE + SET_PAD

        val isPlane = state.format.projection == Projection.PLANE_2D
        val isSphere = state.format.projection == Projection.SPHERE_360
        val projIdx = when (state.format.projection) {
            Projection.PLANE_2D -> 0
            Projection.FISHEYE -> 2
            else -> 1
        }
        val aspect = state.screenAspect()
        val spans = VrSettings.SCREEN_SPAN_STEPS

        // 准星停在哪一档（只描边、未触发）→ 读数预演那一档。2.9.2 起张角是分档轨道，
        // 候选档由 `uiopsRowBar` 的返回值（吸附后的档位序号）给，不再找 `span<i>` 命中区。
        var hoverSpan = 0

        val readoutH = if (isPlane) 48f else 0f
        // 2.9.3：卡高按当前投影的行数收（球面 3 行 / 2D 4 行 + 读数带），
        // 动作带**紧跟卡底**而不是钉在 632 —— 球面这页只有 3 行时，卡收在 420、
        // 按钮还钉在 632，中间空出 200 多像素，按钮像掉在页面上没人管。
        // 行数变、卡跟着变，这是这页的实情；把按钮黏在卡上，三种模式都不会分裂。
        val rowCount = if (isSphere) 3 else 4
        val cardBottom = UIO_TOP + UIO_ROW_H_UI * rowCount + readoutH
        uiopsBoxOf(RectF(left, UIO_TOP, left + full, cardBottom))

        fun row(i: Int) = RectF(
            left, UIO_TOP + UIO_ROW_H_UI * i, left + full, UIO_TOP + UIO_ROW_H_UI * (i + 1)
        )

        val rProj = row(0)
        uiopsSegsAfterKey(
            rProj, "投影模式", listOf("2D 银幕", "球面", "鱼眼"), projIdx,
            ids = listOf("prj0", "prj1", "prj2"),
            actions = listOf(
                VrAction.SetProjection(Projection.PLANE_2D),
                VrAction.SetProjection(Projection.SPHERE_360),
                VrAction.SetProjection(Projection.FISHEYE)
            )
        )

        when {
            isPlane -> {
                val rScene = row(1)
                uiopsHair(rScene)
                val bd = PanoSky.backdrops()
                val bdSel = PanoSky.backdropOf(s.envInView, s.panoIndex)
                uiopsSegsAfterKey(
                    rScene, "场景", bd.map { it.first }, bdSel,
                    ids = bd.indices.map { "bd$it" },
                    actions = bd.indices.map { VrAction.PickBackdrop(it) }
                )

                val rShape = row(2)
                uiopsHair(rShape)
                uiopsSegsAfterKey(
                    rShape, "银幕形状", listOf("平面", "曲面"), if (s.screenCurved) 1 else 0,
                    ids = listOf("cv0", "cv1"),
                    // 段选必须「点哪是哪」——两态也不能用 Toggle（见 DT-1025）。
                    actions = listOf(
                        VrAction.SetOption("screenCurve", false),
                        VrAction.SetOption("screenCurve", true)
                    )
                )

                val rSpan = row(3)
                uiopsHair(rSpan)
                val spanIdx = spans.indexOfFirst { it == s.screenSpanDeg }.coerceAtLeast(0)
                // 2.9.2：6 枚段选 → 分档轨道（用户口径：数值项要做成有档位的轨）。
                // 准星压上去先出一条竖线停在会落到的那一档，下面读数行跟着预演那一档的尺寸。
                hoverSpan = uiopsRowBar(
                    rSpan, "银幕张角",
                    { i ->
                        VrSettings.screenSpanLabel(
                            spans[(i ?: spanIdx).coerceIn(0, spans.lastIndex)]
                        )
                    },
                    spanIdx / (spans.size - 1f), "screenSpan", spans.size
                )?.let { spans[it] } ?: 0

                val shownSpan = if (hoverSpan > 0) hoverSpan else s.screenSpanDeg
                val size = if (s.screenCurved) ProjectionMesh.curvedSize(shownSpan, aspect)
                           else ProjectionMesh.screenSize(shownSpan, aspect)
                label(
                    String.format(Locale.US, "%.1f × %.1f m", size.width, size.height),
                    left + full - UIO_INSET,
                    baseY(UIO_TOP + UIO_ROW_H_UI * 4 + readoutH / 2f, VrType.BODY),
                    VrType.BODY,
                    if (hoverSpan > 0) C_TEXT else VrTheme.Ink3,
                    Paint.Align.RIGHT
                )
            }

            isSphere -> {
                val rScene = row(1)
                uiopsHair(rScene)
                val bd = PanoSky.backdrops()
                val bdSel = PanoSky.backdropOf(s.envInView, s.panoIndex)
                uiopsSegsAfterKey(
                    rScene, "场景", bd.map { it.first }, bdSel,
                    ids = bd.indices.map { "bd$it" },
                    actions = bd.indices.map { VrAction.PickBackdrop(it) }
                )

                val rZoom = row(2)
                uiopsHair(rZoom)
                val steps = VrSettings.CONTENT_SCALE_STEPS
                val idx = steps.indexOfFirst { it == s.contentScalePercent }.coerceAtLeast(0)
                // 2.9.2：同上，6 档段选 → 分档轨道。
                uiopsRowBar(
                    rZoom, "画面缩放",
                    { i ->
                        VrSettings.contentScaleLabel(
                            steps[(i ?: idx).coerceIn(0, steps.lastIndex)]
                        )
                    },
                    idx / (steps.size - 1f), "contentZoom", steps.size
                )
            }

            else -> {
                // 28:2x：显示的是「这部片子实际生效的值」—— 按片覆盖优先，没调过才回全局默认。
                val fovNow = state.format.fisheyeFovDeg ?: s.fisheyeFovDeg
                val circleNow = state.format.fisheyeCirclePercent ?: s.fisheyeCirclePercent
                val fullNow = state.format.fisheyeFullFrame ?: s.fisheyeFullFrame

                val fovSteps = VrSettings.FISHEYE_FOV_STEPS
                val rFov = row(1)
                uiopsHair(rFov)
                val fovIdx = fovSteps.indexOfFirst { it == fovNow }.coerceAtLeast(0)
                // 2.9.3：鱼眼这两条从「行内三段」（标签|轨|值挤一行）改成与其它页同一个
                // 两段式轨。同一件控件在 2D 页是「标签+读数在上、轨在下」，到鱼眼页变成
                // 一行三段，用户看到的就是「这一页的控件长得不一样」。
                uiopsRowBar(
                    rFov, "鱼眼张角",
                    { i -> VrSettings.fisheyeFovLabel(fovSteps[(i ?: fovIdx).coerceIn(0, fovSteps.lastIndex)]) },
                    fovIdx / (fovSteps.size - 1).toFloat(), "fisheyeFov", fovSteps.size
                )

                val circleSteps = VrSettings.FISHEYE_CIRCLE_STEPS
                val rCircle = row(2)
                uiopsHair(rCircle)
                val circleIdx = circleSteps.indexOfFirst { it == circleNow }.coerceAtLeast(0)
                uiopsRowBar(
                    rCircle, "鱼眼画面圆",
                    { i ->
                        VrSettings.fisheyeCircleLabel(
                            circleSteps[(i ?: circleIdx).coerceIn(0, circleSteps.lastIndex)]
                        )
                    },
                    circleIdx / (circleSteps.size - 1).toFloat(), "fisheyeCircle", circleSteps.size
                )

                val rFull = row(3)
                uiopsHair(rFull)
                uiopsKey(rFull, "鱼眼全画幅")
                uiopsSwitch(rFull, fullNow)
                addHit(
                    "fyFull", "鱼眼全画幅", rFull,
                    VrAction.ToggleOption("fisheyeFullFrame"),
                    lift = RectF(rFull), liftRadius = 22f
                )
            }
        }

        // 动作带：黏在卡底下方 20（稿 `.actbar` 原钉 632，页只有 3 行时会悬空）。
        setAction(
            RectF(left, cardBottom + 20f, left + full, cardBottom + 76f),
            "清除格式记忆", "clearMem", VrAction.ClearFormatMemory
        )
    }


    // ── 页 2 · 外观（稿 `visionos-uiops-sample.html`）──────────────────
    /**
     * 一页收下原来「界面与手势」和「触发键」两页（用户判：设在同一个功能里，拆两页只是多一次点击）。
     *
     * 版面照稿：**两栏各 7 行、行高 72、分组容器 + 发丝线**，不是每行一张独立小卡。
     * 左栏 界面大小 / 外观 / 主题 / 快退-快进步长（标签行 + 控件行）/ 重定倒计时（同）
     * 右栏 摇头翻页 / 点头·播放暂停 / 点头·确认建议格式 / 单击（标签行 + 控件行）/ 双击（同）
     *
     * 为什么改成容器：14 张独立小卡竖着排，卡间 8 的缝会让眼睛逐张判「这是不是一个新项」；
     * 一个圆角盒子 + 1px 分隔线一眼就是「一组」。行高也从 82 收到 72 —— 7 行 × 72 = 504
     * 正好落在内容带（110–632）里，不用像 82 那样把最后一行压出带外。
     *
     * 删掉两项都有依据：「长按 = 返回进入点」是**页面规则不是偏好**（摆成一行只读项
     * 等于给一个按不动的假按钮）；「恢复默认」与左栏底部「完成」抢同一条动作带，
     * 稿里动作带是空的，这一页不再放它。
     *
     * 控件宽固定 98：这一页段选的选项长度差得远（「115%」到「切换控制台」），按文字
     * 宽度自适应会让同一栏两条段选左右不齐；等高等宽之后两栏各自成为一组等距格子。
     *
     * 2.8.9：行高 72 → 64，左栏 7 行 → 8 行。原因是**「界面大小」那 6 枚段选从来就没装下**：
     * 6 × 98 + 5 × 8 = 628，而一行可用宽只有 466 − 48 = 418 —— 右侧对齐之后整条往左溢出
     * 170，压到左栏之外的侧栏上，把「界面大小」这四个字盖掉（2.8.9 取证实拍）。
     * 现在拆成两行：上行「界面大小 + 当前档位读数」，下行 6 枚**只写数字**的段选，
     * 每枚按可用宽均分（63），% 由读数承担。左栏因此 8 行，64 × 8 = 512 仍在内容带里；
     * 右栏仍是 7 行（单击/双击本来就是标签行 + 控件行两行），各自成组、各自等高。
     */
    private val UIO_ROW_H = 92f

    /**
     * 3 号页（外观）左栏的行高：64。
     *
     * 这一栏比别的页多一行（「界面大小」的 6 枚段选放不进一行，拆成「标签+读数」与
     * 「6 枚数字段选」两行），8 × 72 = 576 会把最后一行压出内容带（110–632）。
     * 8 × 64 = 512 正好收在带里；右栏仍按 72 排 7 行（504），两栏容器同高。
     */
    private val UIO_ROW_H_UI = 108f
    private val UIO_TOP = 116f
    private val UIO_SEG_W = 220f
    /** 2.9.7：段宽由内容算 —— 量宽 + 两侧各 [UIO_SEG_PAD_X]，夹在 [UIO_SEG_MIN_W]..[UIO_SEG_W]。 */
    private val UIO_SEG_MIN_W = 96f
    private val UIO_SEG_PAD_X = 34f
    private val UIO_SEG_GAP = 8f
    private val UIO_SEG_H = 44f
    private val UIO_INSET = 28f

    private fun uiopsRow(
        left: Float,
        index: Int,
        rowH: Float = UIO_ROW_H,
        colW: Float = SET_COL
    ): RectF {
        val top = UIO_TOP + rowH * index
        return RectF(left, top, left + colW, top + rowH)
    }

    /** 分组容器：圆角 22 + `.group` 底 + `inset 0 0 0 1px` 边。 */
    private fun uiopsBox(left: Float, rows: Int) = uiopsBoxOf(
        RectF(left, UIO_TOP, left + SET_COL, UIO_TOP + UIO_ROW_H * rows)
    )

    /** 同 [uiopsBox]，但容器矩形由调用方给 —— 整宽单栏（画面）与带读数行的页要用。 */
    private fun uiopsBoxOf(rect: RectF) {
        VisionShape.drawMatte(
            canvas, rect, 22f,
            VrTheme.onLight(0x13FFFFFF, 0x1AFFFFFF),
            VrTheme.onLight(0x17FFFFFF, 0x140A0E16),
            0
        )
    }

    /** `.r + .r::before`：只在两行之间，左右各缩 24。cont 行不画。 */
    private fun uiopsHair(rect: RectF) {
        fill.color = VrTheme.onLight(0x1AFFFFFF, 0x140A0E16)
        canvas.drawRect(
            rect.left + UIO_INSET, rect.top,
            rect.right - UIO_INSET, rect.top + 1f, fill
        )
    }

    private fun uiopsKey(rect: RectF, text: String) {
        label(text, rect.left + UIO_INSET, baseY(rect.centerY(), VrType.BODY), VrType.BODY, C_TEXT)
    }

    /**
     * 段选：**宽由文字算**，组紧跟标签一枚接一枚往右排。
     *
     * 对齐：整组靠右到行内距（与开关/读数/色点同一条），除非右对齐会压回标签。
     * 2.9.7（用户原话：**「按钮不要强行凑长度做成又长又空的按钮」**）：
     * 段宽 = 量宽 + 两侧各 [UIO_SEG_PAD_X]，夹在 [UIO_SEG_MIN_W]..[segW]；组从 [startX]
     * （标签右缘 + 20）起排，右缘不越 [endX]（默认行右内距）。
     *
     * 之前是「按可用宽均分（上限 220）」，一口气犯了两条：
     * ① 两字标签的胶囊被撑到 220 —— 半宽行里两枚就吃掉 448，胶囊里空出大半，像没做完的占位块；
     * ② 均分再叠加「右对齐到右缘」：2.9.6 外观页「明暗」两枚 220 + 缝 8 = 448 顶到半宽行右缘，
     *    起点只剩 68，直接压到「主题」上（机侧图实拍重叠，用户原图）。
     * 内容宽天生避开这两条：胶囊贴着字、组永远在标签右边、离右缘还有富余。
     */
    private fun uiopsSegs(
        rect: RectF,
        items: List<String>,
        selected: Int,
        ids: List<String>,
        actions: List<VrAction>,
        segW: Float = UIO_SEG_W,
        startX: Float? = null,
        // 缝可调：默认 8。
        gap: Float = UIO_SEG_GAP,
        /**
         * 组**不许越过的右缘**（不是「铺到哪」）。给了它只是截断保护：
         * 以前它是「铺满到这条线」的指令，那是胶囊变胖的源头，2.9.7 起没有这层含义。
         */
        endX: Float? = null
    ) {
        if (items.isEmpty()) return
        val limit = endX ?: (rect.right - UIO_INSET)
        // 量宽按当前字号来（字号档一调，胶囊跟着变宽变窄，不会先截字）。
        sChip.textSize = VrType.BODY
        var ws = items.map {
            (sChip.measureText(it) + UIO_SEG_PAD_X * 2f).coerceIn(UIO_SEG_MIN_W, segW)
        }
        val inner = gap * (items.size - 1)
        // 2.9.8：**整组统一右对齐到 limit**。开关、读数、色点本来就靠右，段选不跟它们对齐
        // 就是用户看到的「有的左对齐有的右对齐」。宽度仍是内容宽 —— 右对齐不再变胖，
        // 2.9.6 的重叠是「先撑到 220 再右对齐」，两件事叠在一起才会顶到标签。
        var x = limit - ws.sum() - inner
        // 唯一例外：标签长、组又宽，右对齐会压回标签上 —— 这时贴标签排，宁可收窄。
        var room = limit - x - inner
        if (startX != null && x < startX) {
            x = startX
            room = limit - x - inner
        }
        // 溢出保护：整组按剩余宽等比收窄（最坏情况每枚 40，交给 ellipsize 截字）。
        if (room > 0f && ws.sum() > room) {
            val total = ws.sum()
            ws = ws.map { it * room / total }
        }
        val top = rect.centerY() - UIO_SEG_H / 2f
        val radius = UIO_SEG_H / 2f
        items.forEachIndexed { i, text ->
            val w = ws[i]
            val pill = RectF(x, top, x + w, top + UIO_SEG_H)
            val on = i == selected
            if (on) {
                fill.color = 0xFFF5F5F7.toInt()
                canvas.drawRoundRect(pill, radius, radius, fill)
            } else {
                fill.color = VrTheme.onLight(0x0DFFFFFF, 0x0F0A0E16)
                canvas.drawRoundRect(pill, radius, radius, fill)
                fill.style = Paint.Style.STROKE
                fill.strokeWidth = 1f
                fill.color = VrTheme.onLight(0x14FFFFFF, 0x1A0A0E16)
                canvas.drawRoundRect(
                    RectF(pill.left + .5f, pill.top + .5f, pill.right - .5f, pill.bottom - .5f),
                    radius - .5f, radius - .5f, fill
                )
                fill.style = Paint.Style.FILL
                fill.strokeWidth = 0f
            }
            sChip.color = if (on) 0xFF14161A.toInt() else VrTheme.onLight(0xE0FFFFFF, 0xCC0E0F14)
            sChip.typeface = Typeface.create(
                "sans-serif-medium", if (on) Typeface.BOLD else Typeface.NORMAL
            )
            // 2.9.3：段选文字**只走 BODY 28**，不再按宽度降档（那是「标签 28 / 选项 20」的病根）。
            sChip.textSize = VrType.BODY
            canvas.drawText(
                ellipsize(text, w - 20f, sChip), pill.centerX(),
                baseY(pill.centerY(), VrType.BODY), sChip
            )
            sChip.textSize = VrType.SMALL
            if (i < actions.size) {
                addHit(ids[i], text, pill, actions[i], lift = RectF(pill), liftRadius = radius)
            }
            x += w + gap
        }
    }

    /**
     * 「标签 + 段选」同一行：段组从标签右缘 20 起，**跟着标签往右排**。
     *
     * 2.9.7：段宽回到内容宽（见 [uiopsSegs]），[uiopsSegs] 的 endX 降级成「不许越过的右缘」。
     * 演进史值得记一笔：定宽 98/112 → 4 个字贴边要降字号（「标签 28 / 选项 20」）；
     * 2.9.3 改成「按可用宽均分」解决降档，却换来了「胶囊太胖」—— 用户判词是「又长又空」，
     * 而且均分 + 右对齐在外观页半宽行直接压出了重叠。内容宽同时收掉两头。
     */
    private fun uiopsSegsAfterKey(
        rect: RectF,
        keyText: String,
        items: List<String>,
        selected: Int,
        ids: List<String>,
        actions: List<VrAction>
    ) {
        // 行标签由这里一起画：「标签 + 段选」是**同一行的一种排法**，调用方只管给名字。
        uiopsKey(rect, keyText)
        small.textSize = VrType.BODY
        val keyW = small.measureText(keyText)
        uiopsSegs(
            rect, items, selected, ids, actions,
            segW = UIO_SEG_W,
            startX = rect.left + UIO_INSET + keyW + 20f,
            endX = rect.right - UIO_INSET
        )
    }

    /** 开关：稿 `.sw` 51×31，钮 27（半径 13.5），关在左、开在右，各留 2。 */
    private fun uiopsSwitch(rect: RectF, on: Boolean) {
        val w = 51f
        val h = 31f
        val left = rect.right - UIO_INSET - w
        val top = rect.centerY() - h / 2f
        fill.color = if (on) VrTheme.AccentFill else VrTheme.onLight(0x38FFFFFF, 0x140A0E16)
        canvas.drawRoundRect(RectF(left, top, left + w, top + h), h / 2f, h / 2f, fill)
        fill.color = if (on) VrTheme.OnAccent else 0xFFFFFFFF.toInt()
        canvas.drawCircle(
            if (on) left + w - 15.5f else left + 15.5f,
            rect.centerY(), 13.5f, fill
        )
    }

    /** 主题四色点：稿 `.dots` 44 可点 / 36 圆 / 缝 16 / 右移 4（`margin-right:-4px`）。 */
    private fun uiopsDots(
        rect: RectF,
        ids: List<String>,
        selected: Int,
        hits: List<String>,
        actions: List<VrAction>
    ) {
        if (ids.isEmpty()) return
        val cell = 44f
        val gap = 16f
        val total = cell * ids.size + gap * (ids.size - 1)
        var x = rect.right - UIO_INSET + 4f - total
        val cy = rect.centerY()
        ids.forEachIndexed { i, id ->
            val box = RectF(x, cy - cell / 2f, x + cell, cy + cell / 2f)
            val on = i == selected
            fill.color = uiopsSwatch(id)
            canvas.drawCircle(box.centerX(), cy, 18f, fill)
            // `inset 0 0 0 1px rgba(0,0,0,.22)`：给浅色块一圈边，白底主题才不会糊成一片。
            // alpha10 起加深到 .35 —— 选中环要画在色块**外面**，中间必须有这条暗缝，
            // 否则白色主题的「白环 + 白块」并成一个更大的白圆，等于没标选中（首拍实测）。
            fill.style = Paint.Style.STROKE
            fill.strokeWidth = 1f
            fill.color = 0x59000000
            canvas.drawCircle(box.centerX(), cy, 17.5f, fill)
            if (on) {
                fill.strokeWidth = 2f
                fill.color = 0xFFFFFFFF.toInt()
                canvas.drawCircle(box.centerX(), cy, 20.5f, fill)
            }
            fill.style = Paint.Style.FILL
            fill.strokeWidth = 0f
            if (i < actions.size) {
                addHit(hits[i], ThemeStore.labelOf(id), box, actions[i],
                    lift = RectF(box), liftRadius = 22f)
            }
            x += cell + gap
        }
    }

    private fun uiopsSwatch(id: String): Int = when (id) {
        ThemeStore.CYAN -> 0xFF67E8F9.toInt()
        ThemeStore.AMBER -> 0xFFFFD570.toInt()
        ThemeStore.INDIGO -> 0xFF8FA8FF.toInt()
        else -> 0xFFFFFFFF.toInt()
    }

    /**
     * 2.9.6：**一行两项**的半宽成对布局。
     *
     * 返回左、右两个矩形，中间一条竖缝（与行缝同色、上下各缩 16）。为什么不拆成两个容器：
     * 外观页的格子节奏是「一张整宽卡、行间一条发丝线」，拆容器会在页中间开出两个圆角、
     * 把 5 行切成 3+2 两块，看上去像两页拼在一起。
     */
    private fun uiopsPair(left: Float, index: Int, rowH: Float = UIO_ROW_H_UI): Pair<RectF, RectF> {
        val top = UIO_TOP + rowH * index
        val a = RectF(left, top, left + SET_COL, top + rowH)
        val b = RectF(
            left + SET_COL + SET_COL_GAP, top,
            left + SET_COL * 2 + SET_COL_GAP, top + rowH
        )
        fill.color = VrTheme.onLight(0x1AFFFFFF, 0x140A0E16)
        val sx = (a.right + b.left) / 2f
        canvas.drawRect(sx - 0.5f, top + 16f, sx + 0.5f, top + rowH - 16f, fill)
        return a to b
    }

    /**
     * 3 号页 · 外观：**量放两边、语义项各占一行**。
     *
     * 2.9.3 这一页是整宽单栏 5 行（界面大小 / 明暗 / 主题 / 步长 / 倒计时），2.9.6 用户要
     * 「字号调节」与「界面透明度调节」两项。纵向预算只有 540（108×5 占到 656，底下只剩 64），
     * 再加两行要 764 —— 直接越过 720。所以不是「加两行」，是**把同一行的宽度用起来**：
     *   ① 界面大小（整宽 · 6 档轨）
     *   ② 字号 ｜ 界面透明度（半宽成对 · 各 4 档轨）
     *   ③ 明暗 ｜ 主题（半宽成对 · 两枚段选 / 四个色点）
     *   ④ 快退 / 快进步长（整宽 · 3 枚段选）
     *   ⑤ 重定倒计时（整宽 · 3 枚段选）
     * 仍是 5 行 540。④⑤ 不并半宽：半宽只剩 ~52px，`15 秒` 这种 4 字标签会先被截字。
     *
     * 行名「明暗」不叫「外观」：页名已经是「外观」，页里再有一行同名，看着像重复渲染
     * （2.9.5 随页名收两字一并改）。
     */
    private fun settingsUiPage(state: VrUiState) {
        val s = state.settings
        val left = SET_SIDE + SET_PAD
        val full = SET_COL * 2 + SET_COL_GAP

        uiopsBoxOf(RectF(left, UIO_TOP, left + full, UIO_TOP + UIO_ROW_H_UI * 5))

        // ① 界面大小：6 档 115–180% 的分档轨道。准星压上去读数先预演落点档。
        val uiSteps = VrSettings.UI_SCALE_STEPS
        val uiIdx = uiSteps.indexOfFirst { it == s.uiScalePercent }.coerceAtLeast(0)
        uiopsRowBar(
            uiopsRow(left, 0, UIO_ROW_H_UI, full), "界面大小",
            { i -> VrSettings.uiScaleLabel(uiSteps[(i ?: uiIdx).coerceIn(0, uiSteps.lastIndex)]) },
            uiIdx / (uiSteps.size - 1f), "uiScale", uiSteps.size
        )

        // ② 字号 ｜ 界面透明度：两条 4 档分档轨，半宽并排。
        uiopsHair(uiopsRow(left, 1, UIO_ROW_H_UI, full))
        val (fontRow, opacityRow) = uiopsPair(left, 1)

        val fontSteps = VrSettings.UI_FONT_STEPS
        val fontIdx = fontSteps.indexOfFirst { it == s.uiFontPercent }.coerceAtLeast(0)
        uiopsRowBar(
            fontRow, "字号",
            { i -> VrSettings.uiFontLabel(fontSteps[(i ?: fontIdx).coerceIn(0, fontSteps.lastIndex)]) },
            fontIdx / (fontSteps.size - 1f), "uiFont", fontSteps.size
        )

        val opaSteps = VrSettings.UI_OPACITY_STEPS
        val opaIdx = opaSteps.indexOfFirst { it == s.uiOpacityPercent }.coerceAtLeast(0)
        uiopsRowBar(
            opacityRow, "界面透明度",
            { i -> VrSettings.uiOpacityLabel(opaSteps[(i ?: opaIdx).coerceIn(0, opaSteps.lastIndex)]) },
            opaIdx / (opaSteps.size - 1f), "uiOpacity", opaSteps.size
        )

        // ③ 明暗 ｜ 主题：一枚两档段选 + 四个色点，半宽各占一边。
        uiopsHair(uiopsRow(left, 2, UIO_ROW_H_UI, full))
        val (lookRow, themeRow) = uiopsPair(left, 2)
        val looks = ThemeStore.looks
        val lookIdx = looks.indexOf(state.look).coerceAtLeast(0)
        uiopsSegsAfterKey(
            lookRow, "明暗", looks.map { ThemeStore.labelOfLook(it) }, lookIdx,
            looks.indices.map { "uioLook$it" },
            looks.map { VrAction.SetLook(it) }
        )
        val tids = ThemeStore.ids
        val tIdx = tids.indexOf(state.themeId).coerceAtLeast(0)
        uiopsKey(themeRow, "主题")
        uiopsDots(themeRow, tids, tIdx, tids.map { "uioThm$it" }, tids.map { VrAction.SetTheme(it) })

        // ④ 快退 / 快进步长：3 档段选，一行放得下 28 号。
        val seekSteps = VrSettings.SEEK_STEP_CHOICES
        val seekIdx = seekSteps.indexOfFirst { it == s.seekStepSeconds }.coerceAtLeast(0)
        uiopsRow(left, 3, UIO_ROW_H_UI, full).let { r ->
            uiopsHair(r)
            uiopsSegsAfterKey(
                r, "快退 / 快进步长",
                seekSteps.map { VrSettings.seekStepLabel(it) }, seekIdx,
                seekSteps.indices.map { "uioSeek$it" },
                seekSteps.indices.map {
                    VrAction.SetAdjust("seekStep", fractionOf(it, seekSteps.size))
                }
            )
        }

        // ⑤ 重定倒计时：3 档段选（3 / 5 / 8 秒）。
        val alignSteps = VrSettings.ALIGN_STEPS_MS
        val alignIdx = alignSteps.indexOfFirst { it == s.alignCountdownMs }.coerceAtLeast(0)
        uiopsRow(left, 4, UIO_ROW_H_UI, full).let { r ->
            uiopsHair(r)
            uiopsSegsAfterKey(
                r, "复位倒计时", alignSteps.map { "${it / 1000} 秒" }, alignIdx,
                alignSteps.indices.map { "uioAlign$it" },
                alignSteps.indices.map {
                    VrAction.SetAdjust("alignCount", fractionOf(it, alignSteps.size))
                }
            )
        }
    }

    /**
     * 4 号页 · 手势：三条开关 + 两个触发键候选，整宽单栏。
     *
     * 2.9.3 从「外观」的右栏拆出来：单击 / 双击是**四枚候选**的段选，
     * 466 宽只装得下 98 一枚、只能把字号退到 CAP；整宽行里 4 枚各 198，
     * 28 号读得开。拆页之后 3 号页只剩值项、4 号页只剩手势，各自成组。
     */
    private fun settingsHandPage(state: VrUiState) {
        val s = state.settings
        val left = SET_SIDE + SET_PAD
        val full = SET_COL * 2 + SET_COL_GAP
        uiopsBoxOf(RectF(left, UIO_TOP, left + full, UIO_TOP + UIO_ROW_H_UI * 5))

        uiopsRow(left, 0, UIO_ROW_H_UI, full).let { r ->
            uiopsKey(r, "摇头翻页")
            uiopsSwitch(r, s.shakePage)
            addHit(
                "uioShake", "摇头翻页", r, VrAction.ToggleOption("shakePage"),
                lift = RectF(r), liftRadius = 22f
            )
        }
        uiopsRow(left, 1, UIO_ROW_H_UI, full).let { r ->
            uiopsHair(r)
            uiopsKey(r, "点头 · 播放/暂停")
            uiopsSwitch(r, s.nodPlay)
            addHit(
                "uioNod", "点头 · 播放/暂停", r, VrAction.ToggleOption("nodPlay"),
                lift = RectF(r), liftRadius = 22f
            )
        }
        uiopsRow(left, 2, UIO_ROW_H_UI, full).let { r ->
            uiopsHair(r)
            uiopsKey(r, "点头 · 确认建议格式")
            uiopsSwitch(r, s.nodConfirmFormat)
            addHit(
                "uioNodFmt", "点头 · 确认建议格式", r, VrAction.ToggleOption("nodConfirmFormat"),
                lift = RectF(r), liftRadius = 22f
            )
        }

        // 绑定候选 = 非破坏性的那四个（BACK / EXIT_VR 只能从长按规则走，不摆出来）
        val cands = TriggerBinding.values().filter { !it.destructive }
        val clickIdx = cands.indexOf(s.clickBinding).coerceAtLeast(0)
        uiopsRow(left, 3, UIO_ROW_H_UI, full).let { r ->
            uiopsHair(r)
            uiopsSegsAfterKey(
                r, "单击", cands.map { bindingShort(it) }, clickIdx,
                cands.indices.map { "uioClk$it" },
                cands.map { VrAction.SetBinding("click", it) }
            )
        }
        val dblIdx = cands.indexOf(s.doubleBinding).coerceAtLeast(0)
        uiopsRow(left, 4, UIO_ROW_H_UI, full).let { r ->
            uiopsHair(r)
            uiopsSegsAfterKey(
                r, "双击", cands.map { bindingShort(it) }, dblIdx,
                cands.indices.map { "uioDbl$it" },
                cands.map { VrAction.SetBinding("double", it) }
            )
        }
    }

    /**
     * 触发键候选在 VR 设置页里的短名。
     *
     * 2.9.9：RECENTER 从「重定」改成「视角复位」——弯号式的内部术语，用户看不出是什么动作。
     * 宽度由 [uiopsSegs] 按字数算（内容宽，夹 96..220），四个字读得开，不再有「98 宽」的死约束。
     */
    private fun bindingShort(b: TriggerBinding): String = when (b) {
        TriggerBinding.CONSOLE -> "控制台"
        TriggerBinding.PLAY_PAUSE -> "播放"
        TriggerBinding.RECENTER -> "视角复位"
        TriggerBinding.SETTINGS -> "设置"
        else -> b.label
    }

    /** 段选第 i 项 → 轨道比例（`SetAdjust` 对档位型按序号吸附，能精确落到第 i 档）。 */
    private fun fractionOf(index: Int, count: Int): Float =
        if (count <= 1) 0f else index.toFloat() / (count - 1).toFloat()

    /**
     * 2.5.2-alpha26：**唯一的面 + 边饰绘制入口**。
     *
     * 为什么必须收口：这块 UI 的边饰（顶部内亮线、内描边、外投影）一直是"谁用谁画"。
     * 于是每个调用点各自算宽度、各自决定要不要裁、各自决定偏移多少像素 ——
     * 胶囊的顶亮线就是被画成 `left+4 … width-4` 的直横条，没裁进 22 圆角，
     * 左右各甩出约 10px 悬空白线（用户连着两轮指的就是这个）。
     * 卡片、胶囊、面板、浮条各有一份实现，补一处漏三处，这就是"修不完"的来源。
     *
     * 现在只有这一个函数能画"贴着轮廓的线"：
     * - 填充：普通圆角矩形；
     * - [topHi]：稿里的 `inset 0 .5px 0` 顶部内亮线 —— **裁进轮廓后画**，端点天然收在圆角里；
     * - [rim]：稿里的 `inset 0 0 0 1px` 内描边 —— 用内缩半像素的轮廓描，不会外溢。
     * 调用点只允许给颜色，不允许再自己 `drawRect` / `drawRoundRect(0f)` 画线。
     * 门禁 `tools/check_ui_edges.py` 会拦任何绕过它的细线绘制。
     */
    private fun surface(
        rect: RectF,
        radius: Float,
        color: Int = 0,
        rim: Int = 0,
        rimWidth: Float = 1f,
        topHi: Int = 0,
        topHiH: Float = 1f
    ) {
        if (color != 0) {
            fill.color = color
            canvas.drawRoundRect(rect, radius, radius, fill)
        }
        if (rim == 0 && topHi == 0) return
        surfaceClip.reset()
        surfaceClip.addRoundRect(rect, radius, radius, Path.Direction.CW)
        canvas.save()
        canvas.clipPath(surfaceClip)
        if (topHi != 0) {
            fill.color = topHi
            // 裁进轮廓后直接铺一条实心带：端点被圆角切掉，不存在"悬空尾巴"。
            canvas.drawRect(rect.left, rect.top, rect.right, rect.top + topHiH, fill)
        }
        if (rim != 0) {
            val inset = rimWidth / 2f
            val inner = RectF(rect)
            inner.inset(inset, inset)
            stroke.reset()
            stroke.style = Paint.Style.STROKE
            stroke.strokeWidth = rimWidth
            stroke.color = rim
            canvas.drawRoundRect(inner, (radius - inset).coerceAtLeast(0f), (radius - inset).coerceAtLeast(0f), stroke)
        }
        canvas.restore()
    }

    /**
     * 2.5.2-alpha26：**唯一的舞台变换入口**。
     *
     * 稿的舞台 1920×1080、`.win` 1280×720 摆在 (320,180)，也就是面板占 2/3。
     * 之前只有片库页做了这一步，设置页各写一份缩放 —— 新页面自然漏，尺寸就跳一倍。
     * 现在任何页面想进画布坐标只能走这里，[innerScale] / [innerY] 是页面自己的设计单位。
     * 门禁禁止在别处出现 `translate(STAGE_X` 与 `scale(STAGE_K`。
     */
    private fun stageApply(innerScale: Float, innerY: Float = 0f, innerX: Float = 0f) {
        canvas.save()
        canvas.translate(STAGE_X, STAGE_Y)
        canvas.scale(STAGE_K, STAGE_K)
        canvas.scale(innerScale, innerScale)
        // 偏移放在**内层缩放之后**：调用方给的 innerX/innerY 是页面自己的设计单位（稿面像素），
        // 1 设计像素 = DS×STAGE_K 画布像素。放在缩放之前会按 STAGE_K 换算，980×640 的浮层
        // 就整体右移 41px（实测：设置/格式浮层左侧留白 542 vs 右侧 462）。
        if (innerX != 0f || innerY != 0f) canvas.translate(innerX, innerY)
        stageS = hitScale
        stageDx = hitDx
        stageDy = hitDy
        hitScale = innerScale * STAGE_K
        hitDx = STAGE_X + innerX * innerScale * STAGE_K
        hitDy = STAGE_Y + innerY * innerScale * STAGE_K
    }

    /** [stageApply] 的出口：还原画布矩阵与命中换算。必须成对调用。 */
    private fun stageRestore() {
        hitScale = stageS
        hitDx = stageDx
        hitDy = stageDy
        canvas.restore()
    }

    private fun panel(rect: RectF, radius: Float = VrTheme.R_PANEL, veilBase: Int? = null) {
        // 先把「这一帧的面板在画布上的真实形状」记下来：GL 端的 backdrop blur 只认这个矩形。
        // 必须走 canvas.matrix 反算 —— 片库那层外面套了 translate(COL_L, LIB_OY) 和
        // scale(0.64375)，直接把局部 rect 传出去会偏 100px、小 36%。
        val m = android.graphics.Matrix()
        canvas.getMatrix(m)
        val v = FloatArray(9)
        m.getValues(v)
        // MSCALE_X = v[0]、MSKEW_Y = v[3]；片库那层是纯各向同性缩放，两者长度就是这个 scale。
        val scale = kotlin.math.hypot(v[0], v[3])
        maskTmp.set(rect)
        m.mapRect(maskTmp)
        // mapRect 出来的是**位图**坐标（render() 开头 canvas.scale(TEX_SCALE=2) 也在矩阵里），
        // 而 GL 端 uCanvas 用的是 1024×512 画布坐标 —— 少除这一次 2，遮罩会大一倍，
        // 把 quad 四周留白一起糊成「模糊方框」。radius 同理：canvas scale × 2 换回画布 px。
        maskTmp.set(
            maskTmp.left / TEX_SCALE, maskTmp.top / TEX_SCALE,
            maskTmp.right / TEX_SCALE, maskTmp.bottom / TEX_SCALE
        )
        panelShape = PanelShape(
            maskTmp.left, maskTmp.top, maskTmp.right, maskTmp.bottom,
            radius * if (scale > 0f) scale / TEX_SCALE else 1f
        )
        // V2.50：面板一度是不透明实底 0xEE/#19191A，怕亮场景里透出视频压对比度。
        // visionOS 皮肤（2026-12-05 重做）：玻璃必须透出**被模糊过的**背景 ——
        // 直接透原始画面会出现格子线穿堂（alpha13% 实测），有背板之后这个问题消失。
        // 面仍留 86%：暗场景里能看见背后画面在动，亮场景下白字对比 >10:1。
        //
        // 2.5.1：分场景。片库/设置没有视频垫底，透到的是纯黑，25% 透光的板等于
        // 「不存在」；这两页用 PANEL_VEIL_LIT（#36363C）让板自己立起来。
        val base = GlassTune.veil ?: veilBase ?: if (isLitScene()) VrTheme.PANEL_VEIL_LIT else VrTheme.PANEL_VEIL
        // 2.5.2-alpha23：**满幅面板不画外投影**（用户反复指的「圆角外的黑直角」就是它）。
        //
        // 片库/设置这两页的面板是 1280×720，直接铺满整张 UI 位图（实测 GL 端遮罩矩形
        // 是 0,0,1024,576 = 整个画布）。drawGlass 的投影用的是 `clipOutPath(圆角路径)`
        // —— 只挖掉圆角本身，四个角的**方角三角区**没挖，投影就落在那儿；而位图边缘
        // 又把模糊尾巴硬切一刀，于是那四块变成带硬边的暗方块，形状正好是
        // 「包围盒方角减去圆角」。放大图里能直接看到：圆角弧线外侧一条 45° 的暗带，
        // 两端垂直/水平切口。
        // 稿 `.win` 的 box-shadow 语义是「阴影只落在 border-box 之外」，面板既然铺满
        // 画布，外面一格像素都没有，这条阴影本来就无处可落 —— 直接不画。
        // 浮条、卡片这类有余量的元素照旧（rect 不满幅，shadow 正常传下去）。
        val fullBleed = maskTmp.left <= 1f && maskTmp.top <= 1f &&
            maskTmp.right >= W - 1f && maskTmp.bottom >= H - 1f
        VisionShape.drawGlass(
            canvas, rect, radius,
            GlassTune.veil ?: base,
            VrTheme.GLASS_TOP, VrTheme.GLASS_BOTTOM,
            VrTheme.RIM_TOP, VrTheme.RIM_BOTTOM,
            if (fullBleed) 0 else VrTheme.PANEL_SHADOW,
            backdrop = backdrop
        )
    }

    /** 没有视频垫底的场景：板要自己发亮。播放页除外。 */
    private fun isLitScene(): Boolean = currentState?.screen != VrScreen.PLAYER

    /**
     * 浮层底：热调仍可覆盖不透明度；亮场景把基色按比例抬一档。
     *
     * 不抬的后果：面板升到 #36363C、提示胶囊仍是 #161A20，卡片看起来像在板上
     * 抠了个洞。抬的是 RGB 而不是换色相 —— 冷调（PILL）与暖调（CARD）各自保住。
     */
    private fun sceneVeil(base: Int): Int {
        // 亮色下浮层底已经是近白，再「抬一档」会全部撞到 255、丢掉冷暖差异。
        if (VrTheme.mode == VrTheme.MODE_LIGHT) return VrTheme.floatVeil(base)
        if (!isLitScene()) return VrTheme.floatVeil(base)
        fun lift(c: Int) = (c + 0x22).coerceAtMost(0xFF)
        val r = lift((base shr 16) and 0xFF)
        val g = lift((base shr 8) and 0xFF)
        val b = lift(base and 0xFF)
        return VrTheme.floatVeil((base and 0xFF000000.toInt()) or (r shl 16) or (g shl 8) or b)
    }

    /**
     * 19:3x：播放态提示（缓冲 / 片尾）的胶囊底。
     *
     * 稿 `visionos-playstate-sample.html` 给的是 `rgba(26,29,36,.62)`，比控制台那条
     * [VrTheme.PILL_VEIL]（α .93）淡一大截。**单独开一个基色，不动 PILL_VEIL**：
     * 那块玻璃上还挂着音量 / 亮度浮条，浮条是一行要读数字的控件，压到 .62
     * 在亮画面上数字就糊了。而播放态这两枚只在「画面停着」时出现，底下本来没有
     * 可看的内容，淡一档才像「一层薄提示」而不是「一块盖上去的板」。
     *
     * 缓冲与片尾必须同底：两者是同一条锚线上的互斥状态（缓冲完就进片尾），
     * 底不一样的话两枚一切换就闪一下深浅。
     */
    private fun playStateVeil(): Int =
        sceneVeil(VrTheme.onLight(0x9E161A20, 0x9EF7F9FC))

    /**
     * 2.8.9：按标签量宽给按钮定宽。
     *
     * VR 正文抬到 BODY 32 之后，原来写死 144 宽的空态按钮只放得下 3 个字，`button()`
     * 内部的 `ellipsize` 把「重新扫描」画成「重新扫…」（289 号机侧 dump 实拍）。
     * 空态是整页唯一的出口，绝不能被截字；这里按实测文字宽 + 两侧留白给宽，并保底 144。
     */
    private fun btnWidth(label: String, ink: Float = VrType.BODY, pad: Float = 52f, minW: Float = 144f): Float {
        medium.textSize = ink
        val w = maxOf(minW, medium.measureText(label) + pad)
        medium.textSize = VrType.BODY
        return w
    }

    private fun button(
        id: String,
        label: String,
        rect: RectF,
        action: VrAction,
        highlighted: Boolean = false,
        sub: String? = null,
        hitRect: RectF? = null,
        /**
         * 字面高度。默认 [VrTheme.ITEM]（全局按钮档，26）。
         * 独占说明卡按稿 `.btn{font-size:18}` 走 [VrType.BODY]：那张卡的按钮是 230 宽，
         * 26px 的「按 2D 观看」几乎顶满整枚钮，和稿的留白感差一整档。
         */
        ink: Float = VrTheme.ITEM,
        /**
         * 主体钮是否带那圈同色微光（`AccentCache` 投影）。默认带 —— 控制台 / 浮层
         * 里的小按钮靠它在深底上「浮起来」。稿 `.btn.primary` 是**干净实心胶囊、没有光晕**，
         * 独占说明卡的按钮又大又是白底，那圈雾在 730 宽的卡上非常显眼，所以那张卡关掉。
         */
        glow: Boolean = true
    ) {
        // 主按钮是胶囊：半径取半高（上限 28），不再沿用固定 18 —— 52 高的钮固定半径 18
        // 只能得到「圆角矩形」，两端还留着一小截直线，与稿 `.act / .btn{border-radius:26}`
        // 的全圆端对不上（26 正好是 52 的一半）。次级元件（分页、分段、工具胶囊）继续走
        // R_BUTTON 的圆角矩形，胶囊与圆角方本身也是主次操作的一层区分。
        val btnR = kotlin.math.min(rect.height() / 2f, 28f)
        addHit(id, label, hitRect ?: rect, action, lift = rect, liftRadius = btnR)
        // visionOS 皮肤（2026-12-05 重做）：未高亮是「上亮下暗」的玻璃小方，
        // 高亮时才披强调色，并在四周散一圈同色微光——靠光而不是靠描边表示焦点。
        if (highlighted) {
            // 2.5.1：高亮 = visionOS primary button（白底 + 深字），不再是「披一层强调色」。
            // 强调色改成白以后，C_ACCENT 填充 + 白字是 1:1，肉眼等于没字 —— 这是换色
            // 带出来的回归，必须在同一刀里修掉：底用 AccentFill（F5F5F7，成片纯白在
            // VR 里会过曝）、字用 OnAccent（#1A1A1F，17.3:1）。
            VisionShape.drawGlass(
                canvas, rect, btnR,
                VrTheme.AccentFill, 0x2EFFFFFF, 0x30000000,
                0x73FFFFFF, 0x40000000, if (glow) VrTheme.AccentCache else 0, 0f
            )
        } else {
            VisionShape.drawGlass(
                canvas, rect, btnR,
                VrTheme.BTN_BOTTOM, 0x12FFFFFF, 0x24000000,
                VrTheme.BTN_RIM_TOP, VrTheme.BTN_RIM_BOTTOM, 0
            )
        }
        // V2.5：格式确认屏改三列后按钮只有 248px 宽，长标签按可用宽度等比缩字，
        // 绘制完立刻复位，避免共用 Paint 影响后续按钮与标题。
        // 15:0x：25px → 28px（约 1.9°）。下限也从 17px 提到 20px ——
        // 旧下限在 1.8m 面板上只有 0.8°，缩到下限等于放弃可读性。
        text.textSize = ink
        // 高亮底是白板，字必须翻成深色（#1A1A1F，17.3:1）；白底白字是 1:1 的死角。
        text.color = if (highlighted) VrTheme.OnAccent else C_TEXT
        val labelLimit = rect.width() - UiGrid.PAD
        val labelWidth = text.measureText(label)
        if (labelWidth > labelLimit) {
            text.textSize = (ink * labelLimit / labelWidth).coerceAtLeast(VrTheme.META)
        }
        // V2.7.4：缩到下限还放不下就截断，宁可少显示几个字也不能越过卡片边界。
        //
        // 19:3x：光学偏置从写死的 10f 改成**随字号走**（`ink / 26 * 10`）。
        // 10f 是按全局 26px 按钮字反推出来的（26 × 0.385 ≈ 10），字号降到 16
        // 还留 10 就整行沉到按钮下沿；改写成比例后 ink=26 的调用点读数一字不变
        // （26/26×10 = 10.0），20px 的独占卡与 16px 的片尾钮自动落到视觉中心。
        //
        // 19:3x：对齐方式**在这里自己定**，不再靠调用方留在 CENTER。
        // 原先 `canvas.drawText(label, rect.centerX(), ...)` 用的是 paint 当前的对齐，
        // 只要前一步设过 LEFT 又没复位，字就从 centerX 往右画、当场溢出按钮右沿
        // （片尾「重看」实拍就是这么贴到右边去的）。画完恢复原值，不影响后续绘制。
        val prevAlign = text.textAlign
        text.textAlign = Paint.Align.CENTER
        canvas.drawText(
            ellipsize(label, rect.width() - 24f, text),
            rect.centerX(), rect.centerY() + if (sub == null) ink / 26f * 10f else -5f, text
        )
        text.textAlign = prevAlign
        text.textSize = ink
        if (sub != null) {
            small.textSize = VrTheme.BODY
            small.color = if (highlighted) SUB_ON_ACCENT else C_MUTED
            val subLimit = rect.width() - UiGrid.PAD
            val subWidth = small.measureText(sub)
            if (subWidth > subLimit) {
                small.textSize = (VrTheme.BODY * subLimit / subWidth).coerceAtLeast(VrTheme.TINY)
            }
            canvas.drawText(sub, rect.centerX(), rect.centerY() + 31f, small)
            small.textSize = VrTheme.BODY
            small.color = C_MUTED
        }
    }

    /**
     * 片库的一格：232×165px，在片库那块 2.4×1.2 米的平面上约 14.0°×10.8°。
     *
     * V2.13：原来只有 106px 高，标题被压在 30px 的底条里、字号 17px——
     * 真机反馈「看不清、完全无法识别是哪一个文件」。现在格子中央放的是
     * **拍摄日期 + 时刻**：用户自己的片子就是 `VID_20260712_143022.mp4`，
     * 名字本身没有含义，时刻才是他记得住的东西。有海报就直接铺满，日期退到角标。
     */
    /**
     * V2.43：名字写在海报**外面**。原来 232×145 的格子里塞 44px 时刻 +
     * 22px 日期 + 19px 分辨率，还压在渐变条上，戴镜后根本认不出是哪一部。
     *
     * 命中区始终用**名义 rect**，不随悬停放大：否则准星一压上去目标就挪位，
     * 凝视进度会在临界处反复归零。放大只改绘制。
     */
    /**
     * 2.5.2-alpha15：海报墙一格 —— 148×222（2:3），**封面铺满整张卡**。
     *
     * 和 [cellPoster] 的根本区别：那张卡是「16:9 缩略图 + 56 文字区」的横版构图，
     * 一张竖版海报塞进 112 高的图区只能裁掉上下大半；这里整张卡就是海报，
     * 片名压一条底部渐变压在黑边上（海报墙上信息的常规读法）。
     *
     * 封面来源不分贵贱，一律走 [drawPosterInto]：用户刮削出的 `xxx-poster.jpg`、
     * 同目录 `poster.jpg|folder.jpg|cover.jpg`、生成封面、抽帧兜底，`PosterRepository`
     * 早就把这一条链算完写进 `item.posterPath` 了，这里只消费结果、不重新找文件。
     * 没有封面时才退到 [drawIdentity]（拍摄时间 / 播放三角），绝不空卡。
     */
    private fun wallCard(
        id: String,
        item: MediaItemEntity,
        rect: RectF,
        action: VrAction,
        badge: String?,
        unsupported: Boolean = false,
        current: Boolean,
        hover: Boolean,
        progress: Float? = null
    ) {
        // 2026-12-09：放大交给卡自己（稿 `--s`：1 → 1.024），跟着蓄力进度连续走，
        // 命中区仍用名义 rect（否则准星一压目标就挪位）。
        val lift = gazePower(id)
        val k = 1f + 0.024f * lift
        val box = RectF(
            rect.centerX() - rect.width() * k / 2f, rect.centerY() - rect.height() * k / 2f,
            rect.centerX() + rect.width() * k / 2f, rect.centerY() + rect.height() * k / 2f
        )
        // 2026-12-10：圆角收到五阶（100/30/26/18/12）里的 18。原来 16 不在阶上，
        // 和同一屏的 4 列卡、面板都对不齐。
        val radius = 18f
        addHit(
            id, prettyName(item.title), RectF(rect), action,
            lift = RectF(box), liftRadius = radius
        )

        // 卡底：先铺一层近黑，兜住「封面比卡窄」时的边（cover 裁切理论上不留边，
        // 但生成封面是 16:9 的，竖着摆一定上下补黑）。
        fill.color = VrTheme.CARD_FACE
        canvas.drawRoundRect(box, radius, radius, fill)
        fill.color = 0xFF12141A.toInt()
        canvas.drawRoundRect(box, radius, radius, fill)
        // 2026-12-10：**封面必须整张看得见**。这一档的卡是 176×264（2:3），
        // 而封面几乎都是 320×180（16:9）：原来走 `drawPosterInto` 的 cover 裁满，
        // 一张 16:9 的封面塞进 2:3 只剩中间 37% 宽的一条 —— 生成的封面（纯渐变 + 居中
        // 片名）裁完就是一块没有字的色块，看起来就是「根本没读封面」。
        // 现在底铺一层压暗的 cover 裁满（补满上下），面上再 contain 整张封面。
        val poster = item.posterPath.takeIf { it.isNotBlank() }?.let { posterLoader(it) }
        if (poster == null || poster.width <= 0 || poster.height <= 0) {
            drawIdentity(item, box, radius)
        } else {
            drawCoverBackdrop(poster, box, radius)
            drawCoverFit(poster, box, radius)
        }

        // 底部渐变压字（片名 −32 / 副行 −12）：与海报墙上的集合卡共用 [wallCaption]，
        // 一张卡一个数、两张卡两套数 —— 那正是「各做各的」。
        wallCaption(
            box, prettyName(item.title),
            if (item.durationMs > 0L) formatTime(item.durationMs) else null,
            radius
        )

        // 续播角标：走唯一的角标入口，与其他卡面同一角（右上 8/8）、同一盒（19 / 圆角 5）。
        if (badge != null) {
            cornerTag(box, badge, fillColor = VrTheme.onLight(0xFF3574D9, 0xFF2F6FD0))
        }
        if (progress != null) {
            fill.color = 0x38FFFFFF
            canvas.drawRect(RectF(box.left, box.bottom - 3f, box.right, box.bottom), fill)
            fill.color = C_ACCENT
            canvas.drawRect(
                RectF(box.left, box.bottom - 3f, box.left + box.width() * progress.coerceIn(0f, 1f), box.bottom), fill
            )
        }

        if (current) {
            // 与 4 列海报格同一套「当前片」标记（稿 `.cell[data-on]` 外描边 + 辉光），
            // 半径跟着 16 圆角走：16 + 1。
            stroke.color = 0x2E3C84F6
            stroke.strokeWidth = 6f
            canvas.drawRoundRect(
                RectF(box.left - 3f, box.top - 3f, box.right + 3f, box.bottom + 3f), 21f, 21f, stroke
            )
            stroke.color = C_ACCENT
            stroke.strokeWidth = 2f
            canvas.drawRoundRect(
                RectF(box.left - 1f, box.top - 1f, box.right + 1f, box.bottom + 1f), 19f, 19f, stroke
            )
        }
        if (unsupported) {
            small.textSize = LIB_FS_BAD
            small.textAlign = Paint.Align.CENTER
            small.color = 0xD9FFFFFF.toInt()
            canvas.drawText("不支持", box.centerX(), box.top + 18f, small)
            small.textAlign = Paint.Align.LEFT
        }
        small.color = C_MUTED
    }

    /** 稿 `[data-view="list"] .cell`：466×82 圆角 14、padding 0 16、`.th` 100×56 圆角 9。 */
    private fun cellRow(
        id: String,
        item: MediaItemEntity,
        rect: RectF,
        action: VrAction,
        badge: String?,
        unsupported: Boolean = false,
        current: Boolean,
        hover: Boolean,
        progress: Float? = null
    ) {
        addHit(
            id, prettyName(item.title), RectF(rect), action,
            lift = RectF(rect), liftRadius = 12f
        )
        fill.color = if (current) VrTheme.onLight(0x33FFFFFF, 0x1F0A0E16) else VrTheme.CARD_FACE
        canvas.drawRoundRect(rect, 12f, 12f, fill)

        val th = RectF(rect.left + 16f, rect.top + 13f, rect.left + 116f, rect.top + 69f)
        canvas.save()
        val clipRow = Path()
        // 3.0.2 按稿 `visionos-lib-photo.html` / `visionos-lib-placeholder.html` 的 `.rth`：
        // 缩略图圆角 9（行本身 12）。这里原来是 12 —— 和 `drawPosterInto(…, 9f)` 的 9
        // 差 3，于是有海报时外圈裁 12、海报自己收 9，贴角处露出一小片底色，
        // 看着像缩略图没对齐行。裁切路径与画进图里的圆角必须是同一个数。
        clipRow.addRoundRect(th, 9f, 9f, Path.Direction.CW)
        canvas.clipPath(clipRow)
        fill.color = 0xFF12141A.toInt()
        canvas.drawRect(th, fill)
        if (!drawPosterInto(item, th, 9f)) drawIdentity(item, th, 12f)
        if (progress != null) {
            fill.color = 0x38FFFFFF
            canvas.drawRect(RectF(th.left, th.bottom - 2.5f, th.right, th.bottom), fill)
            fill.color = C_ACCENT
            canvas.drawRect(
                RectF(th.left, th.bottom - 2.5f, th.left + th.width() * progress.coerceIn(0f, 1f), th.bottom), fill
            )
        }
        if (badge != null) {
            // 行内缩略图 100×56：同一枚角标同比缩一档（内缩 5 / 内边距 5 / LIB_FS_TAG_LIST），
            // 位置仍是右上，不再压到缩略图左下角。
            cornerTag(th, badge, fs = LIB_FS_TAG_LIST, fillColor = VrTheme.onLight(0xFF3574D9, 0xFF2F6FD0),
                pad = 5f, inset = 5f)
        }
        canvas.restore()

        val stamp = timestampOf(item.title)
        val name = stamp?.let { it.date + " " + it.time } ?: prettyName(item.title)
        strong.textSize = LIB_FS_ROW
        strong.textAlign = Paint.Align.LEFT
        strong.color = if (unsupported) VrTheme.onLight(0x61FFFFFF, 0x610A0E16) else C_TEXT
        canvas.drawText(ellipsize(name, rect.width() - 148f, strong), th.right + 16f, rect.centerY() + 1f, strong)
        strong.textAlign = Paint.Align.CENTER

        small.textSize = LIB_FS_META
        small.color = VrTheme.onLight(0x61FFFFFF, 0x610A0E16)
        small.textAlign = Paint.Align.LEFT
        canvas.drawText(
            ellipsize(if (stamp != null) stamp.date else "本机", rect.width() - 148f, small),
            th.right + 16f, rect.centerY() + 19f, small
        )
        small.textAlign = Paint.Align.CENTER
    }

    /** 把海报（或生成的封面）裁圆角填进 [box]。没有海报时返回 false，由调用方画身份块。 */
    private fun drawPosterInto(item: MediaItemEntity, box: RectF, radius: Float): Boolean {        val poster = item.posterPath.takeIf { it.isNotBlank() }?.let { posterLoader(it) }
        if (poster == null || poster.width <= 0 || poster.height <= 0) return false
        canvas.save()
        val clip = Path()
        clip.addRoundRect(box, radius, radius, Path.Direction.CW)
        canvas.clipPath(clip)
        val scale = max(box.width() / poster.width, box.height() / poster.height)
        val dw = poster.width * scale
        val dh = poster.height * scale
        val dst = RectF(
            box.centerX() - dw / 2f, box.centerY() - dh / 2f,
            box.centerX() + dw / 2f, box.centerY() + dh / 2f
        )
        canvas.drawBitmap(poster, Rect(0, 0, poster.width, poster.height), dst, bitmapPaint)
        canvas.restore()
        return true
    }

    /**
     * 竖版卡（176×264）的**封面底**：整张封面 cover 裁满、压到 55% 亮度。
     *
     * 2:3 的卡装 16:9 的封面，cover 裁满只能露出中间一条，上下留两条黑边；
     * 先把这张封面放大裁满、压暗当底，再由 [drawCoverFit] 把整张摆上去，
     * 观感是「这一部的封面」而不是「一块没有内容的色块」。
     */
    private fun drawCoverBackdrop(poster: Bitmap, box: RectF, radius: Float) {
        canvas.save()
        val clip = Path()
        clip.addRoundRect(box, radius, radius, Path.Direction.CW)
        canvas.clipPath(clip)
        val scale = max(box.width() / poster.width, box.height() / poster.height)
        val dw = poster.width * scale
        val dh = poster.height * scale
        bitmapPaint.alpha = 140
        canvas.drawBitmap(
            poster, Rect(0, 0, poster.width, poster.height),
            RectF(
                box.centerX() - dw / 2f, box.centerY() - dh / 2f,
                box.centerX() + dw / 2f, box.centerY() + dh / 2f
            ), bitmapPaint
        )
        bitmapPaint.alpha = 255
        canvas.restore()
    }

    /** 整张封面按 contain 摆进 [box]：留边由 [drawCoverBackdrop] 补，不再裁掉画面。 */
    private fun drawCoverFit(poster: Bitmap, box: RectF, radius: Float) {
        canvas.save()
        val clip = Path()
        clip.addRoundRect(box, radius, radius, Path.Direction.CW)
        canvas.clipPath(clip)
        val scale = Math.min(box.width() / poster.width, box.height() / poster.height)
        val dw = poster.width * scale
        val dh = poster.height * scale
        canvas.drawBitmap(
            poster, Rect(0, 0, poster.width, poster.height),
            RectF(
                box.centerX() - dw / 2f, box.centerY() - dh / 2f,
                box.centerX() + dw / 2f, box.centerY() + dh / 2f
            ), bitmapPaint
        )
        canvas.restore()
    }

    /** 稿 `.cell`：225×168 圆角 18，`.th` 112 图区 + `.tx` 56 文字区（padding 2 13）。 */
    private fun cellPoster(
        id: String,
        item: MediaItemEntity,
        rect: RectF,
        action: VrAction,
        badge: String?,
        unsupported: Boolean = false,
        current: Boolean,
        hover: Boolean,
        progress: Float? = null
    ) {
        val lift = gazePower(id)
        val k = 1f + 0.024f * lift
        val box = RectF(
            rect.centerX() - rect.width() * k / 2f, rect.centerY() - rect.height() * k / 2f,
            rect.centerX() + rect.width() * k / 2f, rect.centerY() + rect.height() * k / 2f
        )
        val thB = box.top + 112f
        addHit(
            id, prettyName(item.title), RectF(rect), action,
            lift = RectF(box), liftRadius = 18f
        )

        fill.color = VrTheme.CARD_FACE
        canvas.drawRoundRect(box, 18f, 18f, fill)
        canvas.save()
        val clipCard = Path()
        clipCard.addRoundRect(box, 18f, 18f, Path.Direction.CW)
        canvas.clipPath(clipCard)
        fill.color = 0xFF12141A.toInt()
        canvas.drawRect(box.left, box.top, box.right, thB, fill)
        val th = RectF(box.left, box.top, box.right, thB)
        // 传 18 而不是 0：这一档的图区顶边就是卡顶边，占位图不自己裁圆角的话，
        // 上面两个角会从卡片的 18 圆角外头伸出直角（外层虽有 clipPath，但 [drawIdentity]
        // 也要能独立被试绘，两边口径必须一致）。
        if (!drawPosterInto(item, th, 0f)) drawIdentity(item, th, 18f)
        scrimPaint.shader = LinearGradient(
            0f, box.top, 0f, thB, 0x0A000000.toInt(), 0x4D000000.toInt(), Shader.TileMode.CLAMP
        )
        canvas.drawRect(th, scrimPaint)
        scrimPaint.shader = null

        if (progress != null) {
            fill.color = 0x38FFFFFF
            canvas.drawRect(RectF(box.left, thB - 3f, box.right, thB), fill)
            fill.color = C_ACCENT
            canvas.drawRect(
                RectF(box.left, thB - 3f, box.left + box.width() * progress.coerceIn(0f, 1f), thB), fill
            )
        }

        // 角标：续看 / 时长互斥，位置都走 [cornerTag] 的右上 8/8。
        // 原来续看在左下（蓝底）、时长在右下（黑底），同一张卡上两套角，切个视图就换位置。
        if (badge != null) {
            cornerTag(box, badge, fillColor = VrTheme.onLight(0xFF3574D9, 0xFF2F6FD0))
        }

        val length = item.durationMs.takeIf { it > 0L }?.let { formatTime(it) }
        if (length != null && badge == null) {
            cornerTag(box, length, fillColor = 0x85000000.toInt())
        }
        canvas.restore()

        val stamp = timestampOf(item.title)
        val name = stamp?.let { it.date + " " + it.time } ?: prettyName(item.title)
        // 稿 `.cell .tx{padding:2 13}` + 居中：`.tt` 行盒 13,116.12,199×26（20/400，lh 26）；
        // `.ts` 行盒 13,142.12,199×21.75（15/400，t3）。稿上这两行都是常规字重。
        small.textSize = LIB_FS_ROW
        small.textAlign = Paint.Align.LEFT
        small.color = if (unsupported) VrTheme.onLight(0x61FFFFFF, 0x610A0E16) else C_TEXT
        canvas.drawText(
            ellipsize(name, box.width() - 26f, small),
            box.left + 13f, baselineIn(box.top + 116.12f, 26f, small), small
        )

        small.textSize = LIB_FS_META
        small.color = VrTheme.onLight(0x61FFFFFF, 0x610A0E16)
        val meta = if (stamp != null) stamp.date else "本机"
        canvas.drawText(
            ellipsize(meta, box.width() - 26f, small),
            box.left + 13f, baselineIn(box.top + 142.12f, 21.75f, small), small
        )
        small.textAlign = Paint.Align.CENTER

        if (unsupported) {
            small.textSize = LIB_FS_BAD
            small.textAlign = Paint.Align.LEFT
            val w = small.measureText("不支持") + 12f
            fill.color = 0xEBF87171.toInt()
            canvas.drawRoundRect(RectF(box.right - 8f - w, box.top + 8f, box.right - 8f, box.top + 28f), 5f, 5f, fill)
            small.color = 0xFF1A0B0B.toInt()
            canvas.drawText("不支持", box.right - 8f - w + 6f, box.top + 23f, small)
            small.textAlign = Paint.Align.CENTER
        }

        if (current) {
            // 稿 `.cell[data-on]{box-shadow:0 0 0 2px var(--accent),0 0 22px -4px var(--accent)}`：
            // 环画在盒子**外面**（不是内描边），所以按盒外扩 1px 描 2px，再补一圈辉光。
            stroke.color = 0x2E3C84F6
            stroke.strokeWidth = 6f
            canvas.drawRoundRect(
                RectF(box.left - 3f, box.top - 3f, box.right + 3f, box.bottom + 3f), 21f, 21f, stroke
            )
            stroke.color = C_ACCENT
            stroke.strokeWidth = 2f
            canvas.drawRoundRect(
                RectF(box.left - 1f, box.top - 1f, box.right + 1f, box.bottom + 1f), 19f, 19f, stroke
            )
        }
    }

    /** 片库的一格。alpha24 起「宽格子」（≥300px）转交给 [cellRow]，窄格子仍是海报格。 */
    private fun cell(
        id: String,
        item: MediaItemEntity,
        rect: RectF,
        action: VrAction,
        badge: String?,
        /** 20:2x：后台探测 + `DecoderCaps.isUnsupported` 判定「确定解不了」。 */
        unsupported: Boolean = false,
        current: Boolean,
        hover: Boolean,
        progress: Float? = null
    ) {
        // 2.5.1-alpha24：片库现在是两列列表行（376×82），宽格子走行式排布；
        // 窄格子（海报格）保持原样，换片库/集合那层的卡不受影响。
        if (rect.width() >= 300f) {
            cellRow(id, item, rect, action, badge, unsupported, current, hover, progress)
            return
        }
        val k = if (hover) 1.05f else 1f
        val w = rect.width() * k
        val h = rect.height() * k
        val box = RectF(
            rect.centerX() - w / 2f, rect.centerY() - h / 2f,
            rect.centerX() + w / 2f, rect.centerY() + h / 2f
        )
        addHit(id, prettyName(item.title), RectF(rect), action, lift = RectF(box), liftRadius = VrTheme.R_CARD)
        fill.color = C_POSTER
        canvas.drawRoundRect(box, VrTheme.R_CARD, VrTheme.R_CARD, fill)

        val poster = item.posterPath.takeIf { it.isNotBlank() }?.let { posterLoader(it) }
        if (poster != null && poster.width > 0 && poster.height > 0) {
            canvas.save()
            val clip = Path()
            clip.addRoundRect(box, VrTheme.R_CARD, VrTheme.R_CARD, Path.Direction.CW)
            canvas.clipPath(clip)
            val scale = max(box.width() / poster.width, box.height() / poster.height)
            val dw = poster.width * scale
            val dh = poster.height * scale
            val dst = RectF(
                box.centerX() - dw / 2f, box.centerY() - dh / 2f,
                box.centerX() + dw / 2f, box.centerY() + dh / 2f
            )
            canvas.drawBitmap(poster, Rect(0, 0, poster.width, poster.height), dst, bitmapPaint)
            canvas.restore()
            if (!PosterRepository.isGeneratedCover(item.posterPath)) {
                drawPosterCaption(item, box)
            }
        } else {
            drawIdentity(item, box, 18f)
        }

        // 续播进度：一条贴着海报底边的细线，只在有断点时出现。
        if (progress != null) {
            fill.color = 0x99000000.toInt()
            canvas.drawRoundRect(
                RectF(box.left + 8f, box.bottom - 8f, box.right - 8f, box.bottom - 5f),
                2f, 2f, fill
            )
            fill.color = C_ACCENT
            canvas.drawRoundRect(
                RectF(
                    box.left + 8f, box.bottom - 8f,
                    box.left + 8f + (box.width() - 16f) * progress.coerceIn(0f, 1f),
                    box.bottom - 5f
                ), 2f, 2f, fill
            )
        }

        if (badge != null) {
            // 同一枚续看角标在这张 157 宽的卡上原来是一枚 radius 10 / 高 20 的胶囊，
            // 别的卡是 radius 5 / 高 19 —— 形状也各写一套。现在统一走 [cornerTag]。
            cornerTag(box, badge, fs = VrType.SMALL, fillColor = 0xE62A2A2F.toInt(), textColor = C_ACCENT)
        }

        // 20:2x：「本机解不了」角标。**左上角**，与右上角「续 mm:ss」分列两端。
        // 卡片只有 157px 宽：右上胶囊约 60px（从 left+89 起），左上 3 字约 56px
        // （到 left+64 止），中间留 25px，两者不会叠。文案压成 3 个字是宽度约束 —— 所以用「不支持」而不是「无法解码」。
        // 只在「平台明确说不支持」时出现；编码未知 / 探测失败一律不标。
        if (unsupported) {
            val tag = "不支持"
            small.textSize = VrType.SMALL
            val tw = small.measureText(tag) + 14f
            fill.color = 0xE62A2A2F.toInt()
            canvas.drawRoundRect(
                RectF(box.left + 8f, box.top + 4f, box.left + 8f + tw, box.top + 24f),
                10f, 10f, fill
            )
            label(tag, box.left + 15f, box.top + 19f, VrTheme.TINY, C_DANGER, Paint.Align.LEFT)
        }

        stroke.color = if (hover || current) C_ACCENT else C_BORDER
        stroke.strokeWidth = if (hover || current) 3f else 1.5f
        canvas.drawRoundRect(box, 12f, 12f, stroke)

        // 名字在卡外：不压画面、不抢对比度，字号按 1024×512 / 2 米 ≈ 16.5px/度
        // 取 15px（0.9°）下限，悬停提到 17px 并变白加粗。
        val stamp = timestampOf(item.title)
        val name = stamp?.let { "${it.date} ${it.time}" } ?: prettyName(item.title)
        small.textSize = if (hover) 17f else 15f
        val shown = ellipsize(name, rect.width() + 20f, small)
        if (hover) {
            strongLabel(shown, rect.centerX(), rect.bottom + 22f, 17f, C_TEXT, Paint.Align.CENTER)
        } else {
            label(
                shown, rect.centerX(), rect.bottom + 22f,VrType.SMALL,
                if (current) C_TEXT else C_MUTED, Paint.Align.CENTER
            )
        }
    }

    /**
     * 真海报上的一条细身份条：左边时刻、右边时长。
     * V2.43：卡片缩到 100px 高，渐变只占 30%，字号按高度算——
     * 原来固定 42px 渐变 + 17px 字在缩小的卡上会盖掉半个画面。
     */
    private fun drawPosterCaption(item: MediaItemEntity, rect: RectF) {
        val stamp = timestampOf(item.title)
        val when_ = stamp?.time ?: prettyName(item.title)
        val length = item.durationMs.takeIf { it > 0L }?.let { formatTime(it) }
        val bandH = (rect.height() * 0.30f).coerceAtMost(32f)
        val bandTop = rect.bottom - bandH

        scrimPaint.shader = LinearGradient(
            0f, bandTop, 0f, rect.bottom,
            0x00000000, 0xC4000000.toInt(), Shader.TileMode.CLAMP
        )
        canvas.save()
        val clip = Path()
        clip.addRoundRect(rect, VrTheme.R_CARD, VrTheme.R_CARD, Path.Direction.CW)
        canvas.clipPath(clip)
        canvas.drawRect(RectF(rect.left, bandTop, rect.right, rect.bottom), scrimPaint)
        canvas.restore()
        scrimPaint.shader = null

        small.textSize = VrType.SMALL
        small.color = C_TEXT
        small.textAlign = Paint.Align.LEFT
        canvas.drawText(
            ellipsize(when_, rect.width() - 70f, small),
            rect.left + 10f, rect.bottom - 9f, small
        )
        if (length != null) {
            small.color = C_ACCENT
            small.textAlign = Paint.Align.RIGHT
            canvas.drawText(length, rect.right - 10f, rect.bottom - 9f, small)
        }
        small.textAlign = Paint.Align.CENTER
        small.color = C_MUTED
    }

    /** 没有海报时，格子里放「什么时候拍的」；名字已经在卡外，卡内不重复写。 */
    private fun drawIdentity(item: MediaItemEntity, rect: RectF, radius: Float = 0f) {
        val ph = placeholderPoster
        if (ph != null && ph.width > 0 && ph.height > 0) {
            // cover 裁满。占位图是 2:3 竖版，而三档的图区都是横向的（卡片格 225×112、
            // 行内缩略 100×56、海报墙 176×264），cover 之后横向卡只能看见竖向
            // 0.332–0.668 这一段 —— 恰好是柔光所在的中段，正是定稿样张里那段的取法。
            canvas.save()
            if (radius > 0f) {
                val clip = Path()
                clip.addRoundRect(rect, radius, radius, Path.Direction.CW)
                canvas.clipPath(clip)
            }
            val scale = max(rect.width() / ph.width, rect.height() / ph.height)
            val dw = ph.width * scale
            val dh = ph.height * scale
            canvas.drawBitmap(
                ph, Rect(0, 0, ph.width, ph.height),
                RectF(
                    rect.centerX() - dw / 2f, rect.centerY() - dh / 2f,
                    rect.centerX() + dw / 2f, rect.centerY() + dh / 2f
                ), bitmapPaint
            )
            canvas.restore()
            return
        }
        val stamp = timestampOf(item.title)
        val h = rect.height()
        if (stamp != null) {
            label(stamp.date, rect.centerX(), rect.top + h * 0.30f,VrType.SMALL, C_DIM, Paint.Align.CENTER)
            strongLabel(stamp.time, rect.centerX(), rect.top + h * 0.70f, 30f, C_TEXT, Paint.Align.CENTER)
        } else {
            // 名字在卡外，卡内只留一个淡的播放三角：不重复文字，也不显得是空卡。
            glyph(Glyph.PLAY, rect.centerX(), rect.centerY(), 34f, C_DIM, 3f)
        }
    }

    private fun sameFormat(a: VrFormat, b: VrFormat): Boolean =
        a.projection == b.projection && a.layout == b.layout && a.fov == b.fov

    /**
     * V2.9：没海报时格子中间显示什么。
     *
     * 时长能区分「这一段是不是我要找的」，分辨率能区分「这是相机拍的大片还是手机随手拍」。
     * 两条都没有就返回 null，让格子保持干净，不塞占位符。
     */
    private fun metaOf(item: MediaItemEntity): String? {
        val parts = ArrayList<String>(2)
        if (item.durationMs > 0L) parts += formatTime(item.durationMs)
        if (item.width > 0 && item.height > 0) parts += "${item.width}×${item.height}"
        return if (parts.isEmpty()) null else parts.joinToString(" · ")
    }

    /**
     * V2.7.4：把文件名变成人能读的东西。
     *
     * 真机反馈「片库的文件名非常杂乱」。用户自己的视频本来就长这样：
     * `VID_20260712_143022.mp4`、`PXL_20260712_143022123.mp4`、`GOPR0231.MP4`。
     * 把日期时间抽出来显示成 `2026-07-12 14:30`，比原样堆在卡片上清楚得多；
     * 认不出的名字按原样显示（不再去掉第二层扩展名、不再把下划线换成空格）。
     */
    private fun prettyName(raw: String): String {
        // V2.29：传进来的 title 在扫描 / 列举时已经去掉过一次真实扩展名，
        // 这里再 substringBeforeLast('.') 就是**二次去扩展名** ——
        // "Avengers.Endgame.2024" 会被切成 "Avengers.Endgame"，
        // 中文名里带点的版本 / 集数也一起被切掉。去掉这一步。
        // 同理不再把 '_' 换成空格：用户自己起的名字、中文名要原样显示，
        // 对标参考应用按文件名如实呈现，不擅自改写。
        val name = raw.trim()
        val stamp = Regex("(\\d{4})(\\d{2})(\\d{2})[_-](\\d{2})(\\d{2})").find(name)
        if (stamp != null) {
            val (y, mo, d, h, mi) = stamp.destructured
            return "$y-$mo-$d $h:$mi"
        }
        // 只折叠多余空白，不改字符本身。
        return name.replace(Regex("\\s+"), " ").trim()
    }

    /** 超宽就截断加省略号，绝不让文字越过卡片边界。 */
    private fun ellipsize(value: String, maxWidth: Float, paint: Paint): String {
        if (maxWidth <= 0f || paint.measureText(value) <= maxWidth) return value
        val dots = "…"
        val dotsWidth = paint.measureText(dots)
        var end = value.length
        while (end > 1 && paint.measureText(value, 0, end) + dotsWidth > maxWidth) end--
        return value.substring(0, end).trimEnd() + dots
    }

    /**
     * 2.1.0：按像素宽度折行，最多 [maxLines] 行，最后一行放不下就省略。
     *
     * 错误卡的第二行现在可能是「画面 5400×2700 超过本机上限 4096×2176；
     * 换一个 4096×2176 以内的版本或转 H.265」这种长句，20px 一行放不下。
     * 不折行就只能 ellipsize，把最关键的「换什么」那句截掉——等于白给。
     */
    private fun wrapText(
        value: String,
        paint: Paint,
        maxWidth: Float,
        maxLines: Int
    ): List<String> {
        if (maxWidth <= 0f || maxLines <= 0) return emptyList()
        val out = ArrayList<String>(maxLines)
        var start = 0
        while (start < value.length && out.size < maxLines) {
            var end = start
            while (end < value.length && paint.measureText(value, start, end + 1) <= maxWidth) end++
            if (end == start) end = start + 1
            if (out.size == maxLines - 1 && end < value.length) {
                var cut = end
                while (cut > start &&
                    paint.measureText(value, start, cut) + paint.measureText("…") > maxWidth
                ) cut--
                out.add(value.substring(start, cut).trimEnd() + "…")
                return out
            }
            out.add(value.substring(start, end))
            start = end
        }
        return out
    }

    private fun heading(value: String, y: Float) {
        // 15:0x：30px → 34px（约 2.3°）。区块标题是「一进这块就该读到」的那一行，
        // 之前和正文只差 1 档，视觉上分不出层级。
        text.textSize = VrTheme.TITLE
        text.color = C_TEXT
        canvas.drawText(value, W / 2f, y, text)
    }

    /**
     * V2.8：左对齐 / 右对齐的文本。
     * 片库顶栏要「左标题 + 右页码」，居中排会互相压在一起。
     * 画完立刻把 Paint 的对齐方式复位，避免污染后面共用的 centerText / button。
     */
    private fun label(
        value: String,
        x: Float,
        y: Float,
        size: Float,
        color: Int,
        align: Paint.Align = Paint.Align.LEFT,
        tracking: Float = 0f,
        shadow: Boolean = false,
        weight: Int = 400
    ) {
        small.textSize = size
        small.color = color
        small.textAlign = align
        // 2.5.1：字距。汉字默认是「紧挨着」的字面框，同一行里 2px 的图标旁边
        // 一行 17px 的字会显得挤成一团；0.4px 的字距在 1/4 缩放下正好让笔画分开。
        // 12-11：`tracking` 按**稿的口径**收 px（`.ipd h3{letter-spacing:.1px}`），而
        // `Paint.letterSpacing` 的单位是 em —— 之前直接把 .1 塞进去，18px 下等于 1.8px。
        // 换算这一步语义上是对的，但实测在本工程这条绘制链上 `letterSpacing` **不生效**
        // （0.1em → 0.00556em 重建装机后，「距」的墨迹位移实测 0.0px），所以现在没有
        // 调用点再用它；要贴稿的字距只能逐字形摆（见 drawIpdCapsule 的标题两笔）。
        small.letterSpacing = if (size > 0f) tracking / size else 0f
        // 12-11：稿里 600 / 500 两档要靠字面真取，默认族是 Regular(400)。
        val face = when (weight) {
            600 -> typeSemi
            500 -> typeMedium
            else -> null
        }
        if (face != null) small.typeface = face
        if (shadow) {
            // 12-09：浮条读数在亮幕上会被玻璃底吃掉一半。稿里的白字没有描边，
            // 所以只补 1px 深色偏移复本（不描边、不加粗），玻璃 veil 仍按稿 `.44`。
            small.color = 0x8C000000.toInt()
            canvas.drawText(value, x + 1f, y + 1f, small)
            small.color = color
        }
        canvas.drawText(value, x, y, small)
        if (face != null) small.typeface = null
        small.letterSpacing = 0f
        small.textAlign = Paint.Align.CENTER
        small.color = C_MUTED
    }

    /**
     * 居中一行小字。
     *
     * alpha43：补 `x` 参数。原来 x 写死成 `W / 2f`，于是 `heroCard()` 空态那句
     * 「还没有新片」被画到了**整块画布的正中**（也就是片库中栏第 3 行上），
     * 而不是右栏那张卡里 —— alpha43 的界面快照一眼就看出来了。
     * 整屏居中的调用点保持默认值，不受影响。
     */
    /**
     * 2.5.1-alpha16：`eyeAspectText()` 已删除。
     *
     * 它只服务于「第 2 页写出眼画幅与补偿状态」那两行说明（`1.23:1 · 按短边补偿`）。
     * 那两行是纯原理 —— 圆扁不扁用户看画面就知道，写个比值既不改变操作也不改变判断，
     * 属于 DPP §7.5 CL2 的解释层，已随说明行一起从默认面撤掉。
     */
    /**
     * 单行文字的中线对齐：文字要落在某条中线上时，用它算基线。
     *
     * 2.9.3 之前整套界面按字号拍常数补位 —— BODY 写 `+7f`、SMALL 写 `+6f` / `+6.5f` /
     * `+5.5f`。那是 0.25em 的手算近似，而 Noto Sans CJK 的墨迹中线在 0.34em：字号越大字越
     * 偏下；同一行里 28 与 24 两档并排时偏差还各不相同（用户报的「按钮的文字标签不居中」）。
     * 现在一律按度量实测：`(ascent + descent) / 2` 是字体盒中线，取负值当基线偏移。
     */
    private fun baseY(cy: Float, size: Float): Float {
        metrics.textSize = size
        val fm = metrics.fontMetrics
        // 再补一条**墨迹中线**：字体盒中线不是汉字看起来的中线 —— Noto Sans CJK 的字面
        // 上沿在 0.88em、下沿 0.12em，墨迹中线比盒中线高一点（2.9.3 机侧实测：补偿前
        // 28 号字在 108 高的行里上留白比下留白少 5px@2x，补偿后逐行量到 ±1px）。
        // 这一条按字号缩放，所以 20 / 24 / 28 / 36 / 48 各行同时归位。
        return cy - (fm.ascent + fm.descent) / 2f + size * 0.05f
    }

    /** 只用来量字体度量的笔，不参与任何绘制。 */
    private val metrics = Paint(Paint.ANTI_ALIAS_FLAG)

    private fun centerText(
        value: String,
        y: Float,
        size: Float,
        color: Int = C_MUTED,
        x: Float = W / 2f
    ) {
        small.textSize = size
        small.color = color
        canvas.drawText(value, x, y, small)
        small.color = C_MUTED
    }

    /** 粗体版的 label：日期时刻这种「一眼要读到」的字用它。 */
    private fun strongLabel(
        value: String,
        x: Float,
        y: Float,
        size: Float,
        color: Int,
        align: Paint.Align = Paint.Align.LEFT
    ) {
        strong.textSize = size
        strong.color = color
        strong.textAlign = align
        canvas.drawText(value, x, y, strong)
        strong.textAlign = Paint.Align.CENTER
        strong.color = C_TEXT
    }

    /** 同 [strongLabel]，但用 sans-serif-medium：稿里 600 档的标题都用它。 */
    private fun mediumLabel(
        value: String,
        x: Float,
        y: Float,
        size: Float,
        color: Int,
        align: Paint.Align = Paint.Align.LEFT
    ) {
        medium.textSize = size
        medium.color = color
        medium.textAlign = align
        canvas.drawText(value, x, y, medium)
        medium.textAlign = Paint.Align.CENTER
        medium.color = C_TEXT
    }

    // ── 图标按钮（V2.13） ─────────────────────────────────────────────

    /**
     * 片库顶栏的四个按钮。
     *
     * 用户的原话是「四个按钮也占了很大一部分面积（建议改成图标按钮）」。
     * 但纸盒上只有凝视可用，图标不能真的画成 40px 的小东西——那样根本瞄不中。
     * 所以做法是：**图标画小，命中区不缩小**，按钮框仍是 96×66px（约 5.8°×4.3°）。
     */
    private enum class Glyph(val filled: Boolean = false) {
        CHEVRON_LEFT, CHEVRON_RIGHT, GEAR, POWER,
        // V2.42：控制台要全是图标，光靠上面四个不够——文字按钮是这块「简陋」的主因。
        GRID, CLOCK, CC, FRAME,
        // 播放/暂停是填充型：Lucide 的 play/pause 本来就是实心形状，
        // 描边渲染会变成空心框，在 26px 下完全认不出。
        PLAY(filled = true), PAUSE(filled = true),
        // 上一首/下一首、快退/快进：Lucide 原始就是实心三角（skip-* / rewind / fast-forward），
        // 按描边画出来是「空心三角轮廓」，32px 下比实心弱一档，真机上像没画完。
        PREV(filled = true), NEXT(filled = true),
        // alpha43：REW30/FWD30 的 3/4 圈弧线箭头在 26px 下箭头尖端与弧末端
        // 对不齐，真机上看起来就是「图标错位」。
        SEEK_BACK(filled = true), SEEK_FORWARD(filled = true), MORE, SLIDERS,
        // 2.5.1-alpha18：片库左栏「筛选」。Lucide 的 filter（漏斗）——不用自绘，
        // 也不用「≡」这种 Unicode 字符（不同字体渲染成三种东西）。
        FILTER,
        // 2.5.0-alpha2：控制台 6 键里的音量 / 亮度。
        SPEAKER, SUN,
        // 2.5.1-alpha25：片库标题行的视图 / 明暗开关。
        LIST, MOON
    }

    private fun iconButton(
        id: String,
        name: String,
        rect: RectF,
        action: VrAction,
        glyph: Glyph,
        dimmed: Boolean = false
    ) {
        addHit(id, name, RectF(rect), action, lift = RectF(rect), liftRadius = 16f)
        // 和其它按钮同一套玻璃：面板上再挖一块纯色 + 1px 灰边，是「山寨感」的
        // 另一个来源 —— 同层元素必须用同一套材质，否则一眼看出是拼的。
        VisionShape.drawGlass(
            canvas, rect, 16f, 0x14FFFFFF, 0x0AFFFFFF, 0x1A000000,
            VrTheme.BTN_RIM_TOP, VrTheme.BTN_RIM_BOTTOM, 0
        )

        val color = if (dimmed) 0x66F2F2F3 else C_TEXT
        glyph(glyph, rect.centerX(), rect.centerY(), 30f, color, 3.2f)
        stroke.strokeCap = Paint.Cap.BUTT
        stroke.color = C_BORDER
        stroke.strokeWidth = 2f
    }


    /**
     * 图标统一走 [Icons]（Lucide v1.87.0 · ISC）。
     *
     * 这里不再手绘，也不再用任何 Unicode 字符：符号字形在不同系统字体下
     * 渲染完全两样（有的变成 emoji、有的缺字变成方块），是「山寨感」的
     * 直接来源。`size` 与 `lw` 都是**画布像素**，Icons 内部按 24 单位视图盒换算。
     */
    private fun glyph(kind: Glyph, cx: Float, cy: Float, size: Float, color: Int, lw: Float = 2.4f) {
        val px = size * VrType.GLYPH
        Icons.draw(canvas, kind.name, cx, cy, px, color, strokePx = lw, filled = kind.filled)
    }

    // ── 文件名 → 人能读的身份（V2.13） ───────────────────────────────
    private data class Stamp(val date: String, val time: String)

    /**
     * 从文件名里抽出「什么时候拍的」。
     *
     * 覆盖两类真实名字：`VID_20260712_143022` / `PXL_20260712_143022123`
     * 与 `2026-07-12 14.30.22`。抽不出来就返回 null，由调用方退回显示名字本身。
     * 年份等于今年时不写年份——片库里绝大多数是今年拍的，写了只是噪音。
     */
    private fun timestampOf(raw: String): Stamp? {
        val base = raw.substringBeforeLast('.').ifBlank { raw }
        val groups = STAMP_COMPACT.find(base)?.groupValues
            ?: STAMP_LOOSE.find(base)?.groupValues
            ?: return null
        val year = groups[1].toIntOrNull() ?: return null
        val month = groups[2].toIntOrNull() ?: return null
        val day = groups[3].toIntOrNull() ?: return null
        val hour = groups[4].toIntOrNull() ?: return null
        val minute = groups[5].toIntOrNull() ?: return null
        if (month !in 1..12 || day !in 1..31 || hour !in 0..23 || minute !in 0..59) return null
        val second = groups.getOrNull(6)?.toIntOrNull()?.takeIf { it in 0..59 }
        val thisYear = java.util.Calendar.getInstance().get(java.util.Calendar.YEAR)
        val date = if (year == thisYear) "${month}月${day}日" else "${year}年${month}月${day}日"
        val time = if (second == null) {
            "%02d:%02d".format(hour, minute)
        } else {
            "%02d:%02d:%02d".format(hour, minute, second)
        }
        return Stamp(date, time)
    }

    /** 两行以内放下名字；放不下就先找平衡断点，再不行截断加省略号。 */
    /**
     * 折成最多两行；放不下就省略。
     *
     * [size] 必须传**绘制时真正用的字号**：这函数原来写死 `strong.textSize = HEAD(32)`，
     * 而柜名实际画 20 —— 用 32 的去量 20 的字，结果永远提前截断（「手机里的片子」
     * 在 148 宽里只留下「手机里…」，这一轮就是被它坑的）。
     */
    private fun wrapTwoLines(value: String, maxWidth: Float, size: Float = VrType.HEAD): List<String> {
        strong.textSize = size
        if (strong.measureText(value) <= maxWidth) return listOf(value)
        val words = value.split(' ').filter { it.isNotEmpty() }
        if (words.size >= 2) {
            var bestCut = 0
            var bestDiff = Float.MAX_VALUE
            for (i in 1 until words.size) {
                val head = words.take(i).joinToString(" ")
                val tail = words.drop(i).joinToString(" ")
                val headWidth = strong.measureText(head)
                val tailWidth = strong.measureText(tail)
                if (headWidth <= maxWidth && tailWidth <= maxWidth) {
                    val diff = kotlin.math.abs(headWidth - tailWidth)
                    if (diff < bestDiff) {
                        bestDiff = diff
                        bestCut = i
                    }
                }
            }
            if (bestCut > 0) {
                return listOf(
                    words.take(bestCut).joinToString(" "),
                    words.drop(bestCut).joinToString(" ")
                )
            }
        }
        return listOf(ellipsize(value, maxWidth, strong))
    }

    private fun formatTime(ms: Long): String {
        val seconds = ms / 1_000L
        return "%02d:%02d".format(seconds / 60L, seconds % 60L)
    }
}

