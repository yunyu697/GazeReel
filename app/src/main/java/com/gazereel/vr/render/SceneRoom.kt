package com.gazereel.vr.render

import android.opengl.GLES20
import java.nio.ByteBuffer
import java.nio.ByteOrder
import com.gazereel.vr.data.RunLog
import java.nio.FloatBuffer
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** 一块几何：顶点缓冲 + 顶点数。 */
class SceneGeometry(val vertices: FloatBuffer, val vertexCount: Int)

/**
 * 2.5.1-alpha14：**环境变体**。
 *
 * 用户要的三档不是「换一套贴图」，而是**三种看片的地方**，
 * 所以差异必须落在几何上 —— 只换颜色的话三档会像同一间屋子开了三盏灯：
 *
 * - [CINEMA]：16:5x 起的影院。前墙开洞、丝绒幕框与侧幕、木地板、吸音布墙。
 * - [DARK_ROOM]：暗室。同样的洞口与厅体量，但**没有幕框、没有侧幕、没有幕头**，
 *   墙与地压到近黑 —— 只剩一块发光的幕浮在黑里。这是「极简」的正确形态：
 *   减到只剩下幕，而不是给影院刷成灰色。
 * - [ROOFTOP]：夜露天台。没有天花、没有前墙，三面女儿墙围出一块湿混凝土平台；
 *   幕挂在一副自立钢架上，背后直接是夜空与城市剪影。抬头能看见星。
 *
 * 三档共用同一套材质编号与同一份着色器（见 [GlUtils.SCENE_FRAGMENT]），
 * 依然**不引任何贴图**：木纹、毡面、混凝土、星空、窗格全部现场生成。
 *
 * ## 边界（必须写清）
 *
 * 只在 `Projection.PLANE_2D` 且「厅还在」时参与绘制（见 `VrRenderer`）。
 * 180°/360° 是相机中心的内翻球面，半径远大于房间，房间会被它整个挡住；
 * 曲面幕与 >70° 的平面幕按 alpha10 的决定整组收掉。这是几何事实，不是没做。
 */
enum class Environment(val label: String) {
    CINEMA("影院"),
    DARK_ROOM("暗室"),
    ROOFTOP("夜露天台"),

    /**
     * 2.5.1-alpha28：不搭房间，改成相机中心的一层 360° 全景底（见 [PanoSky]）。
     * 这一档没有墙、没有地板，几何是空的 —— 幕直接浮在全景里。
     */
    PANO("全景");

    companion object {
        fun of(index: Int): Environment = entries[index.coerceIn(0, entries.lastIndex)]
    }
}

object SceneRoom {

    const val STRIDE_FLOATS = 7
    const val STRIDE_BYTES = STRIDE_FLOATS * 4

    // ── 房间尺度（与 ProjectionMesh 的银幕参数必须对齐）──────────────────
    const val HALF_W = 6.0f
    const val FLOOR_Y = -1.25f
    /** 厅高的**下限**。真正的天花由幕推导（幕框顶 + [VALANCE_MIN]），见 build。 */
    private const val CEIL_Y = 2.9f
    /** 幕头（valance）至少要有这么高，否则「银幕吊在天花上」这件事看不出来。 */
    private const val VALANCE_MIN = 0.30f
    private const val BACK_Z = 12.0f
    /** 前墙略在银幕之后，避免与银幕共面打架。 */
    private const val FRONT_Z = -5.06f
    /** 幕框丝绒故意比银幕靠前 6cm，形成一圈「布包着幕」的层次。 */
    private const val FRAME_Z = -4.94f
    private const val FRAME_W = 0.28f
    /** 下幕框故意窄：要留出 0.25 米的墙裙，否则银幕看着还像插在地上。 */
    private const val FRAME_BOTTOM = 0.10f
    /** 侧幕帘宽度。从幕框外沿再往外 0.75 米，落地垂坠。 */
    private const val SIDE_CURTAIN_W = 0.75f

