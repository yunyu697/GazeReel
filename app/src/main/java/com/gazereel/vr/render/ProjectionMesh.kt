package com.gazereel.vr.render

import com.gazereel.vr.core.Projection
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/** PRD 6.1：按投影模式选择内翻球面 / 半球 / 虚拟影院平面。 */
class ProjectionMesh {

    data class Geometry(val vertices: FloatBuffer, val vertexCount: Int)

    /**
     * V2.43：不再有 `flipV` 参数。把球面 v 取补等于把画面上下镜像贴上去，
     * 真机 2026-11-12 确认「整个画面都倒过来了」——方向问题必须在姿态侧解决。
     * 2D 银幕那一层仍用自己的 `flipV = true` 对齐外部纹理，两条路径互不相关。
     */
    /**
     * 18:2x：张角真正参与几何。以前只按 projection 建网格，`fov` 写进 DB 却从不生效
     * （11-10 记的「FOV 是死的」）。现在球面跨度直接取 fov.degrees，
     * 180/220/270/360 共用同一套 u 映射；2D 银幕尺寸按档位现算。
     */
    /**
     * 2.5.1-alpha10：2D 银幕的**档位语义从「宽度百分比」换成「等效横张角」**。
     *
     * 为什么非换不可（用户 2026-12-05 拍板）：百分比是相对一块 5.4 米基准幕的比例，
     * 用户看到「140%」既不知道画面多大、也不知道能盖住多少视野；而「张角」是眼睛
     * 真的能量出来的量 —— 90° 就是左右边缘各偏 45°。曲面幕更是没法用百分比描述：
     * 弧面上「宽 140%」指弧长还是弦长？
     *
     * 张角给定后，距离恒为 [SCREEN_DISTANCE]，16:9 恒定：
     * - 平面幕：宽 = 2d·tan(θ/2)，高 = 宽 × 9/16；
     * - 曲面幕：圆柱弧、**圆心就在眼睛**，弧半张角 = θ/2，弧长 = d·θ，
     *   高 = 弧长 × 9/16。圆心在眼意味着幕上每一点到眼睛等距 —— 边缘不会被透视
     *   拉长、也不会「中间鼓」，这是曲面幕唯一说得通的几何定义。
     */
    fun build(
        projection: Projection,
        fovDegrees: Int?,
        screenSpanDeg: Int = 90,
        screenCurved: Boolean = false,
        fisheyeFovDeg: Int = 200,
        fisheyeCirclePercent: Int = 100,
        fisheyeAspect: Float = 1f,
        fisheyeFullFrame: Boolean = false,
        videoAspect: Float = BOX_ASPECT
    ): Geometry {
        if (projection == Projection.PLANE_2D) {
            return if (screenCurved) {
                arc(screenSpanDeg, videoAspect)
            } else {
                val size = screenSize(screenSpanDeg, videoAspect)
                plane(
                    distance = SCREEN_DISTANCE,
                    width = size.width,
                    height = size.height,
                    centerY = screenCenterY(screenSpanDeg, curved = false, aspect = videoAspect),
                    flipV = true
                )
            }
        }
        // 19:0x：鱼眼不是「等距柱状换一个张角」，而是另一套投影：网格是圆盘、
        // UV 由镜头投影反算。张角属于镜头（全局设置），不属于片子。
        if (projection == Projection.FISHEYE) {
            return fisheye(
                fisheyeFovDeg.toFloat(), fisheyeCirclePercent, fisheyeAspect, fisheyeFullFrame
            )
        }
        return curved((fovDegrees ?: 180).toFloat())
    }

