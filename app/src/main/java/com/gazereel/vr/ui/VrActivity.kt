package com.gazereel.vr.ui

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import com.gazereel.vr.R
import com.gazereel.vr.core.ActionDispatcher
import com.gazereel.vr.core.ClipRequest
import com.gazereel.vr.core.InputChannel
import com.gazereel.vr.core.TriggerEvent
import com.gazereel.vr.core.TriggerKind
import com.gazereel.vr.core.Optics
import com.gazereel.vr.core.SourceType
import com.gazereel.vr.data.db.SourceEntity
import com.gazereel.vr.core.VrAction
import com.gazereel.vr.core.VrFormat
import com.gazereel.vr.core.VrHeadsetProvider
import com.gazereel.vr.data.CrashLog
import com.gazereel.vr.data.CredentialStore
import com.gazereel.vr.data.FormatProber
import com.gazereel.vr.data.LibraryRepository
import com.gazereel.vr.data.MediaIndexer
import com.gazereel.vr.data.PosterRepository
import com.gazereel.vr.data.RandomAccessSourceFactory
import com.gazereel.vr.data.RunLog
import com.gazereel.vr.data.SmbSessionPool
import com.gazereel.vr.data.UnifiedDataSourceFactory
import com.gazereel.vr.data.db.AppDatabase
import com.gazereel.vr.input.GazeDetector
import com.gazereel.vr.input.SettingsRepository
import com.gazereel.vr.input.TriggerDispatcher
import com.gazereel.vr.player.PlaybackService
import com.gazereel.vr.player.PlayerController
import com.gazereel.vr.player.SystemVolume
import com.gazereel.vr.player.SubtitleRepository
import com.gazereel.vr.render.CenterLineView
import com.gazereel.vr.render.GlassTune
import com.gazereel.vr.render.UiProbe
import com.gazereel.vr.render.VrRenderer
import com.gazereel.vr.render.VrSurfaceView
import com.gazereel.vr.render.VrUiLayer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 戴镜后的唯一 Activity：GL 双屏视场 + 三条输入通道 + 前台串流服务。
 *
 * V2.7：进入 VR 是一串容易失败的初始化（数据库、GL、传感器、ExoPlayer、前台服务），
 * 任何一步抛异常，旧版都会直接闪退、用户什么都看不到。现在每一步都带阶段标记，
 * 失败时把原因写到日志并画到屏幕上——用户能看懂发生了什么，我也能据此定位。
 */
/** 调试准星广播：只在 debug 包注册，见 onCreate 里那段说明。 */
private const val DEBUG_GAZE_ACTION = "com.gazereel.vr.DEBUG_GAZE"

class VrActivity : AppCompatActivity() {

    private lateinit var coordinator: VrCoordinator
    private lateinit var gaze: GazeDetector
    private lateinit var trigger: TriggerDispatcher
    private lateinit var renderer: VrRenderer
    private lateinit var player: PlayerController
    private lateinit var headset: VrHeadsetProvider
    private lateinit var glView: VrSurfaceView