    // ── alpha14：天台尺度 ────────────────────────────────────────────────
    /** 女儿墙高度。1.15 m 是「站着能靠、坐着不挡视线」的常见露台高度。 */
    private const val PARAPET_H = 1.15f
    /** 城市剪影所在半径。46 m 是「隔一条街」的距离感，又不会近到看出多边形。 */
    private const val CITY_R = 46f
    /** 夜空穹半径。必须大于城市半径，否则会把城市挡住。 */
    private const val SKY_R = 60f
    /** 自立钢架的边框宽度：幕不靠墙，边框要细，否则像一块广告牌。 */
    private const val STEEL_W = 0.09f

    private const val MAT_FLOOR = 0f
    private const val MAT_WALL = 1f
    private const val MAT_CEIL = 2f
    private const val MAT_VELVET = 3f
    private const val MAT_FELT = 4f
    private const val MAT_CARPET = 5f
    private const val MAT_WET = 6f
    private const val MAT_SKY = 7f
    private const val MAT_CITY = 8f
    private const val MAT_CONCRETE = 9f
    private const val MAT_STEEL = 10f

    /**
     * 这个档位的厅高：`max(2.9, 幕框顶 + 0.30)`。
     *
     * 建造与界面共用这一处 —— 设置页第 2 页的「影厅 · 保留（天花 3.6 m）」直接读它。
     * 早先 UI 与建造各推一遍，改一边就分叉，属于同一种错误的两份抄写。
     */
    fun ceilingFor(spanDeg: Int, aspect: Float = ProjectionMesh.BOX_ASPECT): Float {
        val sy = ProjectionMesh.screenCenterY(spanDeg, curved = false, aspect = aspect)
        val top = sy + ProjectionMesh.screenSize(spanDeg, aspect).height / 2f
        return maxOf(CEIL_Y, top + FRAME_W + VALANCE_MIN)
    }

    /** 顶点累加器。三种环境共用同一套 quad / 顶点格式，避免各自抄一份 stride。 */
    private class Builder {
        val out = ArrayList<Float>(2048)

        fun v(x: Float, y: Float, z: Float) = floatArrayOf(x, y, z)

        /**
         * 一个四边形。四点按逆时针给（从法线那一侧看），拆两个三角形。
         * 法线显式给，不用叉积反推 —— 房间的面法线全部朝**房间内**，方向唯一。
         */
        fun quad(a: FloatArray, b: FloatArray, c: FloatArray, d: FloatArray, n: FloatArray, mat: Float) {
            fun emit(p: FloatArray) {
                out.add(p[0]); out.add(p[1]); out.add(p[2])
                out.add(n[0]); out.add(n[1]); out.add(n[2])
                out.add(mat)
            }
            emit(a); emit(b); emit(c)
            emit(a); emit(c); emit(d)
        }

        fun geometry(): SceneGeometry {
            val data = out.toFloatArray()
            val buffer = ByteBuffer.allocateDirect(data.size * 4)
                .order(ByteOrder.nativeOrder())
                .asFloatBuffer()
            buffer.put(data).position(0)
            return SceneGeometry(buffer, data.size / STRIDE_FLOATS)
        }
    }

    fun build(
        screenSpanDeg: Int = 70,
        aspect: Float = ProjectionMesh.BOX_ASPECT,
        env: Environment = Environment.CINEMA
    ): SceneGeometry {
        val out = Builder()
        // alpha13：洞口按**真实画幅**开，不按 16:9 上限框 —— 竖屏片源在框里内接成一块竖幕，
        // 洞口若仍按框宽开，幕两侧会各留一条黑墙缝，「幕挂在墙上」立刻变成「幕浮在洞里」。
        val screen = ProjectionMesh.screenSize(screenSpanDeg, aspect)
        val screenHalfW = screen.width / 2f
        val screenHalfH = screen.height / 2f

        // 2.5.1-alpha10：前墙洞口、幕框与天花全部由**张角**现算。
        // 幕中心由「地板 + 半高 + 墙裙」推导（见 ProjectionMesh.screenCenterY）。
        val sy = ProjectionMesh.screenCenterY(screenSpanDeg, curved = false, aspect = aspect)
        val oB = sy - screenHalfH
        val oT = sy + screenHalfH
        val oL = -screenHalfW
        val oR = screenHalfW

        /**
         * 天花高度随幕推导，**不再是常量 2.9**。
         *
         * 为什么必须推：档位换成张角后，70° 的 16:9 幕高 3.94 米，中心 1.071、顶边 3.043，
         * 幕框顶 3.323 —— 固定 2.9 的天花会被幕框直接穿出去，前墙「洞上方」那块墙
         * 的 y 范围会变成反向（洞比天花开得还高），等于那块墙不存在。
         * 所以厅跟着幕长：天花 = max(2.9, 幕框顶 + 0.30)。70° 时是 3.62 米，
         * 幕头（valance）仍有 0.30 米可封 —— 这正是「银幕吊起来」的那段垂直距离。
         */
        val ceil = ceilingFor(screenSpanDeg, aspect)

        when (env) {
            Environment.CINEMA -> buildCinema(out, screenSpanDeg, aspect, oB, oT, oL, oR, ceil)
            Environment.DARK_ROOM -> buildDarkRoom(out, oB, oT, oL, oR, ceil)
            Environment.ROOFTOP -> buildRooftop(out, oB, oT, oL, oR)
            // 全景档不搭房间：墙、地板、天花全部由那张 360 度全景图承担，
            // 这里出一份空几何，让幕直接浮在全景里。多画一块前墙就会把全景挡死。
            Environment.PANO -> Unit
        }
        return out.geometry()
    }