    companion object {
        /** 银幕到眼睛的距离（米）。张角与尺寸都从它推出来，全工程只认这一个距离。 */
        const val SCREEN_DISTANCE = 5.0f

        /**
         * 参考地面高度（米）。幕心恒在视线高度 0，只由 [screenBelowFloor] 拿它算「下沿压地多少」；
         * 四档环境都是全景球面，没有程序化房间再来对齐这层地板（SceneRoom 已删）。
         */
        const val ROOM_FLOOR_Y = -1.25f

        /**
         * 2.5.1-alpha10：**银幕档位 = 等效横张角**（°），与 `VrSettings.SCREEN_SPAN_STEPS`
         * 必须逐位相同（门禁核对）。四个档的物理量（16:9、5 米）：
         *
         * | 张角 | 平面宽 | 平面高 | 曲面弧长 | 曲面高 | 下沿压地 |
         * |------|--------|--------|----------|--------|----------|
         * |  40° | 3.64 m | 2.05 m | 3.49 m   | 1.96 m | −0.226 m |
         * |  50° | 4.66 m | 2.62 m | 4.36 m   | 2.45 m | +0.061 m |
         * |  60° | 5.77 m | 3.25 m | 5.24 m   | 2.95 m | +0.374 m |
         * |  70° | 7.00 m | 3.94 m | 6.11 m   | 3.44 m | +0.719 m |
         *
         * 2.5.2-alpha15：**不打暗场了**。张角越大，画面下沿越压到地板以下（最后由 [spanDim]
         * 在渲染里再压一档，见 VrRenderer）；幕心始终 0，所以「放大 = 中心不动」。
         */
        fun screenWidth(spanDeg: Int): Float =
            (2.0 * SCREEN_DISTANCE * tan(Math.toRadians(spanDeg / 2.0))).toFloat()

        fun screenHeight(spanDeg: Int): Float = screenWidth(spanDeg) * 9f / 16f

        /**
         * 2.5.1-alpha13：**画幅自适应的唯一入口**。
         *
         * 上面 [screenWidth] / [screenHeight] 从此只表示「该档位的 16:9 上限框」
         * （宽由张角定死、高 = 宽 × 9/16）。真实幕面是**画面在上限框里内接**：
         *
         * - 竖屏（aspect < 16:9）：高顶到框高，宽 = 高 × aspect —— 幕变窄，成一块竖幕；
         * - 横屏（aspect > 16:9）：宽顶到框宽，高 = 宽 / aspect —— 幕变矮，仍是全档张角；
         * - 16:9：与 alpha12 逐位相同（框即幕），既有片源零回归。
         *
         * 为什么不能「宽固定、高按 aspect 反解」：9:16 在 70° 档（宽 7.00 m）会算出
         * 12.4 m 高，画面下沿会压到 4.9 m 深的地下、上沿高过视线上方 3.1 m —— 幕变成
         * 一根竖井。也不能「等面积」：竖屏 27.6 m² 反解成 3.94 宽 × 7.00 高，同样失控。
         * 只有内接这一条在几何上成立：竖屏只动宽度，超宽只动高度，幕心都不离开视线高度。
         *
         * 弧面幕同一套规则，只是把「框宽」换成弧长（见 [arcLength] / [curvedHeight]）。
         */
        fun screenSize(spanDeg: Int, aspect: Float): ScreenSize {
            val a = aspect.coerceIn(MIN_ASPECT, MAX_ASPECT)
            val boxW = screenWidth(spanDeg)
            val boxH = screenHeight(spanDeg)
            return if (a <= BOX_ASPECT) ScreenSize(boxH * a, boxH) else ScreenSize(boxW, boxW / a)
        }

        /** 幕的宽 × 高（米）。 */
        data class ScreenSize(val width: Float, val height: Float)

        /** 16:9，档位上限框的画幅。也是「没拿到片源尺寸」时的回退值。 */
        const val BOX_ASPECT = 16f / 9f

        /**
         * 内接允许的画幅范围。守住两端只为防脏数据（`0×0`、扫描写坏的巨大宽高比）
         * 把幕算成一条线或一根针 —— 幕一旦退化，凝视落点与幕框都跟着崩。
         * 1:4 到 4:1 已覆盖竖屏短视频、竖屏竖构图与超宽银幕，再极端就不是「幕」了。
         */
        private const val MIN_ASPECT = 0.25f
        private const val MAX_ASPECT = 4f

        /** 该画幅下幕的**张角**（顺时针为正）——竖屏时小于档位，超宽时等于档位。 */
        fun spanOfScreen(spanDeg: Int, aspect: Float): Float {
            val w = screenSize(spanDeg, aspect).width
            return (2.0 * Math.toDegrees(kotlin.math.atan((w / 2f / SCREEN_DISTANCE).toDouble()))).toFloat()
        }

        /**
         * 弧面幕的「宽」是**弧长**，所以内接规则要把框宽换成弧长：[curvedHeight] 是框高。
         * 竖屏时收的是弧长（= 张角），不是高度 —— 与 [screenSize] 同一套取舍，见那里的注释。
         */
        fun curvedSize(spanDeg: Int, aspect: Float): ScreenSize {
            val a = aspect.coerceIn(MIN_ASPECT, MAX_ASPECT)
            val boxArc = arcLength(spanDeg)
            val boxH = curvedHeight(spanDeg)
            return if (a <= BOX_ASPECT) ScreenSize(boxH * a, boxH) else ScreenSize(boxArc, boxArc / a)
        }

        /** 画幅的人话标签，给设置页与日志共用（「9:16」比「0.56」有意义）。 */
        fun aspectLabel(aspect: Float): String {
            val a = aspect.coerceIn(MIN_ASPECT, MAX_ASPECT)
            val known = listOf(
                1f to "1:1", 9f / 16f to "9:16", 3f / 4f to "3:4", 4f / 3f to "4:3",
                16f / 9f to "16:9", 21f / 9f to "21:9", 2.35f to "2.35:1", 2.39f to "2.39:1"
            )
            known.firstOrNull { kotlin.math.abs(it.first - a) / it.first < 0.015f }?.let { return it.second }
            return if (a < 1f) "1:%.2f".format(1f / a) else "%.2f:1".format(a)
        }

        /** 曲面幕的**弧长**（半径 = 眼距，半张角 = θ/2）。平面幕请用 [screenWidth]。 */
        fun arcLength(spanDeg: Int): Float =
            (SCREEN_DISTANCE * Math.toRadians(spanDeg.toDouble())).toFloat()

        fun curvedHeight(spanDeg: Int): Float = arcLength(spanDeg) * 9f / 16f

        /**
         * 厅能容纳的最后一档。**这是唯一的暗场判据**（alpha10 把两套阈值合成一套）：
         *
         * - 曲面幕一律暗场 —— 弧面幕本来就不该有「墙上的洞」，一块绕着眼球的幕
         *   装进一个矩形洞口里只会露出两角的墙；用户拍板「曲面就把厅一起收掉」。
         * - 平面幕超过 70° 也一律暗场 —— 70° 的 16:9 幕已经 7.0×3.94 m，
         *   90° 是 10×5.6 m，幕框顶 5.15 m；再让厅跟着长到 5 米多高，「厅」就成了一句谎话。
         *
         * 必须与 `VrSettings.ROOM_MAX_SPAN_DEG` 相等（门禁核对）。
         */
        const val ROOM_MAX_SPAN_DEG = 70

        /** 暗场：不画厅 / 幕框 / 幕帘，画面中心回到视线高度。 */
        fun isImmersive(spanDeg: Int, curved: Boolean): Boolean =
            curved || spanDeg > ROOM_MAX_SPAN_DEG

        /**
         * 2.5.2-alpha15：**画面中心恒等于视线高度（0）**，与张角无关。
         *
         * 实机反馈：看 2D 电影时视线正对的不是画面中心，而是画面下方约 1/4 —— 张角越大
         * 偏得越多。根因是中心高度按「银幕像一块立在舞台地板上的板子」推导：
         * 底边固定在地板 + 墙裙，半高随张角线性变，中心就被越推越高
         * （40° 时 +0.12 m，70° 时 +1.24 m ≈ 仰头 14°）。VR 里没有真正的舞台和墙裙，
         * 这套推导是把平面影院的物理关系硬搬进一个不存在的房间。
         *
         * 现在的定义只有一条：**画面以眼睛为心**。缩放改的是半宽/半高，
         * 中心一步不动 —— 这正是用户要的「放大缩小时保持中心不动」。
         * 地板高度 [ROOM_FLOOR_Y] 从此只用于判断「画面下沿会不会压到地平面」，
         * 不再参与中心计算。
         */
        fun screenCenterY(spanDeg: Int, curved: Boolean, aspect: Float = BOX_ASPECT): Float = 0f

        /**
         * 画面下沿在地平面以下的深度（米）；`<= 0` 表示没入地。
         *
         * 影院全景图里有一层要坐人的地板（现由图片给出，约 −1.25 m @5 m 处）。
         * 中心回到视线高度后，大张角（≥50°）的下沿会低过那条地平线，压进前几排座椅
         * —— 用户说的「像插进了地板」。这里把它算出来，交给渲染层决定要不要在
         * 幕下补一块舞台前沿的黑色遮罩（真实影院也是这么处理的）。
         */
        fun screenBelowFloor(spanDeg: Int, aspect: Float = BOX_ASPECT): Float {
            val bottom = -screenSize(spanDeg, aspect).height / 2f
            return ROOM_FLOOR_Y - bottom
        }

        /** 旧百分比档位 → 新张角档（升级迁移用）。按**等效横张角**取最近的一档。 */
        fun spanOfLegacyPercent(percent: Int): Int {
            val width = 5.4f * percent / 100f
            val hfov = 2.0 * kotlin.math.atan((width / 2f / SCREEN_DISTANCE).toDouble())
            val deg = Math.toDegrees(hfov).toFloat()
            return if (deg <= 62f) 70 else if (deg <= 86f) 90 else if (deg <= 104f) 110 else 130
        }
    }

