package com.gazereel.vr.render

import android.content.res.AssetManager
import android.graphics.PointF
import android.graphics.SurfaceTexture
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import android.os.SystemClock
import android.view.Surface
import com.gazereel.vr.core.DistortionComposer
import com.gazereel.vr.core.Eye
import com.gazereel.vr.core.Optics
import com.gazereel.vr.core.Projection
import com.gazereel.vr.core.StereoLayout
import com.gazereel.vr.core.VrHeadsetProvider
import com.gazereel.vr.core.eyeTextureRegion
import com.gazereel.vr.data.RunLog
import com.gazereel.vr.input.SettingsRepository
import com.gazereel.vr.ui.ThemeStore
import com.gazereel.vr.ui.VrScreen
import com.gazereel.vr.ui.VrUiState
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/**
 * PRD 6.1：ExoPlayer → SurfaceTexture → 外部纹理 →（[VideoFrame] 拷成普通 2D 纹理）→ 投影几何 → 左右眼。
 * - 每眼用不同的 uEyeRegion 采样同一张 2D 纹理，实现 Mono / SBS / TAB；
 * - UI 作为独立 GL 层画在 2 米虚拟距离，世界锁定（model 固定，不跟随头部）；
 * - 亮度通过 uBrightness 只作用于视频层。
 * - alpha39 纯复刻：每眼 view / projection 全部来自官方 `LensDistortion`，两眼先渲进
 *   [DistortionComposer] 的全屏离屏纹理，再由 SDK 畸变网格合成到屏幕。
 *   **没有左右半屏直出分支，也没有开关。** 这是唯一渲染路径。
 * - 2.3.0：视频着色器不再认识 `uSTMatrix` / `samplerExternalOES`。解码器缓冲的裁剪与行序
 *   在 [VideoFrame.blit] 里一次折进画面坐标，几何 UV 逐位直用（见 [VideoFrame] 类注释的等价性证明）。
 */