    /**
     * alpha9：挑字幕文件。
     *
     * `OpenDocument` 只授予**用户点的那一个文件**的读权限，不碰存储权限——
     * 所以它在「没开所有文件访问」「片子与字幕不同名」两种情况下都能用。
     *
     * MIME 放开成全通配是刻意的：各 ROM 给 .srt 标的类型五花八门
     * （`text/plain` / `application/x-subrip` / 甚至 `application/octet-stream`），
     * 按类型过滤会让字幕文件在选择器里变灰、根本点不到。
     */
    private val subtitlePicker = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) coordinator.onSubtitleFilePicked(uri)
    }

    /**
     * alpha35：手机物理屏幕中心线。
     *
     * 屏幕空间 overlay，叠在 `GLSurfaceView` 之上，只在「还没上膛」时可见。
     * 详情见 [CenterLineView] 的类注释：它不能画进 `VrUiLayer` 的 UI 纹理，
     * 那张纹理左右眼各画一份，`W/2` 是每眼视口中心，不是物理屏幕中线。
     */
    private var centerLine: CenterLineView? = null

    private val handler = Handler(Looper.getMainLooper())
    private var downAt = 0L

    /**
     * alpha10：长按 = 返回，但纸盒里「持续接触」太容易达成。
     *
     * 用户反馈：左右摇头就看片会触发返回——退出播放，再碰一次直接退出 VR。
     * 机理是这条链：屏幕被鼻梁/脸颊压住 → `ACTION_DOWN` → 600ms 后长按 →
     * `TriggerDispatcher` 把 `LONG_PRESS` 映射成 `VrAction.Back` → 逐层退。
     * 脸在屏幕上蹭的时候 DOWN 来得又频繁、又不容易 UP，一次摇头就能攒满 600ms。
     *
     * 所以长按保留原语义，但加三道闸：接触面积过大的整段丢弃、位移超阈值取消、
     * 触发后 1.5 秒内不再响应。真正的防线在 `VrCoordinator.back()`（片库首页要按两次）。
     */
    private val longPress = Runnable {
        val now = SystemClock.elapsedRealtime()
        if (now - lastLongPressAt < LONG_PRESS_COOLDOWN_MS) {
            RunLog.append("ui", "长按被冷却忽略（${now - lastLongPressAt}ms 内重复）")
            return@Runnable
        }
        lastLongPressAt = now
        // alpha11：长按成立时，这一段按压不再产出单击；同时丢弃上一段还挂着的单击，
        // 用户已经按住 600ms，明显不是在凑双击。
        longPressFired = true
        cancelPendingTap()
        RunLog.append("ui", "长按 · 已按住 ${TriggerDispatcher.LONG_PRESS_MS}ms")
        injectTrigger(TriggerKind.LONG_PRESS)
    }

    /** 脸颊/手掌级别接触的「size」下限。单指点击通常 0.05–0.20，贴脸常在 0.4 以上。 */
    private val faceSizeLimit = 0.30f

    /** 长按期间允许的抖动，超过就取消（24dp）。 */
    private val moveCancelPx by lazy { 24f * resources.displayMetrics.density }

    // ── 2.6.0-rc2：边缘横滑 = 手机已从盒子里拿出来，直接退出 VR ──
    //
    // 为什么必须自己识别：alpha10 为了治「摇头触发返回」把左右各 200dp 设成了
    // `systemGestureExclusionRects`（见 excludeSystemGestures），系统的边缘返回手势
    // 被整条排除，事件落到 onTouchEvent 却没人接——用户侧滑时**什么都不会发生**。
    //
    // 判据按「手持手机故意滑」设计，盒内误触几乎不可能同时满足：
    //   起点在左右边缘带内 + 横移 ≥ 视宽 15%（且不少于 160dp） + 纵向不超过横移的 3/4
    //   + 800ms 内完成 + 方向向内。
    // 这也避开了 UI 自己的横向拖动：音量/亮度/瞳距那几条都离屏幕边缘很远。

    /** 边缘带宽度：48dp。手势导航的返回区就在最边上一条，取这么宽只为了容错。 */
    private val swipeEdgePx by lazy { 48f * resources.displayMetrics.density }

    /** 横移下限：160dp 与视宽 15% 取大 —— 小屏上 160dp 已经过半屏，不会再要 15%。 */
    private val swipeMinPx by lazy {
        val w = screenWidthPx()
        (160f * resources.displayMetrics.density).coerceAtLeast(w * 0.15f)
    }

    /** 一次侧滑的时长上限；手持慢滑也能算上，但超过这个数就不是「一划」了。 */
    private val swipeMaxMs = 800L

    /** 这个包是不是 debuggable。本项目没开 buildConfig 生成，直接问系统，语义更准。 */
    private val debuggable by lazy {
        (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0
    }

    /** 本段触摸的起点落在哪条边缘：-1 左、1 右、0 不在边缘带内。 */
    private var swipeEdge = 0

    private fun screenWidthPx(): Float {
        val w = window?.decorView?.width ?: 0
        return if (w > 0) w.toFloat() else resources.displayMetrics.widthPixels.toFloat()
    }

    private var touchStartX = 0f
    private var touchStartY = 0f

    /** 本段触摸是否已被判为「不是用户意图」，后续 MOVE/UP 一律不产生动作。 */
    private var touchRejected = false

    private var lastLongPressAt = 0L

    /**
     * alpha11：这一段落按压是否已经升级成长按。
     *
     * 长按定时器一跑成，UP 就不能再算单击——否则「按住 600ms 再松手」会同时
     * 产生一次长按和一次单击，等于一次按压执行两个动作。
     */
    private var longPressFired = false

    /** 2.5.1-alpha8：实体 ENTER / DPAD_CENTER 是否还按着（长按计时挂在同一个 runnable 上）。 */
    private var enterDown = false

    /**
     * alpha11：挂起中的单击。
     *
     * 双击消歧的全部代价都在这里：第一下 UP 不立刻执行单击，先挂 300ms；
     * 窗口内来了第二下就取消它、改发双击。**这是「双击不再顺手触发单击」的唯一办法**
     * ——旧实现里第一下 CLICK 当场就执行完了，第二下才认出是双击，于是双击必然
     * 附带一次暂停或一次控制台弹出。
     */
    private var pendingTap: Runnable? = null
    private var pendingTapAt = 0L

    private companion object {
        /** 一次误触之后，1.5 秒内不再接受第二次长按。 */
        const val LONG_PRESS_COOLDOWN_MS = 1_500L

        /**
         * alpha10：「正在快速甩头」的角速度门槛（度/秒）。
         *
         * 正常看片转头 <100°/s；回头看画面两侧、找片、找按钮时 200–400°/s。
         * 取 180 是为了只挡住前者之外的那种明确甩头，不误伤慢速转头。
         */
        const val HEAD_TURN_DPS = 180f

        /** tick 周期。与 `handler.postDelayed(this, 33L)` 保持一致。 */
        const val TICK_MS = 33f

        /**
         * 25:2x：`--es gazereel.debug.overlay settings:<page>` 把浮层直接开到指定页。
         * 只认 debug 包（`BuildConfig.DEBUG`），正式包里这个 extra 读都不读。
         */
        const val DEBUG_OVERLAY = "gazereel.debug.overlay"

        /**
         * 3.0.3：遮住退出 VR 那次亮度交接的**最长**时长。
         *
         * 2.10.10 时这里写 260ms（90ms 两写 + 一道余量），前提是「两写之后系统马上换值」。
         * 真机不是：0.3 秒的两写加上 OEM 的异步采样，260ms 遮挡结束时面板还是 VR 那一档，
         * 用户于是看到「退出后亮度没跟环境光」。现在改成上限值 —— 由后台线程在读到
         * `SCREEN_BRIGHTNESS` 真的变了时立刻放行（`releaseHeldNow`），
         * 只有这台 ROM 一直不认账才走满这 1.6 秒。
         */
        const val AUTO_BRIGHTNESS_HOLD_MS = 3000
    }

    /** 当前初始化阶段，崩溃时写进日志，用来定位是哪一步。 */
    private var bootStage = "start"

    /**
     * 进入某个阶段：既更新屏幕上的失败说明，也刷新落盘标记。
     * 标记必须跟着阶段走，否则 native 崩溃时「崩在哪一步」这个信息就丢了。
     */
    private fun stage(name: String) {
        bootStage = name
        CrashLog.markBooting(this, "cardboard", name)
        RunLog.append(this, "vr", "stage=$name mode=cardboard")
    }

    /**
     * alpha39 纯复刻：官方 Cardboard SDK 是**唯一**的头追与光学底座。
     *
     * 反射只用于跨 sourceSet 装配（`src/cardboard/java` 由 AAR 是否存在条件加入），
     * 不是回退手段。初始化失败就让它失败，把真因写进日志即可——按「先复刻、
     * 再观察、后谈兜底」的顺序，要不要兜底得等真机暴露出问题之后再决定。
     */
    private fun createHeadset(): VrHeadsetProvider {
        return runCatching {
            Class.forName("com.gazereel.vr.render.CardboardHeadsetProvider")
                .getConstructor(Context::class.java)
                .newInstance(this) as VrHeadsetProvider
        }.getOrElse { t ->
            val cause = t.cause ?: t
            RunLog.append(
                this, "headset",
                "官方 SDK 底座初始化失败（不回退）：" +
                    "${cause.javaClass.simpleName}: ${cause.message?.take(160)}"
            )
            throw t
        }
    }

    private val tick = object : Runnable {
        override fun run() {
            val now = SystemClock.elapsedRealtime()            // V2.28：只保留手动「挪到这里」确认卡的倒计时；自动检测已停用。
            coordinator.updatePosture(headset.headRotation(), now)
            trackHeadTurn(now)
            gaze.update(now)
            // B14：把准星原始落点交给状态机，调节条据此判断 hover 续时。
            coordinator.tick(gaze.hoveredId)
            // alpha35：上膛后立刻收起物理中心线，别让它压在看片画面正中。
            // 只在状态真的翻转时改 visibility，避免每帧触发一次重绘。
            centerLine?.let { line ->
                val next = if (coordinator.uiState.gazeArmed) View.GONE else View.VISIBLE
                if (line.visibility != next) line.visibility = next
            }
            logUiIfChanged()
            handler.postDelayed(this, 33L)
        }
    }

    /** 只在界面/格式真的变化时记一行，避免每帧刷日志。 */
    private var loggedScreen: VrScreen? = null
    private var loggedOverlay: VrOverlay? = null
    private var loggedFormat: VrFormat? = null

    private fun logUiIfChanged() {
        val state = coordinator.uiState
        if (state.screen == loggedScreen && state.overlay == loggedOverlay &&
            state.format == loggedFormat
        ) {
            return
        }
        loggedScreen = state.screen
        loggedOverlay = state.overlay
        loggedFormat = state.format
        RunLog.append(
            this, "ui",
            "${state.screen}/${state.overlay} format=${state.format.label} " +
                "items=${state.items.size}"
        )
    }

    /** 上一帧的偏航角（度），用于求「转头速度」。NaN 表示还没有上一帧。 */
    private var lastYawDeg = Float.NaN

    /**
     * alpha10：每帧量一次偏航速度，快速甩头时通知状态机。
     *
     * 不能用 `GestureRecognizer` 的摇头判据替代：那个要求「往返 + 幅度 15° + 700ms 窗口」，
     * 而这里要的是「此刻正在甩头」这个瞬时事实。阈值 180°/s 来自实测量级——
     * 正常看片转头 <100°/s，回头看两侧、找片、找按钮时 200–400°/s。
     */
    private fun trackHeadTurn(now: Long) {
        if (!::headset.isInitialized) return
        val r = headset.headRotation()
        if (r.size < 11) return
        val yaw = Math.toDegrees(
            kotlin.math.atan2((-r[8]).toDouble(), r[10].toDouble())
        ).toFloat()
        if (!lastYawDeg.isNaN()) {
            var d = yaw - lastYawDeg
            if (d > 180f) d -= 360f
            if (d < -180f) d += 360f
            // tick 周期 33ms，实测帧率稳定 20–30fps，按 33ms 折算够用。
            val dps = kotlin.math.abs(d) * 1000f / TICK_MS
            if (dps > HEAD_TURN_DPS) coordinator.noteHeadTurn(now)
        }
        lastYawDeg = yaw
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 2026-12-11：`gaze:` / `gazeseq:` 只在 onCreate 解析，想「先开页面、再挪准星」就得重启，
        // 而重启会把已经选好的页面打回片库（实测三次）。这里补一条只在 debug 包生效的运行时通道：
        //   adb shell am broadcast -a com.gazereel.vr.DEBUG_GAZE --es p "856;322"   （p=off 交回头姿）
        //   adb shell am broadcast -a com.gazereel.vr.DEBUG_GAZE --es arm 1      （等价按一下触发键）
        // 它只动调试落点，不碰任何业务状态。
        runCatching {
            val drill = object : android.content.BroadcastReceiver() {
                override fun onReceive(c: android.content.Context?, i: android.content.Intent?) {
                    i ?: return
                    val p = i.getStringExtra("p")
                    if (p != null) {
                        val pt = if (p == "off") null else {
                            val xs = p.substringBefore(";").trim()
                            val ys = p.substringAfter(";", "").trim()
                            val x = xs.toFloatOrNull(); val y = ys.toFloatOrNull()
                            if (x != null && y != null) android.graphics.PointF(x, y) else null
                        }
                        pendingDebugGaze = pt
                        if (::gaze.isInitialized) gaze.debugPoint = pt
                        RunLog.append(this@VrActivity, "debug", "准星运行时改点 → ${pt ?: "头姿"}")
                    }
                    if (i.getStringExtra("arm") == "1") {
                        if (::coordinator.isInitialized) coordinator.debugArmGaze() else pendingArmGaze = true
                    }
                }
            }
            val f = android.content.IntentFilter(DEBUG_GAZE_ACTION)
            if (android.os.Build.VERSION.SDK_INT >= 33) {
                // debug 包用 EXPORTED：adb shell 发的广播在 NOT_EXPORTED 上会被静默丢掉
                // （实测 ActivityManager 打 Enqueued: 0 receivers）。这条动作只挪调试准星，
                // release 包仍然注册成 NOT_EXPORTED，等于没有这个入口。
                val dbg = (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0
                val flag = if (dbg) android.content.Context.RECEIVER_EXPORTED
                else android.content.Context.RECEIVER_NOT_EXPORTED
                registerReceiver(drill, f, flag)
            } else {
                @Suppress("DEPRECATION")
                registerReceiver(drill, f)
            }
        }.onFailure { RunLog.append(this, "debug", "调试准星接收器注册失败：${it.message}") }
        immersive()
        // 真机定档通道：debug 包才生效，读 settings 里的玻璃三档（veil / lift / step）。
        GlassTune.bind(this)
        // 2.5.0-alpha6 本地播放器：从文件管理器 / 相册 / 其它 App「打开视频」进来时，
        // data 里是 content:// 或 file://。
        //
        // 这条路径对**所有应用**开放（manifest 里导出了，见 AndroidManifest 的说明），
        // 所以只认这两种 scheme，并且后面每个环节都要能承受「给了一个假 URI」：
        // VrCoordinator.openExternal 会先真的 openFileDescriptor 试读，失败只提示不崩。
        // 不接受自定义 scheme 或裸路径字符串——那等于把「任意字符串当文件打开」的入口开在外面。
        externalUri = intent?.takeIf { it.action == Intent.ACTION_VIEW }?.data
            ?.takeIf { it.scheme == "content" || it.scheme == "file" }
        // 真机验收入口（tools/verify_device.sh）：extra 里点名要播哪一部片。
        // 只有带着这个 extra 进来才会自动起播；正常从配置页进 VR 时它是 null，
        // 这条路径完全不走（片库照旧停在原地等凝视）。
        pendingClip = ClipRequest.normalize(intent?.getStringExtra(ClipRequest.EXTRA_CLIP))
        pendingItem = ClipRequest.item(intent?.getStringExtra(ClipRequest.EXTRA_ITEM))
        // alpha7：前台服务必须在**任何重活之前**拉起来。
        //
        // 原来它排在 boot() 末尾（GL / Cardboard / ExoPlayer 都初始化完之后）。服务与
        // Activity 同进程，它的 onCreate 要排主线程消息队列，而 boot() 之后 tick 每 33ms
        // 就跑一轮头追与绘制；模拟器上这段初始化够重，等轮到 Service.onCreate 时
        // 系统给的 5 秒已经用光，于是抛
        // `ForegroundServiceDidNotStartInTimeException` —— 整个进程被系统带走，
        // 用户看到的正是「点开视频又回到桌面」，且日志里只有一句 CRASH，极易被当成别的问题。
        //
        // 2.5.2-alpha15：**这段注释原来把结论写反了**。`startForegroundService()` 只是
        // 排一个消息，真正的 `Service.onCreate` 要等主线程空出来才跑；而紧接着的
        // `boot()` 在主线程上同步跑完（慢机实测 2 分 30 秒），5 秒窗口在这之前就用光了。
        // 放在「重活之前」等于把自己钉死在超时上 —— 模拟器三次都是这么崩的（DT-613）。
        // 现在改成 boot() 返回之后再拉服务：那时主线程已经空出来，服务能立刻挂上前台，
        // 而保活锁本来就只为「长时间串流」准备，晚这两秒不影响任何功能。
        try {
            boot()
            startPlaybackService()
            // 外部打开与验收点名的区别：它不经过片库，boot 完就能起播，
            // 不需要等 mediaDao 第一次回调（片库可能是空的，用户就是从别处点进来的）。
            externalUri?.let { coordinator.openExternal(it) }
            debugOpenOverlay()
        } catch (t: Throwable) {
            showFailure(t)
        }
    }

    /** 外部「打开视频」传进来的 URI；null 表示这次不是从外部打开进来的。 */
    private var externalUri: Uri? = null

    /**
     * 把前台服务拉起来（WifiLock / PARTIAL_WAKE_LOCK 的持有者）。
     *
     * 为什么单独成函数：`startForegroundService` 之后，系统只给 5 秒让服务调用
     * `startForeground()`，否则以 `ForegroundServiceDidNotStartInTimeException`
     * 把**整个进程**杀掉。服务与 Activity 同进程，它的 onCreate 排在主线程消息队列里 ——
     * 所以调用点必须选在主线程**已经空出来**的时候（现在放在 `boot()` 返回之后），
     * 不能跟着一段同步重活后面。
     *
     * 失败不致命：服务只负责保活与锁，起不来最多是后台被系统回收，不该挡住看片。
     */
    private fun startPlaybackService() {
        runCatching { startForegroundService(Intent(this, PlaybackService::class.java)) }
            .onFailure {
                RunLog.append(
                    this, "svc",
                    "前台服务启动失败 ${it.javaClass.simpleName}: ${it.message?.take(120)}"
                )
                CrashLog.write(this, it, "foreground-service")
            }
    }

    /** 验收请求：片名片段；null 表示这次进 VR 不是验收驱动。 */
    private var pendingClip: String? = null

    /** `gaze:x;y` 在 boot() 之前到达时的暂存落点，建好探测器再交过去。 */
    private var pendingDebugGaze: android.graphics.PointF? = null
    /** `msg:<文本>` 同理：boot() 之前改 uiState 会被初始化覆盖，先存下来。 */
    private var pendingDebugMessage: String? = null
    /** `gazeseq:a>b` 的第二步：看过空白之后要钉住的目标点（取证用）。 */
    private var pendingGazeSeq: android.graphics.PointF? = null

    /** `arm:1` 同理：coordinator 建好之后再上膛。 */
    /** `hold:<vol|lum>` 在 onCreate 里就下发时 coordinator 还没建，先存这里（同 `arm:1`）。 */
    private var pendingHoldKey: String? = null
    private var pendingHoldMs: Long = 60_000L
    private var pendingArmGaze = false

    /** `hold:align|posture|buffer|tail`：取证件，等 uiLayer 建好再挂（同 [pendingArmGaze]）。 */
    private var pendingHold: String? = null

    /**
     * 模拟器专用通道：把设置浮层直接开到第 N 页。
     *
     * 为什么需要它：模拟器没有头部传感器，凝视点被钉在画面正中，而「画面 / 手势」两页的
     * 入口是控制台上的一颗键 —— 瞄不到就永远进不去。于是在这套环境下，这两页的排版
     * 只能靠纸上算，从来没被实拍校验过（25:1x 的「250% 暗场」标签就是这样漏掉的）。
     * 这条通道不改任何用户路径：正式包连这个 extra 都不读。
     */
    private fun debugOpenOverlay() {
        // 这个项目没开 buildConfig 生成（没有 BuildConfig.DEBUG 可用），
        // 直接问系统的 debuggable 标志 —— 语义更准，也不依赖 Gradle 开关。
        val debuggable = (applicationInfo.flags and
            android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0
        if (!debuggable) return
        val spec = runCatching { intent?.getStringExtra(DEBUG_OVERLAY) }.getOrNull() ?: return
        // 2.5.1-alpha10：允许一次带多项，例如 `span:70,curve:off,settings:1` —— 每项各管一件事。
        // 早先只认单项，「70° 平面」这种组合档根本拍不出来，只能拍出默认值。
        // 分隔符同时认 `|` 和 `,`：`adb shell` 会把 `|` 当管道，反斜杠转义后又会把 `\|`
        // 原样塞进 extra（实测 `span:70\|curve:off` 让 span 的值变成 "70\" 解析失败），
        // 所以跨 shell 传参一律用逗号。
        val tokens = spec.split('|', ',').map { it.trim() }.filter { it.isNotEmpty() }
        var routed = false
        for (token in tokens) {
            val kind = token.substringBefore(':', token)
            // `span:<70|90|110|130>` 与 `curve:<on|off>` 是截图取证通道。
            // 这两项在设置第 2 页左上角，模拟器准星钉在正中、瞄不到。
            if (kind == "span" || kind == "curve" || kind == "speed") {
                val v = token.substringAfter(':', "")
                if (kind == "span") {
                    val deg = v.toIntOrNull()?.takeIf { it in VrSettings.SCREEN_SPAN_STEPS }
                        ?: continue
                    coordinator.debugSetScreen(spanDeg = deg)
                } else if (kind == "speed") {
                    // 2.5.1-alpha11：倍速卡同样在模拟器上瞄不到，开一条取证通道。
                    val idx = v.toIntOrNull()?.takeIf { it in VrSettings.SPEED_STEPS.indices }
                        ?: continue
                    coordinator.debugSetSpeed(idx)
                } else {
                    coordinator.debugSetScreen(curved = v == "on" || v == "1" || v == "true")
                }
                routed = true
            }
            // `snap:1`：把九屏快照（`UiSnapshot`，同一份 VrUiLayer 真实绘制）写盘。
            // 播放页控制台在模拟器上没有可播的片源、起不了播放，而控制台几何
            // （键径 / 双翼 / 播放键）只能靠这条通道离线看。落盘到 files/ui-snap/vr-ui.png，
            // `adb shell run-as com.gazereel.vr cat files/ui-snap/vr-ui.png` 取回。
            // `console:1`：把播放页控制台直接摆出来（模拟器片库为空、起不了播放，
            // 控制台几何与键径此前没有任何机侧证据）。3 秒后设，等启动流程跑完。
            if (kind == "console") {
                handler.postDelayed({ coordinator.debugShowConsole() }, 3_000L)
                routed = true
            }
            // `lib:<...>`：把片库直接摆成某一档，供像素对照拍图。
            // `rescan`：直接跑一次「重扫片库」（侧栏那一格在模拟器上瞄不到）。
            if (kind == "rescan") {
                coordinator.debugRescanLibrary()
                routed = true
            }
            // `msg:<文本>`：把一条短提示按持久态摆出来（片库页会整条跳过，所以顺带切到播放页）。
            // 短提示活 3 秒、dump 要等 10 秒落盘，没有这条通道就永远拍不到它的版面。
            // 不能就地改 `coordinator.uiState`：本段跑在启动收尾之前，screen 与 message 都会被覆盖
            // （连拍四张都是「片库 + 按触发键开始」）。推迟到 3 秒后、启动全部跑完再设。
            if (kind == "msg") {
                val text = token.substringAfter(':', "")
                handler.postDelayed({ coordinator.debugSay(text) }, 3_000L)
                routed = true
            }
            // `libmenu:<scene|sort|->`：把片库头行的下拉菜单直接摆开/收起，供像素对照拍图。
            // 菜单是靠凝视点开的，模拟器上的虚拟准星瞄不到 40×36 的 chip，所以留这条取证通道。
            if (kind == "libmenu") {
                coordinator.debugLibMenu(token.substringAfter(':', ""))
                routed = true
            }
            // `cabinets:<1|0>`：直接把「切换片库」浮层摆开 / 收起，供像素对照拍图。
            // 模拟器上只有一个片源，而 `railCabinets` 要求 `cabinets.size > 2` 才注册命中区，
            // 这一层在手头这台机器上根本点不到 —— 没有这条通道，它的版面只能靠纸上算。
            if (kind == "cabinets") {
                coordinator.debugOpenCabinets(token.substringAfter(':', "1") != "0")
                // `gazeseq` 第二步：浮层开出来 400ms 之后再把准星钉过去。
                // 没有这一步，准星一直压在板中心那一格上，蓄力到点就把柜子切了、
                // 浮层自己关掉 —— 12-19 连拍四张都是「片库」而不是浮层，就是这个原因。
                pendingGazeSeq?.let { p2 ->
                    handler.postDelayed({
                        gaze.debugPoint = p2
                        // 画出来的准星由 renderer 画，只改 `gaze.debugPoint` 的话
                        // 命中判定动了、准星图还钉在原来的位置（拍出来的图会自相矛盾）。
                        if (::renderer.isInitialized) renderer.debugCursor = p2
                        RunLog.append(this@VrActivity, "debug", "准星第二步落到 (${p2.x}, ${p2.y})")
                    }, 400L)
                }
                routed = true
            }
            if (kind == "lib") {
                val sub = token.substringAfter(':', "")
                when (sub) {
                    "list" -> coordinator.debugSetLibraryView(list = true)
                    "grid" -> coordinator.debugSetLibraryView(list = false)
                    "poster" -> coordinator.debugSetLibraryView(poster = true)
                    "grid-poster" -> coordinator.debugSetLibraryView(poster = false)
                    "poster-stacks" -> coordinator.debugSetLibraryView(poster = true, stacks = true)
                    "stacks" -> coordinator.debugSetLibraryView(stacks = true)
                    "items" -> coordinator.debugSetLibraryView(stacks = false)
                    "list-stacks" -> coordinator.debugSetLibraryView(list = true, stacks = true)
                    "grid-stacks" -> coordinator.debugSetLibraryView(list = false, stacks = true)
                    else -> {}
                }
                // `lib:open:<序号>`：直接翻进第 i 叠，取证「叠里的片子列表长什么样」。
                if (sub.startsWith("open:")) {
                    val i = sub.removePrefix("open:").toIntOrNull()
                    if (i != null) coordinator.debugOpenStack(i)
                    else RunLog.append(this, "debug", "lib:open 序号不是整数：$sub")
                }
                routed = true
            }
        }
        if (routed) {
            val s = coordinator.uiState.settings
            RunLog.append(
                this, "debug",
                "浮层直达 $spec（幕 ${s.screenSpanDeg}° " + (if (s.screenCurved) "曲面）" else "平面）")
            )
        }
        // 2.5.1-alpha12：`gaze:x;y` 把准星钉在画布某点，`arm:1` 等价于按一下触发键。
        // 这两项是为了让「凝视停留 / 按住连续翻页」在无头模拟器上真的有覆盖 ——
        // 准星本来由头姿算，`adb input tap` 进不了凝视通道，这条链路此前是零覆盖。
        // 值里用 `;` 分隔 x 与 y：overlay 的逗号已经是「多项」的分隔符。
        tokens.firstOrNull { it.substringBefore(':', it) == "gaze" }?.let { token ->
            val v = token.substringAfter(':', "")
            // 这一行跑在 boot() 之前，`gaze` 还是 lateinit —— 直接赋值会抛
            // UninitializedPropertyAccessException，把整个 onCreate 掀掉（症状是
            // 进 VR 后黑屏、UiDump 永远不落盘）。所以先存下来，boot() 建好再交过去。
            fun applyPoint(p: android.graphics.PointF?) {
                pendingDebugGaze = p
                if (::gaze.isInitialized) gaze.debugPoint = p
                // 2.5.5-alpha6：同一个点也交给渲染器当「画出来的准星」。模拟器头姿恒定，
                // 不这么做准星永远在画布正中，滑块跟不跟准星就永远验不出来。
                if (::renderer.isInitialized) renderer.debugCursor = p
            }
            if (v == "off") {
                applyPoint(null)
                RunLog.append(this, "debug", "准星落点交回头姿")
            } else {
                val xs = v.substringBefore(';').trim()
                val ys = v.substringAfter(';', "").trim()
                val x = xs.toFloatOrNull()
                val y = ys.toFloatOrNull()
                if (x != null && y != null) {
                    applyPoint(android.graphics.PointF(x, y))
                    RunLog.append(this, "debug", "准星钉在 ($xs, $ys)")
                }
            }
        }
        // 2026-12-09：`gazeseq:x1;y1>x2;y2` —— 先看一眼空白、再钉到目标。
        //
        // 为什么要两步：浮层刚出现时探测器会进 `mustClear`（`GazeDetector:302`：
        // 「视線本来就压在按钮上，必须先看过一次空白处」）。用一个静止落点取证，
        // 这条闸门永远过不去 —— 屏上不会有一点 illumination。这里只在 debuggable 上
        // 生效，作用是让「蓄力到底长什么样」在自动化里有覆盖，不绕过任何业务动作。
        tokens.firstOrNull { it.substringBefore(':', it) == "gazeseq" }?.let { token ->
            val v = token.substringAfter(':', "")
            val a = v.substringBefore('>', "")
            val b = v.substringAfter('>', "")
            val p1 = a.split(';').mapNotNull { it.trim().toFloatOrNull() }
            val p2 = b.split(';').mapNotNull { it.trim().toFloatOrNull() }
            if (p1.size == 2 && p2.size == 2) {
                pendingDebugGaze = android.graphics.PointF(p1[0], p1[1])
                pendingGazeSeq = android.graphics.PointF(p2[0], p2[1])
                if (::gaze.isInitialized) gaze.debugPoint = pendingDebugGaze
                RunLog.append(this, "debug", "准星两步：(${p1[0]},${p1[1]}) → (${p2[0]},${p2[1]})")
            }
        }
        // 2.5.2-alpha31：`probe:<vol|lum>[,<档位>[,<画布x>]]` —— 音量 / 亮度浮条的取证通道。
        //
        // 为什么需要它：浮条只在「控制台已显示 + 准星压在键上 150ms」才出，而模拟器
        // 上准星钉不住（`GazeDetector` 的 mustClear 闸门 + `keyevent 66` 是切换不是开），
        // 这条链路以前只能靠运气拍。「只能调到 100」的真正考点是**准星 x → 档位**那段
        // 算术（`pendingAdjLeft/Right`），所以这里把两个变量拆开注入：
        //   档位 → 强制浮条按该档位画（看图、看会不会闪）；
        //   画布x → 取代真实凝视点走一遍落档算术，结果写进 run_log.txt（看数）。
        // 例：`probe:vol;0.5;411.7` = 浮条画 50%，同时按画布 x=411.7 试算档位。
        // 分隔符用 `;` 而不是 `,`：overlay 的逗号 / 竖线是「多项」的分隔符。
        tokens.firstOrNull { it.substringBefore(':', it) == "probe" }?.let { token ->
            val parts = token.substringAfter(':', "").split(';')
            when (parts.getOrNull(0)?.trim()) {
                "vol" -> UiProbe.forceKey = "volume"
                "lum" -> UiProbe.forceKey = "brightness"
            }
            parts.getOrNull(1)?.trim()?.toFloatOrNull()?.let { UiProbe.forceFraction = it.coerceIn(0f, 1f) }
            parts.getOrNull(2)?.trim()?.toFloatOrNull()?.let { UiProbe.adjX = it }
            RunLog.append(
                this, "debug",
                "浮条探针 key=${UiProbe.forceKey} 档位=${UiProbe.forceFraction} 试算x=${UiProbe.adjX}"
            )
        }
        // 3.0.1：`peektrace:1` —— 浮条与进度条交接的**逐帧采样**。
        //
        // 这两条带子在竖直方向叠 14px，「浮条还在淡、进度条已经整条拍上去」只在帧序列里
        // 看得出来。截屏是一帧一张、也对不上时间；`RunLog.append` 又是文件 IO，每帧一条
        // 会把渲染线程拖住（性能门禁 20%）。所以采样先攒内存，退场走完一次落盘，
        // 格式 `[peekframe n=<行数>]` + 逐行 `t=.. a=.. p=.. shown=..`，
        // 供 `tools/check_peek_timing.py` 判 `max(a×p)` 与两段的时长。
        //
        // 配合 `hold:<vol|lum>;<ms>` 用：驻留过期是**同一进程内**的状态切换，
        // 能看到完整的「浮条 200ms 退 → 进度条 80ms 进」；两次 `am start` 会走
        // onCreate 重来，浮条从 0 起，采不到交接。
        tokens.firstOrNull { it.substringBefore(':', it) == "peektrace" }?.let { token ->
            val on = token.substringAfter(':', "1").trim() != "0"
            UiProbe.traceTiming = on
            if (on) {
                RunLog.append(this, "debug", "浮条交接逐帧采样：开")
            }
        }
        // 2.5.3-alpha2：`hold:<vol|lum>[,<ms>]` —— **硬件侧键那条路径**的取证通道。
        //
        // 侧键调音量时浮条只驻留 1.4s，转储那一帧必须正好落在窗口里，手掐时间要么早要么晚
        // （实测两次都拍在窗口外，误以为浮条没画）。这条通道把驻留按住（默认 60s），
        // 用的是与侧键**同一个** state 字段（`peekHoldKey`），不是探针的 forceKey ——
        // 所以它证明的是「侧键这条路会画出浮条」，而不是「探针能画」。
        tokens.firstOrNull { it.substringBefore(':', it) == "hold" }?.let { token ->
            val parts = token.substringAfter(':', "").split(';')
            val key = when (parts.getOrNull(0)?.trim()) {
                "vol" -> "volume"
                "lum" -> "brightness"
                else -> null
            }
            val ms = parts.getOrNull(1)?.trim()?.toLongOrNull() ?: 60_000L
            if (key != null) {
                if (::coordinator.isInitialized) {
                    coordinator.debugHoldPeek(key, ms)
                } else {
                    // 冷启动这条路：onCreate 解析 token 时协调器还没建（与 `arm:1` 同坑）。
                    pendingHoldKey = key
                    pendingHoldMs = ms
                }
                RunLog.append(this, "debug", "侧键浮条驻留 key=$key ${ms}ms（转储通道）")
            }
        }
        if (tokens.any { it == "arm:1" || it == "arm" }) {
            if (::coordinator.isInitialized) coordinator.debugArmGaze() else pendingArmGaze = true
        }

        // 2026-12-19：`fatal:<refusal|error>` —— 独占说明卡（无法播放 / 播放失败）的取证通道。
        // 两张卡只在「片子打不开」时出现，模拟器上要么没有 .insv 片源、要么造不出
        // 解不了的编码，改完版面想看一眼就得先造坏片。延后 5 秒：冷启动首帧要 4–6 秒，
        // 立刻摆状态的话会被 boot() 之后的初次开片覆盖掉。
        tokens.firstOrNull { it.substringBefore(':', it) == "fatal" }?.let { token ->
            val kind = token.substringAfter(':', "")
            if (kind == "refusal" || kind == "error") {
                handler.postDelayed({
                    if (::coordinator.isInitialized) coordinator.debugFatal(kind)
                    else RunLog.append(this, "debug", "fatal:$kind 时协调器尚未建立")
                }, 5_000L)
            }
        }

        // 2.5.1-alpha14：`env:<0|1|2>` 同 span/curve 一样是取证通道 ——
        // 环境卡在设置第 2 页，模拟器瞄不到。序号与 Environment.entries 同序。
        tokens.firstOrNull { it.substringBefore(':', it) == "env" }?.let { token ->
            token.substringAfter(':', "").toIntOrNull()?.let { idx ->
                coordinator.debugSetEnvironment(idx)
                RunLog.append(this, "debug", "环境取证 env:$idx")
            }
        }

        // 2.5.1-alpha29：`pano:<0|1>` —— 全景图那张卡只在「全景」档出现，模拟器同样瞄不到。
        tokens.firstOrNull { it.substringBefore(':', it) == "pano" }?.let { token ->
            token.substringAfter(':', "").toIntOrNull()?.let { idx ->
                coordinator.debugSetPano(idx)
                RunLog.append(this, "debug", "全景取证 pano:$idx")
            }
        }

        // 2.5.2-alpha4：`blur:<0|1|2>` —— 玻璃背板模糊的取证开关。0 = 整段跳过。
        // 面板底把背景压到 ~14%，单看一张图分不清「糊了」还是「只是被压暗了」，
        // 只有同机同态开/关两张相减，才能证明模糊真的发生、遮罩边界对得上。
        tokens.firstOrNull { it.substringBefore(':', it) == "blur" }?.let { token ->
            token.substringAfter(':', "").toFloatOrNull()?.let { v ->
                VrRenderer.debugBlurScale = v.coerceIn(-1f, 3f)
                RunLog.append(this, "debug", "玻璃模糊取证 blur:$v")
            }
        }

        // 2.5.2-alpha23：`warp:<0|1>` —— 取证通道。0 = 跳过镜片畸变，两眼镜像原样贴半屏。
        //
        // 畸变网格是给镜片做**预补偿**的：屏幕上弯，透过镜片才直。所以 `screencap`
        // 拿到的帧天生弯，拿它判「圆角圆不圆 / 底边平不平」在物理上就不成立。
        // warp:0 拍到的就是透过镜片的画面，这才是能拿去和稿面对图的证据。
        tokens.firstOrNull { it.substringBefore(':', it) == "warp" }?.let { token ->
            token.substringAfter(':', "").toIntOrNull()?.let { v ->
                VrRenderer.debugFlatView = (v == 0)
                RunLog.append(this, "debug", "等视角直出 warp:$v")
            }
        }

        // 2.5.2-alpha13：`hl:<0|1|2>` —— 稿 `.win::before` 顶部玻璃高光的三态取证开关。
        // 0 = 不做（发版默认）、1 = 稿面 19.44%、2 = 收窄 8%。同一台机、同一帧、
        // 只差这一个数，才谈得上「洗不洗白画面」这种主观判断。
        tokens.firstOrNull { it.substringBefore(':', it) == "hl" }?.let { token ->
            token.substringAfter(':', "").toIntOrNull()?.let { v ->
                VrRenderer.debugTopGlow = v.coerceIn(0, 2)
                RunLog.append(this, "debug", "顶部高光取证 hl:$v")
            }
        }

        // 2.5.1-alpha15：`spatial:<0|1>` —— 空间音频卡在设置首页最后一行，瞄不到。
        // 走的是和卡片同一个 toggle 路径，日志里同时写「意愿」与「实际」。
        tokens.firstOrNull { it.substringBefore(':', it) == "spatial" }?.let { token ->
            val v = token.substringAfter(':', "")
            coordinator.debugSetSpatial(v == "1" || v == "on" || v == "true")
        }

        // 2.5.1-alpha17：`act:sound` —— 验「系统未开启」这一态的那一枪**停在 VR 内**。
        // 为什么要这条：模拟器 `Spatializer.isAvailable()` 恒假，「系统未开启」在本机
        // 永远到不了，卡片只能显示「本机不支持」；而这一枪到底有没有把前台交给系统设置、
        // 日志有没有落一条，是**与真机无关**的事实，必须能单独验。
        // 判据也变了：alpha16 验「能拉起声音页」，这里验「前台仍是本应用」。
        if (tokens.any { it == "act:sound" }) {
            // 延后 6 秒：这一枪的产物是「VR 内的一行提示」，而冷启动时首帧要 4–6 秒，
            // 提示的生命周期只有 3.2 秒 —— 立刻打出去，等画面出来时它已经过期了。
            // 这条延迟只属于取证通道；真人操作时卡片本来就已经在眼前。
            handler.postDelayed({
                coordinator.handle(VrAction.HintSoundNeedsPhone, InputChannel.SYSTEM)
            }, 6_000L)
        }


        // 2.5.1-alpha18：片库检索层的取证通道。
        //
        // `act:filter` 把这一层打开（同样延后 6 秒 —— 冷启动首帧要 4–6 秒，
        // 立刻下发的话拍到的还是「戴稳了？」）；
        // `filter:<时间>;<长度>;<排序>` 直接把三档设好，用来拍「筛过的片库」与
        // 「排序换过的一页」—— 模拟器没有头姿，格子瞄不到，只能走这条路。
        if (tokens.any { it == "act:filter" }) {
            handler.postDelayed({
                coordinator.handle(VrAction.OpenFilter, InputChannel.SYSTEM)
            }, 6_000L)
        }
        tokens.firstOrNull { it.substringBefore(':', it) == "filter" }?.let { token ->
            val parts = token.substringAfter(':', "").split(';')
            val time = parts.getOrNull(0)?.toIntOrNull()
            val length = parts.getOrNull(1)?.toIntOrNull()
            val sort = parts.getOrNull(2)?.toIntOrNull()
            handler.postDelayed({
                time?.let { coordinator.handle(VrAction.SetFilterTime(it), InputChannel.SYSTEM) }
                length?.let { coordinator.handle(VrAction.SetFilterLength(it), InputChannel.SYSTEM) }
                sort?.let { coordinator.handle(VrAction.SetFilterSort(it), InputChannel.SYSTEM) }
            }, 5_000L)
            RunLog.append(this, "debug", "检索取证 filter:$time / $length / $sort")
        }

        // 它不能像 span/curve 那样在 onCreate 里同步下发 —— 那时还没开片、
        // `currentTracks` 是空的，切过去只会得到「轨道未就绪」。
        tokens.firstOrNull { it.substringBefore(':', it) == "aud" }?.let { token ->
            val want = token.substringAfter(':', "").toIntOrNull()
            if (want != null) {
                var audioTries = 0
                val pick = object : Runnable {
                    override fun run() {
                        audioTries++
                        if (coordinator.uiState.audioTracks.size > want) {
                            coordinator.debugSelectAudio(want)
                            RunLog.append(
                                this@VrActivity, "debug",
                                "音轨取证 aud:$want（第 $audioTries 次探测，共 ${coordinator.uiState.audioTracks.size} 组）"
                            )
                            return
                        }
                        if (audioTries < 60) handler.postDelayed(this, 500L)
                    }
                }
                handler.postDelayed(pick, 1_500L)
            }
        }
        // 2026-12-19：`proj:2d|sphere|fish` —— 设置「画面与环境」页三档各是一套行，
        // 拍哪一档都得先把投影切过去。模拟器没有传感器、凝视点不跟着头动，点了也白点。
        tokens.firstOrNull { it.substringBefore(':', it) == "proj" }?.let { token ->
            val want = when (token.substringAfter(':', "")) {
                "2d" -> com.gazereel.vr.core.Projection.PLANE_2D
                "sphere" -> com.gazereel.vr.core.Projection.SPHERE_360
                "fish" -> com.gazereel.vr.core.Projection.FISHEYE
                else -> null
            }
            if (want != null) {
                handler.postDelayed({
                    coordinator.debugProjection(want)
                    RunLog.append(this, "debug", "投影取证 proj:${want.name}")
                }, 2_000L)
            }
        }
        // 2026-12-19：取证件 —— 把某一屏强行常驻在 UI 画布上（`hold:align|posture|buffer|tail`）。
        // 这几屏分别挂在陀螺仪姿态、播放进度这些模拟器给不出来的东西上，`am start`
        // 打不到，光靠真机才有机会拍到。这里只记录，等 uiLayer 建好再挂（同 `arm:1`）。
        tokens.firstOrNull { it.substringBefore(':', it) == "hold" }?.let { token ->
            pendingHold = token.substringAfter(':', "")
            RunLog.append(this, "debug", "取证 hold:$pendingHold")
        }
        // 剩下的 `settings:<page>` / `adjust:<key>` / `longpress` / `ovl:<name>` 一次只认一条。
        // 2.5.2-alpha32：原来按**参数里出现的先后**取第一条（`firstOrNull`），
        // 于是 `arm:1,confirm:1,settings:1` 这种「先把佩戴确认放行、再开设置页」的常用组合
        // 会被 `confirm` 抢走 —— 拍到的「设置页」其实是片库，白跑一整轮取证。
        // 改成按**语义优先级**挑：浮层类（settings/ovl/tune）优先于一次性动作（confirm/longpress）。
        val kinds = listOf("settings", "ovl", "tune", "adjust", "confirm", "longpress")
        val one = kinds.firstNotNullOfOrNull { want ->
            tokens.firstOrNull { it.substringBefore(':', it) == want }
        } ?: return
        val kind = one.substringBefore(':', one)
        val arg = one.substringAfter(':', if (kind == "settings") "0" else "")
        val page = arg.toIntOrNull() ?: 0
        // 不能在 onCreate 里同步开：`openExternal` 跑在协程里，落地时把 overlay 重置成
        // NONE（VrCoordinator 1071），起播前还会再清一次（1271）。实测两种固定延时都被吃掉：
        // 同步开 → 2 秒后被覆盖；延时 7 秒开 → 那一次正好落在 startPlayback 之前，0.9 秒后又被清。
        // 所以这里不猜时间，等「真的出帧」（buffering 落回 false）再开，最多等 40 秒。
        var tries = 0
        val open = object : Runnable {
            override fun run() {
                tries++
                val st = coordinator.uiState
                // 调节轨道要多等几拍：起播瞬间播放器会自己把控制台弹出来（auto_fade），
                // 那一刻开轨道会被 CONSOLE 盖掉 —— 实测第 3 次探测（约 4.5 秒）正好撞上。
                val needFrames = if (kind == "adjust") tries >= 8 else true
                // 2.5.1-alpha29：`settings:<page>` 在**片库态**也要能开。
                // 原来只认「播放页且出帧」，于是「在模拟器里拍一张设置页」必须先在片库里
                // 点开一部片子 —— 而设置页本身跟播放没有任何关系，这条限制纯属历史遗留。
                val ready = if (kind == "settings" || kind == "ovl") {
                    st.screen == VrScreen.LIBRARY || (st.screen == VrScreen.PLAYER && !st.buffering)
                } else if (kind == "confirm") {
                    // 2.5.2-alpha18：格式确认卡本身就是一层 overlay，`screen` 还停在进入点
                    // （片库/播放），旧判据「必须是 PLAYER 且出帧」把它挡在门外 —— 于是
                    // 无头模拟器上任何新片都永远卡这张卡。判据改成「看 overlay 在不在」。
                    st.overlay == VrOverlay.FORMAT
                } else if (kind == "adjust") {
                    // 2.5.2-alpha18：浮层取证不再要求「已经是播放页」。
                    // 理由：这张浮条是纯 UI 画布上的浮层，形态与数值跟在哪一屏无关；
                    // 而模拟器上 intent 起播会被格式确认卡挡住（pendingOpen 那条路走不到），
                    // 结果「浮条本体」永远拍不到。这里放开的是**取证件**，不是用户路径。
                    true
                } else {
                    st.screen == VrScreen.PLAYER && !st.buffering
                }
                if (ready && needFrames) {
                    if (kind == "confirm") {
                        // 2.5.1-alpha11：新片的格式确认卡。探测要 5–6 秒才把 pendingOpen 摆好，
                        // 所以这里每半秒试一次、直到真的按掉；按不掉（不是新片 / 已在播）也写一行。
                        if (coordinator.debugConfirmFormat()) {
                            RunLog.append(
                                this@VrActivity, "debug",
                                "格式确认卡已采用建议（出帧后第 $tries 次探测）"
                            )
                            return
                        }
                        // 2.5.2-alpha18：`--es overlay confirm` 走 intent 起播时 pendingOpen 为 null，
                        // 上面那条（那条是「从片库点开」的路）会一直返回 false。这里补一步：
                        // 只要确认卡真的在屏上，就按「就用这个」同一个动作（VrAction.SetFormat +
                        // 建议格式）按掉它，而不是绕过确认去起播。
                        if (st.overlay == VrOverlay.FORMAT) {
                            coordinator.handle(VrAction.SetFormat(st.suggestedFormat), InputChannel.SYSTEM)
                            RunLog.append(
                                this@VrActivity, "debug",
                                "格式确认卡按建议按掉（intent 起播路径，第 $tries 次探测）"
                            )
                            return
                        }
                        if (tries < 60) handler.postDelayed(this, 500L)
                        return
                    }
                    if (kind == "longpress") {
                        // 纸盒触控片的长按在模拟器里注入不了（input tap 进不到 onTouchEvent），
                        // `input keyevent --longpress` 也只是带个 flag、按住时长不到 600ms。
                        // 所以这里直接发 LONG_PRESS 触发事件，把 TriggerDispatcher 那条分支真正跑一遍。
                        //
                        // alpha9：长按不再只认片库，语义是「回进入点」，所以这条通道要连发三次
                        // 把三种情形都走一遍（日志可逐行核对）：
                        //   ① 播放页长按 → 片库（进入点是片库）
                        //   ② 片库（刚从播放退回来）长按 → 回到那一部
                        //   ③ 播放页再长按 → 又回片库（不会一路退出去）
                        coordinator.handle(VrAction.Back, InputChannel.SYSTEM)
                        handler.postDelayed({
                            injectTrigger(TriggerKind.LONG_PRESS)
                            RunLog.append(
                                this@VrActivity, "debug",
                                "长按注入 1/3（片库 · ${tries} 次探测后）"
                            )
                        }, 900L)
                        handler.postDelayed({
                            injectTrigger(TriggerKind.LONG_PRESS)
                            RunLog.append(this@VrActivity, "debug", "长按注入 2/3（应已回到播放）")
                        }, 2_100L)
                        handler.postDelayed({
                            injectTrigger(TriggerKind.LONG_PRESS)
                            RunLog.append(this@VrActivity, "debug", "长按注入 3/3（应已回到片库）")
                        }, 3_300L)
                        return
                    }
                    if (kind == "adjust") {
                        // 2.5.2-alpha18：先把姿势提示层让位，再开浮条；开完 0.7 秒自己落盘一张
                        // 平面转储 —— 不靠外部掐时间，浮条本体（8 秒活口）一定能在图里。
                        coordinator.debugPrepAdjust()
                        coordinator.handle(VrAction.OpenAdjust(arg), InputChannel.SYSTEM)
                        com.gazereel.vr.render.UiDump.arm(
                            java.io.File(getExternalFilesDir(null), "ui-dump.png"), 700
                        )
                        RunLog.append(
                            this@VrActivity, "debug",
                            "浮层直达 adjust:$arg（出帧后第 $tries 次探测，0.7s 后落盘）"
                        )
                        return
                    }
                    if (kind == "tune") {
                        // 2.5.2-alpha15：瞳距调校平时只能「设置页 → 凝视那一行」两步进，
                        // 而模拟器一条 intent 只认一个 gaze，第二步永远打不出去 ——
                        // 界面改了却拍不到「前/后」对照。这里走和那一行完全相同的动作，
                        // 不绕过 PLAYER 前置：不是播放页时它自己会拒绝并写一行日志。
                        if (arg == "ipd") {
                            // 12-09：姿势提示层（"摆正一下头"）层序比浮条高，`arm:1` 之后
                            // 检测器一动就会冒出来把胶囊顶掉 —— 落盘图里只剩准星。
                            // 和 adjust 一样先让它让位。
                            coordinator.debugPrepAdjust()
                            coordinator.handle(VrAction.StartIpdTuning, InputChannel.SYSTEM)
                            // 12-09：和 adjust 一样顺手落一张平面转储 —— 瞳距胶囊是唯一
                            // 需要「同一屏上量尺寸」的浮层，靠外面掐时间截屏太容易错过。
                            com.gazereel.vr.render.UiDump.armIpdVisible(
                                java.io.File(getExternalFilesDir(null), "ui-dump.png")
                            )
                            RunLog.append(
                                this@VrActivity, "debug",
                                "浮层直达 tune:ipd（出帧后第 $tries 次探测，等浮条可见再落盘）"
                            )
                            return
                        }
                    }
                    if (kind == "ovl") {
                        // 2.5.2-alpha8：五个浮层（筛选 / 格式 / 字幕轨 / 字幕样式 / 换片库）
                        // 平时都要点进去才看得到，模拟器里片库恒空、没有片可播，等于拍不到。
                        // 这条调试通道直接把浮层打开，让「拍一张稿面对照」不再依赖有片子。
                        val act = when (arg) {
                            "filter" -> VrAction.OpenFilter
                            "fmt" -> VrAction.OpenFormat
                            "sub" -> VrAction.OpenSubtitleTracks
                            "styl" -> VrAction.OpenSubtitleStyle
                            "cab" -> VrAction.OpenCabinets
                            else -> null
                        }
                        if (act != null) {
                            coordinator.handle(act, InputChannel.SYSTEM)
                            RunLog.append(
                                this@VrActivity, "debug",
                                "浮层直达 ovl:$arg（出帧后第 $tries 次探测）"
                            )
                            return
                        }
                        RunLog.append(this@VrActivity, "debug", "ovl 不认识的名字：$arg")
                        return
                    }
                    coordinator.handle(VrAction.OpenSettings, InputChannel.SYSTEM)
                    if (page != 0) {
                        coordinator.handle(VrAction.SettingsPage(page), InputChannel.SYSTEM)
                    }
                    // `gazeseq` 第二步：浮层开出来 400ms 后把落点钉到目标上。
                    // 放在这里而不是 onCreate，是因为「空白闸门」只有在浮层出现那一刻
                    // 才被置位（`GazeDetector:302`）——早钉晚钉都不对，必须卡在开屏之后。
                    pendingGazeSeq?.let { p2 ->
                        handler.postDelayed({
                            gaze.debugPoint = p2
                            RunLog.append(this@VrActivity, "debug", "准星第二步落到 (${p2.x}, ${p2.y})")
                        }, 400L)
                    }
                    RunLog.append(
                        this@VrActivity, "debug",
                        "浮层直达 settings:$page（出帧后第 $tries 次探测）"
                    )
                } else if (tries < 40) {
                    handler.postDelayed(this, 1_000L)
                }
            }
        }
        handler.postDelayed(open, 1_500L)
    }

    /** 验收项号，只写日志。 */
    private var pendingItem: String? = null

    /** 只尝试一次：片库 Flow 每次变动都会回调，重复起播会把正在看的片顶掉。 */
    private var pendingClipTried = false

    /**
     * 验收请求的落地时刻：片库第一次非空之后。
     *
     * 太早（items 还没到）会把「片库为空」当成「没找到」；太晚（等用户操作）就不是自动了。
     * 命中与没命中都写日志，`verify` 标签是脚本读回执的唯一依据 —— 没有这一行，
     * 脚本就分不清「片子没起播」和「起播了但不是这一部」。
     */
    private fun consumePendingClip() {
        if (pendingClipTried) return
        val clip = pendingClip ?: return
        if (coordinator.uiState.items.isEmpty()) return
        pendingClipTried = true
        val hit = runCatching { coordinator.playByTitle(clip) }
            .onFailure { RunLog.append(this, "verify", "起播失败 ${it.javaClass.simpleName}: ${it.message?.take(120)}") }
            .getOrNull()
        val tag = ClipRequest.describe(pendingItem, clip)
        if (hit == null) {
            RunLog.append(this, "verify", "未命中 · $tag（片库无此影片：先添加片库、索引完成后再试）")
            coordinator.showMessage("片库中无《$clip》")
        } else {
            RunLog.append(this, "verify", "命中 · $tag → $hit")
        }
    }

    /**
     * V2.18：池子必须是字段，退出时要关。
     *
     * 真机反馈「取消勾选之后再扫描提示失败，要完全退出 APP 重开才能成功」。
     * 查下来是一次**连接泄漏**：这里原本是局部变量，`onDestroy` 够不着它，
     * 于是每进一次 VR 就在 NAS 上留下一条没关的 SMB 会话。
     * 进出几次之后 NAS 的并发连接被占满，配置页再扫描就连不上了——
     * 而重启 App 会把所有连接放掉，所以「重开就好了」。
     */
    private var pool: SmbSessionPool? = null

    private fun boot() {
        stage("database")
        val database = AppDatabase.get(this)
        val credentials = CredentialStore(this)
        val pool = SmbSessionPool().also { this.pool = it }
        val settings = SettingsRepository(this)
        val library = LibraryRepository(database)

        // V2.7.9：识别规则换代后，旧的格式记忆是有毒的。
        //
        // 19:23 那轮用户在格式确认里接受了「360 球面 Mono」，那条结论被写进覆盖表；
        // 之后无论探测到什么都不再采用，一律优先用覆盖表 ——
        // 于是左右分幅的 180 被当成 360 Mono 渲染，正中看到的就是两幅的接缝。
        // 覆盖表里存的是「旧规则 + 用户误选」的产物，一次性清掉，代价只是重选一次。
        stage("format-memory")
        runCatching {
            val prefs = getSharedPreferences("gazereel", MODE_PRIVATE)
            if (prefs.getInt(LibraryRepository.MEMORY_VERSION_KEY, 0) <
                LibraryRepository.MEMORY_VERSION
            ) {
                kotlinx.coroutines.runBlocking { library.clearFormatMemory() }
                prefs.edit()
                    .putInt(LibraryRepository.MEMORY_VERSION_KEY, LibraryRepository.MEMORY_VERSION)
                    .apply()
                RunLog.append(this, "fmt", "旧格式记忆已清空（识别规则已换代）")
            }
        }

        stage("ui-layer")
        val posters = PosterRepository(this)
        // 无封面时的通用占位封面。inSampleSize = 2 解码（627×940）：三档图区最大才
        // 176×264，原图 1254×1881 全尺寸要 9.4 MB 常驻，没必要；减半后约 2.4 MB，
        // 而且在 cover 裁切下肉眼无差。
        val placeholderPoster = runCatching {
            val opts = android.graphics.BitmapFactory.Options()
            opts.inSampleSize = 2
            android.graphics.BitmapFactory.decodeResource(
                resources, R.drawable.poster_placeholder, opts
            )
        }.getOrNull()
        // 「画面格式」六格缩略图 = 稿里那六张 canvas 的原始像素（200×84），直接解码。
        // 第一版是照稿的 JS 在 Kotlin 里逐像素重算，结果 2D 与鱼眼两格的边界对不上稿
        // （稿的 2D 幕是球面上按 tan 比例裁出来的弧边），既然稿已经算好了就用它的结果。
        val formatPreviews = listOf("360", "180", "220", "270", "2d", "fisheye")
            .mapNotNull { key ->
                runCatching {
                    assets.open("format/preview_$key.png").use { BitmapFactory.decodeStream(it) }
                }.getOrNull()?.let { key to it }
            }.toMap()
        val uiLayer = VrUiLayer(posters::load, placeholderPoster, formatPreviews)
        // 取证件在**这里**再读一次 intent，而不是靠 [pendingHold] 传过来：那段解析跑在这个
        // 位置之后，靠字段中转会拿到 null（实测四张 hold 图与原图逐字节同尺寸）。
        runCatching {
            intent?.getStringExtra(DEBUG_OVERLAY)
                ?.split('|', ',')
                ?.map { it.trim() }
                ?.firstOrNull { it.substringBefore(':', it) == "hold" }
                ?.substringAfter(':', "")
        }.getOrNull()?.takeIf { it.isNotEmpty() }?.let {
            uiLayer.debugHold = it
            RunLog.append(this, "debug", "取证 hold:$it（uiLayer 建好即挂）")
        }
        // 2.9.2：`cabdemo:1` —— 切换片库改成双列列表后要用真实行来拍，
        // 可模拟器片库恒空、没有柜子可画（空态那条分支只有一块 316 高的提示板）。
        // 这里塞一组**仅取证件用**的假柜子（含超长柜名，用来核省略号），
        // 只在 debuggable 包生效，不影响任何真实数据路径。
        runCatching {
            intent?.getStringExtra(DEBUG_OVERLAY)
                ?.split('|', ',')
                ?.map { it.trim() }
                ?.firstOrNull { it.substringBefore(':', it) == "cabdemo" }
                ?.substringAfter(':', "")
                ?.toIntOrNull()
        }.getOrNull()?.let { n ->
            uiLayer.debugCabinets = com.gazereel.vr.ui.demoCabinets(n)
            RunLog.append(this, "debug", "取证 cabdemo:$n（切换片库假柜子 $n 个）")
        }
        if (intent?.getBooleanExtra("dumpui", false) == true) {
            val delay = intent.getIntExtra("dumpdelay", 15000).toLong()
            com.gazereel.vr.render.UiDump.arm(
                java.io.File(getExternalFilesDir(null), "ui-dump.png"), delay
            )
        }
        val sourceFactory = RandomAccessSourceFactory(pool, credentials, this)
        val dataSourceFactory = UnifiedDataSourceFactory(sourceFactory)
        // alpha8：再给一个字幕仓储一个 ContentResolver —— 手机视频是 content:// 的，
        // 同名 .srt 只能经媒体库文件表去认（见 SubtitleRepository.mediaSidecar）。
        val subtitles = SubtitleRepository(sourceFactory, contentResolver) { msg ->
            com.gazereel.vr.data.RunLog.append("sub", msg)
        }
        // V2.7.6：播放前读一次容器里的球面声明与真实宽高，不再靠文件名猜格式。
        val prober = FormatProber(sourceFactory, this)
        // 2.5.2-alpha15：VR 内「重扫片库」的执行体。索引器一直只在配置页里 new，
        // 所以在盒子里没有任何扫描入口 —— 这里给 VR 侧建一个，只服务侧栏那一项。
        val indexer = MediaIndexer(this, database, pool, credentials)

        // 2.5.2-alpha26：**零片源也要能看片**。
        // 片源此前只在配置页 `SetupActivity` 里创建；直接进 VR（首装后没走添加流程、
        // 或库被清空）时 `source` 表 0 行 → `media_item` 0 行，`observeAll()` 推上来
        // 永远是空表，日志恒 `LIBRARY/NONE items=0`，界面上就是「片库是空的」。
        // 这里在后台补一条「手机里的视频」（address 留空 = 整机全部，见 LocalVideoScanner），
        // 并扫一次：MediaStore 查询是秒级，用户新拷进来的片子下次进 VR 就能看到。
        //
        // 2.7.3-alpha3：**用户自己删光的片库，不许在这里偷偷补回来。**
        // 实测过：删掉唯一片库 → 进 VR → 片库凭空复活（手机上多出一行、VR 里恒显示
        // 「未发现影片」）。删除被撤销比空库难看一百倍，所以补建前先看这笔账：
        // 标记在 `SetupActivity.performDelete` 删到 0 时置位、任一片库重建时清除。
        val sourcesEmptiedByUser = getSharedPreferences("gazereel", MODE_PRIVATE)
            .getBoolean("sources_emptied", false)
        lifecycleScope.launch(Dispatchers.IO) {
            if (sourcesEmptiedByUser) {
                RunLog.append(this@VrActivity, "scan", "片库被用户删光过 · 不补建默认片源")
                return@launch
            }
            val local = database.sourceDao().all().firstOrNull {
                it.type == SourceType.LOCAL.name && it.address.isBlank()
            }
            val src = local ?: run {
                val created = SourceEntity(
                    type = SourceType.LOCAL.name,
                    address = "",
                    displayName = "手机里的视频"
                )
                val id = database.sourceDao().upsert(created)
                RunLog.append(this@VrActivity, "scan", "补建默认片源「手机里的视频」 id=$id")
                created.copy(id = id)
            }
            runCatching { indexer.scan(src, includePosters = true) }.onFailure { error ->
                RunLog.append(
                    this@VrActivity, "scan",
                    "本机片源扫描失败 · " + (error.message ?: error.javaClass.simpleName).take(120)
                )
            }
        }

        // alpha39 纯复刻：头追与光学整体交给官方 Cardboard SDK（EKF 融合、陀螺零偏
        // 估计、50ms 姿态预测、显示空间旋转补偿、neck model、每眼矩阵与桶形畸变）。
        // 工程里没有手写 TYPE_ROTATION_VECTOR 链路，也没有自研离轴视锥。
        headset = createHeadset()
        run {
            val s = settings.current
            RunLog.append(
                this, "pose",
                "mode=cardboard · 头追坐标=Y-up（Cardboard SDK 约定，无方向开关）" +
                    " · 瞳距 ${VrSettings.ipdLabel(s.ipdHalfMm)}" +
                    "（每眼光轴位移 ${"%.1f".format(Optics.lensShiftDeg(s.ipdMm))}°）"
            )
        }
        stage("headset")
        stage("player")
        val dispatcher = ActionDispatcher { action, channel -> coordinator.handle(action, channel) }
        player = PlayerController(this, dataSourceFactory, library) { state ->
            coordinator.onPlaybackState(state)
        }

        stage("coordinator")
        coordinator = VrCoordinator(
            scope = lifecycleScope,
            library = library,
            player = player,
            settings = settings,
            headset = headset,
            subtitles = subtitles,
            systemVolume = SystemVolume(this),
            prober = prober,
            rescanLibrary = { indexer.rescanAll() },
            onExit = { finish() },
            onRecenter = { gaze.reset() },
            context = this,
            // alpha9：字幕轨浮层里的「从文件选字幕…」→ 系统文件选择器。
            onPickSubtitle = { subtitlePicker.launch(arrayOf("*/*")) },
            // 2.9.10：VR 里的亮度条必须是**真的**——改的是本窗口亮度。
            // 2.9.11：`null` 只在退出 VR 时下发（交还系统）；VR 期间按 `vrBrightness` 钉住。
            applyWindowBrightness = { percent ->
                // `onStop` / `onDestroy` 也会来交还一次，那时窗口可能已经 detach ——
                // 拿不到就跳过，别为一个亮度把退出路径炸出 BadTokenException。
                runCatching {
                    val lp = window.attributes
                    val next = if (percent == null) {
                        android.view.WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                    } else {
                        (percent / 100f).coerceIn(0.05f, 1f)
                    }
                    val changed = lp.screenBrightness != next
                    lp.screenBrightness = next
                    // 2.10.3：显式走 `setAttributes`，别只依赖属性赋值的投影 ——
                    // 这一条是「退出后屏幕还按 VR 档亮着」唯一能一眼看到落地的证据。
                    window.setAttributes(lp)
                    if (changed) {
                        RunLog.append(
                            "ui",
                            if (percent == null) {
                                "窗口亮度 → 交还系统（BRIGHTNESS_OVERRIDE_NONE）"
                            } else {
                                "窗口亮度 → ${percent}%（VR 内接管）"
                            }
                        )
                    }
                }
            }
        )
        // 同 `gaze:x;y`：`arm:1` 在 onCreate 里就下发，那时 coordinator 还没建。
        if (pendingArmGaze) coordinator.debugArmGaze()
        // `hold:vol` 同理：冷启动时它比协调器先出生，建好之后才补上。
        pendingHoldKey?.let { coordinator.debugHoldPeek(it, pendingHoldMs) }

        stage("inputs")
        // V2.14：不再把头动当「操作」。准星落点抖 8px 就调 touch()，
        // 手机塞在纸盒里一直在抖，控制台因此永远等不到 8 秒静默。
        gaze = GazeDetector(
            uiLayer, headset, dispatcher, settings,
            { coordinator.uiState }
        )
        // debugOpenOverlay() 跑在 boot() 之前，`gaze` 那时还没建（lateinit），
        // 所以 `gaze:x;y` 先把落点存在这里，等探测器建好再交过去。
        pendingDebugGaze?.let { gaze.debugPoint = it; if (::renderer.isInitialized) renderer.debugCursor = it }
        trigger = TriggerDispatcher(
            uiLayer, headset, dispatcher, settings,
            { coordinator.uiState }, { coordinator.touch() }
        )

        stage("renderer")
        // 2026-12-09：确认事件按序号单向传给绘制层，做稿里那「满格停 200ms + 淡出 300ms」。
        // 只在这个 GL 线程的 provider 里读，序号变化就转一次，不另开通道。
        var seenConfirm = 0
        renderer = VrRenderer(
            headset, uiLayer, settings, assets,
            { coordinator.uiState },
            {
                if (gaze.confirmSeq != seenConfirm) {
                    seenConfirm = gaze.confirmSeq
                    uiLayer.noteGazeConfirm(gaze.lastConfirmId)
                }
                gaze.currentId to gaze.progress
            }
        )
        renderer.onGlReady = { surface ->
            RunLog.append(this, "gl", "surface ready")
            runOnUiThread {
                // alpha35：GL 真正起来了才算「这次进 VR 成功」，
                // 清掉首屏常挂的「上次进 VR 没成功」。播放失败会在这之后另写，
                // 启动失败走 showFailure() 也会重写，两者都不会被误清。
                CrashLog.clear(this)
                player.setSurface(surface)
            }
        }
        renderer.onGlError = { t ->
            RunLog.append(this, "gl", "失败 ${t.javaClass.simpleName}: ${t.message?.take(200)}")
            runOnUiThread { showFailure(t) }
        }
        stage("surface")
        glView = VrSurfaceView(this)
        // 必须 setRenderer 之后才能设 renderMode（GLSurfaceView 的 GLThread 此时才存在）。
        glView.bind(renderer)
        // 2.3.0：帧纹理按片源像素尺寸分配，尺寸回调必须落到 GL 线程。
        // 先补一次「已经报过的那一枪」—— onVideoSizeChanged 一次播放只来一次，
        // 而它很可能发生在 bind 之前（setSurface 在 onGlReady 里，往往更晚，但不保证）。
        player.onVideoSize = { w, h ->
            // alpha13：状态也要这一枪 —— 幕面画幅由它算（渲染器那份只用于分配帧纹理）。
            runCatching { coordinator.noteVideoSize(w, h) }
            runCatching { glView.queueEvent { renderer.setVideoSize(w, h) } }
        }
        player.lastVideoSize?.let { (w, h) ->
            runCatching { coordinator.noteVideoSize(w, h) }
            runCatching { glView.queueEvent { renderer.setVideoSize(w, h) } }
        }
        // alpha35：屏幕空间中心线叠在 GL 之上。GL 画面先加、中心线后加，
        // 后者透明，两眼各画各的，中间这条竖线始终落在**物理屏幕**中线上。
        val root = FrameLayout(this)
        root.addView(
            glView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        val line = CenterLineView(this)
        root.addView(
            line,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        centerLine = line
        setContentView(root)

        stage("headset-start")
        headset.attachTriggerListener { event ->
            runOnUiThread { trigger.onTrigger(event) }
        }
        headset.start()
        // alpha35：正前方由戴稳后按下的**纸盒物理触发键**定一次
        // （ArmGaze → recenterTo(当前姿态, 400ms)）。Provider 的「姿态稳定后自动定基准」
        // 只是没按过触发键时的兜底；任何显式 recenterTo / recenter / recenterYaw
        // 都会撤销它，不会在几秒后把用户定的方向覆盖掉。
        // 这里不能直接调 recenter()：此刻还没收到过姿态数据，rotation 仍是单位矩阵，
        // 第一帧真数据一到画面就跳到手机的绝对朝向。
        player.onEnded = { mediaId -> coordinator.autoPlayNext(mediaId) }
        player.onError = { message -> coordinator.showMessage(message) }

        lifecycleScope.launch {
            // V2.17：这里必须是「只含未隐藏的片库」，而且要和「全部片源」一起给——
            // 原来读的是 all()，隐藏对 VR 完全无效；而配置页反过来只读 enabled，
            // 隐藏之后再也显示不回来。两个查询接反了，是两个方向的死路。
            database.sourceDao().observeEnabled().collect { enabled ->
                val all = withContext(Dispatchers.IO) { database.sourceDao().all() }
                coordinator.setSources(
                    all.associateBy { it.id },
                    enabled.map { it.id }.toSet()
                )
            }
        }
        lifecycleScope.launch {
            database.mediaDao().observeAll().collect { items ->
                coordinator.loadItems(items)
                consumePendingClip()
            }
        }
        lifecycleScope.launch {
            database.progressDao().observeAll().collect { all -> coordinator.loadProgress(all) }
        }

        // V2.46 / P0：通知权限一律在戴镜前的 SetupActivity 申请。
        // 原来这里在 IMMERSIVE_STICKY 全屏里弹系统授权框，手机已经塞进纸盒，
        // 用户既看不清也够不着，而且没有 onRequestPermissionsResult 处理结果。
        // alpha7：服务启动已挪到 onCreate 里 boot() 之前，见 startPlaybackService()。

        stage("ready")
        // 走到这里说明整套初始化都过了，撤掉「正在启动」标记。
        CrashLog.clearBootMarker(this)
        handler.post(tick)
    }

    /**
     * 把「闪退」变成一页能读的错误说明：写日志 + 在屏幕上说清哪一步失败。
     * 用户不需要连电脑，照着屏幕上的字就能反馈。
     */
    private fun showFailure(t: Throwable) {
        CrashLog.write(this, t, bootStage)
        // alpha35：Java 层异常已被 onCreate 接住，进程没死，不是 native 崩溃。
        // 不清标记的话，下次启动会拿它当「Cardboard 崩过」把官方头追白禁掉。
        CrashLog.clearBootMarker(this)
        RunLog.append(
            this,
            "FAIL",
            "$bootStage ${t.javaClass.simpleName}: ${t.message?.take(200)}"
        )
        runCatching { handler.removeCallbacks(tick) }
        // 初始化没走完时，PlayerController 的定时器仍会回调还没建好的 coordinator，
        // 不在这里停掉就会在错误页上二次崩溃。
        if (::player.isInitialized) runCatching { player.release() }
        if (::headset.isInitialized) runCatching { headset.stop() }
        val scroll = android.widget.ScrollView(this).apply {
            setBackgroundColor(getColor(R.color.vr_bg))
        }
        val text = android.widget.TextView(this).apply {
            // theme-ignore: 失败页底是定色 vr_bg（深色），不跟手机明暗走，字恒为近白。
            setTextColor(0xFFEAF2FA.toInt())
            textSize = 14f
            setPadding(56, 120, 56, 120)
            text = buildString {
                appendLine("进入 VR 失败了")
                appendLine()
                appendLine("发生在：$bootStage")
                appendLine("${t.javaClass.simpleName}: ${t.message ?: "没有更多信息"}")
                appendLine()
                appendLine("这一步已经记进日志。返回上一页会看到「上次进入 VR 失败」，")
                appendLine("点开就能把详细内容发出来。下面是技术细节：")
                appendLine()
                append(t.stackTraceToString().take(2000))
            }
        }
        scroll.addView(text)
        runCatching { setContentView(scroll) }
    }

    /**
     * alpha6：已经在 VR 里时，再从文件管理器/相册「用凝影打开」另一部片。
     *
     * standard launchMode 下系统不会新建实例，而是把新 intent 投给现有实例并调这里
     * （实测日志：`Activity not started, intent has been delivered to currently
     * running top-most instance`）。不接这一枪，用户在别的 App 里点了视频却**什么
     * 都没发生**——比报错更难理解，因为他刚刚才成功打开过一次。
     *
     * 只认 content/file 两种 scheme，与 onCreate 同一套判据；具体能不能读由
     * openExternal 里那次 openFileDescriptor 试读决定，这里不做重复判断。
     */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // 让 getIntent() 与当前真正在处理的那一份保持一致，
        // 否则后续任何读 intent 的代码拿到的还是第一次进来的 URI。
        setIntent(intent)
        // 2.5.2-alpha30：热启动也认取证 token。
        //
        // 起因：音量/亮度浮条只在「控制台已显示 + 准星压在按钮上」才出现，
        // 而控制台要按一下触发键才出来 —— 于是冷启动时把准星钉住的那一次，
        // 浮条根本不存在，永远拍不到它。这里让第二次 intent 能把准星重新钉一次：
        // 先 `input keyevent 66` 唤出控制台，再 `am start … --es gazereel.debug.overlay 'gazeseq:…'`。
        // 只动 debug 通道，正式包里这个 extra 读都不读。
        debugOpenOverlay()
        val uri = intent.takeIf { it.action == Intent.ACTION_VIEW }?.data
            ?.takeIf { it.scheme == "content" || it.scheme == "file" } ?: return
        if (!::coordinator.isInitialized) return
        RunLog.append(this, "play", "external 热打开 ${uri.lastPathSegment}")
        coordinator.openExternal(uri)
    }

    override fun onResume() {
        super.onResume()
        if (::glView.isInitialized) glView.onResume()
        // V2.46 / P0：临时离开再回来，不再铺「戴稳了？」全屏遮罩。
        // 只清凝视停留进度（1 秒静默）就足以防误触；画面、进度、控制台都保持。
        if (::coordinator.isInitialized) {
            if (::gaze.isInitialized) gaze.reset()
            coordinator.onReturnForeground()
            // 2.9.11：`onPause` 里把亮度交还了系统（退出后手机要跟着环境光），
            // 回到 VR 必须重新接管，否则来电/锁屏回来会停在系统给的亮度上。
            coordinator.reapplyWindowBrightness()
            // 2.10.10：回到 VR 时若还有一次押后的撤覆盖在排队，必须取消 —— 否则它会在
            // 260ms 后把刚重新接管的亮度交还出去（来电挂断回来，屏幕当场变暗）。
            cancelHeldRelease()
            // 2.10.5：回到 VR 等于「又要接管窗口亮度了」，清掉退出时那次自动亮度触发标志 ——
            // 否则第二次离开 VR 就不会再恢复自动亮度（用户会以为「又坏了」）。
            autoBrightnessRestored = false
            // 2.10.7：**没授权「修改系统设置」就在这里说一句**。
            //
            // 没有这个权限，退出 VR 时那次「重新触发自动亮度」只会写一行日志 ——
            // 用户看到的仍然是「退出后亮度不跟随环境光」。而出口在手机设置页，
            // 他若不知道有这件事，就永远不会去点。只在 VR 内提示、不跳系统设置
            // （Cardboard 离开即退出 VR），与空间音频、所有文件访问那两条同一口径。
            coordinator.hintBrightnessNeedsPhoneOnce()
            handler.removeCallbacks(tick)
            handler.post(tick)
        }
    }

    override fun onPause() {
        // V2.46 / P0：来电 / 锁屏 / 切后台时暂停播放并保存断点，
        // 不再让声音在后台外放、自动连播把进度跑掉。
        if (::coordinator.isInitialized) {
            coordinator.onLeaveForeground()
            // 2.9.11：离开 VR 立刻把窗口亮度交还系统 —— 接管只在 VR 期间成立，
            // 摘了盒子看手机时，屏幕必须跟着环境光走。
            // 2.10.10：交还前先让自动亮度重跑一次采样，并在采样到位前继续用窗口覆盖
            // 压着面板 —— 见 holdWindowThroughAutoBrightnessRestore()。
            holdWindowThroughAutoBrightnessRestore()
        }
        if (::glView.isInitialized) glView.onPause()
        // 后台不再每 33ms 轮询头追与 UI，省电也避免状态在看不见时继续推进。
        handler.removeCallbacks(tick)
        // alpha11：挂起中的单击不能在后台落地，否则回来时凭空执行一次控件动作。
        cancelPendingTap()
        super.onPause()
    }

    /**
     * 2.10.3：**交还亮度的兜底点**。
     *
     * `onPause` 是主路径，但它有两条漏网：① Activity 被直接 finish（返回键连按两次、
     * 系统回收）时，窗口还没销毁、`onPause` 之后仍有若干帧在合成，这一帧若沿用接管值
     * 就是用户说的「退出 VR 后亮度没被系统接管」；② 某些机型 `onPause` 与窗口移除
     * 之间有延迟，属性改了但没走完一次 relayout。
     *
     * 所以 `onStop` / `onDestroy` 各再交还一次（幂等：值相同就不写、也不打日志）。
     */
    override fun onStop() {
        // 2.10.10：押后的撤覆盖若还没到点，就地落地 —— 窗口这时已经不可见、覆盖本来
        // 也不再生效，留一个挂着的 Runnable 只会让下次进来被它偷袭。
        cancelHeldRelease()
        if (::coordinator.isInitialized) coordinator.releaseWindowBrightness()
        // 2.10.5：交还窗口亮度**不等于**屏幕会回到环境光对应的亮度 —— 自动亮度只在光感
        // 回调到来时才重算，摘了盒子那几十秒屏幕会停在 VR 那一档。这里补一次「关掉再打开
        // 自动亮度」，强制它重跑采样（见 SystemBrightness.restoreAutoMode）。
        // 2.10.10：`onPause` 已触发过时这里返回 0，不重复 toggle。
        restoreAutoBrightnessAfterVr()
        super.onStop()
    }

    /** 2.10.5：本次离开 VR 是否已触发过自动亮度（同一 Activity 反复进后台只做一次）。 */
    private var autoBrightnessRestored = false

    /**
     * 2.10.10：**一次押后的「交还窗口亮度」**。
     *
     * `onPause` 原本立刻把窗口覆盖撤掉，`onStop` 再去 toggle 自动亮度，于是面板先掉回
     * `SCREEN_BRIGHTNESS` 种子值、再被 toggle 弹两下（手动 / 自动）。三次跳变挤在肉眼
     * 可见的几百毫秒里，用户的描述是「退出 VR 的亮度 toggle 会让屏幕闪一下」。
     */
    private var releaseHeld = false
    private val releaseHold = Runnable {
        releaseHeld = false
        if (::coordinator.isInitialized) coordinator.releaseWindowBrightness()
    }

    /**
     * 2.10.10：退出 VR 时把「撤覆盖」押后到自动亮度采样到位之后。
     *
     * toggle 本身躲不开：`AutomaticBrightnessController` 只在光感回调到来时才重算面板亮度，
     * 摘了盒子那几十秒屏幕会停在 VR 那一档（2.10.5 的成因），逼它重跑采样只能靠
     * 「手动 → 自动」这两次写。但**这两次写不必让用户看见**——`onPause` 那一刻窗口还没
     * 退场，`window.screenBrightness` 仍压着面板，借这段重叠把 toggle 压到覆盖底下，
     * 等自动值算出来再撤。用户只看到一次变化：VR 那一档 → 环境光对应的那一档。
     *
     * 不需要 toggle 的情形（没授权 / 用户自己关了自动亮度 / 本次已触发过）返回 0：
     * 立刻撤覆盖——没有任何东西要遮，多押一段只会让屏幕更晚回到环境光。
     */
    private fun holdWindowThroughAutoBrightnessRestore() {
        if (!::coordinator.isInitialized) return
        val holdMs = restoreAutoBrightnessAfterVr()
        if (holdMs <= 0) {
            coordinator.releaseWindowBrightness()
            return
        }
        handler.removeCallbacks(releaseHold)
        releaseHeld = true
        handler.postDelayed(releaseHold, holdMs.toLong())
    }

    /** 押后的撤覆盖若还在排队就取消（回到 VR 时要重新接管，不能被它撤掉）。 */
    private fun cancelHeldRelease() {
        if (!releaseHeld) return
        handler.removeCallbacks(releaseHold)
        releaseHeld = false
    }

    /**
     * 2.10.5：把「自动亮度」重新触发一次，每次离开 VR 只做一次。
     *
     * **返回需要遮住这段 toggle 的毫秒数**（2.10.10）：0 表示没触发、无需遮挡。
     * 260 = 两次写之间的 90ms + 自动采样落位的一道余量（约 4 帧）。
     *
     * 幂等标志在 [onResume] 里清零：同一个 Activity 可能反复进后台（来电、锁屏），
     * 每次回来都会重新接管窗口亮度，所以每次离开也该重新触发一次自动亮度。
     *
     * 没有 `WRITE_SETTINGS` 时什么都不做、只写一行日志 —— 不静默假装成功（DT 老账：
     * 「改完没效果，日志也不说」，排障时最费时间的就是这种）。用户自己关掉了自动亮度
     * 也不碰：那是他的选择，不该被我们这个「恢复」动作替他打开。
     */
    private fun restoreAutoBrightnessAfterVr(): Int {
        if (autoBrightnessRestored) return 0
        autoBrightnessRestored = true
        val systemBrightness = com.gazereel.vr.player.SystemBrightness(this)
        if (!systemBrightness.canWrite()) {
            RunLog.append(this, "ui", "自动亮度 → 未授权修改系统设置，退出后需手动触发一次")
            return 0
        }
        if (!systemBrightness.isAutoMode()) {
            RunLog.append(this, "ui", "自动亮度 → 系统自动亮度未开，不代改（手机页「亮度跟随环境光」有读数）")
            return 0
        }
        // 里面要睡 300ms 两写、再轮询到面板换值（最长 1200ms），不能在主线程做。
        Thread {
            val h = systemBrightness.handoffAutoMode()
            val verdict = when {
                !h.wrote -> "未执行：${h.reason}"
                h.landed -> "已交接：面板 ${h.beforeRaw}→${h.afterRaw}（${h.waitedMs}ms，模式回读自动）"
                h.autoHeld ->
                    "已切回自动（模式回读 OK），${h.waitedMs}ms 内亮度值未变 ${h.beforeRaw}→${h.afterRaw}" +
                        "：环境光没变或 ROM 未回写，下次光感回调会跟随"
                else ->
                    "写入被 ROM 吞了：第二写后模式回读=${h.modeAfter}（非自动），亮度 ${h.beforeRaw}→${h.afterRaw}"
            }
            RunLog.append(this, "ui", "自动亮度 → $verdict")
            // 面板已经换过去了：不用再压着覆盖，立刻交还，让屏幕马上呈现环境光那一档。
            if (h.landed) releaseHeldNow()
        }.start()
        return AUTO_BRIGHTNESS_HOLD_MS
    }

    /**
     * 3.0.3：后台线程读到面板换值后，把押后的「撤覆盖」提前放行。
     *
     * 押后本身是为了遮住两次 `SCREEN_BRIGHTNESS_MODE` 写造成的跳动；既然已经读到
     * 面板换到环境光那一档，再压着覆盖就是白等 —— 那 1.6 秒上限只留给不认账的 ROM。
     * 已经回到 VR（`onResume` → `cancelHeldRelease` 清掉标志）时不放行，否则会把
     * 刚重新接管的窗口亮度又撤掉（2.10.10 那个「来电回来屏幕当场变暗」）。
     */
    private fun releaseHeldNow() {
        handler.post {
            if (!releaseHeld) return@post
            handler.removeCallbacks(releaseHold)
            releaseHold.run()
        }
    }

    /**
     * V2.46 / P0：把系统返回、手势返回、实体返回键统一到状态机。
     *
     * 原来只覆写 onKeyDown(KEYCODE_BACK)，Android 10+ 的手势导航走
     * OnBackPressedDispatcher，直接 finish() 绕过逐层退与 saveProgress。
     */
    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onBackPressed() {
        if (::coordinator.isInitialized) {
            coordinator.handle(VrAction.Back, InputChannel.SYSTEM)
        } else {
            super.onBackPressed()
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                touchStartX = event.x
                touchStartY = event.y
                // 2.6.0-rc2：先记起点在不在边缘带，UP 时才有得判。贴在脸上那种接触
                // 下面就被丢掉了，所以不会攒出一次「侧滑」。
                swipeEdge = when {
                    touchStartX <= swipeEdgePx -> -1
                    touchStartX >= screenWidthPx() - swipeEdgePx -> 1
                    else -> 0
                }
                // alpha10：贴脸接触直接整段丢弃。`size` 是触点相对屏幕的归一化面积，
                // 鼻梁、脸颊压上来时远大于手指点击；这类接触即便被当作「长按」也
                // 绝不是用户意图。
                // 注入事件（`adb shell input`）的 size 恒为 1.0，真实手指到不了这个值；
                // 只在 debuggable 包放行，否则模拟器上任何触摸都会被当成贴脸丢掉，侧滑无从验证。
                val injected = debuggable && event.size >= 0.99f
                if (event.size > faceSizeLimit && !injected) {
                    touchRejected = true
                    RunLog.append(
                        "ui",
                        "触摸忽略 · 接触面积 ${"%.2f".format(event.size)}（贴脸/手掌，不武装长按）"
                    )
                    return true
                }
                touchRejected = false
                longPressFired = false
                downAt = SystemClock.elapsedRealtime()
                handler.postDelayed(longPress, TriggerDispatcher.LONG_PRESS_MS)
            }
            MotionEvent.ACTION_MOVE -> {
                // 原来完全不看 MOVE：按住再划出去（或脸在屏幕上滑动）照样算长按。
                if (!touchRejected &&
                    (Math.abs(event.x - touchStartX) > moveCancelPx ||
                        Math.abs(event.y - touchStartY) > moveCancelPx)
                ) {
                    handler.removeCallbacks(longPress)
                    touchRejected = true
                }
            }
            MotionEvent.ACTION_UP -> {
                handler.removeCallbacks(longPress)
                // 2.6.0-rc2：边缘横滑优先于单击判定 —— 它必然已经被 MOVE 标成
                // touchRejected（位移远超 24dp），走不到下面那条单击分支。
                if (isEdgeSwipe(event)) {
                    val edge = swipeEdge
                    touchRejected = false
                    longPressFired = false
                    swipeEdge = 0
                    exitBySwipe(event, edge)
                    return true
                }
                // alpha11：长按已经跑成的这一按不再算单击 —— 否则一次按压出两个动作。
                if (!touchRejected && !longPressFired) {
                    handleTap()
                }
                touchRejected = false
                longPressFired = false
                swipeEdge = 0
            }
            MotionEvent.ACTION_CANCEL -> {
                handler.removeCallbacks(longPress)
                touchRejected = false
                longPressFired = false
                swipeEdge = 0
            }
        }
        return true
    }

    /**
     * 2.6.0-rc2：这一下松手算不算「边缘横滑」。
     *
     * 五条全中才算：起点在边缘带内、横移够长、纵向不喧宾夺主、方向向内、800ms 内完成。
     * 任意一条不中就当普通触摸处理，行为与改动前完全一致。
     */
    private fun isEdgeSwipe(event: MotionEvent): Boolean {
        if (swipeEdge == 0) return false
        val dx = event.x - touchStartX
        val dy = event.y - touchStartY
        if (Math.abs(dx) < swipeMinPx) return false
        if (Math.abs(dy) > Math.abs(dx) * 0.75f) return false
        // 从左边缘起手必须往右划、从右边缘必须往左划；向外划不是返回。
        if (swipeEdge < 0 && dx <= 0f) return false
        if (swipeEdge > 0 && dx >= 0f) return false
        val dur = SystemClock.elapsedRealtime() - downAt
        return dur in 1..swipeMaxMs
    }

    /**
     * 侧滑即退出 VR，不走逐层退。
     *
     * 依据是「能干净地做一次边缘横滑」本身就说明手机已经离开纸盒：盒内人脸压着屏幕，
     * 产生的是大面积贴脸触点，在 DOWN 就被 [faceSizeLimit] 丢掉；摇头蹭边缘则过不了
     * 位移与方向判据。这时用户要的是离开，不是再看一层。
     *
     * 退出前落盘断点由 [VrCoordinator] 的 `VrAction.Exit` 分支统一做，这里不另写一份。
     */
    private fun exitBySwipe(event: MotionEvent, edge: Int) {
        val dx = (event.x - touchStartX).toInt()
        val dy = (event.y - touchStartY).toInt()
        RunLog.append(
            "ui",
            "边缘横滑 · 退出 VR（${if (edge < 0) "左" else "右"}边缘起手 · " +
                "dx=$dx dy=$dy · ${SystemClock.elapsedRealtime() - downAt}ms）"
        )
        cancelPendingTap()
        if (::coordinator.isInitialized) {
            coordinator.handle(VrAction.Exit, InputChannel.SYSTEM)
        } else {
            finish()
        }
    }

    /**
     * alpha11：单击 / 双击消歧。
     *
     * 第一下松手不立刻执行，先挂 [TriggerDispatcher.DOUBLE_TAP_MS]；窗口内来了第二下，
     * 就取消挂起的那次、只发双击。这样双击不会顺手触发一次单击 —— 旧实现里
     * 第一下已经当场执行完，用户双击重定中心时片子和控制台会先被搅一次。
     *
     * 代价是每次单击晚 300ms 生效，这是消歧的必要成本；300ms 与系统
     * `ViewConfiguration.getDoubleTapTimeout()` 一致，不会出现「窗口内第二下
     * 既不算双击也不算单击」的空档。
     */
    private fun handleTap() {
        val now = SystemClock.elapsedRealtime()
        val pending = pendingTap
        if (pending != null && now - pendingTapAt in 0..TriggerDispatcher.DOUBLE_TAP_MS) {
            handler.removeCallbacks(pending)
            pendingTap = null
            RunLog.append("ui", "双击 · 两下间隔 ${now - pendingTapAt}ms")
            injectTrigger(TriggerKind.DOUBLE_CLICK)
            return
        }
        cancelPendingTap()
        val single = Runnable {
            pendingTap = null
            RunLog.append("ui", "单击 · ${TriggerDispatcher.DOUBLE_TAP_MS}ms 内无第二下")
            injectTrigger(TriggerKind.CLICK)
        }
        pendingTap = single
        pendingTapAt = now
        handler.postDelayed(single, TriggerDispatcher.DOUBLE_TAP_MS)
    }

    /** 丢弃还挂着的单击。Activity 退到后台、或长按成立时都必须调用。 */
    private fun cancelPendingTap() {
        pendingTap?.let { handler.removeCallbacks(it) }
        pendingTap = null
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        // 无需第二台设备：系统按键与有线耳机线控作为可选备用通道。
        return when (keyCode) {
            KeyEvent.KEYCODE_VOLUME_UP -> {
                // V2.33 / B13：调瞳距期间把实体侧键临时借给瞳距（零瞄准、可边看边按）。
                // 退出那态会立刻归还——由 VrCoordinator.isIpdTuning 单点决定，没有第二份标志。
                val key = if (coordinator.isIpdTuning) "ipd" else "volume"
                coordinator.handle(VrAction.Adjust(key, 1), InputChannel.SYSTEM); true
            }
            KeyEvent.KEYCODE_VOLUME_DOWN -> {
                val key = if (coordinator.isIpdTuning) "ipd" else "volume"
                coordinator.handle(VrAction.Adjust(key, -1), InputChannel.SYSTEM); true
            }
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_DPAD_CENTER -> {
                // alpha11：实体键与触控片走同一套消歧，否则同一块纸盒上
                // 「触控双击能重定、实体键双击却先后执行两次单击」。
                //
                // 2.5.1-alpha8：实体键也支持**长按**。片库页长按 = 回到播放
                // （零瞄准回程，见 TriggerDispatcher），纸盒触控片本来就有长按，
                // 蓝牙遥控 / 外接键盘此前只有单击，等于这条回程对它们不存在。
                // 复用同一个 `longPress`，冷却与日志都与其他通道一致。
                if (event.repeatCount == 0 && !enterDown) {
                    enterDown = true
                    longPressFired = false
                    handler.postDelayed(longPress, TriggerDispatcher.LONG_PRESS_MS)
                }
                true
            }
            KeyEvent.KEYCODE_BACK -> {
                // 统一走 onBackPressed()，硬件键与手势导航不再有两条行为。
                onBackPressed(); true
            }
            else -> super.onKeyDown(keyCode, event)
        }
    }

    /**
     * 2.5.1-alpha8：实体键松开。
     *
     * 与触控片的 ACTION_UP 同一套语义：长按已经成立就不再补一次单击，
     * 否则「按住 600ms 再松手」会一次按压出两个动作。
     */
    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        return when (keyCode) {
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_DPAD_CENTER -> {
                handler.removeCallbacks(longPress)
                if (enterDown && !longPressFired) handleTap()
                enterDown = false
                longPressFired = false
                true
            }
            else -> super.onKeyUp(keyCode, event)
        }
    }

    private fun injectTrigger(kind: TriggerKind) {
        trigger.onTrigger(TriggerEvent(kind, SystemClock.elapsedRealtime()))
    }

    @Suppress("DEPRECATION")
    private fun immersive() {
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.decorView.systemUiVisibility = (
            View.SYSTEM_UI_FLAG_FULLSCREEN or
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE
            )
        excludeSystemGestures()
    }

    /**
     * alpha10：把系统「边缘返回」手势从屏幕左右两侧排除掉。
     *
     * 用户反馈「左右摇头就触发返回」还有第二条通路，而且它比触摸更长：
     * 手势导航的边缘返回由**系统**消费，事件根本不会进 `onTouchEvent`——
     * 所以面积/位移过滤对它无效。横屏时视觉左右正好是物理屏幕的上下两端，
     * 也正是鼻梁、眉骨压在屏幕上的位置，摇头时脸在那里一蹭就是一次边缘返回。
     *
     * `systemGestureExclusionRects` 是系统给全屏应用的正规出口（每侧上限 200dp）。
     * 这里只排左右两条，不动上下：垂直方向没有返回手势，划走也只会拉出状态栏。
     */
    private fun excludeSystemGestures() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        val decor = window.decorView
        decor.post {
            val w = decor.width
            val h = decor.height
            if (w <= 0 || h <= 0) return@post
            val band = (200f * decor.resources.displayMetrics.density).toInt().coerceAtMost(w / 4)
            runCatching {
                decor.systemGestureExclusionRects = listOf(
                    Rect(0, 0, band, h),
                    Rect(w - band, 0, w, h)
                )
            }
            RunLog.append("ui", "系统手势排除 · 左右各 ${band}px（屏幕 ${w}x$h）")
        }
    }

    override fun onDestroy() {
        // 2.10.10：窗口要销毁了，押后的撤覆盖没有意义，先摘掉排队里的那一个。
        cancelHeldRelease()
        // 2.10.3：交还亮度的最后一道（与 `onPause` / `onStop` 幂等：值相同不写、不打日志）。
        if (::coordinator.isInitialized) coordinator.releaseWindowBrightness()
        // 2.10.5：直接 finish / 被系统回收时可能不走 `onStop`，这里再兜一次自动亮度恢复
        // （`autoBrightnessRestored` 保证同一次离开只触发一次）。
        restoreAutoBrightnessAfterVr()
        handler.removeCallbacks(tick)
        handler.removeCallbacks(longPress)
        cancelPendingTap()
        // C5 / V2.32：SDK 畸变渲染器与离屏 FBO 必须在 GL 线程释放。
        // 排在 onPause() 之前投递，保证 GL 线程还活着、事件能排到队列前面；
        // 默认关时 renderer.releaseGl() 是空操作，直出路径行为完全不变。
        if (::glView.isInitialized && ::renderer.isInitialized) {
            runCatching { glView.queueEvent { runCatching { renderer.releaseGl() } } }
        }
        if (::glView.isInitialized) glView.onPause()
        // 初始化失败时这些可能没建起来，逐个判断，避免二次崩溃。
        // V2.46 / P0：onPause 已存过一次；这里再兜一次，覆盖进程直接被结束的路径。
        if (::player.isInitialized) runCatching { player.saveProgress() }
        if (::player.isInitialized) runCatching { player.release() }
        if (::renderer.isInitialized) runCatching { renderer.release() }
        if (::headset.isInitialized) runCatching { headset.stop() }
        runCatching { stopService(Intent(this, PlaybackService::class.java)) }
        // V2.18：把 SMB 会话还给 NAS。不关就是每次进出 VR 泄漏一条连接。
        // V2.28：close() 现在与 SMB 调用共用一把锁；放到后台执行，别让一次
        // 慢网络 IO 把 onDestroy 卡在主线程上（关闭的是本页自己的池子，
        // 与配置页那条互不干扰）。
        pool?.let { closing -> Thread { runCatching { closing.close() } }.start() }
        pool = null
        super.onDestroy()
    }
}