    /**
     * 世界锁定 UI：一块 2 米外、**正对眼睛**的平面，可以整体转向 (yaw, pitch)。
     *
     * V2.13：尺寸变成参数。片库要在一屏里放下 8 个能读清的格子，
     * 1.8×0.9 米（约 48.5°×25.4°）摊不开，片库单独用 2.4×1.2 米（约 62°×33°）。
     * 尺寸必须与 VrUiLayer.panelSpec() 一致，否则凝视落点会整体偏移。
     *
     * V2.19c：**是「转向」不是「平移」**，这条差点写错。
     *
     * 姿态确认卡要出现在候选方向的视线正前方，最直觉的做法是把平面平移过去
     * （`y = 2·tan(pitch)`）。但平面若保持与 XY 平行，视线与它的法线夹角就等于
     * 候选角度本身——抬头 60° 时卡片被压扁到 `cos 60° = 0.5`，还带强透视，字读不了。
     * 控制台只偏 13°（`cos 13° = 0.97`）时看不出来，所以这个错误只在大角度下暴露，
     * 而姿态调整恰恰全是大角度。
     *
     * 正确做法：中心 `C = 2f`，两个轴取 `r`（右）与 `u = r × f`（上），
     * 平面与视线垂直。任何角度下都不变形，凝视映射也与 `VrUiLayer.gazePoint` 对齐。
     */
    fun uiQuad(
        yaw: Float = 0f,
        pitch: Float = 0f,
        width: Float = 1.8f,
        height: Float = 0.9f
    ): Geometry {
        val cy = cos(yaw)
        val sy = sin(yaw)
        val cp = cos(pitch)
        val sp = sin(pitch)

        // 视线方向 f（y 向上，−z 为正前方）
        val fx = sy * cp
        val fy = sp
        val fz = -cy * cp
        val cx = 2f * fx
        val cyy = 2f * fy
        val cz = 2f * fz

        // 右轴与上轴：r 与俯仰无关，u = r × f
        val rx = cy
        val rz = sy
        val ux = -sy * sp
        val uy = cp
        val uz = cy * sp

        val hw = width / 2f
        val hh = height / 2f
        fun corner(sx: Float, sy2: Float): FloatArray = floatArrayOf(
            cx + sx * hw * rx + sy2 * hh * ux,
            cyy + sy2 * hh * uy,
            cz + sx * hw * rz + sy2 * hh * uz
        )

        val bl = corner(-1f, -1f)
        val br = corner(1f, -1f)
        val tl = corner(-1f, 1f)
        val tr = corner(1f, 1f)

        val out = mutableListOf<Float>()
        fun emit(p: FloatArray, u: Float, v: Float) {
            out.add(p[0]); out.add(p[1]); out.add(p[2]); out.add(u); out.add(v)
        }
        // Bitmap 2D 纹理的 v=0 是顶部，所以底边 v=1、顶边 v=0。
        emit(bl, 0f, 1f); emit(br, 1f, 1f); emit(tl, 0f, 0f)
        emit(tl, 0f, 0f); emit(br, 1f, 1f); emit(tr, 1f, 0f)
        return toGeometry(out)
    }