    /** 影院：前墙开洞 + 丝绒幕框 / 侧幕 / 幕头 + 木地板 + 吸音布墙 + 天花。 */
    private fun buildCinema(
        out: Builder,
        spanDeg: Int,
        aspect: Float,
        oB: Float,
        oT: Float,
        oL: Float,
        oR: Float,
        ceil: Float
    ) {
        val up = floatArrayOf(0f, 1f, 0f)
        val down = floatArrayOf(0f, -1f, 0f)
        val front = floatArrayOf(0f, 0f, 1f)

        // 地面（法线朝上）。整块，从银幕下沿一直到后墙。
        out.quad(
            out.v(-HALF_W, FLOOR_Y, FRONT_Z), out.v(HALF_W, FLOOR_Y, FRONT_Z),
            out.v(HALF_W, FLOOR_Y, BACK_Z), out.v(-HALF_W, FLOOR_Y, BACK_Z),
            up, MAT_FLOOR
        )
        // 天花（法线朝下）。高度由幕推导（见 build 开头），不是常量 2.9。
        out.quad(
            out.v(-HALF_W, ceil, BACK_Z), out.v(HALF_W, ceil, BACK_Z),
            out.v(HALF_W, ceil, FRONT_Z), out.v(-HALF_W, ceil, FRONT_Z),
            down, MAT_CEIL
        )
        // 后墙（法线朝 −z，朝向观众）。
        out.quad(
            out.v(HALF_W, FLOOR_Y, BACK_Z), out.v(-HALF_W, FLOOR_Y, BACK_Z),
            out.v(-HALF_W, ceil, BACK_Z), out.v(HALF_W, ceil, BACK_Z),
            floatArrayOf(0f, 0f, -1f), MAT_WALL
        )
        // 左墙（法线朝 +x）。
        out.quad(
            out.v(-HALF_W, FLOOR_Y, FRONT_Z), out.v(-HALF_W, FLOOR_Y, BACK_Z),
            out.v(-HALF_W, ceil, BACK_Z), out.v(-HALF_W, ceil, FRONT_Z),
            floatArrayOf(1f, 0f, 0f), MAT_WALL
        )
        // 右墙（法线朝 −x）。
        out.quad(
            out.v(HALF_W, FLOOR_Y, BACK_Z), out.v(HALF_W, FLOOR_Y, FRONT_Z),
            out.v(HALF_W, ceil, FRONT_Z), out.v(HALF_W, ceil, BACK_Z),
            floatArrayOf(-1f, 0f, 0f), MAT_WALL
        )

        // 前墙：按银幕尺寸开洞，四块拼出一个矩形缺口。
        out.quad(
            out.v(-HALF_W, FLOOR_Y, FRONT_Z), out.v(HALF_W, FLOOR_Y, FRONT_Z),
            out.v(HALF_W, oB, FRONT_Z), out.v(-HALF_W, oB, FRONT_Z),
            front, MAT_WALL
        )
        out.quad(
            out.v(-HALF_W, oT, FRONT_Z), out.v(HALF_W, oT, FRONT_Z),
            out.v(HALF_W, ceil, FRONT_Z), out.v(-HALF_W, ceil, FRONT_Z),
            front, MAT_WALL
        )
        out.quad(
            out.v(-HALF_W, oB, FRONT_Z), out.v(oL, oB, FRONT_Z),
            out.v(oL, oT, FRONT_Z), out.v(-HALF_W, oT, FRONT_Z),
            front, MAT_WALL
        )
        out.quad(
            out.v(oR, oB, FRONT_Z), out.v(HALF_W, oB, FRONT_Z),
            out.v(HALF_W, oT, FRONT_Z), out.v(oR, oT, FRONT_Z),
            front, MAT_WALL
        )

        // 幕框：上 / 左 / 右三边 0.28 米，**下边单独做窄**。
        //
        // 17:2x：原来四边都是 0.28。银幕抬到 0.62 之后底边离地只有 0.35 米，
        // 一条 0.28 的下幕框会把整条墙裙盖掉 —— 看上去仍然「贴着地面」。
        // 影院银幕下沿本来就是一条细窄的压边（masking），这里给 0.10，
        // 于是幕下方留出 0.25 米的真墙，银幕才有「挂在墙上」的落点。
        val fL = oL - FRAME_W
        val fR = oR + FRAME_W
        val fB = oB - FRAME_BOTTOM
        val fT = oT + FRAME_W
        out.quad(
            out.v(fL, oT, FRAME_Z), out.v(fR, oT, FRAME_Z),
            out.v(fR, fT, FRAME_Z), out.v(fL, fT, FRAME_Z), front, MAT_VELVET
        )
        out.quad(
            out.v(fL, fB, FRAME_Z), out.v(fR, fB, FRAME_Z),
            out.v(fR, oB, FRAME_Z), out.v(fL, oB, FRAME_Z), front, MAT_VELVET
        )
        out.quad(
            out.v(fL, fB, FRAME_Z), out.v(oL, fB, FRAME_Z),
            out.v(oL, fT, FRAME_Z), out.v(fL, fT, FRAME_Z), front, MAT_VELVET
        )
        out.quad(
            out.v(oR, fB, FRAME_Z), out.v(fR, fB, FRAME_Z),
            out.v(fR, fT, FRAME_Z), out.v(oR, fT, FRAME_Z), front, MAT_VELVET
        )

        // 侧幕帘：从幕框顶一直垂到地面。
        //
        // 这是「银幕挂在墙上」最直接的视觉证据 —— 两侧有垂坠的幕布落地，
        // 原来只有一圈 28cm 的框，幕布外面直接是墙，任何高度都会像一块立牌。
        // z 再往前 3cm，压住幕框外沿，避免共面打架。
        val cz = FRAME_Z - 0.03f
        out.quad(
            out.v(fL - SIDE_CURTAIN_W, FLOOR_Y, cz), out.v(fL, FLOOR_Y, cz),
            out.v(fL, fT, cz), out.v(fL - SIDE_CURTAIN_W, fT, cz), front, MAT_VELVET
        )
        out.quad(
            out.v(fR, FLOOR_Y, cz), out.v(fR + SIDE_CURTAIN_W, FLOOR_Y, cz),
            out.v(fR + SIDE_CURTAIN_W, fT, cz), out.v(fR, fT, cz), front, MAT_VELVET
        )

        // 幕头（valance）：幕框顶到天花的一条丝绒，把银幕「吊」起来。
        // 宽度收到两侧幕帘外沿，正好把前墙洞口的上半段封死，不再露出一圈墙。
        out.quad(
            out.v(fL - SIDE_CURTAIN_W, fT, cz), out.v(fR + SIDE_CURTAIN_W, fT, cz),
            out.v(fR + SIDE_CURTAIN_W, ceil, cz), out.v(fL - SIDE_CURTAIN_W, ceil, cz),
            front, MAT_VELVET
        )
    }

