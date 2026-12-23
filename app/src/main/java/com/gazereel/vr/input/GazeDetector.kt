package com.gazereel.vr.input

import android.os.SystemClock
import com.gazereel.vr.core.ActionDispatcher
import com.gazereel.vr.core.InputChannel
import com.gazereel.vr.core.VrAction
import com.gazereel.vr.core.VrHeadsetProvider
import com.gazereel.vr.render.VrUiLayer
import com.gazereel.vr.ui.VrUiState

/**
 * PRD 4.2 / 6.5：准星停留在目标上推进进度环，走完即确认并进入冷却。
 * 头动不算「有活动」——只有触发键、实体键与识别到的手势会刷新控制台计时。
 *
 * V2.9：进入 VR 之后凝视默认是关的，必须由一次触发键单击「上膛」
 * （[VrUiState.gazeArmed] 由 false 变 true）。
 *
 * 为什么非要一次物理确认：
 * 把手机塞进纸盒、拉头带、对焦，整个过程手机一直在动，准星会扫过整个片库。
 * 任何「停留即确认」的判定在这种晃动里都等于随机点击，用户看到的就是
 * 「还没看清就自己打开了正对着的那个视频」。
 *
 * 试过但不成立的两条路，记在这里免得再走一遍：
 * - 「正中留空」只保证静止时准星压不到卡片，挡不住配戴期的扫动；
 * - 「必须先移动过头才计时」更糟——配戴时的晃动恰好会把它解开。
 *
 * 纸盒上唯一不会被晃动误触的输入就是触发键，所以上膛只能交给它。
 */