    /**
     * 2.6.0：贴在 UI 平面上的小四边形（准星）。
     *
     * 准星原来画在 2048×1024 的 UI 位图里，而那张位图是「内容签名变了才重传」的
     * （省掉每帧 2MB 上传），于是准星被钉在 10fps、每格约 0.7° 上。它得跟着头
     * 每帧走，所以从位图里拆出来，做成这个 6 顶点的小 quad：位置每帧由 `gazePoint`
     * 给出，吃同一个 mvp，与面板严丝合缝。
     *
     * [u]/[v]：准星中心在画布上的归一化位置（v 向下，与位图同向）。
     * [size]：quad 边长（米）。[yaw]/[pitch]/[width]/[height] 必须与同一帧
     * `uiQuad(...)` 完全一致 —— 基向量同一套写法，改一处必须改另一处。
     * [lift]：沿法线朝眼睛方向的微抬，避免与面板共面。
     */
    fun crossQuad(
        yaw: Float,
        pitch: Float,
        width: Float,
        height: Float,
        u: Float,
        v: Float,
        size: Float,
        lift: Float = 0.002f
    ): Geometry {
        val cy = cos(yaw)
        val sy = sin(yaw)
        val cp = cos(pitch)
        val sp = sin(pitch)

        val fx = sy * cp
        val fy = sp
        val fz = -cy * cp
        val rx = cy
        val rz = sy
        val ux = -sy * sp
        val uy = cp
        val uz = cy * sp

        // 准星中心：面板中心（2 m 处）+ 画布内偏移 + 法线微抬
        val ox = (u - 0.5f) * width
        val oy = (0.5f - v) * height
        val bx = 2f * fx + ox * rx + oy * ux + lift * fx
        val by = 2f * fy + oy * uy + lift * fy
        val bz = 2f * fz + ox * rz + oy * uz + lift * fz
        val hs = size / 2f

        fun corner(sx: Float, sy2: Float): FloatArray = floatArrayOf(
            bx + sx * hs * rx + sy2 * hs * ux,
            by + sy2 * hs * uy,
            bz + sx * hs * rz + sy2 * hs * uz
        )

        val bl = corner(-1f, -1f)
        val br = corner(1f, -1f)
        val tl = corner(-1f, 1f)
        val tr = corner(1f, 1f)

        val out = mutableListOf<Float>()
        fun emit(p: FloatArray, uu: Float, vv: Float) {
            out.add(p[0]); out.add(p[1]); out.add(p[2]); out.add(uu); out.add(vv)
        }
        // 与 uiQuad 同一套顶点顺序与 UV（v=0 是顶部）。
        emit(bl, 0f, 1f); emit(br, 1f, 1f); emit(tl, 0f, 0f)
        emit(tl, 0f, 0f); emit(br, 1f, 1f); emit(tr, 1f, 0f)
        return toGeometry(out)
    }