    /**
     * 暗室：厅体量不变，**把「厅」减到只剩洞与四面近黑的毡面**。
     *
     * 保留天花与四壁不是为了像影院，而是为了让「黑」有界 —— 只画一块幕在黑背景里，
     * 与曲面幕的暗场没有区别，也就没有「换了一个地方」的意义。
     * 洞的四边直接是墙，没有框：幕与墙齐平，边缘只靠亮度差分开。
     */
    private fun buildDarkRoom(
        out: Builder,
        oB: Float,
        oT: Float,
        oL: Float,
        oR: Float,
        ceil: Float
    ) {
        val up = floatArrayOf(0f, 1f, 0f)
        val down = floatArrayOf(0f, -1f, 0f)
        val front = floatArrayOf(0f, 0f, 1f)

        out.quad(
            out.v(-HALF_W, FLOOR_Y, FRONT_Z), out.v(HALF_W, FLOOR_Y, FRONT_Z),
            out.v(HALF_W, FLOOR_Y, BACK_Z), out.v(-HALF_W, FLOOR_Y, BACK_Z),
            up, MAT_CARPET
        )
        out.quad(
            out.v(-HALF_W, ceil, BACK_Z), out.v(HALF_W, ceil, BACK_Z),
            out.v(HALF_W, ceil, FRONT_Z), out.v(-HALF_W, ceil, FRONT_Z),
            down, MAT_FELT
        )
        out.quad(
            out.v(HALF_W, FLOOR_Y, BACK_Z), out.v(-HALF_W, FLOOR_Y, BACK_Z),
            out.v(-HALF_W, ceil, BACK_Z), out.v(HALF_W, ceil, BACK_Z),
            floatArrayOf(0f, 0f, -1f), MAT_FELT
        )
        out.quad(
            out.v(-HALF_W, FLOOR_Y, FRONT_Z), out.v(-HALF_W, FLOOR_Y, BACK_Z),
            out.v(-HALF_W, ceil, BACK_Z), out.v(-HALF_W, ceil, FRONT_Z),
            floatArrayOf(1f, 0f, 0f), MAT_FELT
        )
        out.quad(
            out.v(HALF_W, FLOOR_Y, BACK_Z), out.v(HALF_W, FLOOR_Y, FRONT_Z),
            out.v(HALF_W, ceil, FRONT_Z), out.v(HALF_W, ceil, BACK_Z),
            floatArrayOf(-1f, 0f, 0f), MAT_FELT
        )

        // 前墙四块（同影院），材质换成毡面，且不画幕框/侧幕/幕头。
        out.quad(
            out.v(-HALF_W, FLOOR_Y, FRONT_Z), out.v(HALF_W, FLOOR_Y, FRONT_Z),
            out.v(HALF_W, oB, FRONT_Z), out.v(-HALF_W, oB, FRONT_Z),
            front, MAT_FELT
        )
        out.quad(
            out.v(-HALF_W, oT, FRONT_Z), out.v(HALF_W, oT, FRONT_Z),
            out.v(HALF_W, ceil, FRONT_Z), out.v(-HALF_W, ceil, FRONT_Z),
            front, MAT_FELT
        )
        out.quad(
            out.v(-HALF_W, oB, FRONT_Z), out.v(oL, oB, FRONT_Z),
            out.v(oL, oT, FRONT_Z), out.v(-HALF_W, oT, FRONT_Z),
            front, MAT_FELT
        )
        out.quad(
            out.v(oR, oB, FRONT_Z), out.v(HALF_W, oB, FRONT_Z),
            out.v(HALF_W, oT, FRONT_Z), out.v(oR, oT, FRONT_Z),
            front, MAT_FELT
        )
    }