class GazeDetector(
    private val uiLayer: VrUiLayer,
    private val headset: VrHeadsetProvider,
    private val dispatcher: ActionDispatcher,
    private val settings: SettingsRepository,
    private val stateProvider: () -> VrUiState
) {
    companion object {
        /**
         * 换屏 / 上膛后的静默期：新界面第一眼不该算「停留」。
         * 只更新落点，不累计停留。
         */
        private const val ARM_DELAY_MS = 1_000L

        /**
         * V2.46 / P0：一次确认之后，视线必须**连续离开**目标这么久，才允许下一次确认。
         *
         * 原来确认完只把 `startedAt=now`，准星一直停在同一个按钮上就会每
         * `gazeDurationMs`（默认 1200ms）再触发一次：暂停变「暂停→继续→暂停」、
         * 「下一部」连跳好几部、开关反复翻。`ActionDispatcher` 的 900ms 冷却比
         * dwell 还短，根本挡不住。现在改成「必须移开、再回来」才算一次新的选择。
         * 250ms 的连续离开是为了避免准星在矩形边缘抖动被当成「已经离开」。
         */
        private const val LEAVE_MS = 250L

        /**
         * 17:5x：唤醒控制台的停留时长。
         *
         * 这一条与投影类型无关 —— 2D / 180° / 360° 都是同一块面板、同一个角度带
         * （上 +38°~+44°、下 −44°~−38°，各 6° 高，见 `VrUiLayer.WAKE_*`）。所以判据不能按影院形态算，要按最坏情况：
         * **球面模式下任何角度都是画面内容**，抬头看上方画面时视线停在 +35° 一带
         * 一两秒是常态。1.2 秒会误触，因此给到 2.4 秒（约为默认值的两倍）。
         *
         * 想唤出的人有两条近路：触发键单击（零延迟），以及真在热区里停住 2.4 秒。
         */
        private const val WAKE_ID_PREFIX = "wakeConsole"
        private const val WAKE_HOLD_MS = 2_400L
    }

    @Volatile var currentId: String? = null
        private set
    @Volatile var progress: Float = 0f
        private set

    /**
     * 2026-12-09：**确认事件的显式出口**。
     *
     * 绘制层要做稿里那 200ms 的「满格一顿」+ 300ms 淡出，而这不能靠比较
     * `progress` 的帧间差值推出来：progress 一到 1，本类当帧就 dispatch
     * 并把它归零，绘制层很可能一帧都没见过 1；而「视线离开」在输出上
     * 也是 `(null, 0)`，两者分不开，靠猜会把「看半秒又移开」误判成确认。
     *
     * 所以确认那一刻自己记一笔：id + 时刻 + 序号。绘制方按 [confirmSeq]
     * 是否变化去取，取到就播那段收尾动画。
     */
    @Volatile var lastConfirmId: String? = null
        private set
    @Volatile var lastConfirmAt: Long = 0L
        private set
    @Volatile var confirmSeq: Int = 0
        private set

    /**
     * V2.33 / B14：准星**原始**落点上的目标 id。
     *
     * 与 [currentId] 不同：这里不受上膛、静默期、`mustLeave` / `mustClear` 影响。
     * 调节条要用它判断「用户是不是正瞄着条」，才能照 AOSP 的 hover 契约续时；
     * 拿 `currentId` 会在 `mustClear` / 冷却窗口里读成 null，条反而提前消失。
     */
    @Volatile var hoveredId: String? = null
        private set

    private var startedAt = 0L
    private var lastX = Float.NaN
    private var lastY = Float.NaN
    private var armedAt = 0L
    private var lastScreen: String? = null

    /** 上一帧压着的目标；上膛那一刻用它判断「准星是不是本来就停在一张卡上」。 */
    private var lastHit: String? = null

    /**
     * 上膛 / 换屏那一瞬间压着的目标。
     *
     * 必须先把视线移开、再回到它上面，才算一次真的选择。
     * 否则「戴稳后按一下触发键」会当场把触发键前就停着的那张卡确认掉。
     */
    private var mustLeave: String? = null

    /** [mustLeave] 生效后，视线第一次离开目标的时刻；0 表示还没离开。 */
    private var mustLeaveSince = 0L

    /**
     * V2.19：比 [mustLeave] 更硬的一条——**准星必须先落在空白处一次**，才允许开始计时。
     *
     * V2.19c 之后这条基本是兜底：姿态确认卡会把整块面板摆到候选方向，
     * 于是准星落在画布正中，而卡上的两个按钮特意在正中留了 16px 缝
     * （见 `VrUiLayer.drawPosturePrompt`），静止的准星压不到任何按钮。
     *
     * 保留它是因为「面板没挪」的情况仍然存在：手动路径里如果用户此刻正偏着看，
     * 卡片出来后准星可能就压在某个按钮上。按 id 判「离开」在这里不够用——
     * 卡片一出来目标 id 全换了，上一帧记下的 id 永远对不上，等于没拦。
     * 所以这里不认 id，只认「有没有看过没有目标的地方」。
     */
    private var mustClear = false

    /** 上一帧的凝视开关状态，用来识别「刚刚上膛」这个瞬间。 */
    private var wasArmed = false

    /**
     * 2.5.1-alpha12：按住不放的连续推进（visionOS 26 Look to Scroll 的纸盒版）。
     *
     * 只对 [GazeTarget.repeatable] 的目标生效；视线离开、换屏、翻到边界都会立刻停。
     */
    private val repeat = GazeRepeat()

    /**
     * 取证用：把准星钉在画布上的某个点。
     *
     * 无头模拟器上准星是「头姿算出来的」，`adb input tap` 进不了凝视通道，
     * 于是「按住翻页」「停留判定」这类功能在自动化里完全没有覆盖。
     * 这里给一个点，[update] 就用它代替头姿落点 —— 其余判定（上膛、静默、离开、
     * 节拍）全部走生产同一条路，不伪造状态。
     */
    @Volatile
    var debugPoint: android.graphics.PointF? = null
    private var dbgAt = 0L
    private var dbgDump = 0L

    /**
     * 17:2x：唤醒区专用的「必须先离开」闸门。
     *
     * 原来的死循环：控制台显示期间唤醒目标不注册，于是 [mustLeave] 会把它当成
     * 「用户已经移开」，250ms 后自动作废；控制台约 8 秒淡出、目标重新注册时，
     * 准星若还停在原处，就会立刻从头累积、再次唤出。用户盯着画面那一块看内容时，
     * 看到的就是控制台周期性往出弹（原话：「一直误唤醒，不胜其烦」）。
     *
     * 独立的标志位解决它：触发一次之后，必须**视线离开唤醒区且控制台已经收起**
     * 才解锁。用户一直盯着同一处，就只会触发那一次。
     */
    private var wakeMustLeave = false

    /**
     * V2.4：参考系跳变（重置正前方 / 未来的姿态缓转）后清空停留进度与上一帧落点。
     * 否则 update() 会把参考系切换造成的准星位移当成「仍在原目标上」，首帧误触发。
     */
    fun reset() {
        currentId = null
        hoveredId = null
        progress = 0f
        startedAt = 0L
        lastX = Float.NaN
        lastY = Float.NaN
        armedAt = SystemClock.elapsedRealtime() + ARM_DELAY_MS
        mustLeave = null
        mustLeaveSince = 0L
        mustClear = false
        wakeMustLeave = false
        repeat.cancel()
    }

    fun update(now: Long = SystemClock.elapsedRealtime()) {
        val state = stateProvider()
        val rotation = headset.headRotation()
        val point = debugPoint ?: uiLayer.gazePoint(rotation, state)
        // V2.14：这里原来会在落点抖动超过 8px 时调 touch()，把头动当成「操作」。
        // 手机塞在纸盒里一直在抖，于是控制台的 8 秒静默永远数不完，一直挡在画面上。
        // 「操作」只算触发键、实体键与识别到的手势，头动不算。
        lastX = point.x
        lastY = point.y

        // 2.5.2-alpha33：命中也走「这一个落点」，与下面的落值换算共用同一个 PointF。
        val target = uiLayer.targetAt(point)
        hoveredId = target?.id
        // GZDBG：只在 debugPoint 钉住时打，用来确认「gaze:x;y 的坐标系」。
        // 之前两次取证都打偏，根因就是没人知道这个点是 canvas 还是 design 空间。
        if (debugPoint != null && now - dbgAt > 400L) {
            dbgAt = now
            android.util.Log.w("GZDBG", "p=(" + point.x + "," + point.y + ") hit=" + target?.id + " screen=" + state.screen + " look=" + state.look)
            if (now - dbgDump > 2000L) {
                dbgDump = now
                android.util.Log.w("GZDBG", "TGT " + uiLayer.currentTargets().joinToString(" ") { it.id + "@" + it.rect.left.toInt() + "," + it.rect.top.toInt() + "-" + it.rect.right.toInt() + "," + it.rect.bottom.toInt() })
                // TGTD：同一批目标的**设计坐标**（`addHit` 的入参，未经舞台缩放）。
                // 对稿要比的是这个：画布只有 1024×576、浮层还乘了 STAGE_K，
                // 反算出来的数值带着两层缩放误差，量出来的「差 8px」根本判不了红黑。
                android.util.Log.w("GZDBG", "TGTD " + uiLayer.proofRects().entries.joinToString(" ") {
                    it.key + "@" + it.value.left.toInt() + "," + it.value.top.toInt() + "-" + it.value.right.toInt() + "," + it.value.bottom.toInt()
                })
            }
        }


        // 17:2x：唤醒区闸门。解锁要同时满足「控制台已经收起」与「视线已离开唤醒区」。
        // 少写前半个条件，就会形成「控制台一消失就立刻重来」的死循环。
        val hitWake = target?.id?.startsWith(WAKE_ID_PREFIX) == true
        if (!state.consoleVisible && !hitWake) wakeMustLeave = false

        // V2.9：没上膛就只记录落点，绝不累计停留。
        if (!state.gazeArmed) {
            lastHit = target?.id
            currentId = null
            progress = 0f
            wasArmed = false
            repeat.cancel()
            return
        }

        // 刚刚上膛：清掉一切可能继承下来的进度，并要求离开当前压着的目标。
        if (!wasArmed) {
            wasArmed = true
            armedAt = now + ARM_DELAY_MS
            startedAt = now
            currentId = null
            progress = 0f
            mustLeave = target?.id ?: lastHit
            lastHit = target?.id
            return
        }

        // V2.19：姿态确认浮层也算一次「换屏」。它出现时准星本来就停在画面中央，
        // 而「挪到这里」正好在中央——不算换屏的话，浮层刚出来就会被停留确认掉，
        // 变成「没问就自己转了」，正好违背「先问再动」。
        val postureUp = state.postureCandidate != null
        // V2.33：「新浮层出现算一次换屏」——调节条带自己的凝视目标，
        // 瞳距「边看边调」又换掉整层输入语义，两者都必须重新走 1 秒静默。
        val adjustUp = state.feedback != null
        // V2.46 / P0：翻页、换柜、进叠、倒计时开始/结束都算换屏。
        // 原来只认 screen/overlay，于是「翻到下一页」时准星没动、currentId 没变，
        // 旧的停留进度会直接把新页同一格里的片子打开。
        //
        // 2.5.2-alpha13：**设置页翻页也算换屏**。它原本漏了这个维度 —— `settingsPage`
        // 从 0 切到 3 时 screen/overlay 一个都没变，准星位置也没动，新页里躺在静止
        // 视线正中的那一行就被当场确认掉了。实机日志里「手势绑定 · 已恢复默认」连着
        // 出现两次（13:42:57 / 13:43:04），就是切到第 3 页后什么都没按，设置自己重置了。
        val screenKey = "${state.screen}/${state.overlay}/$postureUp/${state.ipdTuning}/$adjustUp" +
            "/${state.page}/${state.cabinet}/${state.cabinetsOpen}/${state.activeStack ?: ""}" +
            "/${state.alignCountdown != null}/p${state.settingsPage}"
        if (screenKey != lastScreen) {
            lastScreen = screenKey
            armedAt = now + ARM_DELAY_MS
            currentId = null
            progress = 0f
            startedAt = now
            mustLeave = if (postureUp) null else target?.id
            mustLeaveSince = 0L
            // 浮层里目标 id 全是新的，按 id 判「离开」必然失效，改成「先看一次空白」。
            mustClear = postureUp
            lastHit = target?.id
            // 2.5.1-alpha12：换屏（含翻页本身）要断掉连续推进，否则「翻到下一页」
            // 会被记成「还在同一目标上」，节拍毫不停顿地连翻三页。
            repeat.cancel()
            return
        }
        if (now < armedAt) {
            currentId = null
            progress = 0f
            return
        }

        // 2.5.1-alpha12：调试通道把准星**钉死**在一点（`gaze:x;y`）。
        // 「先移开再回来」「先看一次空白」两道闸门的前提都是视线会动，
        // 钉住的视线永远满足不了它们，于是一次也确认不了 —— 实拍时表现为
        // 日志只有「准星钉在 (x, y)」，之后再无任何 seek / 翻页。
        // 钉住本身就是显式意图，这里直接放行；只影响 debugPoint 非空的那条路，
        // 真实头姿（debugPoint == null）完全不受影响。
        if (debugPoint != null) {
            mustLeave = null
            mustLeaveSince = 0L
            mustClear = false
        }

        // 2.5.1-alpha12：按住不放的连续推进（见 [GazeRepeat]）。
        // 必须放在「离开 / 先看空白」两道闸门之前：推进期间用户本来就一直压着同一目标，
        // 那两道闸门在这里只会把节拍切断。真正的收手由 stillOn 一条路负责 ——
        // 视线离开、目标消失、动作到了边界（末页）三种情况共用同一个出口。
        repeat.activeId?.let { id ->
            val t = target
            val stillOn = t != null && t.id == id && canRepeat(t.action, state)
            if (repeat.due(stillOn, now)) {
                dispatcher.dispatch(
                    uiLayer.resolveAction(t!!.action, point),
                    InputChannel.GAZE,
                    gazeCompleted = true,
                    // 节拍 800ms 比分发层的 900ms 凝视冷却短，必须走节拍专用口子，
                    // 否则每一枪都被静默丢掉 —— 见 [ActionDispatcher.dispatch]。
                    repeatTick = true
                )
            }
            // 进度环在推进期间保持满格：用户能一眼看出「还在走」，而不是以为没按上。
            currentId = t?.id
            progress = if (stillOn) 1f else 0f
            return
        }
        // V2.19：浮层刚出现时，视线本来就压在按钮上。必须先看过一次空白处。
        if (mustClear) {
            if (target != null) {
                currentId = null
                progress = 0f
                return
            }
            mustClear = false
        }
        if (mustLeave != null) {
            if (target?.id == mustLeave) {
                // 还压在刚确认过的那个目标上：进度归零，且「离开过」的记录作废。
                mustLeaveSince = 0L
                currentId = null
                progress = 0f
                return
            }
            if (mustLeaveSince == 0L) {
                mustLeaveSince = now
                currentId = null
                progress = 0f
                return
            }
            if (now - mustLeaveSince < LEAVE_MS) {
                currentId = null
                progress = 0f
                return
            }
            mustLeave = null
            mustLeaveSince = 0L
        }

        if (target?.id != currentId) {
            currentId = target?.id
            startedAt = now
            progress = 0f
            return
        }
        if (target == null) {
            progress = 0f
            return
        }
        // 17:2x：触发过唤醒之后，准星还压在同一处（或另一侧唤醒区）就不允许再累积。
        // 这一条才是「盯着画面某一块看内容不会反复弹控制台」的真正保障，
        // 单靠时长做不到 —— 用户看片本来就会长时间停在同一处。
        if (hitWake && wakeMustLeave) {
            currentId = null
            progress = 0f
            return
        }
        // 15:5x / 17:2x：唤醒控制台仍比普通按钮慢一点。现在热区可见、且有闸门兜底，
        // 不必再给 2.6 秒；1.2 秒足够区分「主动去瞄」和「顺手扫过」。
        val holdMs =
            if (hitWake) WAKE_HOLD_MS else settings.current.gazeDurationMs
        // 2026-12-09：稿 `--p = Math.pow(p, 1.8) * 100`（`GazeReel-界面.html:1796`）。
        // 线性进度前段涨太快，观感是「一压就满」而不是蓄力。曲线只改亮度曲线，
        // 不改总时长 —— pow(1f, 1.8) 仍是 1，到时才 dispatch，确认点不挪。
        val raw = ((now - startedAt).toFloat() / holdMs).coerceIn(0f, 1f)
        progress = Math.pow(raw.toDouble(), 1.8).toFloat()
        if (progress >= 1f) {
            // 2026-12-09：先把「刚确认了谁、在哪一刻」记下来再 dispatch ——
            // 绘制层的 200ms 停顿 + 300ms 淡出从这里起算（见 lastConfirmId 注释）。
            lastConfirmId = target.id
            lastConfirmAt = now
            confirmSeq++
            // alpha35：SeekAt 这类动态动作在确认这一刻按真实落点换成具体值，
            // 凝视与触发键两条通道共用同一个换算点（VrUiLayer.resolveAction）。
            dispatcher.dispatch(
                uiLayer.resolveAction(target.action, point),
                InputChannel.GAZE,
                gazeCompleted = true
            )
            // V2.46 / P0：同一次停留只算一次。想再按，必须把视线移开再回来。
            // 2.5.1-alpha12：可重复的动作例外 —— 改成「按住继续」，由 [GazeRepeat]
            // 按节拍推进，视线离开即停。`mustLeave` 反而要清空，否则第一拍就会被
            // 「还压在同一目标上」判成未离开、节拍永远起不来。
            if (target.repeatable && canRepeat(target.action, state)) {
                repeat.begin(target.id, now)
                mustLeave = null
                mustLeaveSince = 0L
            } else {
                mustLeave = target.id
                mustLeaveSince = 0L
            }
            // 17:2x：唤醒区更严 —— 必须等控制台收起并且视线离开，见 wakeMustLeave。
            if (hitWake) wakeMustLeave = true
            currentId = null
            progress = 0f
            startedAt = now
        }
    }

    /**
     * 这个动作此刻还允许继续推进吗。
     *
     * 翻页到末页 / 首页必须停下 —— 否则 [VrAction.PageFlip] 会在边界上每 800ms
     * 弹一次「已经是最后一页」，用户看到的是提示刷屏、而不是「按不动了」。
     */
    private fun canRepeat(action: VrAction, state: VrUiState): Boolean = when (action) {
        is VrAction.PageFlip -> {
            val next = state.page + action.delta
            next in 0 until state.pageCount
        }
        is VrAction.SeekBy -> true
        else -> false
    }
}