    /**
     * V2.20：整屏四边形（裁剪空间 −1..1），只给「离屏读回」用。
     *
     * 抽帧判立体布局要把同一张视频纹理原样画进一块小 FBO 再读像素，
     * 这条路径不需要任何投影，单位 MVP + 铺满视口就是我们要的东西。
     */
    fun screenQuad(): Geometry {
        val out = mutableListOf<Float>()
        fun emit(x: Float, y: Float, u: Float, v: Float) {
            out.add(x); out.add(y); out.add(0f); out.add(u); out.add(v)
        }
        emit(-1f, -1f, 0f, 0f); emit(1f, -1f, 1f, 0f); emit(-1f, 1f, 0f, 1f)
        emit(-1f, 1f, 0f, 1f); emit(1f, -1f, 1f, 0f); emit(1f, 1f, 1f, 1f)
        return toGeometry(out)
    }

    /**
     * 19:0x：**单镜头鱼眼**的反畸变网格。
     *
     * 为什么不能沿用 `curved()`：那条路径把 UV 当等距柱状图线性铺上去
     * （`u = 0.5 - θ/span`），鱼眼图的半径与角度是 `ρ = f·α` 的关系 ——
     * 拿线性 UV 去采样，画面中心被拉大、边缘被挤成一圈，越靠边越夸张，
     * 正是「认成 180° 会看到的扭曲」。
     *
     * 做法：**网格用极坐标圆盘，UV 用鱼眼投影反算**。
     * - 半径 r ∈ [0,1] 对应「离画面圆边缘还有多远」，α = r·FOV/2 是它离光轴的角度；
     * - 顶点位置 = 绕光轴转 α、方位角 ψ 的单位方向 × 10 m（与球面同半径，深度排序一致）；
     * - 纹理坐标 = `(0.5 + 0.5·circle·r·cosψ, 0.5 + 0.5·circle·r·sinψ)`；
     *   `circle` 是「画面圆占整幅的比例」，圆没占满时按比例缩，免得把圆外黑边卷进来。
     *
     * 只实现**等距投影**（equidistant，VR180 规范与 MKX / VRCA / RF5.2 的默认）。
     * 等立体角与立体投影会在边缘留一点形变，但不会像不反畸变那样整幅扭曲 —— 如实记录。
     *
     * 圆盘边缘之外没有几何：片源圆外的黑边不会被采样，也不会出现「采样越界拉出条纹」。
     *
     * `aspect` 是该眼区域的像素宽高比（SBS 取半幅、TAB 取半高后算），只影响 UV 的 u/v 倍率，
     * 不动顶点角度 —— 它保证「圆在屏幕上还是圆的」，不改变张角与视场。
     * `uEyeRegion` 仍由顶点着色器负责（SBS 时每眼取半幅，半幅内就是一个圆）。
     */
    private fun fisheye(
        fovDeg: Float,
        circlePercent: Int,
        aspect: Float,
        fullFrame: Boolean = false
    ): Geometry {
        val safeAspect = if (aspect.isFinite() && aspect > 0.05f) aspect else 1f
        // 19:2x：全画幅是**另一种画幅形态**，不是「圆小一点」。它必须换成矩形网格：
        // 圆盘最多铺到「半径 = 短边一半」那条边，四角天生没有几何，
        // 而全画幅的片子四角恰恰是有效像素 —— 用圆盘会在四角留黑。
        if (fullFrame) return fisheyeFullFrame(fovDeg, safeAspect)

        val radialBands = 28
        val segments = 96
        val radius = 10f
        val halfFov = Math.toRadians(fovDeg.toDouble()) / 2.0
        val circle = (circlePercent.coerceIn(50, 100)) / 100f
        // 19:1x：**圆度补偿**。纹理坐标的 u、v 是各自归一化的，而画面圆在**像素**里是正圆。
        // 单眼画幅不是正方形时（最典型：单镜头鱼眼存成 2:1，圆只占中间），
        // 若仍按 u、v 同倍率铺，圆会被横向拉成椭圆 —— 转一圈看，四周的直线都在弯。
        // 按「圆的直径永远只受**短边**限制」换算：宽画面只在 u 上收窄，高画面只在 v 上收窄。
        // 正方形（VR180 规范的 SBS，每眼 1:1）时 au = av = 1，与旧版逐位相同。
        val scaleU = if (safeAspect >= 1f) 1f / safeAspect else 1f
        val scaleV = if (safeAspect <= 1f) safeAspect else 1f
        val out = mutableListOf<Float>()

        fun vertex(r: Double, psi: Double): FloatArray {
            val alpha = r * halfFov
            val sa = sin(alpha)
            val ca = cos(alpha)
            val u = (0.5 + 0.5 * circle * r * cos(psi) * scaleU).toFloat()
            val v = (0.5 + 0.5 * circle * r * sin(psi) * scaleV).toFloat()
            return floatArrayOf(
                (radius * sa * cos(psi)).toFloat(),
                (radius * sa * sin(psi)).toFloat(),
                (-radius * ca).toFloat(),
                u, v
            )
        }

        fun emit(p: FloatArray) {
            for (value in p) out.add(value)
        }

        for (band in 0 until radialBands) {
            val r0 = band.toDouble() / radialBands
            val r1 = (band + 1).toDouble() / radialBands
            for (seg in 0 until segments) {
                val p0 = 2.0 * PI * seg / segments
                val p1 = 2.0 * PI * (seg + 1) / segments
                // 两个三角形拼一格；r0=0 时第一圈会退化成零面积三角形，不影响绘制。
                emit(vertex(r0, p0)); emit(vertex(r1, p0)); emit(vertex(r0, p1))
                emit(vertex(r1, p0)); emit(vertex(r1, p1)); emit(vertex(r0, p1))
            }
        }
        return toGeometry(out)
    }