    /**
     * 夜露天台：没有天花、没有前墙，三面女儿墙 + 湿混凝土平台 + 自立钢架 + 星空与城市。
     *
     * 三个决定：
     * 1. **前方不设女儿墙**。幕下沿在 70° 时是 -0.90 m，而 1.15 m 的女儿墙顶在 -0.10 m，
     *    立一道前墙会把幕的下半截挡掉三分之一；天台的正确形态是「幕立在露台外沿之上」。
     * 2. **幕靠自己站着**。两根 0.09 m 的钢柱从地面顶到幕框下沿，左右各一，
     *    否则「一块悬空的幕」在 3DoF 里会读成贴图错误。
     * 3. 城市剪影与夜空是**两圈几何**，不是背景色：转头时城市会横移、星会流动，
     *    这是「在室外」与「在黑屋子里贴了一张夜景」的区别。
     */
    private fun buildRooftop(
        out: Builder,
        oB: Float,
        oT: Float,
        oL: Float,
        oR: Float
    ) {
        val up = floatArrayOf(0f, 1f, 0f)
        val front = floatArrayOf(0f, 0f, 1f)

        // 平台：湿混凝土。范围与厅一致，省掉「露台比厅大」这种无人验证的细节。
        out.quad(
            out.v(-HALF_W, FLOOR_Y, FRONT_Z), out.v(HALF_W, FLOOR_Y, FRONT_Z),
            out.v(HALF_W, FLOOR_Y, BACK_Z), out.v(-HALF_W, FLOOR_Y, BACK_Z),
            up, MAT_WET
        )

        // 三面女儿墙（左 / 右 / 后）。法线朝内。
        val pTop = FLOOR_Y + PARAPET_H
        out.quad(
            out.v(-HALF_W, FLOOR_Y, FRONT_Z), out.v(-HALF_W, FLOOR_Y, BACK_Z),
            out.v(-HALF_W, pTop, BACK_Z), out.v(-HALF_W, pTop, FRONT_Z),
            floatArrayOf(1f, 0f, 0f), MAT_CONCRETE
        )
        out.quad(
            out.v(HALF_W, FLOOR_Y, BACK_Z), out.v(HALF_W, FLOOR_Y, FRONT_Z),
            out.v(HALF_W, pTop, FRONT_Z), out.v(HALF_W, pTop, BACK_Z),
            floatArrayOf(-1f, 0f, 0f), MAT_CONCRETE
        )
        out.quad(
            out.v(HALF_W, FLOOR_Y, BACK_Z), out.v(-HALF_W, FLOOR_Y, BACK_Z),
            out.v(-HALF_W, pTop, BACK_Z), out.v(HALF_W, pTop, BACK_Z),
            floatArrayOf(0f, 0f, -1f), MAT_CONCRETE
        )

        // 自立钢架：左右立柱 + 四周细边。立柱落地，视觉上把幕「撑」起来。
        val fL = oL - STEEL_W
        val fR = oR + STEEL_W
        val fB = oB - STEEL_W
        val fT = oT + STEEL_W
        val fz = FRAME_Z
        out.quad(
            out.v(fL, FLOOR_Y, fz), out.v(fL + STEEL_W, FLOOR_Y, fz),
            out.v(fL + STEEL_W, fB, fz), out.v(fL, fB, fz), front, MAT_STEEL
        )
        out.quad(
            out.v(fR - STEEL_W, FLOOR_Y, fz), out.v(fR, FLOOR_Y, fz),
            out.v(fR, fB, fz), out.v(fR - STEEL_W, fB, fz), front, MAT_STEEL
        )
        out.quad(
            out.v(fL, oT, fz), out.v(fR, oT, fz),
            out.v(fR, fT, fz), out.v(fL, fT, fz), front, MAT_STEEL
        )
        out.quad(
            out.v(fL, fB, fz), out.v(fR, fB, fz),
            out.v(fR, oB, fz), out.v(fL, oB, fz), front, MAT_STEEL
        )
        out.quad(
            out.v(fL, fB, fz), out.v(oL, fB, fz),
            out.v(oL, fT, fz), out.v(fL, fT, fz), front, MAT_STEEL
        )
        out.quad(
            out.v(oR, fB, fz), out.v(fR, fB, fz),
            out.v(fR, fT, fz), out.v(oR, fT, fz), front, MAT_STEEL
        )

        // 城市剪影：一圈朝内的竖筒。底部压到平台以下 0.2 m，避免与女儿墙之间露天际缝。
        val cityBottom = FLOOR_Y - 0.2f
        val segs = 28
        for (i in 0 until segs) {
            val a0 = i * 2f * Math.PI.toFloat() / segs
            val a1 = (i + 1) * 2f * Math.PI.toFloat() / segs
            val x0 = cos(a0) * CITY_R
            val z0 = sin(a0) * CITY_R
            val x1 = cos(a1) * CITY_R
            val z1 = sin(a1) * CITY_R
            // 每段楼顶高度不一样：一条平顶的天际线会读成一堵围栏，
            // 高低起伏才像「隔壁还有别的楼」。5.5~14 m，hash 由段号现算（无资产）。
            val n = sin(i * 12.9898f) * 43758.5453f
            val hFrac = n - kotlin.math.floor(n)
            val cityTop = 5.5f + 8.5f * hFrac
            // 法线朝圆心（观众所在处）。
            val nx = -(cos(a0) + cos(a1)) / 2f
            val nz = -(sin(a0) + sin(a1)) / 2f
            val len = sqrt(nx * nx + nz * nz).coerceAtLeast(1e-4f)
            out.quad(
                out.v(x0, cityBottom, z0), out.v(x1, cityBottom, z1),
                out.v(x1, cityTop, z1), out.v(x0, cityTop, z0),
                floatArrayOf(nx / len, 0f, nz / len), MAT_CITY
            )
        }

        // 夜空穹：内翻半球，从地平线下 0.15R 到天顶。分环不必多 —— 颜色是连续的，
        // 星点来自片元里的方向 hash，几何只负责「有一个球」。
        val rings = 6
        val skyBottom = -0.15f
        for (i in 0 until segs) {
            val a0 = i * 2f * Math.PI.toFloat() / segs
            val a1 = (i + 1) * 2f * Math.PI.toFloat() / segs
            for (j in 0 until rings) {
                val y0 = skyBottom + (1f - skyBottom) * j / rings
                val y1 = skyBottom + (1f - skyBottom) * (j + 1) / rings
                val r0 = sqrt((1f - y0 * y0).coerceAtLeast(0f)) * SKY_R
                val r1 = sqrt((1f - y1 * y1).coerceAtLeast(0f)) * SKY_R
                val p0x = cos(a0) * r0; val p0z = sin(a0) * r0
                val p1x = cos(a1) * r0; val p1z = sin(a1) * r0
                val p2x = cos(a1) * r1; val p2z = sin(a1) * r1
                val p3x = cos(a0) * r1; val p3z = sin(a0) * r1
                val nx = -(cos(a0) + cos(a1)) / 2f
                val nz = -(sin(a0) + sin(a1)) / 2f
                val ny = -((y0 + y1) / 2f)
                val nl = sqrt(nx * nx + ny * ny + nz * nz).coerceAtLeast(1e-4f)
                out.quad(
                    out.v(p0x, y0 * SKY_R, p0z), out.v(p1x, y0 * SKY_R, p1z),
                    out.v(p2x, y1 * SKY_R, p2z), out.v(p3x, y1 * SKY_R, p3z),
                    floatArrayOf(nx / nl, ny / nl, nz / nl), MAT_SKY
                )
            }
        }
    }