class VrRenderer(
    private val headset: VrHeadsetProvider,
    private val uiLayer: VrUiLayer,
    private val settings: SettingsRepository,
    private val assets: AssetManager,
    private val stateProvider: () -> VrUiState,
    private val gazeProvider: () -> Pair<String?, Float>
) : GLSurfaceView.Renderer, SurfaceTexture.OnFrameAvailableListener {

    /** GL 线程就绪后把 Surface 交给 PlayerController.setVideoSurface()。 */
    var onGlReady: ((Surface) -> Unit)? = null

    /**
     * V2.7：GL 线程上抛出的异常会直接杀掉进程，外层 try-catch 兜不住。
     * 这里把失败收成一个回调，让 Activity 能显示原因，而不是让用户看到闪退。
     */
    var onGlError: ((Throwable) -> Unit)? = null
    @Volatile private var glFailed = false

    private val mesh = ProjectionMesh()
    private val backdrop = GlassBackdrop()
    private val stMatrix = FloatArray(16).apply { Matrix.setIdentityM(this, 0) }
    private val mvp = FloatArray(16)
    // alpha35 / 02：头锁定 UI 用「去掉姿态旋转」的 MVP；类字段复用，避免每帧分配。
    private val headLockedMvp = FloatArray(16)
    private val eyeViewTmp = FloatArray(16)
    private val frameLock = Any()

    private var videoProgram: GlProgram? = null
    private var uiProgram: GlProgram? = null
    // 2.5.2-alpha4：玻璃背板模糊。两张 1/4 纹理 + 两个 FBO，两只眼各跑一遍。
    private var blurProgram: GlProgram? = null
    private var panelBlurProgram: GlProgram? = null
    private var blurTexA = 0
    private var blurTexB = 0
    private var blurFboA = 0
    private var blurFboB = 0
    private var blurW = 0
    private var blurH = 0
    private var videoTextureId = 0
    /** 2.3.0：解码器外部纹理 → 普通 2D 帧纹理。视频着色器只认后者。 */
    private val videoFrame = VideoFrame()
    /** 片源像素尺寸，由 `PlayerController.onVideoSizeChanged` 传进来（GL 线程写读）。 */
    private var videoWidth = 0
    private var videoHeight = 0
    private var loggedMissingSize = false
    private var uiTextureId = 0
    private var surfaceTexture: SurfaceTexture? = null
    private var videoSurface: Surface? = null
    private var videoGeometry: ProjectionMesh.Geometry? = null
    // V2.19 / B5：UI 平面不再只有「居中 / 下移 / 片库」三块固定几何。
    // 舒适俯角是连续量，缓动期间每帧都在变，所以按 panelSpec 现算并按需重建。
    private var uiGeometry: ProjectionMesh.Geometry? = null
    private var uiSpec: VrUiLayer.PanelSpec? = null

    /**
     * 2.5.5-alpha6：取证口 —— 把**画出来的准星**钉到指定画布点（`gaze:x;y` 令牌）。
     *
     * 为什么非要这一条：模拟器没有陀螺仪，头姿恒定 → 准星永远在画布正中，而
     * `STAGE_X = (W − 1280·DS·K)/2` 恰好让「按 x/DS 换算」在中点等于真值。
     * 也就是说**滑块错位这个缺陷在模拟器上永远看不出来**，之前的取证全是假绿。
     * 只有准星能离开中点，`localXOf` 的效果才验得出来。正常运行恒为 null。
     */
    var debugCursor: android.graphics.PointF? = null
    /**
     * 17:6x：唤出徽标。热区在 ±38°，主画布（播放页 ±16.7°）画不到，所以单开
     * 一张 512×160 纹理 + 一个独立 quad。几何只有上和下两个，按角度缓存。
     */
    private var wakeTextureId = 0
    private val wakeGeometries = HashMap<Float, ProjectionMesh.Geometry>()
    private var lastWakeDeg: Float? = null
    private var lastWakeStep = -1
    /**
     * 2.6.0：准星（独立小 quad）。
     *
     * 原来准星画在 UI 位图里，而位图是「内容签名变了才重传」的，于是准星被钉在
     * 10fps、每格约 0.7°（`uiSignature` 里 cursor 量化到 0.1 画布单位 +
     * `nowMs / 100`）。实机观感是「转头时准星一格一格跳」。现在它有自己的
     * [VrUiLayer.CROSS_TEX] 见方的纹理与一个 6 顶点 quad：纹理只管造型
     * （环 + 心点，亮暗档变了才重传），位置每帧重建，60fps 跟手。
     *
     * [crossSig]：位置签名（量化到 1/4 画布像素）。不动时不重建几何，
     * 省下每帧一个 FloatBuffer 分配。
     * [lastCrossLight]：上传时的亮暗档。−1 = 还没传过。
     */
    private var crossTextureId = 0
    private var crossGeometry: ProjectionMesh.Geometry? = null
    private var crossSig = Int.MIN_VALUE
    private var lastCrossLight = -1
    /**
     * 2.6.0-rc4：性能自检，每 5 秒往 RunLog 写一行。
     *
     * 为什么需要：rc3 把准星从位图里拆出来之后，用户仍然报「准星移动卡顿」。
     * 那时准星已经是每帧重画的，所以剩下的可能只有两个 —— ①整帧率本身不够
     * （准星再跟手也只能跑到帧率）；②UI 位图的全量重绘把 GL 线程占住了
     * （重绘那一帧会掉帧，看起来就是「准星一顿」）。
     *
     * 这两个数只能实测，猜不出来，所以常开一行：fps、帧均耗时、UI 重绘次数
     * 与它自己的画/传耗时、以及准星真正被画的帧数（用来确认四顶点路径确实在跑，
     * 而不是被 `crosshairVisible` 挡掉）。
     *
     * 开销：每帧两个 ++、每 5 秒一次字符串拼接。可以忽略。
     */
    private var perfFrames = 0
    private var perfCrossFrames = 0
    private var perfUiRedraws = 0
    private var perfUiRenderMs = 0.0
    private var perfUiUploadMs = 0.0
    private var perfSinceMs = 0L
    /**
     * 2.5.1-alpha28：360° 全景环境底 —— 2.5.2-alpha13 起它是**唯一**的环境层
     * （四档环境各对应一张图，见 `Environment`）。
     */
    private val pano = PanoSky(assets)
    private var lastProjection: Projection? = null
    private var lastFovDegrees: Int? = null
    private var lastScreenSpanDeg: Int = -1
    private var lastScreenCurved: Boolean = false
    /** 2.5.1-alpha14：环境变了要留一条日志。 */
    private var lastEnvironment: Int = -1
    /**
     * 环境压暗的缓动量：0 = 全亮（暂停 / 开控制台），1 = 压到 40%（播放中）。
     * 每帧按固定比例逼近目标，约 0.3 秒完成；不按 dt 算，慢机上只会更缓、不会跳。
     */
    private var dimMix: Float = 0f
    private var lastFisheyeFov: Int = -1
    private var lastFisheyeCircle: Int = -1
    private var lastFisheyeAspectPermille: Int = -1
    // 19:2x：全画幅开关换的是**另一种网格**（矩形 vs 圆盘），漏进重建判定就不是「差一点」，
    // 而是整幅几何不换 —— 圆盘把全画幅片子的四角留黑，且边缘被拉成条纹。
    private var lastFisheyeFullFrame: Boolean? = null
    private var lastLayout: com.gazereel.vr.core.StereoLayout? = null
    /**
     * 2.5.2-alpha11：当前幕面的物理尺寸（米）。圆角裁切要按米算（见 GlUtils 的
     * `uCornerR` 注释），而尺寸本来只在重建几何那一段算过一次 —— 存下来，
     * 绘制时不再自己按张角+画幅重算一遍（两处各算一份迟早分叉）。
     * 0 表示这一帧没有幕面（球面 / 180 / 鱼眼），圆角整套跳过。
     */
    private var screenWidthM: Float = 0f
    private var screenHeightM: Float = 0f
    /**
     * 2.5.2-alpha15：**幕板**。画面后面那块比画面大一圈的深色板（见 `ProjectionMesh.screenBacking`）。
     * 只在「平面 2D 幕」有；曲面幕与球面/鱼眼没有直边可框，留空。
     */
    private var backingGeometry: ProjectionMesh.Geometry? = null
    /** 幕板用的 1×1 深色纹理；几何里 UV 全取 (0.5,0.5)，采到的永远是这一像素。 */
    private var backingTextureId = 0
    private var loggedStMatrix = false
    private var width = 1
    private var height = 1
    @Volatile private var frameAvailable = false

    // V2.31：UI 位图的脏标记与上次上传时间，见 [uiSignature]。
    private var lastUiKey = 0
    private var lastUiUploadMs = 0L

    // 惰性解析放在 GL 线程上：Provider 的 distortionComposer() 只是造一个不碰 GL
    // 的薄对象，真正的 FBO 与 SDK 畸变渲染器在它自己的 beginFrame 里分配。
    private var composer: DistortionComposer? = null

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        try {
            // C5：GL 上下文重建时，上一轮的 FBO / 纹理 / SDK DistortionRenderer
            // 全部作废。这里已经在 GL 线程上，正好按约定释放，下一帧按需重建。
            composer?.release()
            GLES20.glDisable(GLES20.GL_CULL_FACE)       // 内翻球面需要双面可见
            GLES20.glEnable(GLES20.GL_BLEND)
            // Canvas 的 ARGB_8888 是预乘 alpha，混合因子用 ONE 避免边缘二次变暗。
            GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA)
            GLES20.glClearColor(0.031f, 0.067f, 0.118f, 1f)

            videoTextureId = GlUtils.createExternalTexture()
            // 2.3.0：GL 上下文重建后旧 FBO / 帧纹理已随上下文失效，先忘掉 id 再按新尺寸重建。
            videoFrame.forget()
            if (videoWidth > 0 && videoHeight > 0) videoFrame.ensureSize(videoWidth, videoHeight)
            // 15:0x：纹理按 2 倍分辨率分配，与 VrUiLayer 的 TEX_SCALE 对齐。
            // 分配尺寸写死小一点的话，texSubImage2D 传更大的位图会直接失败（GL_INVALID_VALUE），
            // 表现是整块 UI 变成上一帧残留 —— 这条必须和位图尺寸一起改。
            uiTextureId = GlUtils.createUiTexture(
                VrUiLayer.W * VrUiLayer.TEX_SCALE,
                VrUiLayer.H * VrUiLayer.TEX_SCALE
            )
            videoProgram = GlProgram.video()
            uiProgram = GlProgram(Shaders.UI_VERTEX, Shaders.UI_FRAGMENT)
            wakeTextureId = GlUtils.createUiTexture(VrUiLayer.WAKE_W, VrUiLayer.WAKE_H)
            // 2.6.0：准星独立纹理。上下文重建后上一轮的上传也作废，
            // `lastCrossLight` 归位，下一帧按当前亮暗档重传一次。
            crossTextureId = GlUtils.createUiTexture(VrUiLayer.CROSS_TEX, VrUiLayer.CROSS_TEX)
            lastCrossLight = -1
            crossSig = Int.MIN_VALUE
            surfaceTexture = SurfaceTexture(videoTextureId).apply {
                setOnFrameAvailableListener(this@VrRenderer)
            }
            videoSurface = Surface(surfaceTexture)
            backdrop.setup()
            onGlReady?.invoke(videoSurface!!)
        } catch (t: Throwable) {
            failGl(t)
        }
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        this.width = width
        this.height = height
    }

    override fun onDrawFrame(gl: GL10?) {
        if (glFailed) {
            // 已经失败过就只清屏，不再每帧重复抛异常。
            // 若异常发生在 SDK 链的 beginFrame 与 endFrame 之间，离屏 FBO 还绑着，
            // 不先解绑，清屏就清进纹理、屏幕停在上一帧。
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            return
        }
        try {
            drawFrame()
        } catch (t: Throwable) {
            failGl(t)
        }
    }

    private fun fmt(v: Float): String = String.format(java.util.Locale.US, "%.3f", v)

    /**
     * 把瞳距换算成投影矩阵上的水平光轴位移（离轴视锥）。
     *
     * ## 为什么改 `proj[8]`
     *
     * 标准透视投影里 `clip.x = m[0]·x + m[8]·z + m[12]·w`、`clip.w = -z`，于是
     * `ndc.x = -m[0]·x/z - m[8]`。取视轴上的点（x=0）就是 `ndc.x = -m[8]`，
     * 也就是说 **`m[8]` 本身就是光轴在近平面上的归一化偏移**。给它加一个量，
     * 整幅画面就在视口里整体平移，而视场角、透视关系、深度全都不变 —— 这正是
     * 「光轴转一点」的等价写法，也是纸盒里瞳距偏大/偏小时该发生的事。
     *
     * ## 为什么不用相机平移
     *
     * 旧实现是每眼相机沿 x 挪 ±IPD/2。片源铺在半径 10 的球面上，62→75mm 只挪
     * 6.5mm，对应视差 `atan(0.0065/10) ≈ 0.04°` —— 数学上正确、肉眼上等于没有。
     * 这也是 `Optics` KDoc 里记着的那次事故。
     *
     * ## 符号与幅度
     *
     * `Optics.eyeShiftDeg` 约定「正 = 光轴朝屏幕右侧转 = 画面内容向左移」，左眼取正、
     * 右眼取负，于是调大瞳距时两幅画面各自向外分开。
     *
     * 视轴上的点 `x=0` 有 `ndc.x = -m[8]`，所以 **`m[8]` 增大 = ndc.x 减小 = 内容左移**，
     * 与 `Optics` 的正号约定同向 —— 这也是这里用 `+=` 而不是 `-=` 的原因。
     * （第一版写成 `-=`，被 `tools/check_ipd_shift.py` 抓出来：那样左眼内容会右移，
     * 两幅向内聚拢，正好与「调大瞳距要分开」相反。）
     *
     * `m[0] = 1 / tan(halfFovX)`，反解出 `tan(halfFovX)` 后，把角度偏移折算成
     * 近平面上的 ndc 偏移量。偏移上限由 `Optics.MAX_SHIFT_DEG`（9°）夹住。
     */
    private fun applyIpdShift(eye: Eye, projection: FloatArray) {
        val deg = Optics.eyeShiftDeg(eye == Eye.LEFT, settings.current.ipdMm)
        if (deg == 0f) return
        val m0 = projection[0]
        // m[0] 必为正且有限；SDK 换过参数导致异常时宁可不偏移，也不要画出歪画面。
        if (m0 <= 1e-6f) return
        val tanHalfFovX = 1f / m0
        val ndcShift = (Math.tan(Math.toRadians(deg.toDouble())) / tanHalfFovX).toFloat()
        projection[8] += ndcShift
    }

    private fun drawFrame() {
        val state = stateProvider()
        val ipdMeters = settings.current.ipdMm / 1_000f

        // 真机定档：settings 里改了玻璃的三个变量，这里每 0.7 秒收一次（release 包是空操作）。
        GlassTune.maybeRefresh()

        // 2026-12-05：玻璃背板。要在 UI 合成之前抓，本帧的 `render()` 才用得上；
        // 内部自己按渲染器分档节流，非播放态直接把背板置空（片库页不该透出上一部片子）。
        if (state.screen == VrScreen.PLAYER && videoFrame.textureId != 0) {
            backdrop.update(videoFrame.textureId, state.format)
            uiLayer.backdrop = backdrop.bitmap
        } else {
            uiLayer.backdrop = null
        }

        if (frameAvailable) {
            synchronized(frameLock) { frameAvailable = false }
            surfaceTexture?.updateTexImage()
            surfaceTexture?.getTransformMatrix(stMatrix)
            // 真机排查用：ST 矩阵若不是单位矩阵，说明解码器把画面放进了更大的纹理缓冲。
            // 2.3.0 起它只在 [VideoFrame.blit] 里用一次，记下来仍然有用：换片源时对方向不上，
            // 这一行能直接看出是「缓冲带裁剪」还是「几何建错」。
            if (!loggedStMatrix) {
                loggedStMatrix = true
                RunLog.append(
                    "gl",
                    "ST矩阵 x=(${fmt(stMatrix[0])},${fmt(stMatrix[1])}) " +
                        "y=(${fmt(stMatrix[4])},${fmt(stMatrix[5])}) " +
                        "平移=(${fmt(stMatrix[12])},${fmt(stMatrix[13])})"
                )
            }
            copyFrame()
        }

        // 18:2x：fov 与银幕宽度也参与几何重建。少了这两条，220/270 手选后
        // 网格仍是旧跨度、调幕宽后前墙洞口仍是旧尺寸 —— 参数「存了没生效」。
        val fovDeg = state.format.fov.degrees
        val screenSpanDeg = settings.current.screenSpanDeg
        val screenCurved = settings.current.screenCurved
        // 19:0x：鱼眼张角与画面圆也算几何输入 —— 它们改的是 UV 反算，不重建网格就不生效。
        // 28:2x：按片覆盖优先（用户在 VR 里为这部片子调过的值），没调过才用全局默认。
        val fisheyeFov = state.format.fisheyeFovDeg ?: settings.current.fisheyeFovDeg
        val fisheyeCircle = state.format.fisheyeCirclePercent ?: settings.current.fisheyeCirclePercent
        // 19:1x：圆度补偿要按**该眼区域**的像素宽高比算（SBS 取半幅、TAB 取半高）。
        // 尺寸来自片库条目，可能比 format 晚到，所以它也必须进重建判定。
        val fisheyeAspect = state.eyeAspect()
        val aspectPermille = (fisheyeAspect * 1000f).roundToInt()
        val fisheyeFullFrame = state.format.fisheyeFullFrame ?: settings.current.fisheyeFullFrame
        if (lastProjection != state.format.projection || lastLayout != state.format.layout ||
            lastFovDegrees != fovDeg || lastScreenSpanDeg != screenSpanDeg ||
            lastScreenCurved != screenCurved ||
            lastFisheyeFov != fisheyeFov || lastFisheyeCircle != fisheyeCircle ||
            lastFisheyeAspectPermille != aspectPermille ||
            lastFisheyeFullFrame != fisheyeFullFrame) {
            videoGeometry = mesh.build(
                state.format.projection, fovDeg, screenSpanDeg, screenCurved,
                fisheyeFov, fisheyeCircle, fisheyeAspect, fisheyeFullFrame,
                // alpha13：同一个「该眼区域宽高比」既是鱼眼的圆度补偿，也是 2D 幕的画幅。
                // 复用而不是再算一遍 —— 两处各算一份迟早会分叉（幕对上了、圆被拉扁）。
                videoAspect = fisheyeAspect
            )
            lastProjection = state.format.projection
            lastLayout = state.format.layout
            // 幕板：只在平面 2D 幕上做。边框按幕宽 3% 给（40° 约 11 cm、70° 约 21 cm），
            // 下限 8 cm —— 小幕上细到看不见就等于没做，大幕上再粗就成了电视机框。
            backingGeometry = if (state.format.projection == Projection.PLANE_2D && !screenCurved) {
                val border = (ProjectionMesh.screenWidth(screenSpanDeg) * 0.03f).coerceAtLeast(0.08f)
                mesh.screenBacking(screenSpanDeg, fisheyeAspect, border)
            } else {
                null
            }
            lastFovDegrees = fovDeg
            lastScreenSpanDeg = screenSpanDeg
            lastScreenCurved = screenCurved
            lastFisheyeFov = fisheyeFov
            lastFisheyeCircle = fisheyeCircle
            lastFisheyeAspectPermille = aspectPermille
            lastFisheyeFullFrame = fisheyeFullFrame
            // 真机排查用：正前方（网格 u=0.5, v=0.5）落在纹理的哪个坐标。
            // SBS 应该是左眼 (0.25, 0.5)、右眼 (0.75, 0.5)——即各取半幅的中心；
            // 如果是 (0.5, 0.5)，说明每眼取半幅根本没生效，视点就落在两幅的接缝上。
            val left = state.format.eyeTextureRegion(Eye.LEFT)
            val right = state.format.eyeTextureRegion(Eye.RIGHT)
            // alpha13：把**真实幕面**写进日志 —— 「自适应到底生效没有」不能靠看图猜，
            // 竖屏应当量到一块窄幕（宽 < 高）、实张角小于档位；16:9 应与 alpha12 逐位相同。
            //
            // **全景片没有幕**：180/360/220/270 是绕眼的内翻球面、鱼眼是反畸变圆盘，
            // 它们不吃「幕张角」。这里原来不分投影一律印「幕 X×Y m」，180° 片会印出
            // 一块并不存在的幕 —— 日志里出现假数字比不印更糟，所以非 2D 一律显式写明。
            val screenAspect = state.screenAspect()
            val screenSize = if (screenCurved) ProjectionMesh.curvedSize(screenSpanDeg, screenAspect)
                             else ProjectionMesh.screenSize(screenSpanDeg, screenAspect)
            val actualSpan = if (screenCurved) {
                // 弧面的「宽」是弧长，张角 = 弧长 / 半径；平面幕才有 tan 关系。
                (Math.toDegrees((screenSize.width / ProjectionMesh.SCREEN_DISTANCE).toDouble())).toFloat()
            } else {
                ProjectionMesh.spanOfScreen(screenSpanDeg, screenAspect)
            }
            // alpha11：幕面尺寸留给绘制用（圆角按米算）。
            val isPlane = state.format.projection == Projection.PLANE_2D
            screenWidthM = if (isPlane) screenSize.width else 0f
            screenHeightM = if (isPlane) screenSize.height else 0f
            val screenText = if (isPlane) {
                "幕 ${"%.2f".format(screenSize.width)}×${"%.2f".format(screenSize.height)} m " +
                    "实张角 ${"%.1f".format(actualSpan)}° " +
                    (if (screenCurved) "曲面" else "平面") + " "
            } else {
                "无幕面（${state.format.projection.name} 铺在球面/圆盘上，档位不参与） "
            }
            RunLog.append(
                "gl",
                "几何 ${state.format.projection}/${state.format.layout}/${state.format.fov.name} " +
                    "跨度 ${fovDeg ?: 0}° 幕张角 ${screenSpanDeg}° " +
                    screenText +
                    "鱼眼 ${fisheyeFov}°/圆 ${fisheyeCircle}%/眼画幅 " +
                    "${"%.2f".format(fisheyeAspect)}/" +
                    (if (fisheyeFullFrame) "全画幅" else "圆形") + " " +
                    "每眼区域 左=(${fmt(left.xScale)},${fmt(left.xOffset)}) " +
                    "右=(${fmt(right.xScale)},${fmt(right.xOffset)}) " +
                    "正前方采样 左=(${fmt(0.5f * left.xScale + left.xOffset)}," +
                    "${fmt(0.5f * left.yScale + left.yOffset)}) " +
                    "右=(${fmt(0.5f * right.xScale + right.xOffset)}," +
                    "${fmt(0.5f * right.yScale + right.yOffset)}) · " +
                    "STx=${fmt(stMatrix[0])} STdx=${fmt(stMatrix[12])}" +
                    // alpha11：圆角要能在日志里核到具体数，不能只在截图上「看着像」。
                    if (isPlane) " 圆角 ${"%.2f".format(screenWidthM * CORNER_FRAC)} m" +
                        "（稿 46/1280 = ${"%.2f".format(CORNER_FRAC * 100)}%）" +
                        " 内描边 设计 ${"%.1f".format(screenWidthM * EDGE_FRAC * 1000f)} mm（不足两像素时抬到两设备像素）" else ""
            )
        }

        val (gazeId, gazeProgress) = gazeProvider()        // V2.14：光标画在真实视线落点上，由这里算好交给绘制层——
        // 绘制层拿不到头部姿态，而准星钉在画布正中正是「定位不准」的根源。
        // 2.5.5-alpha6：取证口透传进图层（图层自己也要知道「准星是钉住的」）。
        uiLayer.debugCursor = debugCursor
        val cursor = debugCursor ?: uiLayer.gazePoint(headset.headRotation(), state)
        // V2.31：UI 是 1024×512 的 ARGB_8888，全量 render + texSubImage2D 每帧要
        // 重画并上传 2MB。看片时画面几乎不变，这笔开销却每帧都在，直接挤占解码
        // 与 SMB 读取的时间。改成「内容签名 + 静止时最多 10fps」按需上传：签名一变
        // 立刻更新（按钮、格式、消息、准星都不延迟），静止时靠 100ms 量化时间
        // 推动淡出动画，200ms 兜底刷新。
        val nowMs = SystemClock.elapsedRealtime()
        // 2.6.0-rc4：性能自检的窗口计数，见 [perfFrames]。放在这里是因为
        // nowMs 已经取到，且这一行之后就是本帧真正的活儿。
        perfFrames++
        if (crossGeometry != null) perfCrossFrames++
        if (perfSinceMs == 0L) perfSinceMs = nowMs
        if (nowMs - perfSinceMs >= 5_000L) {
            val span = nowMs - perfSinceMs
            val redraws = perfUiRedraws
            val detail = if (redraws > 0) {
                " 重绘${redraws}次/画${"%.1f".format(perfUiRenderMs / redraws)}ms" +
                    "/传${"%.1f".format(perfUiUploadMs / redraws)}ms"
            } else ""
            RunLog.append(
                "perf",
                "fps=${"%.1f".format(perfFrames * 1000f / span)}" +
                    " 帧均=${"%.1f".format(span.toFloat() / perfFrames)}ms" +
                    detail +
                    " 准星${perfCrossFrames}/${perfFrames}帧"
            )
            perfSinceMs = nowMs
            perfFrames = 0
            perfCrossFrames = 0
            perfUiRedraws = 0
            perfUiRenderMs = 0.0
            perfUiUploadMs = 0.0
        }
        val uiKey = uiSignature(state, gazeId, gazeProgress)
        // 12-09：转储待落盘时必须继续重画，否则静态浮层（瞳距胶囊）签名不变、
        // 一帧都不再 produce，maybeSave 永远等不到 due 之后的那一次调用，
        // 落盘就只剩一个准星。只在调试通道生效，正常观看不受影响。
        if (uiKey != lastUiKey || nowMs - lastUiUploadMs >= UI_MAX_INTERVAL_MS ||
            uiLayer.animating() || UiDump.active()
        ) {
            lastUiKey = uiKey
            lastUiUploadMs = nowMs
            val t0 = SystemClock.elapsedRealtimeNanos()
            val uiBitmap = uiLayer.render(state, gazeId, gazeProgress, cursor)
            val t1 = SystemClock.elapsedRealtimeNanos()
            if (UiDump.active()) UiDump.maybeSave(uiBitmap)
            GlUtils.uploadBitmap(uiTextureId, uiBitmap)
            val t2 = SystemClock.elapsedRealtimeNanos()
            // 这两个耗时会包含缓冲/纹理撑住 GL 线程的时间，正是「准星一顿」的候选来源。
            perfUiRedraws++
            perfUiRenderMs += (t1 - t0) / 1_000_000.0
            perfUiUploadMs += (t2 - t1) / 1_000_000.0
        }

        // beginFrame 必须在 glClear 之前——清的是离屏纹理，不是屏幕；
        // 顺序反了会拿上一帧的合成结果当底。
        val activeComposer = distortion()
        activeComposer.flatView = debugFlatView
        val targets = activeComposer.beginFrame(width, height)
        if (targets == null) {
            // SDK 畸变链这一帧没起来：解绑可能已绑定的离屏 FBO，跳过本帧。
            // alpha39 没有备用渲染路径，失败原因由 SdkDistortionComposer 记进日志。
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
            return
        }
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)
        val panel = uiLayer.panelSpec(state)
        // 缓动期间朝向每帧都在变；量化到 1 毫弧度（约 0.06°），避免 24 帧各建一次 FloatBuffer。
        // V2.19c：姿态确认卡会把整块平面转到候选方向，所以 yaw 也要参与比较。
        // alpha35 / 02：头锁定层的朝向恒为 (0,0)，几何只建一次，不再随姿态重建。
        val specKey = if (panel.headLocked) {
            VrUiLayer.PanelSpec(panel.width, panel.height, 0f, 0f, headLocked = true)
        } else {
            VrUiLayer.PanelSpec(
                panel.width, panel.height,
                Math.round(panel.yaw * 1000f) / 1000f,
                Math.round(panel.pitch * 1000f) / 1000f
            )
        }
        if (uiSpec != specKey) {
            uiSpec = specKey
            uiGeometry = mesh.uiQuad(specKey.yaw, specKey.pitch, specKey.width, specKey.height)
        }

        // 2.6.0：准星几何（见 [crossTextureId] 的注释）。
        //
        // 基准取的是 [specKey] —— 用来建 uiGeometry 的那份**已量化**的平面参数，
        // 不是原始的 `panel`：准星要贴在同一帧真正画出去的那块平面上，用原始值
        // 会在缓动期间与面板差半步（准星看着「浮在按钮外」）。
        // 位置量化到 1/4 画布像素（约 0.04°）：肉眼无差，静止时省掉每帧的顶点缓冲分配。
        //
        // 取证件（`UiDump.active()`）期间让位：那时 `VrUiLayer.render()` 会把准星
        // 画进位图（对稿证据链不变），这里再画一遍就是同一张图上两个准星。
        val crossPoint =
            if (!UiDump.active() && uiLayer.crosshairVisible(state, cursor)) cursor else null
        val crossKey = if (crossPoint == null) {
            -1
        } else {
            ((crossPoint.x * 4f).toInt() shl 16) xor (crossPoint.y * 4f).toInt()
        }
        if (crossKey != crossSig) {
            crossSig = crossKey
            crossGeometry = crossPoint?.let { p ->
                mesh.crossQuad(
                    specKey.yaw, specKey.pitch, specKey.width, specKey.height,
                    p.x / VrUiLayer.W, p.y / VrUiLayer.H,
                    size = VrUiLayer.CROSS_PX.toFloat() / VrUiLayer.W * specKey.width
                )
            }
        }
        // 纹理只管造型：环色跟亮暗档走，一场观看里最多重传两次。
        if (crossPoint != null) {
            val light = if (VrTheme.mode == VrTheme.MODE_LIGHT) 1 else 0
            if (light != lastCrossLight) {
                lastCrossLight = light
                GlUtils.uploadBitmap(crossTextureId, uiLayer.renderCrosshair())
            }
        }

        // 17:6x：唤出徽标。热区离「当前内容正前方」±75°~±81°（中心 ±78°），
        // 主画布画不到那里，所以单独一个 quad，中心挂在热区方向、距眼 2 米。
        // 轴由 uiLayer.wakeAxisDeg(state) 按投影现算（影院 = 银幕中心），
        // 必须与命中区注册用同一个函数，这里不写死数字、也不另算银幕仰角。
        // 纹理在循环外上传一次（两只眼共用），进度量化到 2% 再上传 ——
        // 1024×64×4B = 256KB，每帧都传会白烧带宽。
        val wakeDeg = when (gazeId) {
            "wakeConsoleUp" -> uiLayer.wakeUpDeg(state)
            "wakeConsoleDown" -> uiLayer.wakeDownDeg(state)
            else -> null
        }
        val wakeGeometry: ProjectionMesh.Geometry?
        if (wakeDeg != null) {
            wakeGeometry = wakeGeometries.getOrPut(wakeDeg) {
                mesh.uiQuad(
                    0f,
                    Math.toRadians(wakeDeg.toDouble()).toFloat(),
                    VrUiLayer.WAKE_QUAD_W,
                    VrUiLayer.WAKE_QUAD_H
                )
            }
            val step = (gazeProgress.coerceIn(0f, 1f) * 50f).toInt()
            if (wakeDeg != lastWakeDeg || step != lastWakeStep) {
                lastWakeDeg = wakeDeg
                lastWakeStep = step
                GlUtils.uploadBitmap(wakeTextureId, uiLayer.renderWakeBadge(gazeProgress))
            }
        } else {
            wakeGeometry = null
            lastWakeDeg = null
            lastWakeStep = -1
        }

        // 2.5.1-alpha14：环境变体 + 播放时压暗。
        //
        // 压暗的判据只有「播放中」一条：暂停、拖进度、开控制台都会回到 1.0 —— 那些时刻
        // 用户是在看厅，不是在看电影。0.40 是用户给的数（压暗到 40%），缓动只是让
        // 起播/暂停那一下不闪，不改变稳态值。
        // 2.5.2-alpha1：**画的是「这一刻在用的那一档」，不是「存的那一档」**。
        // 厅收起时存的偏好可能是影院，但画面里只有全景；设置页那张卡现在也按
        // `VrSettings.envInView` 显示「全景」。三处（卡片值、可点性、这里铺什么）
        // 从此读同一个派生量，再也不会出现「卡片说影院、背后是全景」。
        val env = settings.current.envInView
        if (env.ordinal != lastEnvironment) {
            lastEnvironment = env.ordinal
            RunLog.append(
                "gl",
                "环境 → ${env.label} · ${PanoSky.labelOf(Environment.panoFor(env, settings.current.panoIndex))}"
            )
        }
        // 2.10.3：**暗场的判据是「用户的播放意图」，不是「画面这一刻有没有在走」**。
        //
        // 原来取 `state.playing`（ExoPlayer 的 isPlaying）。它每次 seek 都会短暂变 false
        // —— `seekTo` 要重新填缓冲，`isPlaying` 跟着抖一下。而 dimMix 每帧插值 0.12，
        // 抖动会被放大成一段可见的过渡：2D 银幕背后那张全景底先亮回来再暗下去，
        // 用户看到的就是「调进度条时背景亮度会闪」。
        //
        // 缓冲不是暂停：用户按了播放，意图就没变。`wantPlay` 恰好是这个语义
        // （19:2x 就为这件事从 `playing` 里分出来的），而拖动进度条全程它都是 true
        // —— 闪的源头被掐掉，暂停/播完仍照常亮回来。
        dimMix += ((if (state.wantPlay) 1f else 0f) - dimMix) * 0.12f
        // 2.5.2-alpha15：大张角时环境再压一档。
        //
        // 中心回到眼高后，60°/70° 的画面下沿必然低过全景图里的地平线（几何必然，
        // 见 `ProjectionMesh.screenBelowFloor`）。厅若还亮着，画面那条硬边就会读成
        // 「从地板上挖了个口」；压暗后观众的注意力在画面上，边界退成一块深色幕板。
        // 只压环境，画面本身不吃这一档（画面亮度仍是用户设置的 `uBrightness`）。
        val spanDim = when {
            !state.playing -> 1f
            screenSpanDeg >= 70 -> 0.70f
            screenSpanDeg >= 60 -> 0.78f
            else -> 1f
        }
        // 2.5.2-alpha30：整屏暗幕必须压在**全景自己**身上。
        //
        // 佩戴确认那份稿写的是 `.mask{inset:0;background:#0b0c10}` —— 整屏暗幕。
        // 但 UI 层在 VR 里不是一块铺满眼睛的贴图：它由 `mesh.uiQuad(...)` 贴成
        // **舞台窗口那么大**的一块四边形（VrUiLayer.W×H 对应面板那一块）。
        // 于是 `drawArmPrompt` 里那条 `drawRect(0,0,W,H)` 只会把**窗口内**压暗，
        // 窗口外（画面上下两条）还是全景原样 —— 实机帧逐行量得出来：有幕/无幕
        // 同姿态比值，y=300 是 0.62、y=120 是 0.99、y=900 是 0.97。
        // 所以整屏暗幕不能画在 UI 上，要直接压环境：这里把 envDim 乘一档。
        val armDim = if (!state.gazeArmed) 0.30f else 1f
        val envDim = (1f - 0.60f * dimMix) * spanDim * armDim

        for (eye in listOf(Eye.LEFT, Eye.RIGHT)) {
            val viewport = targets.viewportOf(eye)
            GLES20.glViewport(viewport[0], viewport[1], viewport[2], viewport[3])
            val params = headset.eyeParams(eye)
            // 15:5x：把用户瞳距接回渲染，这是「瞳距能拖、画面不动」的正解。
            //
            // 接入 Cardboard SDK 时，Provider 的 eyeParams 注释写明「眼位、FOV、IPD 全由
            // LensDistortion 按纸盒参数给出，接口上连 aspect / ipdMeters 都不再传」——
            // 于是 Optics 里那套离轴视锥（连同注释「上一版为什么界面能拖、画面一点变化都没有」）
            // 写完就再没被调用过。用户设置里的 ipdHalfMm 只能改 UI 数字和日志文本，
            // 渲染端一次都没读，所以「有 UI、调了没效果」。
            //
            // 修法不动三件套：SDK 给的投影矩阵照样用，只在它上面叠一个水平 skew，
            // 等价于把光轴转一个角（这正是纸盒里「画面要落到镜片中心」的几何含义，
            // 与物体远近无关，所以对 180° 球面和 2D 银幕都成立）。
            applyIpdShift(eye, params.projectionMatrix)
            Matrix.multiplyMM(mvp, 0, params.projectionMatrix, 0, params.viewMatrix, 0)
            // alpha35 / 02：头锁定 UI 去掉姿态旋转，只留眼位平移（IPD 视差不变）；
            // 世界锁定 UI 与视频共用 mvp。
            val uiMvpMatrix: FloatArray = if (panel.headLocked) {
                val eyeX = if (eye == Eye.LEFT) -ipdMeters / 2f else ipdMeters / 2f
                Matrix.setLookAtM(eyeViewTmp, 0, eyeX, 0f, 0f, eyeX, 0f, -1f, 0f, 1f, 0f)
                Matrix.multiplyMM(headLockedMvp, 0, params.projectionMatrix, 0, eyeViewTmp, 0)
                headLockedMvp
            } else {
                mvp
            }

            // 16:5x：影院形态。场景层插在视频之前，只在 2D 银幕时画 ——
            // 180°/360° 是相机中心的内翻球面，半径远大于房间，房间会被它整个挡住。
            // `screenLuma` 用亮度设置当代理：画面调亮，厅里的间接光跟着亮，
            // 这是「坐在厅里看幕」和「贴脸看一块板」之间最容易察觉的差别。
            //
            // 2.5.1-alpha10：暗场只有**一个判据**（`ProjectionMesh.isImmersive`）——
            // 曲面，或平面幕大于 70°。曲面幕圆心在眼、绕着脸铺开，本来就装不进
            // 一个矩形洞口；平面幕到 90° 已是 10×5.6 米、幕框顶 5.15 米，再让厅跟着
            // 长高就只是自欺。两种情形一律把厅、幕框、幕帘整组抽掉，画面落在纯黑里。
            // 2.5.1-alpha29：**厅收起时也铺全景底**。
            // alpha28 只把全景挂在「环境 == 全景」这一档上，而环境卡在厅收起时是禁用的
            //（`enabled = hallKept`），默认又是「曲面 70°」= 厅收起 —— 于是新装/没进设置
            // 切档的人看到的就是一片纯黑（用户 2026-12-07 的原话：“背景是黑的”）。
            // 现在的判据：只要这一帧不画厅（曲面 / >70°），背景就交给全景；
            // 画厅的帧仍走程序化房间，全景档例外 —— 全景档本来就没有房间。
            // 2.5.2-alpha1：这句「不画厅」不再自己算一遍 `isImmersive`，改由
            // `envInView` 承担（见上面 `val env`）；两处各算一次就是上一版错位的来源。
            val plane = state.format.projection == Projection.PLANE_2D
            // 2.5.1-alpha29：**片库也算「有背景的界面」**。
            // 片库没有片子，`state.format` 是默认的 360° 球面，可这块面板背后本来就该是环境底
            // —— 设计稿 `.win` 是半透明压在环境上的（alpha26 量到的「板底色比稿亮 18~20」
            // 正是因为应用背后是纯黑垫底）。所以「要不要画底」不看投影，看**这一屏有没有视频在铺满视野**：
            // 片库没有 → 总有底；播放页只有 2D 片才有方向可谈，360/180 的球面把背景全挡住了。
            val wantBackdrop = plane || state.screen == VrScreen.LIBRARY
            // 2.5.2-alpha13：**四档环境都是全景**，这里只剩一条路 —— 铺球面。
            // 原来这里分「全景档铺图 / 其余档铺程序化房间」，房间那一支就是实机报的
            // 「一片糊、太假」的来源，整组删掉（连同 SceneRoom 与它的着色器）。
            if (wantBackdrop) {
                pano.draw(
                    mvp,
                    dim = envDim,
                    index = Environment.panoFor(env, settings.current.panoIndex),
                    // 亮暗两档各有一张图：日间走 assetLight，夜间走 asset。缺亮版时两档
                    // 是同一张（`assetLight` 缺省等于 `asset`），不会出现空屏。
                    light = state.look == com.gazereel.vr.ui.ThemeStore.LIGHT
                )
            }

            // 2.3.0：只在帧纹理就绪时画视频。纹理没分配（尺寸未到 / 分配失败）时不画 ——
            // 画了只会拿到一张空的采样结果，屏幕上是一片纯色，看起来像「渲染坏了」。
            // alpha6：再加一道「只在播放屏画」。原来只判断纹理分配过，而退出播放后纹理
            // 一直留着（`forget()` 只在 onSurfaceCreated 调用），于是从播放退回片库时，
            // 最后一帧会继续画在半透明面板背后——实测空片库页背后杵着一张定格的测试网格。
            if (state.screen == VrScreen.PLAYER && videoFrame.textureId != 0) videoGeometry?.let { geometry ->
                // 2.5.2-alpha11：幕面圆角。四个角要"透"出后面的环境，所以这一段**必须在
                // 混合打开的状态下画** —— 本帧此前混合是关的（Cardboard 的 beginFrame 会重置），
                // 直接用 GL_ONE / 1-SRC_ALPHA 那套预乘约定会让半透明的角比周围亮一档，
                // 这里临时换成标准 alpha 混合，画完立刻还原成"关"。
                // 先取程序再开混合：`?: return@let` 若发生在 glEnable 之后，
                // 混合状态就被留在"开"上，下一眼的场景会按 alpha 混一遍。
                val prog = videoProgram ?: return@let
                GLES20.glEnable(GLES20.GL_BLEND)
                GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)
                // 2.5.2-alpha15：**先画幕板，再画画面** —— 画面永远压在板上，板只在四周
                // 露出一圈深色边。这一步不解掉「画面压地」（那是几何必然），解的是「画面像
                // 从场景里挖了个洞」：有框的幕读起来是挂着的屏幕，无框的硬边读起来是缺口。
                backingGeometry?.let { bg ->
                    ensureBackingTexture()
                    if (backingTextureId != 0) {
                        drawGeometry(
                            program = prog,
                            geometry = bg,
                            samplerUnit = GLES20.GL_TEXTURE0,
                            bindTexture = {
                                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, backingTextureId)
                            },
                            samplerName = "uVideo",
                            beforeDraw = { program ->
                                // 整块板 = 一个像素的颜色：不裁角、不描边、不加高光、不吃亮度与缩放。
                                GLES20.glUniform4f(program.uniform("uEyeRegion"), 0f, 0f, 1f, 1f)
                                GLES20.glUniform1f(program.uniform("uBrightness"), 1f)
                                GLES20.glUniform2f(program.uniform("uPlaneSize"), 0f, 0f)
                                GLES20.glUniform1f(program.uniform("uCornerR"), 0f)
                                GLES20.glUniform1f(program.uniform("uEdgeW"), 0f)
                                GLES20.glUniform1f(program.uniform("uGlowH"), 0f)
                                GLES20.glUniform1f(program.uniform("uContentZoom"), 1f)
                            }
                        )
                    }
                }
                drawGeometry(
                    program = prog,
                    geometry = geometry,
                    samplerUnit = GLES20.GL_TEXTURE0,
                    bindTexture = { GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, videoFrame.textureId) },
                    samplerName = "uVideo",
                    beforeDraw = { program ->
                        GLES20.glUniform4fv(
                            program.uniform("uEyeRegion"), 1,
                            state.format.eyeTextureRegion(eye).toFloatArray(), 0
                        )
                        // UI 层不吃这个系数（它画在同一张画布上，但只由窗口背光影响）。
                        // 2.10.3：**画面亮度读 VR 自己那一档**（`vrBrightness`），不是手机页的 App 亮度。
                        //
                        // 这里原来读 `settings.brightness` —— 那是手机端「App 亮度」那条滑块的值。
                        // 2.9.11 把 VR 内的亮度拆成独立一档 `vrBrightness`（进 VR 即接管窗口），
                        // 而着色器这一行没跟着改：VR 里拖亮度条，只有窗口背光在变，
                        // **画面的增益纹丝不动**。背光压低只让整屏变灰，高光区的绝对亮度几乎不掉，
                        // 用户的原话是「UI 能看到明显亮度变化，但视频画面的亮度变化很小」。
                        //
                        // 基准取 100（VR 亮度档的满档）：100 → 1.0 不改色，调暗按比例落到 0.20，
                        // 调亮封顶 1.20（再高就只剩过曝的白）。
                        GLES20.glUniform1f(
                            program.uniform("uBrightness"),
                            (settings.current.vrBrightness / 100f).coerceIn(0.20f, 1.20f)
                        )
                        // alpha11：圆角半径（米）+ 幕面尺寸（米）。球面 / 180 / 鱼眼没有幕面，
                        // screenWidthM 是 0 —— 着色器见到 0 就整段跳过，不吃任何分支。
                        GLES20.glUniform2f(
                            program.uniform("uPlaneSize"), screenWidthM, screenHeightM
                        )
                        GLES20.glUniform1f(
                            program.uniform("uCornerR"),
                            if (screenWidthM > 0f) screenWidthM * CORNER_FRAC else 0f
                        )
                        // alpha12：稿 `.win::after` 的内描边。1.6px / 1280 换算成米；
                        // 两套停靠档照抄稿的两个分支 —— 亮色主题那条更亮（.95 起），
                        // 不是把暗色那一组按比例提亮，暗场里 .68 起的高光会糊成一片白。
                        GLES20.glUniform1f(
                            program.uniform("uEdgeW"),
                            if (screenWidthM > 0f) screenWidthM * EDGE_FRAC else 0f
                        )
                        val edgeLit = state.look == ThemeStore.LIGHT
                        if (edgeLit) {
                            GLES20.glUniform4f(program.uniform("uEdgeStops"), 0.95f, 0.55f, 0.75f, 0.30f)
                            GLES20.glUniform2f(program.uniform("uEdgePos"), 0.40f, 0.60f)
                        } else {
                            GLES20.glUniform4f(program.uniform("uEdgeStops"), 0.68f, 0.26f, 0.38f, 0.08f)
                            GLES20.glUniform2f(program.uniform("uEdgePos"), 0.37f, 0.57f)
                        }
                        // alpha13：稿 `.win::before` 顶部玻璃高光。三态由取证开关选，
                        // 0 关（发版默认）/ 1 稿面 19.44% / 2 收窄 8%。停靠点照稿的两个分支：
                        // 暗 `.10@0 → .025@46%`、亮 `.72@0 → .20@46%`，都收在 100% 归零。
                        val glowMode = debugTopGlow
                        val glowH = when (glowMode) {
                            1 -> screenHeightM * GLOW_FRAC
                            2 -> screenHeightM * GLOW_FRAC_NARROW
                            else -> 0f
                        }
                        GLES20.glUniform1f(
                            program.uniform("uGlowH"),
                            if (screenWidthM > 0f) glowH else 0f
                        )
                        val glowLit = state.look == ThemeStore.LIGHT
                        val glowA0 = when {
                            glowMode == 2 && glowLit -> 0.60f
                            glowMode == 2 -> 0.06f
                            glowLit -> 0.72f
                            else -> 0.10f
                        }
                        val glowA1 = when {
                            glowMode == 2 && glowLit -> 0.16f
                            glowMode == 2 -> 0.015f
                            glowLit -> 0.20f
                            else -> 0.025f
                        }
                        GLES20.glUniform2f(program.uniform("uGlowStops"), glowA0, glowA1)
                        if (glowMode != lastGlowMode) {
                            lastGlowMode = glowMode
                            RunLog.append(
                                "gl",
                                "高光诊断 mode=$glowMode loc=${program.uniform("uGlowH")} " +
                                    "H=$glowH a0=$glowA0 a1=$glowA1 幕=${screenWidthM}×${screenHeightM}"
                            )
                        }
                        // 18:2x：内容远近感只在球面生效。2D 银幕已经由「银幕宽度」
                        // 调张角，再叠一层 UV 缩放会变成裁画面，两个设置互相打架。
                        // 19:0x：鱼眼同理，而且更硬 —— 鱼眼的 UV 是投影反算出来的，
                        // 再乘一次缩放会把采样点推到画面圆的**外面**，那圈黑角会被卷进来，
                        // 边缘出现一个月牙形黑洞。鱼眼的取景只由「张角 + 画面圆」决定。
                        GLES20.glUniform1f(
                            program.uniform("uContentZoom"),
                            if (state.format.projection == Projection.PLANE_2D ||
                                state.format.projection == Projection.FISHEYE) 1f
                            else settings.current.contentScalePercent / 100f
                        )
                    }
                )
                GLES20.glDisable(GLES20.GL_BLEND)
            }

            // 2.5.2-alpha1：**UI 是唯一带半透明的层，混合必须在这里重新声明**。
            // Cardboard 的 DistortionRenderer.beginFrame() 会重置 GL 状态（关混合），
            // onSurfaceCreated 里那次 glEnable 只在建上下文时生效 —— 于是 UI 位图里
            // 所有 alpha 在 (0,1) 之间的像素（面板外侧的投影、圆角抗锯齿边、浮条柔和边）
            // 都被当成不透明像素直接写进帧缓冲：rgb 是预乘后的 0 → **纯黑**。
            // 用户看到的「片库背面一圈黑框」就是这条：不是谁故意画的黑边，是 52% 黑
            // 的 box-shadow 丢了 alpha。实测（起居厅全景，亮墙 100,92,81 作底）：
            // 关掉混合时投影环是 (0,0,0) 且宽 46px；开机前 dump 里同一位置 alpha 只有 65/255。
            // 2.5.2-alpha4：**先糊背景，再叠面板**。
            //
            // 顺序不能反：CSS 的 backdrop-filter 是把「背后那块」先模糊掉，再由面板的
            // rgba(128,128,128,.26) 盖上去；若先画面板半透明底再模糊，糊的是「合成后的
            // 像素」，背景的细节已经被 26% 底折射过一次，观感会钝成一层灰雾。
            // 遮罩只吃面板本人（`panelShape` 由绘制端每帧记录），quad 四周留白保持清晰。
            val shape = uiLayer.panelShape
            val geometry = uiGeometry
            if (shape != null && geometry != null) {
                val fboId = IntArray(1)
                GLES20.glGetIntegerv(GLES20.GL_FRAMEBUFFER_BINDING, fboId, 0)
                blurBackdropForPanel(
                    fboId[0], viewport[0], viewport[1], viewport[2], viewport[3],
                    shape, geometry, uiMvpMatrix
                )
            }

            GLES20.glEnable(GLES20.GL_BLEND)
            GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA)
            uiGeometry?.let { geometry ->
                drawGeometry(
                    program = uiProgram ?: return@let,
                    geometry = geometry,
                    samplerUnit = GLES20.GL_TEXTURE0,
                    bindTexture = { GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, uiTextureId) },
                    samplerName = "uUi",
                    mvpMatrix = uiMvpMatrix
                )
            }

            // 2.6.0：准星压在 UI 之上 —— 同一个程序、同一份 mvp，只换一张纹理。
            // 每帧都在画（几何已经跟着姿态更新过），所以它不再是 10fps 的一格一格。
            crossGeometry?.let { geometry ->
                val program = uiProgram ?: return@let
                drawGeometry(
                    program = program,
                    geometry = geometry,
                    samplerUnit = GLES20.GL_TEXTURE0,
                    bindTexture = {
                        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, crossTextureId)
                    },
                    samplerName = "uUi",
                    mvpMatrix = uiMvpMatrix
                )
            }

            // 17:6x：唤出徽标压在 UI 之上（它只在控制台淡出时出现，此时主画布上没有
            // 别的可点元素）。用同一个 UI 程序与同一份 mvp，只是另一张纹理。
            wakeGeometry?.let { geometry ->
                val program = uiProgram ?: return@let
                drawGeometry(
                    program = program,
                    geometry = geometry,
                    samplerUnit = GLES20.GL_TEXTURE0,
                    bindTexture = {
                        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, wakeTextureId)
                    },
                    samplerName = "uUi",
                    mvpMatrix = uiMvpMatrix
                )
            }
        }
        // 两眼都画完了才合成；只画一只眼就合成会在另一侧读到旧像素。
        activeComposer.endFrame()
        GlUtils.checkError("onDrawFrame")
    }

    /**
     * 2.3.0：新帧到达后把它从外部纹理拷进普通 2D 纹理。
     *
     * **尺寸来源**：`PlayerController.onVideoSizeChanged` → [setVideoSize]（经 `queueEvent` 落到 GL 线程）。
     * 若那一枪没来（个别容器/硬解路径），先按 1920×1080 分配并把这件事记进日志 ——
     * UV 是归一化的，尺寸估错只影响清晰度，不影响几何；但**必须留下证据**，
     * 否则「画面有点糊」会被当成渲染问题查半天。
     */
    private fun copyFrame() {
        var w = videoWidth
        var h = videoHeight
        if (w <= 0 || h <= 0) {
            if (!loggedMissingSize) {
                loggedMissingSize = true
                RunLog.append("gl", "片源尺寸未回报，帧纹理暂按 1920×1080 分配")
            }
            w = 1920
            h = 1080
        }
        if (videoFrame.ensureSize(w, h)) videoFrame.blit(videoTextureId, stMatrix)
    }

    /**
     * 片源像素尺寸（**必须在 GL 线程调用**，VrActivity 用 `queueEvent` 投递）。
     * 尺寸变化会触发帧纹理重分配；同一部片子重复回报相同值是一次整数比较，不做任何事。
     */
    fun setVideoSize(width: Int, height: Int) {
        if (width <= 0 || height <= 0) return
        if (width == videoWidth && height == videoHeight) return
        videoWidth = width
        videoHeight = height
        videoFrame.ensureSize(width, height)
    }

    /**
     * 2.5.2-alpha4：**玻璃背板的真模糊**。
     *
     * 设计稿面板是 `background: rgba(128,128,128,.26)` + `backdrop-filter: blur(40px) saturate(1.5)`。
     * 应用只做了 26% 的底，没有 blur —— 于是背景（厅 / 全景 / 视频）以**清晰**形态透上来。
     * 同一套坐标、同一套颜色，看着也不像稿，差的就是这一层：玻璃是模糊出来的，不是调出来的。
     *
     * 做法（每只眼、每帧，全部在 GL 里）：
     * 1. 把该眼当前帧缓冲 `glBlitFramebuffer` 到 1/4 尺寸的 A（线性采样顺带先降一次采样）；
     * 2. A → B 跑水平 9 tap，B → A 跑垂直 9 tap，重复两轮（σ 相当于 untouched 的 2·√2）；
     * 3. 用面板圆角遮罩（`VrUiLayer.panelShape`，画布坐标）把这层模糊贴回原帧缓冲，
     *    之后 UI 纹理照旧叠在上面 —— 面板的 26% 底是**画在模糊之上的**，与 CSS 语义一致。
     *
     * 为什么遮罩要精确到面板本身而不是整个 quad：quad 四周还有 20~40 画布像素的留白，
     * 连留白一起糊会露出一个「模糊的方框」，比不糊更假。
     */
    private fun blurBackdropForPanel(
        srcFbo: Int,
        vx: Int, vy: Int, vw: Int, vh: Int,
        shape: VrUiLayer.PanelShape,
        geometry: ProjectionMesh.Geometry,
        mvpUi: FloatArray
    ) {
        val program = blurProgram ?: GlProgram.blur().also { blurProgram = it }
        val panelProgram = panelBlurProgram ?: GlProgram.panelBlur().also { panelBlurProgram = it }
        ensureBlurTargets(vw, vh)
        // 取证开关：0 = 整段跳过（与 alpha3 的行为一致，用来做同机差分）。
        // 负数 = 诊断态：遮罩涂品红，用来判断「pass 没画下来」还是「纹理是空的」。
        val gain = debugBlurScale
        if (gain == 0f) return

        // 1/4 缓冲尺寸对齐到 4 的倍数，避免每帧因奇偶抖动重分配。
        val qw = blurW
        val qh = blurH
        if (qw <= 0 || qh <= 0) return

        GLES30.glBindFramebuffer(GLES30.GL_READ_FRAMEBUFFER, srcFbo)
        GLES30.glBindFramebuffer(GLES30.GL_DRAW_FRAMEBUFFER, blurFboA)
        GLES30.glBlitFramebuffer(
            vx, vy, vx + vw, vy + vh,
            0, 0, qw, qh,
            GLES20.GL_COLOR_BUFFER_BIT, GLES20.GL_LINEAR
        )
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, blurFboA)

        GLES20.glDisable(GLES20.GL_BLEND)
        GLES20.glViewport(0, 0, qw, qh)
        // 一次性诊断：blit 是否被拒（ES3 的 glBlitFramebuffer 不允许缩放，src/dst 矩形
        // 尺寸必须一致 —— 这里正是「1200×1080 → 300×270」，若模拟器严格实现就是
        // GL_INVALID_OPERATION，A 纹理里全是未定义内容）。只记一次，别刷爆日志。
        if (!blurDiagShown) {
            blurDiagShown = true
            RunLog.append(
                "gl",
                "模糊诊断: rect=${shape.left},${shape.top},${shape.right},${shape.bottom} " +
                    "r=${shape.radius} 视口=${vw}×${vh} 1/4=${qw}×${qh} " +
                    "blitErr=0x${Integer.toHexString(GLES20.glGetError())} srcFbo=$srcFbo"
            )
        }
        program.use()
        GLES20.glUniform1i(program.uniform("uSrc"), 0)

        // 目标 σ 照设计稿实数值来：`.win` 是 `blur(34px) saturate(1.45)`，窗口宽 1280。
        // 也就是说模糊半径 = 窗口宽的 34/1280 = 2.66%。应用里片库面板宽 824 画布 px
        // 对应同一个 1280 窗口 ⇒ σ_canvas = 824 × 2.66% ≈ 21.9 画布 px。
        // 换到 1/4 缓冲：1 画布 px = vw/1024 屏幕 px，1 个 1/4 纹理 px = 4 屏幕 px。
        // 一次 9 tap（步长 s）的 σ = 1.689·s；跑两轮 H/V（4 次 1 维）⇒ σ = 3.378·s。
        val sigmaCanvas = 824f * (34f / 1280f) * kotlin.math.abs(gain)
        val sigmaQuarter = (sigmaCanvas * (vw.toFloat() / VrUiLayer.W.toFloat()) / 4f)
            .coerceIn(1.5f, 12f)
        val step = sigmaQuarter / 3.378f
        val stepU = step / qw
        val stepV = step / qh

        for (round in 0 until 2) {
            // H：A → B
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, blurFboB)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, blurTexA)
            GLES20.glUniform2f(program.uniform("uStep"), stepU, 0f)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, 3)

            // V：B → A
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, blurFboA)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, blurTexB)
            GLES20.glUniform2f(program.uniform("uStep"), 0f, stepV)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, 3)
        }

        // 贴回原帧缓冲：只改面板矩形内的像素。
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, srcFbo)
        GLES20.glViewport(vx, vy, vw, vh)
        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFuncSeparate(
            GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA,
            GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA
        )
        drawGeometry(
            program = panelProgram,
            geometry = geometry,
            samplerUnit = GLES20.GL_TEXTURE0,
            bindTexture = { GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, blurTexA) },
            samplerName = "uBlur",
            mvpMatrix = mvpUi,
            beforeDraw = { p ->
                GLES20.glUniform2f(p.uniform("uEyeOrigin"), vx.toFloat(), vy.toFloat())
                GLES20.glUniform2f(p.uniform("uEyeSize"), vw.toFloat(), vh.toFloat())
                GLES20.glUniform2f(p.uniform("uCanvas"), VrUiLayer.W.toFloat(), VrUiLayer.H.toFloat())
                GLES20.glUniform4f(
                    p.uniform("uRect"),
                    shape.left, shape.top, shape.right, shape.bottom
                )
                GLES20.glUniform1f(p.uniform("uRadius"), shape.radius)
                GLES20.glUniform1f(p.uniform("uAlpha"), 1f)
                GLES20.glUniform1f(p.uniform("uSaturate"), 1.45f)
                GLES20.glUniform1f(p.uniform("uDiagTint"), if (gain < 0f) 1f else 0f)
            }
        )
    }

    private var blurDiagShown = false

    /**
     * 2.5.2-alpha15：幕板用的 1×1 深色纹理（#090A0D）。
     *
     * 不为「纯色四边形」另写一套着色器：视频那支的 UV 与圆角/描边/高光都能被参数关掉，
     * 把 UV 钉在 (0.5,0.5)、采一张 1×1 图，出来的就是纯色。少一支程序，少一处状态漂移。
     */
    private fun ensureBackingTexture() {
        if (backingTextureId != 0) return
        val ids = IntArray(1)
        GLES20.glGenTextures(1, ids, 0)
        backingTextureId = ids[0]
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, backingTextureId)
        val px = ByteBuffer.allocateDirect(4).order(ByteOrder.nativeOrder())
        px.put(9.toByte()).put(10.toByte()).put(13.toByte()).put(255.toByte())
        px.position(0)
        GLES20.glTexImage2D(
            GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, 1, 1, 0,
            GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, px
        )
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_NEAREST)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_NEAREST)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        RunLog.append("gl", "幕板纹理就绪 1×1 #090A0D tex=$backingTextureId")
    }

    /** 惰性分配 1/4 模糊缓冲（A/B 两张纹理 + 两个 FBO）。尺寸变化时重建。 */
    private fun ensureBlurTargets(vw: Int, vh: Int) {
        val w = (vw / 4).coerceAtLeast(8)
        val h = (vh / 4).coerceAtLeast(8)
        if (w == blurW && h == blurH) return
        releaseBlurTargets()
        blurW = w
        blurH = h
        val texIds = IntArray(2)
        GLES20.glGenTextures(2, texIds, 0)
        blurTexA = texIds[0]
        blurTexB = texIds[1]
        for (id in texIds) {
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, id)
            GLES20.glTexImage2D(
                GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, w, h, 0,
                GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null
            )
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        }
        val fboIds = IntArray(2)
        GLES20.glGenFramebuffers(2, fboIds, 0)
        blurFboA = fboIds[0]
        blurFboB = fboIds[1]
        for (i in 0..1) {
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fboIds[i])
            GLES20.glFramebufferTexture2D(
                GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D,
                if (i == 0) blurTexA else blurTexB, 0
            )
        }
        RunLog.append("gl", "玻璃模糊缓冲 $w×$h（视口 ${vw}×${vh}，1/4）")
    }

    private fun releaseBlurTargets() {
        if (blurFboA != 0 || blurFboB != 0) {
            val f = intArrayOf(blurFboA, blurFboB)
            GLES20.glDeleteFramebuffers(2, f, 0)
            blurFboA = 0
            blurFboB = 0
        }
        if (blurTexA != 0 || blurTexB != 0) {
            val t = intArrayOf(blurTexA, blurTexB)
            GLES20.glDeleteTextures(2, t, 0)
            blurTexA = 0
            blurTexB = 0
        }
        blurW = 0
        blurH = 0
    }

    /**
     * 惰性装配 SDK 畸变链（GL 线程）。Provider 造的是不碰 GL 的薄对象，
     * 真正的 FBO / DistortionRenderer 在首次 beginFrame 里分配。
     * alpha39 起没有「装配失败就直出」这条旁路：失败直接抛给 onDrawFrame 的 failGl。
     */
    private fun distortion(): DistortionComposer =
        composer ?: headset.distortionComposer().also { composer = it }

    /**
     * V2.31：只取真正会出现在 UI 位图里的字段，并把高频量量化：
     * 播放进度按秒、倒计时/淡出按 50ms、准星按 1/10 画布、凝视进度按 5%。
     *
     * 不能直接用 `state.hashCode()`：主线程 tick 会更新 positionMs / lastActivityMs，
     * 那样签名每帧都变，脏标记等于没做。反过来也不能只做纯时间节流——
     * 用户选中一个按钮、弹出一条消息都必须当帧生效，等 100ms 会被感觉成「不跟手」。
     */
    private fun uiSignature(
        state: VrUiState,
        gazeId: String?,
        progress: Float
    ): Int {
        var h = state.screen.ordinal
        h = 31 * h + state.overlay.ordinal
        // 18:2x：设置页第 2 页与两个新数值都必须进签名，否则改了值纹理不重绘。
        h = 31 * h + state.settingsPage
        h = 31 * h + state.settings.screenSpanDeg
        h = 31 * h + (if (state.settings.screenCurved) 1 else 0)
        // 2.5.1-alpha14：环境卡上的名字要跟着换，不进签名就会「点了、画面变了、字没变」。
        h = 31 * h + state.settings.environment
        h = 31 * h + state.settings.contentScalePercent
        // 19:0x：鱼眼张角与画面圆也会画在第 2 页卡片上（还有预设高亮），
        // 不进签名就会「点了 + 图像不动、数字要等退出重进才变」。
        // 28:2x：按片覆盖也算签名 —— 切到另一部片子覆盖值不同，字要跟着变。
        h = 31 * h + (state.format.fisheyeFovDeg ?: state.settings.fisheyeFovDeg)
        h = 31 * h + (state.format.fisheyeCirclePercent ?: state.settings.fisheyeCirclePercent)
        // 19:2x：全画幅开关会改第 2 页的画面圆数值显示（改成「不计」）与说明句。
        h = 31 * h + (if (state.format.fisheyeFullFrame ?: state.settings.fisheyeFullFrame) 1 else 0)
        h = 31 * h + (state.refusal?.key?.hashCode() ?: 0)
        // 19:1x：第 2 页要显示「眼画幅 2.00:1 · 已按短边补偿」，尺寸是入库后才有的，
        // 不进签名就会出现「补偿生效了、那行字还写着 1.00:1」。
        h = 31 * h + (state.eyeAspect() * 1000f).toInt()
        // alpha14：幕面画幅另有一条兜底路径（尺寸未到时按 16:9），也要进签名。
        h = 31 * h + (state.screenAspect() * 1000f).toInt()
        h = 31 * h + state.page
        h = 31 * h + state.selectedIndex
        h = 31 * h + state.format.hashCode()
        h = 31 * h + state.suggestedFormat.hashCode()
        h = 31 * h + (state.message?.hashCode() ?: 0)
        // 2.1.0：错误卡第二行按错误类型变（解码超限 / 网络 / 文件损坏），
        // 不进签名就会出现「换了错误类型、卡片还是上一句建议」。
        h = 31 * h + (state.errorHint?.hashCode() ?: 0)
        h = 31 * h + (state.feedback?.hashCode() ?: 0)
        h = 31 * h + (state.postureCandidate?.hashCode() ?: 0)
        h = 31 * h + (state.postureRemainingMs / 100L).hashCode()
        // V2.38：倒计时按 100ms 量化（秒数每 1 秒变一次，弧每 100ms 走一格），
        // 「稳住了 / 还在动」与「已调整 N°」也必须进签名，否则文案要等兜底刷新才变。
        h = 31 * h + (state.alignCountdown?.let {
            listOf(it.remainingMs / 100L, it.movedDeg.toLong(), if (it.steady) 1L else 0L)
                .hashCode()
        } ?: 0)
        h = 31 * h + state.consoleVisible.hashCode()
        h = 31 * h + state.gazeArmed.hashCode()
        h = 31 * h + state.items.size
        // 20:2x：「本机解不了」集合是后台探测后才填的，items.size 那时早就不变了。
        // 不进签名，纹理不会重传，角标会一直不出现（17:6x 踩过同类的坑）。
        h = 31 * h + state.unsupportedKeys.hashCode()
        h = 31 * h + state.stacks.size
        h = 31 * h + (state.activeStack?.hashCode() ?: 0)
        h = 31 * h + state.cabinetsOpen.hashCode()
        h = 31 * h + state.cabinet.hashCode()
        h = 31 * h + state.settings.hashCode()
        h = 31 * h + state.subtitles.size
        h = 31 * h + state.currentTitle.hashCode()
        h = 31 * h + state.durationMs.hashCode()
        h = 31 * h + state.playing.hashCode()
        // 19:2x：键形看 wantPlay、板顶多一行「缓冲中」、进度条多一段缓冲 ——
        // 三者都必须进签名，否则纹理停在旧帧上，改了半天看不见。
        // 缓冲位置按 1% 量化：它每 500ms 都在长，逐毫秒入签名会让纹理白白重传。
        h = 31 * h + state.wantPlay.hashCode()
        h = 31 * h + state.buffering.hashCode()
        // 2.6.0-rc6：播放进度与缓冲只在控制台可见时才画在界面上。以前无条件计入签名，
        // 于是「收起控制台安心看片」每秒仍要重绘一次整张位图（真机 86ms），画面每秒顿一下。
        if (state.consoleVisible) {
            h = 31 * h + (state.positionMs / 1000L).hashCode()
            h = 31 * h + if (state.durationMs > 0L) {
                (state.bufferedMs * 100L / state.durationMs).toInt()
            } else 0
        }
        h = 31 * h + state.progress.size
        h = 31 * h + (gazeId?.hashCode() ?: 0)
        h = 31 * h + (progress * 20f).toInt()
        // 2.6.0-rc6：下面两行原作是为了让「准星动了」把位图重传一遍，可 2.6.0-rc3
        // 起准星已拆成独立 quad（crossQuad + crossTextureId），位图里根本不画它；
        // 而 nowMs/100 让签名每 100ms 必变。真机实测这两行的代价是：每帧都重绘
        // 2048×1152 整张 UI 位图（单次 86ms），fps 被钉死在 11，独立 quad 形同没做。
        // gazeId 仍然在签名里，凝视悬停换控件照样会重绘，删掉不影响任何视觉。
        return h
    }

    private fun drawGeometry(
        program: GlProgram,
        geometry: ProjectionMesh.Geometry,
        samplerUnit: Int,
        bindTexture: () -> Unit,
        samplerName: String,
        mvpMatrix: FloatArray = mvp,
        beforeDraw: (GlProgram) -> Unit = {}
    ) {
        program.use()
        GLES20.glActiveTexture(samplerUnit)
        bindTexture()
        GLES20.glUniform1i(program.uniform(samplerName), 0)
        GLES20.glUniformMatrix4fv(program.uniform("uMvp"), 1, false, mvpMatrix, 0)
        beforeDraw(program)

        val positionLoc = program.attrib("aPosition")
        val uvLoc = program.attrib("aTexCoord")
        val buffer = geometry.vertices
        buffer.position(0)
        GLES20.glEnableVertexAttribArray(positionLoc)
        GLES20.glVertexAttribPointer(positionLoc, 3, GLES20.GL_FLOAT, false, STRIDE, buffer)
        buffer.position(3)
        GLES20.glEnableVertexAttribArray(uvLoc)
        GLES20.glVertexAttribPointer(uvLoc, 2, GLES20.GL_FLOAT, false, STRIDE, buffer)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, geometry.vertexCount)
        GLES20.glDisableVertexAttribArray(positionLoc)
        GLES20.glDisableVertexAttribArray(uvLoc)
    }

    override fun onFrameAvailable(surfaceTexture: SurfaceTexture?) {
        synchronized(frameLock) { frameAvailable = true }
    }

    /** GL 线程上的失败只报一次，之后停止绘制，避免每帧刷同一条错误。 */
    private fun failGl(t: Throwable) {
        if (glFailed) return
        glFailed = true
        android.util.Log.e("CardboardVr.GL", "GL 渲染失败", t)
        onGlError?.invoke(t)
    }

    /**
     * C5 / V2.32：**必须在 GL 线程调用**（VrActivity 用 `queueEvent` 投递）。
     * SDK 的 DistortionRenderer.close() 与 FBO / 纹理删除都要求上下文有效，
     * 挂到主线程那条 [release] 上会在部分机型上留下 GL 资源或直接报错。
     * 置空 composer，下一帧由 distortion() 重新装配（GL 上下文重建时必须）。
     */
    fun releaseGl() {
        runCatching { composer?.release() }
            .onFailure {
                RunLog.append("gl", "[SDK] GL 资源释放异常：${it.message}")
            }
        // 2.3.0：帧纹理与 FBO 是自建 GL 资源，必须在这里显式删；忘掉尺寸，
        // 让下一次上下文重建按片源重新分配。
        runCatching { videoFrame.release() }
        videoWidth = 0
        videoHeight = 0
        loggedMissingSize = false
        // 环境层的程序与贴图随 GL 上下文一起丢弃，重建时 ensureXxx 会重新生成。
        pano.release()
        // 2.5.2-alpha4：玻璃模糊的 1/4 纹理与 FBO 同理，随上下文丢弃。
        runCatching { releaseBlurTargets() }
        blurProgram = null
        panelBlurProgram = null
        composer = null
    }

    fun release() {
        surfaceTexture?.setOnFrameAvailableListener(null)
        videoSurface?.release()
        surfaceTexture?.release()
        videoSurface = null
        surfaceTexture = null
    }

    companion object {
        private const val STRIDE = 5 * 4   // pos(3) + uv(2) floats

        /**
         * 2.5.2-alpha4：玻璃模糊的取证开关。默认 1 = 开。
         *
         * `0` 表示整段 blur pass 跳过 —— 用来做「开 / 关」同机同态的差分截图：
         * 面板底是把背景压到 ~14% 的，单看一张图分不清「糊了」还是「只是被压暗了」，
         * 两张相减才知道模糊到底有没有生效、遮罩边界对不对。只有 debuggable 包的
         * `gazereel.debug.overlay` 会改它。
         */
        @Volatile
        var debugBlurScale = 1f

        /**
         * 2.5.2-alpha23：取证档 —— `true` 时跳过镜片畸变，两眼镜像原样贴回半屏。
         *
         * 为什么要这条：畸变网格是**预补偿**，屏幕上弯、透过镜片才直。`screencap`
         * 拿到的帧天生是弯的，拿它判断「圆角圆不圆、底边平不平」根本立不住 ——
         * 之前几轮把弯帧当证据，结论全错。打开这条通道，拍到的才是透过镜片的画面。
         * 只改取证截图，不改真机观感；只有 debuggable 包的 `gazereel.debug.overlay` 能开。
         */
        @Volatile
        var debugFlatView = false

        /**
         * UI 位图的兜底刷新间隔：render 内部有淡出 / 超时动画，不能完全停更。
         * 2.6.0-rc6：原来是 200ms，真机上一次重绘整张位图要 86ms，
         * 光这条兜底就吃掉每秒 43% 的 GPU 线程时间。签名已经覆盖了全部随时间
         * 变化的量（倒计时、姿态剩余、播放进度都按各自精度单独入签名），
         * 所以兜底只当「漏字段」的保险，1 秒一次足够。
         */
        private const val UI_MAX_INTERVAL_MS = 1000L

        /**
         * 2.5.2-alpha11：视频幕面的圆角比例。
         *
         * 出处是稿 `GazeReel-界面.html` 第 98 行 `.win{left:320px;top:180px;
         * width:1280px;height:720px;border-radius:46px}` —— 46 / 1280 = 3.594%。
         * 为什么按**宽度**取比例而不是直接写死米数：幕宽本身随「幕张角 + 片源画幅」变
         * （70° 的 16:9 是 6.11 m，竖屏会窄到 1.9 m），稿上那个 46px 是跟着窗口一起缩的。
         */
        private const val CORNER_FRAC = 46f / 1280f

        /**
         * 2.5.2-alpha12：幕面内描边的宽度比例。
         *
         * 出处同上一条 `.win::after{padding:1.6px}` —— 1.6 / 1280 = 0.125%。
         * 为什么也是按米：描边要跟着幕一起缩，竖屏窄幕上才还是「一根发丝」。
         */
        private const val EDGE_FRAC = 1.6f / 1280f

        /**
         * 2.5.2-alpha13：稿 `.win::before` 顶部玻璃高光的带高比例。
         *
         * 出处 `GazeReel-界面.html` 第 108 行 `.win::before{height:140px}`，窗高 720 →
         * 140 / 720 = 19.44%。两个取证档：1 = 稿面原样，2 = 收窄到 8%（看「不洗白画面」
         * 的最低可接受档），0 = 不做。发版默认仍是 0，等拍板。
         */
        private const val GLOW_FRAC = 140f / 720f
        private const val GLOW_FRAC_NARROW = 0.08f

        /**
         * 2.5.2-alpha13：顶部高光取证开关，只有 debuggable 包的
         * `gazereel.debug.overlay` 的 `hl:<0|1|2>` 会改它。
         */
        @Volatile
        var debugTopGlow = 0
    }

    /** alpha13 诊断：只在 mode 变化时打一行，证明 uniform 定位与取值真的落到着色器里。 */
    private var lastGlowMode = -1
}