    /**
     * 19:2x：**全画幅鱼眼**的反畸变网格。
     *
     * 与圆盘版的区别只在两处，但两处都不能省：
     *
     * 1. **网格是铺满的矩形**，不是圆盘。全画幅的意思是「镜头影像比画幅大」，
     *    画面里没有黑角，四角也是有效像素。圆盘最多铺到短边，四角天生没有几何 ——
     *    那样会在四角留黑，还会把边缘像素拉成放射状条纹。
     * 2. **半径按半对角线归一**：`r = ρ / √(A² + 1)`（以半高为 1 计），
     *    于是 r=1 正好落在**四角**，整幅都在 [0, 1] 内，一个像素都不浪费。
     *    这也是「全画幅鱼眼标称 180° 是**对角线**」这个行业口径对应的算法：
     *    用户给的张角就是对角线张角，边中点对应的是 `2·atan(1/1)` 那一类更小的角。
     *
     * UV 这里**直接就是画幅坐标**（`u = 0.5 ± px/(2A)`、`v = 0.5 ± py/2`）：
     * 画幅铺满时每一点都对应片源上的同一点，没有任何裁剪，也就不需要圆度补偿 ——
     * 补偿是给「圆 + 黑边」那种画幅用的。
     *
     * 顶点角度仍按等距投影 `α = r·FOV/2`、方位角 `ψ = atan2(py, px)` 反算，
     * 半径恒 10 m（与球面同深度层），右 = +X、上 = +Y、正前方 = −Z，与圆盘版逐位同向。
     */
    private fun fisheyeFullFrame(fovDeg: Float, aspect: Float): Geometry {
        val radius = 10f
        val halfFov = Math.toRadians(fovDeg.toDouble()) / 2.0
        // 半对角线长度，单位是「半高 = 1」。
        val halfDiag = sqrt(1.0 + aspect.toDouble() * aspect.toDouble())
        // 横向格数固定，纵向按画幅比缩：窄画面少几行、宽画面多几行，格子接近正方，
        // 顶点数与圆盘版同量级（~4k），不会因为全画幅把每帧开销翻倍。
        val cols = 72
        val rows = (72 / aspect).toInt().coerceIn(24, 144)
        val out = mutableListOf<Float>()

        fun vertex(px: Double, py: Double): FloatArray {
            val r = (sqrt(px * px + py * py) / halfDiag).coerceIn(0.0, 1.0)
            val alpha = r * halfFov
            val sa = sin(alpha)
            val ca = cos(alpha)
            val psi = atan2(py, px)
            return floatArrayOf(
                (radius * sa * cos(psi)).toFloat(),
                (radius * sa * sin(psi)).toFloat(),
                (-radius * ca).toFloat(),
                (0.5 + px / (2.0 * aspect)).toFloat(),
                (0.5 + py / 2.0).toFloat()
            )
        }

        fun emit(px: Double, py: Double) {
            for (value in vertex(px, py)) out.add(value)
        }

        for (row in 0 until rows) {
            // py 从下往上：−1 是画幅底边，+1 是顶边（v 也随之从 0 到 1）。
            val y0 = -1.0 + 2.0 * row / rows
            val y1 = -1.0 + 2.0 * (row + 1) / rows
            for (col in 0 until cols) {
                val x0 = -aspect + 2.0 * aspect * col / cols
                val x1 = -aspect + 2.0 * aspect * (col + 1) / cols
                emit(x0, y0); emit(x1, y0); emit(x0, y1)
                emit(x1, y0); emit(x1, y1); emit(x0, y1)
            }
        }
        return toGeometry(out)
    }