    /** 给界面与日志用的一行环境描述：三种环境各自「有什么」写清楚，不写形容词。 */
    fun describe(env: Environment, spanDeg: Int, aspect: Float): String = when (env) {
        Environment.CINEMA -> String.format(
            java.util.Locale.US, "影院 · 天花 %.1f m · 幕框与侧幕", ceilingFor(spanDeg, aspect)
        )
        Environment.DARK_ROOM -> "暗室 · 无框 · 近黑毡墙"
        Environment.ROOFTOP -> "夜露天台 · 女儿墙 1.15 m · 城市 46 m · 星空"
        Environment.PANO -> "全景 · 360° 等距圆柱 · 球半径 6 m · 无房间几何"
    }
}

/** 场景绘制器：程序化几何 + Cook-Torrance。 */
class SceneRenderer {

    private var program: GlProgram? = null
    private var geometry: SceneGeometry? = null
    /** 缓存键：张角 × 画幅千分位 × 环境。任一变了，洞口、幕框与天花都得重建。 */
    private var geometryKey: Int = Int.MIN_VALUE

    /** 编译失败就不要再每帧重试 —— 每帧编译一次会把主循环拖垮。 */
    @Volatile
    private var disabled = false

    /**
     * @param screenLuma 当前画面亮度（0..1），房间的间接光跟着它走。
     *   影院里最直观的一条：画面亮，整个厅也跟着亮。
     * @param dim 2.5.1-alpha14：环境压暗系数。播放中是 0.40，暂停/开控制台回到 1.0。
     */
    fun draw(
        mvp: FloatArray,
        screenLuma: Float,
        screenSpanDeg: Int = 70,
        aspect: Float = ProjectionMesh.BOX_ASPECT,
        env: Environment = Environment.CINEMA,
        dim: Float = 1f
    ) {
        if (disabled) return
        val p = ensureProgram() ?: return
        val g = ensureGeometry(screenSpanDeg, aspect, env) ?: return
        // 空几何（全景档不搭房间）不该再往下走：FloatBuffer 上限是 0，
        // `buffer.position(3)` 会直接抛 newPosition > limit，把整帧打断。
        if (g.vertexCount <= 0) return

        // 只有这一层要前后关系：从角落看时地面、前墙、幕框会互相遮挡。
        GLES20.glEnable(GLES20.GL_DEPTH_TEST)
        GLES20.glDepthFunc(GLES20.GL_LEQUAL)
        GLES20.glDepthMask(true)

        p.use()
        GLES20.glUniformMatrix4fv(p.uniform("uMvp"), 1, false, mvp, 0)
        // 主光从银幕打过来，带一点俯角。方向是世界空间的，不随头动 —— 光钉在房间里。
        GLES20.glUniform3f(p.uniform("uLightDir"), 0.10f, 0.26f, 1.0f)
        GLES20.glUniform1f(p.uniform("uLuma"), screenLuma.coerceIn(0f, 1.5f))
        GLES20.glUniform1f(p.uniform("uDim"), dim.coerceIn(0.2f, 1f))

        val posLoc = p.attrib("aPosition")
        val nrmLoc = p.attrib("aNormal")
        val matLoc = p.attrib("aMat")
        val buffer = g.vertices

        buffer.position(0)
        GLES20.glEnableVertexAttribArray(posLoc)
        GLES20.glVertexAttribPointer(
            posLoc, 3, GLES20.GL_FLOAT, false, SceneRoom.STRIDE_BYTES, buffer
        )
        buffer.position(3)
        GLES20.glEnableVertexAttribArray(nrmLoc)
        GLES20.glVertexAttribPointer(
            nrmLoc, 3, GLES20.GL_FLOAT, false, SceneRoom.STRIDE_BYTES, buffer
        )
        buffer.position(6)
        GLES20.glEnableVertexAttribArray(matLoc)
        GLES20.glVertexAttribPointer(
            matLoc, 1, GLES20.GL_FLOAT, false, SceneRoom.STRIDE_BYTES, buffer
        )

        GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, g.vertexCount)