    private fun curved(spanDeg: Float): Geometry {
        val latBands = 32
        // 180° 原来 40 段、360° 64 段；按跨度线性插值并钳在 24~64。
        val lonBands = (40f * spanDeg / 180f).toInt().coerceIn(24, 64)
        val radius = 10f
        // V2.7.4：等距柱状投影的 u=0.5 才是画面中心，且「向左看」必须对应 u 变小。
        // 旧实现让正前方（theta=0）落在 u=0，于是打开 360 视频第一眼看到的是接缝。
        // 18:2x：跨度从写死的两档改成参数。180/360 的取值与旧版逐位相同
        // （±π/2 与 ±π），所以参数化对既有片源零回归；220/270 只是多两个跨度。
        val span = Math.toRadians(spanDeg.toDouble())
        val startTheta = -span / 2
        val endTheta = span / 2
        val out = mutableListOf<Float>()

        fun point(phi: Double, theta: Double): FloatArray = floatArrayOf(
            (-radius * cos(phi) * sin(theta)).toFloat(),
            (radius * sin(phi)).toFloat(),
            (-radius * cos(phi) * cos(theta)).toFloat()
        )

        fun emit(phi: Double, theta: Double) {
            val p = point(phi, theta)
            val u = (0.5 - theta / span).toFloat()
            // 球顶 = v 1、球底 = v 0。方向反不要动这一行：动它就是内容倒像。
            val v = (phi / PI + 0.5).toFloat()
            out.add(p[0]); out.add(p[1]); out.add(p[2]); out.add(u); out.add(v)
        }

        for (lat in 0 until latBands) {
            val phi0 = -PI / 2 + PI * lat / latBands
            val phi1 = -PI / 2 + PI * (lat + 1) / latBands
            for (lon in 0 until lonBands) {
                val t0 = startTheta + (endTheta - startTheta) * lon / lonBands
                val t1 = startTheta + (endTheta - startTheta) * (lon + 1) / lonBands
                emit(phi0, t0); emit(phi1, t0); emit(phi0, t1)
                emit(phi0, t1); emit(phi1, t0); emit(phi1, t1)
            }
        }
        return toGeometry(out)
    }

    /**
     * 2.5.1-alpha10：**曲面幕**。
     *
     * 定义只有一条：**圆柱弧，圆心在眼睛**（半径 = [SCREEN_DISTANCE]，柱轴竖直）。
     * 于是幕上每一点到眼睛距离相同 —— 「边缘被透视拉长」「中间鼓」这两种平面幕的
     * 毛病在几何上就不存在，也不是靠贴图补偿糊过去的。
     *
     * 半张角 = 档位张角 / 2，所以档位说的是「左右边缘各偏多少度」，不是弧长。
     * 高度取弧长的 9/16（16:9 恒定），竖直方向是直线 —— 圆柱面在竖直方向可展，
     * 不需要加纵向分段。
     *
     * 64 段：110° 时每段 1.72°，弦与弧的矢高差 0.11 mm，肉眼与像素都看不出来；
     * 再多段只是把顶点数翻倍，不会让画面更圆。
     */
    private fun arc(spanDeg: Int, videoAspect: Float = BOX_ASPECT, radius: Float = SCREEN_DISTANCE): Geometry {
        val cols = 64
        // alpha13：弧面幕同样按画幅内接，框宽 = 弧长、框高 = 弧长 × 9/16。
        // **竖屏收的是半张角，不是高度** —— 弧面的「宽」就是弧长，减小弧长只能靠减张角；
        // 若反过来把高度拉到 10 米，观者抬头 45° 才看到顶边，那已经不是「幕」了。
        // 于是竖屏：高不变、弧长 = 高 × aspect、档位张角按比例收窄；超宽：弧长不变、高变矮。
        val a = videoAspect.coerceIn(MIN_ASPECT, MAX_ASPECT)
        val screenSize = curvedSize(spanDeg, a)
        val arcL = screenSize.width
        val halfSpan = (arcL / radius) / 2.0
        val halfH = screenSize.height / 2f
        val out = mutableListOf<Float>()

        fun phi(i: Int) = -halfSpan + 2 * halfSpan * i / cols
        fun emit(i: Int, y: Float, v: Float) {
            out.add((radius * sin(phi(i))).toFloat())
            out.add(y)
            out.add((-radius * cos(phi(i))).toFloat())
            out.add(i.toFloat() / cols)
            out.add(v)
        }

        for (i in 0 until cols) {
            // 底边 v=0、顶边 v=1，与 plane(flipV = true) 同向；绕序也与平面幕一致。
            emit(i, -halfH, 0f); emit(i + 1, -halfH, 0f); emit(i, halfH, 1f)
            emit(i, halfH, 1f); emit(i + 1, -halfH, 0f); emit(i + 1, halfH, 1f)
        }
        return toGeometry(out)
    }

    /**
     * 2.5.2-alpha15：**幕板**（画面后面那块略大的深色底）。
     *
     * 实机反馈的「像插进了天花板/地板」，中心回到视线高度后仍然能感觉到：画面本身就是
     * 一块硬边的四边形，边缘直接切在全景图的座椅/天花上，读起来像"挖了个洞"。
     * 真实的幕是**装在框上**的，所以这里补一块比画面大一圈的深色板：
     * 中心与画面严格同高（缩放时一起缩放、中心不动），只往后让 1 cm 避免 z-fighting。
     *
     * UV 全部取 (0.5,0.5)：调用方会绑一张 1×1 的深色纹理，采样到的永远是那一个像素，
     * 于是整块板就是纯色 —— 不需要为「纯色四边形」再写一套着色器。
     * 圆角/内描边/顶部高光在调用方一律按 0 传，着色器整段跳过。
     *
     * @param border 边框宽度（米），由调用方按幕宽的比例给，小幕别细到看不见、大幕别粗成电视框。
     */
    fun screenBacking(spanDeg: Int, aspect: Float, border: Float): Geometry {
        val size = screenSize(spanDeg, aspect)
        val behind = SCREEN_DISTANCE + 0.01f
        val w = size.width + border * 2f
        val h = size.height + border * 2f
        val z = -behind
        val out = mutableListOf<Float>()
        fun quad(x: Float, y: Float) = out.apply {
            add(x); add(y); add(z); add(0.5f); add(0.5f)
        }
        val l = -w / 2f; val r = w / 2f
        val b = -h / 2f; val t = h / 2f
        quad(l, b); quad(r, b); quad(l, t)
        quad(l, t); quad(r, b); quad(r, t)
        return toGeometry(out)
    }

    private fun plane(
        distance: Float,
        width: Float,
        height: Float,
        centerY: Float,
        flipV: Boolean = false
    ): Geometry {
        val left = -width / 2
        val right = width / 2
        val bottom = centerY - height / 2
        val top = centerY + height / 2
        val z = -distance
        val out = mutableListOf<Float>()
        fun emit(x: Float, y: Float, u: Float, v: Float) {
            out.add(x); out.add(y); out.add(z); out.add(u); out.add(v)
        }
        val vTop = if (flipV) 1f else 0f
        val vBottom = if (flipV) 0f else 1f
        emit(left, bottom, 0f, vBottom); emit(right, bottom, 1f, vBottom); emit(left, top, 0f, vTop)
        emit(left, top, 0f, vTop); emit(right, bottom, 1f, vBottom); emit(right, top, 1f, vTop)
        return toGeometry(out)
    }

    private fun toGeometry(values: List<Float>): Geometry {
        val buffer = ByteBuffer.allocateDirect(values.size * 4)
            .order(ByteOrder.nativeOrder()).asFloatBuffer()
        buffer.put(values.toFloatArray())
        buffer.position(0)
        return Geometry(buffer, values.size / 5)
    }
}