        GLES20.glDisableVertexAttribArray(posLoc)
        GLES20.glDisableVertexAttribArray(nrmLoc)
        GLES20.glDisableVertexAttribArray(matLoc)
        // 立刻关掉：视频与 UI 不该继承这里的深度状态。
        GLES20.glDisable(GLES20.GL_DEPTH_TEST)
    }

    private fun ensureProgram(): GlProgram? {
        program?.let { return it }
        return runCatching {
            GlProgram(Shaders.SCENE_VERTEX, Shaders.SCENE_FRAGMENT).also { program = it }
        }.getOrElse {
            // 必须留痕：GLSL 是运行时编译的，失败时画面表现只是「场景没出现」，
            // 没有这条日志就只能猜是几何问题、深度问题还是着色器问题。
            disabled = true
            RunLog.append("scene", "[场景] 着色器编译失败，本批场景不画：${it.message}")
            null
        }
    }

    /** 张角 / 画幅 / 环境变了只重建几何，不重编译着色器。 */
    private fun ensureGeometry(screenSpanDeg: Int, aspect: Float, env: Environment): SceneGeometry? {
        val aspectPermille = (aspect * 1000f).toInt()
        val key = (screenSpanDeg * 100_000 + aspectPermille) * 10 + env.ordinal
        geometry?.takeIf { geometryKey == key }?.let { return it }
        return runCatching {
            SceneRoom.build(screenSpanDeg, aspect, env).also {
                geometry = it
                geometryKey = key
            }
        }.getOrElse {
            disabled = true
            RunLog.append("scene", "[场景] 几何构建失败：${it.message}")
            null
        }
    }

    /** GL 上下文丢了就整体重来，`disabled` 也一并复位。 */
    fun release() {
        program = null
        geometry = null
        geometryKey = Int.MIN_VALUE
        disabled = false
    }
}
