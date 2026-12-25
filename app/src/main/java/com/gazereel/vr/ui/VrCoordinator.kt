package com.gazereel.vr.ui

import android.net.Uri
import android.os.SystemClock
import android.provider.OpenableColumns
import com.gazereel.vr.core.ClipRequest
import com.gazereel.vr.core.InputChannel
import com.gazereel.vr.core.MediaRef
import com.gazereel.vr.core.Projection
import com.gazereel.vr.core.Refusal
import com.gazereel.vr.core.SourceType
import com.gazereel.vr.core.TriggerBinding
import com.gazereel.vr.core.Optics
import com.gazereel.vr.core.VrAction
import com.gazereel.vr.core.VrHeadsetProvider
import com.gazereel.vr.data.FormatProber
import com.gazereel.vr.data.LibraryRepository
import com.gazereel.vr.data.MediaAccess
import com.gazereel.vr.data.RunLog
import com.gazereel.vr.data.SourceAddress
import com.gazereel.vr.data.db.FileNameOrder
import com.gazereel.vr.data.db.MediaItemEntity
import com.gazereel.vr.data.db.PlayProgressEntity
import com.gazereel.vr.data.db.SourceEntity
import com.gazereel.vr.data.parseUnc
import com.gazereel.vr.input.SettingsRepository
import com.gazereel.vr.render.VrTheme
import com.gazereel.vr.player.DecoderCaps
import com.gazereel.vr.player.PlaybackState
import com.gazereel.vr.player.PlayerController
import com.gazereel.vr.player.SubtitleRepository
import com.gazereel.vr.player.SystemVolume
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import com.gazereel.vr.data.db.mediaKeyOf

/**
 * PRD 4.5 界面状态机 + 6.5 动作分发落点：
 * 配置完成进片库 → 选片（无格式记忆则弹确认）→ 播放 → 播完自动连播 → 长按返回上一层。
 * 所有写状态都在主线程，VrRenderer 通过 stateProvider 只读。
 */
class VrCoordinator(
    private val scope: CoroutineScope,
    private val library: LibraryRepository,
    private val player: PlayerController,
    private val settings: SettingsRepository,
    private val headset: VrHeadsetProvider,
    private val subtitles: SubtitleRepository,
    /** V2.14：音量只认系统媒体音量，见 SystemVolume 的类注释。 */
    private val systemVolume: SystemVolume,
    /** V2.7.6：播放前从容器读真实格式；为 null 时退回宽高比 + 文件名。 */
    private val prober: FormatProber? = null,
    /**
     * 2.5.2-alpha15：VR 内「重扫片库」的执行体（`MediaIndexer.rescanAll`）。
     *
     * 由 VrActivity 注入而不是在这里直接持有 `MediaIndexer`：索引器要 DB、SMB 连接池、
     * 凭据仓储三样东西，而协调器的职责是状态机，不该为了一个按钮把数据层整套拖进来。
     * 为 null 时按钮点了只写一行「本机没接扫描」的日志（预览/单测构造不会崩）。
     */
    private val rescanLibrary: (suspend () -> Int)? = null,
    private val onExit: () -> Unit,
    /** V2.4：重定正前方后由 VrActivity 清掉凝视 / 手势窗口，避免首帧误触发。 */
    private val onRecenter: () -> Unit = {},
    /**
     * 2.5.0-alpha2：只为注册「系统音量变化」监听。为 null 时不监听（单测 / 预览构造）。
     * 用 Application context 注册，不会持有 Activity。
     */
    private val context: android.content.Context? = null,
    /**
     * 2.5.0-alpha9：把手挑字幕的「打开文件选择器」交给宿主（只有 Activity 能 startActivityForResult）。
     * 为 null 时（单测 / 预览）按钮给出提示而不是静默无反应。
     */
    private val onPickSubtitle: (() -> Unit)? = null,
    /**
     * 2.9.10：亮度落到宿主窗口。`null` = 交还系统（`BRIGHTNESS_OVERRIDE_NONE`）。
     *
     * 为 null 时（单测 / 预览构造）只改设置值、不碰任何窗口 —— 这也是 2.9.9 及以前的
     * 真实行为：VR 里那根亮度条只写 prefs，屏幕一点没动，用户只能读成「亮度坏了」。
     *
     * 2.9.11：VR 用**自己那一档** `vrBrightness`，进 VR 就接管（不等用户动条），
     * 退出（`VrActivity.onPause`）交还；手机页那套「跟随系统 / App 亮度」只管手机界面。
     */
    private val applyWindowBrightness: ((Int?) -> Unit)? = null
) {
    @Volatile
    var uiState: VrUiState = VrUiState()

    /** 取证开关：把片子对半拆成假集合，见 [debugSetLibraryView]。正式流程永远为 false。 */
    private var debugSplitStacks = false
    /** 2.5.2-alpha15：重扫进行中标志 —— 防连点两次扫两遍，也用来把「已完成」让位给「进行中」。 */
    private var rescanInFlight = false
        private set

    init {
        // alpha43：手机端设置（瞳距 / 缩放 / 快进步长 / 倒计时…）必须在进 VR 那一刻
        // 就进 state。原来这里一直是 VrSettings() 的构造默认值，只有 VR 内主动 toggle
        // 过一次才会 copy(settings = next) 同步 —— 于是戴镜前设好的值在 state 里读不到
        // （连设置页显示的瞳距都是假的 62.0mm）。新增两项设置同样依赖这条同步。
        // 2.5.0-alpha8：进 VR 就把「所有文件访问」状态带进 state。
        // 缺它时字幕轨浮层才会显示授权入口；默认 true 会让入口永远不出现。
        uiState = VrUiState(
            settings = settings.current,
            themeId = themeIdNow(),
            look = lookNow(),
            allFilesAccess = context?.let { MediaAccess.hasAllFiles(it) } ?: true,
            // 2.5.5-alpha8：视图档回填。否则 `libraryList/libraryPoster` 恒为构造默认，
            // 用户上次选的海报墙在重开后被静默摁回卡片格。
            libraryList = settings.current.libraryView == VrSettings.LIBRARY_VIEW_LIST,
            libraryPoster = settings.current.libraryView == VrSettings.LIBRARY_VIEW_POSTER
        )
        // 2.5.0-alpha2：手机端主题的强调色必须在第一帧之前就生效，
        // 否则进 VR 会先闪一帧琥珀再变。
        VrTheme.applyFor(themeIdNow())
        VrTheme.applyMode(lookNow())
        // 2.5.0-alpha2：系统侧音量变了要推回 UI（双向同步的另一半）。
        context?.let { systemVolume.observe(it) { onSystemVolumeChanged() } }
        // 2.5.1-alpha15：空间音频。能力先读一遍（日志只写一次），
        // 再把用户的意愿落到播放器的 AudioAttributes 上 —— 第一次建轨前就必须定，
        // 否则「设置里是开的、第一秒却没有声场」。
        context?.let { com.gazereel.vr.player.SpatialAudio.refresh(it) }
        player.setSpatialAudio(settings.current.spatialAudio)
    }

    /** 当前主题 id；没有 context（单测 / 预览）时按琥珀算。 */
    private fun themeIdNow(): String = context?.let { ThemeStore.of(it) } ?: ThemeStore.VISION

    /** 当前明暗档；没有 context（单测 / 预览）时按夜算。 */
    private fun lookNow(): String = context?.let { ThemeStore.ofLook(it) } ?: ThemeStore.DARK

    /**
     * 2.5.1-alpha22：VR 内切明暗。不跟系统走 —— 系统深色模式切了也不动这里，
     * 因为「看片关灯」和「手机用深色」不是同一件事（用户定过：只在 VR 内手动切）。
     */
    private fun cycleLook() {
        val ctx = context ?: return
        val current = ThemeStore.ofLook(ctx)
        setLook(ThemeStore.looks[(ThemeStore.looks.indexOf(current) + 1) % ThemeStore.looks.size])
    }

    /** 2.5.5-alpha10：段选「外观」直接落到指定档，语义与 [cycleLook] 共用同一条写路径。 */
    private fun setLook(id: String) {
        val ctx = context ?: return
        val next = if (id in ThemeStore.looks) id else ThemeStore.DARK
        ThemeStore.setLook(ctx, next)
        VrTheme.applyMode(next)
        uiState = uiState.copy(look = next)
        // 切档时把「哪一档、取哪张图」直接写进日志：比截图更能证明换图有没有发生。
        run {
            val s = uiState.settings
            val env = com.gazereel.vr.render.Environment.of(s.environment)
            val idx = com.gazereel.vr.render.Environment.panoFor(env, s.panoIndex)
            val light = next == ThemeStore.LIGHT
            android.util.Log.w("PANOLOOK", "look=$next env=${env.label} asset=" +
                com.gazereel.vr.render.PanoSky.assetName(idx, light))
        }
        RunLog.append("ui", "明暗 → ${ThemeStore.labelOfLook(next)}")
    }

    /**
     * 2.5.1-alpha25：视图切换（稿 `.vs` 那一组两个图标）。
     * 只影响片库栅格排布。列表与海报格一页都是 12（2×6 / 4×3），页码本来就不跳；
     * 2.5.2 起海报墙是 10（5×2），所以这里按「当前第一格」重锚一次，跨档不漂页。
     */
    private fun toggleLibraryView() {
        val next = !uiState.libraryList
        // 两档互斥：进列表就把海报墙关掉，否则三档会同时亮两个键。
        // 列表档一页仍是 12（2×6），所以页码不用重锚；但若从海报墙（10/页）切回来，
        // 仍按「当前第一格」找回对应页，避免跨页漂一格。
        val anchor = uiState.page * uiState.perPage
        // 2.5.5-alpha8：视图档落盘（[VrSettings.libraryView]），重开 App 不再弹回卡片格。
        val saved = settings.update {
            it.copy(libraryView = if (next) VrSettings.LIBRARY_VIEW_LIST else VrSettings.LIBRARY_VIEW_GRID)
        }
        uiState = uiState.copy(settings = saved, libraryList = next, libraryPoster = false)
        uiState = uiState.copy(page = pageForIndex(anchor))
        RunLog.append("ui", "片库视图 → ${if (next) "列表" else "海报格"} · 已记住")
    }

    /**
     * 2.5.2-alpha15：第三档「海报墙」。
     *
     * 与列表互斥。切换不动页码锚点（按当前第一格重算）：三档一页分别 12 / 12 / 10
     * （4×3 卡 / 2×6 行 / 5×2 海报墙），锚在「眼前那一格」比锚在页号稳。
     */
    private fun toggleLibraryPoster() {
        val next = !uiState.libraryPoster
        // 三档一页格数不同（12 / 12 / 10），切档必须重锚页码，否则「第 3 页」会
        // 在换排法后指向另一批片子 —— 看起来像丢了内容。
        val anchor = uiState.page * uiState.perPage
        // 2.5.5-alpha8：视图档落盘。海报墙是用户特意选过的偏好，不该每次重开都丢。
        val saved = settings.update {
            it.copy(
                libraryView = if (next) VrSettings.LIBRARY_VIEW_POSTER else VrSettings.LIBRARY_VIEW_GRID
            )
        }
        uiState = uiState.copy(settings = saved, libraryPoster = next, libraryList = false)
        uiState = uiState.copy(page = pageForIndex(anchor))
        RunLog.append("ui", "片库视图 → ${if (next) "海报墙" else "海报格"} · 已记住")
    }

    /**
     * 2.5.5-alpha8：三枚视图键「点谁进谁」。
     *
     * 与 [toggleLibraryView] / [toggleLibraryPoster] 的区别只在语义：那两支是「再点一次
     * 换一档」，配在各自高亮的图标键上会出现「点卡片格却进列表」（从海报墙出发时）。
     * 页码仍按「当前第一格」重锚 —— 三档一页 12 / 12 / 10，不重锚就会换一批片子。
     */
    private fun setLibraryView(mode: Int) {
        val want = mode.coerceIn(VrSettings.LIBRARY_VIEW_GRID, VrSettings.LIBRARY_VIEW_POSTER)
        val list = want == VrSettings.LIBRARY_VIEW_LIST
        val poster = want == VrSettings.LIBRARY_VIEW_POSTER
        if (list == uiState.libraryList && poster == uiState.libraryPoster) return
        val anchor = uiState.page * uiState.perPage
        val saved = settings.update { it.copy(libraryView = want) }
        uiState = uiState.copy(settings = saved, libraryList = list, libraryPoster = poster)
        uiState = uiState.copy(page = pageForIndex(anchor))
        RunLog.append("ui", "片库视图 → ${VrSettings.libraryViewLabel(want)} · 已记住")
    }

    /**
     * 2.5.2-alpha15：VR 内「重扫片库」。
     *
     * 不阻塞主线程：`rescanAll` 整个跑在 IO 上（SMB 枚举可能几十秒），这里只发一条
     * 「正在重扫…」再起协程。扫完把结果写回 pager 那行提示（「重扫完成 · 库内 N 部」），
     * 片库本身不用手动刷新 —— `mediaDao().observeAll()` 的 Flow 会自己把新片推上来。
     */
    private fun rescanLibraryNow() {
        if (rescanInFlight) {
            showNote("正在重新扫描片库…")
            return
        }
        val run = rescanLibrary
        if (run == null) {
            RunLog.append("scan", "重新扫描入口未接入（无索引器）")
            showNote("这台设备不支持重新扫描")
            return
        }
        rescanInFlight = true
        showNote("正在重新扫描片库…")
        RunLog.append("scan", "VR 内重新扫描 · 开始")
        scope.launch {
            val total = runCatching { run() }.getOrElse { error ->
                RunLog.append("scan", "VR 内重新扫描失败 · " + (error.message ?: error.javaClass.simpleName))
                -1
            }
            rescanInFlight = false
            showNote(if (total < 0) "重新扫描失败 · 见日志" else "重新扫描完成 · 库内 $total 部")
            RunLog.append("scan", "VR 内重新扫描 · 结束 · 库内 $total 部")
        }
    }

    /** 在 pager 那行写一条短提示（3 秒后自己消失，见 [tick] 里的 messageUntilMs）。 */
    private fun showNote(text: String) {
        uiState = uiState.copy(message = text, messageUntilMs = System.currentTimeMillis() + 3_000L)
    }

    /** 取证通道：模拟器里侧栏那格瞄不到，进来直接跑一次重扫，看日志与提示行。 */
    fun debugRescanLibrary() = rescanLibraryNow()

    /**
     * 取证通道：把一条短提示直接摆出来。
     *
     * 短提示只活 3 秒，而 dump 要等 10 秒才落盘——靠"真做一次操作"永远拍不到它；
     * 片库页又会把非持久提示整条跳过（见 `drawMessage`），所以在片库上就算拍到了也是空白。
     * 这条通道把屏幕切到播放页（黑底）、把提示改成**持久**，专供版面取证。
     */
    fun debugSay(text: String) {
        uiState = uiState.copy(
            screen = VrScreen.PLAYER,
            consoleVisible = false,
            gazeArmed = true,
            message = text,
            // 不能用 0L —— `drawMessage` 把 `messageUntilMs == 0L` 读成"持久"，那条分支走的是
            // 播放失败卡（首拍就把「已重扫 · 25 部」画成了「播放失败」）。给个远到 dump 之后才到期的
            // 时间戳，既保持 `!= 0L` 的胶囊分支，又能拍到。
            messageUntilMs = System.currentTimeMillis() + 600_000L
        )
    }

    /**
     * 把「第 index 格」换成一页格数不同的视图里的页码。
     *
     * 三档一页 12 / 12 / 10（海报墙 5×2），切档时如果只保留 page 数字，第 3 页
     * 会跳到另一批片子上；按「当前页第一格的下标」重算才停在眼前那批。
     */
    private fun pageForIndex(index: Int): Int {
        if (index <= 0) return 0
        val per = uiState.perPage.coerceAtLeast(1)
        return (index / per).coerceIn(0, uiState.pageCount - 1)
    }

    /**
     * 截图取证通道：把片库直接摆成某个组合（列表 / 海报格 × 集合 / 片子）。
     *
     * 侧栏在左、开关在右上，模拟器的准星钉死在画布中心，靠凝视进不去这两种视图；
     * 没有这条通道，「集合 + 列表」这个组合根本拍不出来。
     */
    /**
     * 2.5.3-alpha2：取证口 —— 直接把片库头行的下拉菜单摆开（`scene` / `sort` / `-` 收起）。
     *
     * 菜单是凝视点开的，模拟器里虚拟准星瞄不到 40×36 的 chip；没有这条通道，
     * 「菜单长什么样」就只能靠猜。它只改 uiState 的一个字段，不碰设置、不落盘。
     */
    fun debugLibMenu(key: String) {
        val next = when (key) {
            "scene", "sort" -> key
            else -> ""
        }
        uiState = uiState.copy(libMenu = next)
        RunLog.append("ui", "debug 片库头行菜单 → " + next.ifEmpty { "收起" })
    }
    /**
     * 2.8.11：取证口 —— 直接把播放页控制台摆出来。
     *
     * 模拟器的片库是空的，起不了播放，于是控制台的键径 / 双翼 / 播放键从来只有纸上算的
     * 数字，用户两轮反馈「按钮太小」都没法用图证明改到位了。这里只改 uiState 的几个字段
     * （屏幕、时长、进度、控制台可见），不碰播放器、不落盘：画出的是真实 `drawConsole`。
     */
    fun debugShowConsole() {
        uiState = uiState.copy(
            screen = VrScreen.PLAYER,
            overlay = VrOverlay.NONE,
            consoleVisible = true,
            currentTitle = "取证片段",
            durationMs = 48L * 60_000L,
            positionMs = 12L * 60_000L,
            bufferedMs = 18L * 60_000L,
            wantPlay = true,
            buffering = false,
            message = null
        )
        RunLog.append("ui", "debug 播放页控制台（取证）")
    }

    fun debugSetLibraryView(list: Boolean? = null, stacks: Boolean? = null, poster: Boolean? = null) {        // 2.5.5-alpha8：**走生产那条路**（[setLibraryView]），不再自己 copy 一遍。
        // 自己 copy 的后果是实拍验不到真事：取证通道确实把画面切成海报墙了，
        // 但设置没落盘 —— 于是「重开还回卡片格」这个 bug 在取证里永远看不见。
        if (list != null || poster != null) {
            val mode = when {
                poster == true -> VrSettings.LIBRARY_VIEW_POSTER
                list == true -> VrSettings.LIBRARY_VIEW_LIST
                else -> VrSettings.LIBRARY_VIEW_GRID
            }
            setLibraryView(mode)
        }
        if (stacks != null) {
            // 落成字段而不是一次性 copy：`loadItems()` 每次都会按真实目录重算集合，
            // 早先直接改 uiState 的结果是——token 应用时片子还没到，或者刚到就被
            // 下一次 loadItems 覆盖，截图里永远看不到集合。
            debugSplitStacks = stacks
            uiState = uiState.copy(activeStack = null)
            if (rawItems.isNotEmpty()) loadItems(rawItems)
        }
        RunLog.append(
            "ui", "debug 片库视图 → " +
                "${if (uiState.libraryPoster) "海报墙" else if (uiState.libraryList) "列表" else "海报格"} · " +
                "${if (uiState.showingStacks) "集合" else "片子"}"
        )
    }

    /**
     * 2.5.5-alpha7：取证通道 —— 直接把「切换片库」浮层摆开 / 收起。
     *
     * 左栏那一格要求 `cabinets.size > 2` 才注册命中区，模拟器上只有一个片源，
     * 于是这层浮层（含「重扫片库」按钮和它下面那句说明）从来没被实拍校验过。
     * 它只改 `cabinetsOpen` 一个字段，不碰设置、不落盘。
     */
    fun debugOpenCabinets(open: Boolean) {
        uiState = uiState.copy(cabinetsOpen = open)
        RunLog.append("ui", "debug 切换片库浮层 → " + if (open) "摆开" else "收起")
    }

    /** 2.5.5-alpha5：取证通道 —— 直接翻进第 i 叠（无头模拟器上没有可瞄的集合卡）。 */
    fun debugOpenStack(index: Int) {
        // overlay 是在 `onCreate` 早期应用的，那一刻片子还没扫完、`stacks` 是空的：
        // 早期版本这里直接 return，于是 `lib:open:2, lib:items` 这类组合在转储里
        // 完全看不到效果（实测拍出来的还是「3 个集合」）。先挂起，等 `loadItems`
        // 把叠算出来后再补刀。
        if (uiState.stacks.size <= index) {
            debugOpenStackPending = index
            RunLog.append("ui", "debug 翻叠 $index 挂起（当前 ${uiState.stacks.size} 叠，等扫描完再补）")
            return
        }
        applyOpenStack(index)
    }

    /** 挂起中的翻叠请求，由 [loadItems] 末尾消费。 */
    private var debugOpenStackPending: Int? = null

    private fun applyOpenStack(index: Int) {
        val st = uiState.stacks.getOrNull(index) ?: run {
            RunLog.append("ui", "debug 翻叠 $index 不存在（共 ${uiState.stacks.size} 叠）")
            return
        }
        uiState = uiState.copy(activeStack = st.key, page = 0)
        RunLog.append("ui", "debug 翻叠 → ${st.label}（${st.items.size} 部）")
    }

    /** 退出 VR 时注销系统音量监听。 */
    fun release() {
        context?.let { systemVolume.stopObserving(it) }
    }

    /**
     * 2.5.0-alpha8：字幕整体挪时间。正数 = 推后，负数 = 提前，一档 0.5s、上限 ±5s。
     *
     * 只改设置、不动 cues：偏移在渲染时按 `position - delay` 查表，
     * 所以来回挪不累积误差，也不需要重新解码字幕文件。
     */
    private fun adjustSubtitleDelay(steps: Int) {
        if (steps == 0) return
        setSubtitleDelay(settings.current.subtitleDelayMs + steps * VrSettings.SUBTITLE_DELAY_STEP_MS)
    }

    private fun setSubtitleDelay(ms: Int) {
        val next = settings.update { it.copy(subtitleDelayMs = VrSettings.clampSubtitleDelay(ms)) }
        uiState = uiState.copy(settings = next)
        RunLog.append("ui", "字幕延迟 → ${VrSettings.subtitleDelayLabel(next.subtitleDelayMs)}")
    }

    /**
     * 2.5.0-alpha8 / 2.5.1-alpha17：把「所有文件访问」的授权页**只讲出来，不替用户跳过去**。
     *
     * 这条原先是 `startActivity(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION)`。
     * 同一类错：Cardboard 里离开 Activity 就是退出 VR，用户得取出手机、开完再装回去。
     * 所以这里改成一句 VR 内提示；权限状态的比对与「由无变有自动重跑字幕加载」
     * 仍由 [onReturnForeground] 负责——用户自己出去开完回来，片子会自己接上。
     */
    private fun hintAllFilesNeedsPhone() {
        RunLog.append("sub", "所有文件访问未授予 · 仅提示，不跳系统设置（离开即退出 VR）")
        showMessage("取出手机 · 设置 › 特殊权限 › 所有文件访问", 3_200L)
    }

    /**
     * 2.5.1-alpha17：空间音频「系统未开启」——**只在本屏说清楚，绝不跳出去**。
     *
     * alpha16 曾经在这里 `startActivity(ACTION_SOUND_SETTINGS)`。那条路是错的：
     * 这是 Cardboard，一离开本 Activity 就等于退出 VR（双眼画面没了、对位也丢了），
     * 用户必须把手机从盒子里取出来才能看见系统页面，开完再装回去重新对齐。
     * 为了开一个开关而替用户退出 VR，代价远大于那句话本身。
     *
     * 所以这里只做两件事：记一条日志（取证用）、在 VR 内给一句「取出手机去开、
     * 回来会自动认出」。什么时候退出 VR 由用户决定。用户开完回来，
     * [onReturnForeground] 会重读系统状态并提示。
     */
    private fun hintSoundNeedsPhone() {
        RunLog.append("audio", "空间音频提示 · ${com.gazereel.vr.player.SpatialAudio.statusLabel()} · 仅提示，不跳系统设置（离开即退出 VR）")
        showMessage("取出手机 · 设置 › 声音 › 空间音频", 3_200L)
    }

    /**
     * 2.5.0-alpha9：让用户自己挑一条字幕（SAF 单选）。
     *
     * 选择器只能由 Activity 打开，所以走 [onPickSubtitle] 回调；结果经
     * [onSubtitleFilePicked] 回来。为什么不用「所有文件访问」代替这条路：
     * 那是全盘权限，而 SAF 只给用户点的那一个文件——片子叫 `IMG_2031.mp4`、
     * 字幕叫 `中英对照.srt` 这种不同名的情况，只有这条路能对上，且零权限。
     */
    private fun pickSubtitleFile() {
        val open = onPickSubtitle
        if (open == null) {
            showMessage("这个环境打不开文件选择器")
            return
        }
        RunLog.append("sub", "打开文件选择器 · 挑一条 srt / vtt")
        open()
    }

    /** 用户挑完字幕回来了。读不出来就给一句话说清楚，不静默失败。 */
    fun onSubtitleFilePicked(uri: android.net.Uri) {
        scope.launch {
            val loaded = withContext(Dispatchers.IO) { subtitles.loadFromUri(uri) }
            if (loaded == null) {
                RunLog.append("sub", "手选字幕读不出 · $uri")
                showMessage("这个文件里没有能用的字幕 · 支持 srt / vtt")
                return@launch
            }
            val (name, cues) = loaded
            uiState = uiState.copy(
                subtitles = cues,
                pickedSubtitleName = name,
                // 手选是「这一部就看这条」的明确表态，字幕总开关跟着打开。
                settings = settings.update { it.copy(subtitlesEnabled = true) }
            )
            RunLog.append(
                "sub",
                "手选字幕 · $name · ${cues.size} 条 · 首条「${cues.first().text}」"
            )
            showMessage("已用你选的字幕 · $name")
        }
    }

    /**
     * 2.5.0-alpha2：控制台「字幕轨」选中一条。     *
     * 三件事一起做：写设置（下次打开还是这条）→ 按这条重新加载 cues →
     * 关掉字幕总开关当且仅当选了「关」。**只管内容**，样式不在这里碰。
     */
    private fun selectSubtitleTrack(track: String) {
        val enabled = track != VrSettings.SUBTITLE_TRACK_OFF
        uiState = uiState.copy(
            settings = settings.update { it.copy(subtitleTrack = track, subtitlesEnabled = enabled) },
            // alpha9：用户改选「自动 / 外挂 srt / 关」= 放弃手挑的那条，
            // 不保留名字，否则浮层会一直说「当前用你选的字幕」而内容已经换掉了。
            pickedSubtitleName = null
        )
        RunLog.append(
            "ui", "字幕轨 → ${VrSettings.subtitleTrackLabel(track)}" +
                if (enabled) "" else "（这一部不看字幕）"
        )
        val ref = currentRef ?: return
        if (!enabled) {
            uiState = uiState.copy(subtitles = emptyList())
            return
        }
        scope.launch {
            val cues = withContext(Dispatchers.IO) {
                runCatching { subtitles.load(ref, track) }.getOrDefault(emptyList())
            }
            uiState = uiState.copy(subtitles = cues)
            RunLog.append("ui", "字幕轨 · 载入 ${cues.size} 条")
        }
    }

    /**
     * 2.5.0-alpha2：主题进 VR —— 在 VR 里也能换，不用摘手机。
     *
     * 顺序与手机端三键一致（品牌青 → 放映琥珀 → 靛蓝），写回 `ThemeStore`，
     * 同时换 `VrTheme` 的强调色；面板与文字不动（v2 第十八节）。
     */
    private fun cycleTheme() {
        val ctx = context ?: return
        val current = ThemeStore.of(ctx)
        val next = ThemeStore.ids[(ThemeStore.ids.indexOf(current) + 1) % ThemeStore.ids.size]
        ThemeStore.set(ctx, next)
        VrTheme.applyFor(next)
        uiState = uiState.copy(themeId = next)
        RunLog.append("ui", "主题 → ${ThemeStore.labelOf(next)}")
    }

    /**
     * 2.5.2-alpha20：按名字直选主题（设置页四段 chip）。
     *
     * 与 [cycleTheme] 同一套落点（写 ThemeStore + 换强调色 + 更新 state），差别只在于
     * 目标是**用户点的那一套**而不是「下一套」。非法 id 直接 return 并记一行日志 ——
     * 静默换默认会让「点了没反应」变成说不清的问题。
     */
    private fun setThemeById(id: String) {
        val ctx = context ?: return
        if (id !in ThemeStore.ids) {
            RunLog.append("ui", "主题直选忽略未知 id=$id")
            return
        }
        if (ThemeStore.of(ctx) == id) return
        ThemeStore.set(ctx, id)
        VrTheme.applyFor(id)
        uiState = uiState.copy(themeId = id)
        RunLog.append("ui", "主题 → ${ThemeStore.labelOf(id)}（直选）")
    }

    /**
     * 2.5.2-alpha20：只换投影，保留当前立体布局与张角（设置页「投影模式」三枚 chip）。
     *
     * 球面档统一走 SPHERE_360：稿的三个选项是「2D 银幕 / 球面 / 鱼眼」，不含 180/220/270
     * 那几档——那些是张角的细分，归张角控制，不归投影切换。
     */
    /** 把当前片子的格式落到 format_override 表（没有当前片子就只改内存）。 */
    private fun rememberFormat(format: com.gazereel.vr.core.VrFormat) {
        val ref = pendingOpen?.second ?: currentRef ?: return
        scope.launch(Dispatchers.IO) { library.rememberFormat(ref, format) }
    }

    private fun setProjection(projection: com.gazereel.vr.core.Projection) {
        val current = uiState.format
        if (current.projection == projection) return
        val next = current.copy(projection = projection)
        uiState = uiState.copy(format = next)
        RunLog.append("fmt", "投影 → ${projection.name}（布局 ${next.layout.name} 不动）")
        rememberFormat(next)
    }

    /**
     * 取证用：直接把当前格式的投影落到指定值。
     *
     * 与 [setProjection] 的区别是**不写格式记忆** —— 取证改的是「这一帧怎么画」，
     * 不该污染「这部片子以后按什么播」。
     */
    fun debugProjection(projection: com.gazereel.vr.core.Projection) {
        if (uiState.format.projection == projection) return
        uiState = uiState.copy(format = uiState.format.copy(projection = projection))
    }

    /**
     * 2.5.1-alpha11：倍速轮换一档，落到设置（跨会话记住）并立刻下给播放器。
     *
     * 为什么先写设置再下播放器：写设置是**意图**，下播放器是**执行**。
     * 反过来（先下再写失败）会变成「这一部是 1.5×、下次打开又回 1×」，
     * 用户会以为是倍速不生效。
     */
    private fun cycleSpeed() {
        val size = VrSettings.SPEED_STEPS.size
        val next = (settings.current.speedIndex + 1) % size
        val label = VrSettings.speedLabel(next)
        val saved = settings.update { it.copy(speedIndex = next) }
        uiState = uiState.copy(settings = saved)
        player.setSpeed(VrSettings.speedOf(next))
        RunLog.append("play", "倍速 → $label（档 $next/$size）")
        showMessage("倍速 $label")
    }

    /**
     * 2.5.1-alpha11：音轨切到下一组；只有一组时只提示、不动播放器。
     *
     * 不重开片源、不 seek：`TrackSelectionOverride` 本身就是无缝切轨，
     * 重开会把播放位置与字幕进度全打乱。
     */
    private fun cycleAudioTrack() {
        val tracks = uiState.audioTracks
        if (tracks.size < 2) {
            val why = if (tracks.isEmpty()) "这部片没有音轨" else "这部片只有 1 条音轨"
            RunLog.append("play", "音轨切换 · $why")
            showMessage(why)
            return
        }
        val next = (uiState.audioTrackIndex + 1) % tracks.size
        // 序号先落，等播放器 emit 回来再对齐：中间这半秒界面不会跳到 0。
        uiState = uiState.copy(audioTrackIndex = next)
        player.selectAudioTrack(next)
        showMessage("音轨 ${next + 1}/${tracks.size} · ${tracks[next]}")
    }

    private companion object {
        /**
         * 2.5.0-alpha6 本地播放器：外部「打开视频」进来的临时片，sourceId 固定 0。
         *
         * 库里真实片源的自增 id 从 1 起，0 不会被任何片源占用，所以
         * `mediaKey = "0:<uri>"` 既不会撞现有断点，又能在同一文件重复打开时命中。
         */
        const val EXTERNAL_SOURCE_ID = 0L

        /**
         * alpha10：片库首页「再按一次才退出 VR」的窗口。
         *
         * 取 1.5 秒：短到打字式的连按够用，长到不会把「误触后过一会儿再碰一次」
         * 也算成确认——纸盒里头的第二次接触往往只隔一两百毫秒，正是要防的那种。
         */
        const val EXIT_CONFIRM_MS = 1_500L

        /**
         * alpha10：快速转头之后「返回」的静默期。
         *
         * 400ms 覆盖「脸离开屏幕 → 系统判定手势 → 事件投递到 App」这条链的延迟；
         * 再长就会把「停下来之后再按返回」也吞掉，那是用户的真实意图。
         */
        const val HEAD_TURN_GRACE_MS = 400L

        /**
         * V2.33 / B14：静止后的淡出时长。对齐 AOSP `VolumeDialogImpl` 的默认 3000ms 量级。
         * 关键不是这个数字，而是**它不再是从激活那一刻起算的固定倒计时**。
         */
        const val FEEDBACK_MS = 2_600L

        /**
         * 一次调节之后的存活时间：够「看清数值 + 转头找到按钮 + 凝视 1.2 秒确认」。
         * 原实现只有 2.6 秒且那张卡没有凝视目标，真机反馈「来不及操作就消失了」。
         */
        const val ADJUST_ACTIVE_MS = 8_000L

        /**
         * 准星停在调节条上时的长保持。对齐 AOSP `VolumeDialogImpl` 的
         * `DIALOG_HOVERING_TIMEOUT_MILLIS = 16000`：用户正在瞄按钮，条就不许消失。
         */
        const val ADJUST_HOVER_MS = 16_000L

        /**
         * V2.38：双击立刻重定用 0.4 秒缓转。
         *
         * 「立刻」是语义要求（不排队、不等倒计时），但整幅画面在一帧里平移几十度
         * 是最典型的晕动来源，所以不取 0——0.4 秒刚好够看清「它转过去了」。
         */
        const val RECENTER_NOW_MS = 400L

        /**
         * V2.38：视线角速度低于它就算「没在动」，约 8°/s。
         *
         * 人手握着手机的自然抖动在 2°/s 以内；主动转头找方向是 20–60°/s。
         * 门槛放在中间，才分得清「稳住了」和「还在调」。
         */
        const val ALIGN_STEADY_DPS = 8f

        /** 连续稳住这么久才亮「稳住了」。0.5 秒：够短，又不至于被一次抖动打断。 */
        const val ALIGN_STEADY_MS = 500L
    }

    /** V2.33 / B13：VrActivity 用它决定音量键是调音量还是临时借给瞳距。 */
    val isIpdTuning: Boolean get() = uiState.ipdTuning

    /** AOSP `computeTimeoutH()` 里 mHovering 的角色：准星是否停在调节条上。 */
    private var adjustHovered = false

    var sources: Map<Long, SourceEntity> = emptyMap()

    /** V2.19 / B4+B5：姿态闭环。它只发现「姿势变了」，动画面的是 Provider。 */
    private val posture = PostureTracker()

    // ── V2.38：重定「正前方」的倒计时 ────────────────────────────────
    /** 倒计时开始那一刻的姿态，用来报告「你一共调了多少度」。 */
    private var alignStartPose: FloatArray? = null
    /** 上一帧的姿态与时刻，用来算视线角速度（判断「稳住了没有」）。 */
    private var alignLastPose: FloatArray? = null
    private var alignLastAtMs = 0L
    /** 归零时刻（SystemClock.elapsedRealtime）。 */
    private var alignUntilMs = 0L
    /** 已经连续稳住多久（毫秒）；一动就清零。 */
    private var alignSteadyMs = 0L

    private fun degrees(rad: Float): Int = Math.toDegrees(rad.toDouble()).toInt()

    /** 姿态矩阵的前向单位向量；与 `VrUiLayer.gazePoint` 同一约定（列主序第三列取负）。 */
    private fun forwardOf(rotation: FloatArray): FloatArray =
        floatArrayOf(-rotation[8], -rotation[9], -rotation[10])

    /** 两个姿态之间「视线方向」的夹角（度）。 */
    private fun angleBetweenDeg(a: FloatArray, b: FloatArray): Float {
        val fa = forwardOf(a)
        val fb = forwardOf(b)
        val dot = (fa[0] * fb[0] + fa[1] * fb[1] + fa[2] * fb[2]).coerceIn(-1f, 1f)
        return Math.toDegrees(kotlin.math.acos(dot).toDouble()).toFloat()
    }

    /**
     * V2.28：自动姿态闭环已停用，这里只剩手动那条路（V2.38 起是倒计时）。
     *
     * alpha14 把首次基准死区收到 2°，并允许「戴稳之后」继续静默校准，于是进 VR
     * 头 6 秒内任何 2–25° 的稳定姿态都会触发一次 0.8 秒自动重定向：塞手机、
     * 按开始、挑片时各定一次正前方，抬头看片就偏十来度；切换视频时再动一次头
     * 又「突然回到画面中央」。真机反馈「更严重了、非常混乱」就是它。
     *
     * 正前方改为只在进 VR 时定一次——`HeadRig` 等姿态稳定下来的第一个瞬间
     * （见 HeadRig.submit 的首次基准），之后不再自动动画面。
     * 用户仍可以自己重定，两条路都不需要瞄准任何按钮（见 [startAlignCountdown]）。
     *
     * 这个方法每帧被 VrActivity 的 tick 调用，拿到的就是当前姿态，所以
     * 「归零那一刻头朝哪儿」不需要任何额外采样。
     *
     * alpha35 / 02：**还没上膛**时不再每帧写视线——「戴稳了？」改成头锁定层
     * （VrRenderer 用相机空间渲染），与姿态零耦合，从而消除「闪」。
     */
    /**
     * 2.5.1-alpha13：把解码器报出的片源像素尺寸写进状态，供**幕面画幅**使用。
     *
     * 与渲染线程各自的 `renderer.setVideoSize` 并行、不互相依赖：渲染器要它分配帧纹理，
     * 状态要它算幕宽高；两边读的是同一枪回调，数值天然一致。
     * 只在真的变了才 copy —— 这条回调偶有重复上报，无谓地换 state 会让 UI 签名抖动。
     */
    fun noteVideoSize(w: Int, h: Int) {
        if (w <= 0 || h <= 0) return
        if (uiState.videoWidth == w && uiState.videoHeight == h) return
        uiState = uiState.copy(videoWidth = w, videoHeight = h)
    }

    fun updatePosture(rotation: FloatArray, nowMs: Long) {        // alpha35 / 02：「戴稳了？」改为头锁定层后，不再需要每帧把视线写进状态。
        if (!uiState.gazeArmed) return
        val cd = uiState.alignCountdown ?: return
        val dt = (nowMs - alignLastAtMs).coerceIn(0L, 200L)
        if (dt > 0L) {
            val speed = angleBetweenDeg(alignLastPose ?: rotation, rotation) * 1000f / dt
            alignSteadyMs = if (speed <= ALIGN_STEADY_DPS) {
                (alignSteadyMs + dt).coerceAtMost(2_000L)
            } else {
                0L
            }
        }
        alignLastPose = rotation.copyOf()
        alignLastAtMs = nowMs

        val remaining = (alignUntilMs - nowMs).coerceAtLeast(0L)
        if (remaining == 0L) {
            applyAlign(rotation, cd)
            return
        }
        uiState = uiState.copy(
            alignCountdown = cd.copy(
                remainingMs = remaining,
                // 面板朝向 = 当前视线方向：卡片因此贴在眼前，用户永远不用去找它。
                yaw = posture.yawOf(rotation),
                pitch = posture.pitchOf(rotation),
                movedDeg = angleBetweenDeg(alignStartPose ?: rotation, rotation).toInt(),
                steady = alignSteadyMs >= ALIGN_STEADY_MS
            )
        )
    }

    /**
     * V2.38：开始重定「正前方」的倒计时。
     *
     * 旧实现是「凝视『正前方』→ 弹确认卡 → 再凝视『挪到这里』」，而用户为了点到
     * 这两个按钮，头已经转到按钮那边去了——被记下的自然是**按钮的位置**，不是
     * 他想要的正前方。真机上「怎么调都差一点」，根子在这里，不在 `recenterTo`。
     *
     * 新语义：看哪儿，哪儿就是正前方。倒计时期间什么都不用点，只要把姿态摆好、
     * 停住；归零那一刻的朝向直接成为新基准。卡片跟着视线走（`panelSpec`），
     * 所以也没有「去找卡片」这一步。
     */
    private fun startAlignCountdown() {
        if (uiState.alignCountdown != null) return
        val now = SystemClock.elapsedRealtime()
        val total = settings.current.alignCountdownMs.coerceIn(
            VrSettings.ALIGN_MIN_MS, VrSettings.ALIGN_MAX_MS
        )
        val rotation = headset.headRotation()
        alignStartPose = rotation.copyOf()
        alignLastPose = rotation.copyOf()
        alignLastAtMs = now
        alignUntilMs = now + total
        alignSteadyMs = 0L
        uiState = uiState.copy(
            // 独占的一层：浮层与控制台全收起来。画面正中要留给用户判断方向，
            // 也保证这一刻不会有第二块 UI 挡在「跟着视线走」的卡片前面。
            overlay = VrOverlay.NONE,
            consoleVisible = false,
            feedback = null,
            message = null,
            messageUntilMs = 0L,
            alignCountdown = AlignCountdown(
                totalMs = total,
                remainingMs = total,
                yaw = posture.yawOf(rotation),
                pitch = posture.pitchOf(rotation),
                movedDeg = 0,
                steady = false
            )
        )
        // 刚凝视过按钮，凝视停留与手势窗口必须清零，否则旧落点会当场再触发一次。
        onRecenter()
        RunLog.append("posture", "重定倒计时 · ${total / 1000} 秒 · 归零处即新的正前方")
    }

    /**
     * 归零：把此刻的视线方向写成新的正前方。
     *
     * 缓转而不是瞬跳：整个视界在一帧里平移几十度是最典型的晕动来源。
     * 结束后 [PostureTracker.suppress] 再静默一个缓转周期，避免「刚定完就被
     * 某条检测抢走画面」。
     */
    private fun applyAlign(rotation: FloatArray, cd: AlignCountdown) {
        val now = SystemClock.elapsedRealtime()
        val steady = alignSteadyMs >= ALIGN_STEADY_MS
        // V2.46 / P0：startAlignCountdown 把 consoleVisible 置成了 false，
        // 结束时必须还回来。否则倒计时一过，播放页 drawPlayer() 直接 return、
        // 准星也不画，用户被丢进一个「无按钮、无光标、无完成提示」的纯视频画面。
        uiState = uiState.copy(
            alignCountdown = null,
            consoleVisible = true,
            lastActivityMs = now
        )
        alignStartPose = null
        alignLastPose = null
        alignSteadyMs = 0L
        posture.suppress(now)
        headset.recenterTo(rotation, PostureTracker.ANIM_MS)
        onRecenter()
        showMessage("正前方已定在刚才的方向 · 调整 ${cd.movedDeg}°")
        RunLog.append(
            "posture",
            "重定完成 · 调整 ${cd.movedDeg}° · 结束时${if (steady) "已稳住" else "仍在动"} · " +
                "用 ${cd.totalMs / 1000} 秒"
        )
    }

    /** 倒计时里单击 = 「现在就定在这里」。 */
    private fun confirmAlignNow() {
        val cd = uiState.alignCountdown ?: return
        applyAlign(headset.headRotation(), cd)
    }

    private fun cancelAlign() {
        // V2.46 / P0：同 applyAlign，控制台要还回来；另外取消也得清凝视窗口，
        // 否则倒计时期间转头找方向留下的 dwell 会在取消那一帧误开一部片。
        uiState = uiState.copy(
            alignCountdown = null,
            consoleVisible = true,
            lastActivityMs = SystemClock.elapsedRealtime()
        )
        alignStartPose = null
        alignLastPose = null
        alignSteadyMs = 0L
        onRecenter()
        showMessage("已取消 · 正前方没动")
        RunLog.append("posture", "重定倒计时已取消")
    }

    /**
     * V2.38：双击触发键，立刻把正前方对齐到现在的朝向。
     *
     * 这是「不想等倒计时」的快捷方式，和倒计时并存。它同样不碰任何按钮，
     * 所以不存在「被按钮位置污染」的问题——记下的就是用户此刻看向的方向。
     */
    private fun recenterNow() {
        val rotation = headset.headRotation()
        val now = SystemClock.elapsedRealtime()
        val yaw = degrees(posture.yawOf(rotation))
        val pitch = degrees(posture.pitchOf(rotation))
        posture.suppress(now)
        headset.recenterTo(rotation, RECENTER_NOW_MS)
        onRecenter()
        showMessage("正前方已对齐到你现在看的方向")
        RunLog.append("posture", "双击立刻重定 · 原朝向 偏航 $yaw° 俯仰 $pitch°")
    }

    /**
     * 自动姿态候选的确认（V2.19c 的「挪到这里」）。
     *
     * V2.28 起自动检测已停用，所以这条分支实际上不会触发；保留是因为
     * 「候选卡」这条链路（PostureTracker 的 TTL / 静默期）还在，删一半会留下死引用。
     */
    private fun confirmPosture() {
        val now = SystemClock.elapsedRealtime()
        val pose = posture.confirm(now)
        if (pose == null) {
            showMessage("没有需要调整的姿势")
            return
        }
        headset.recenterTo(pose, PostureTracker.ANIM_MS)
        // 缓转期间必须把凝视停留与手势窗口清零——只暂停命中不清零，
        // 缓动结束首帧就会拿着缓动前的位置当场再触发一次。
        onRecenter()
        uiState = uiState.copy(postureCandidate = null, postureYaw = 0f, postureRemainingMs = 0L)
        showMessage("正前方已挪到你现在的姿势")
    }

    private fun dismissPosture() {
        posture.dismiss(headset.headRotation())
        uiState = uiState.copy(postureCandidate = null, postureYaw = 0f, postureRemainingMs = 0L)
    }
    private var pendingOpen: Triple<MediaItemEntity, MediaRef, com.gazereel.vr.core.VrFormat>? = null

    /**
     * alpha35：正前方是否已经由**纸盒物理触发键**定过。
     *
     * 定过之后 `startPlayback()` 不能再调 `recenterYaw()`：V2.35 那条修复的前提是
     * 「基准定在塞手机那一刻」，本轮基准改由戴稳后的触发键给定，前提已消失；
     * 再在打开新片时把 yaw 对齐到「凝视卡片那一刻」，反而会转走刚定好的正前方。
     * 没经过 ArmGaze 的异常恢复路径仍保留 V2.35 的兜底。
     */
    private var forwardAnchored = false

    /**
     * alpha35：正在播放这一部的 MediaRef。
     *
     * `applyFormat()` 原来只从 `pendingOpen` 取 ref，而它在 `startPlayback()` 里
     * 已经置 null —— 于是「播放中手选格式」只对本次生效，下次又回到错判。
     * 格式记忆的钥匙是 `sourceId:path`，播放中的当前片必须一直拿得到。
     */
    private var currentRef: MediaRef? = null

    /**
     * V2.17：被隐藏的片库不进 VR 的片库页。
     *
     * `null` 表示「还不知道有哪些片库」——首帧时片源列表可能比媒体列表晚到，
     * 这时若按空集过滤，片库会先空一下再跳出来。所以 null 不做过滤。
     */
    private var enabledSourceIds: Set<Long>? = null

    /** 过滤之前的全量，片源列表晚到时用它重算一次，不必等媒体表再变一次。 */
    private var rawItems: List<MediaItemEntity> = emptyList()

    /** 片源列表 + 「哪些没被隐藏」一起给，隐藏/显示立刻反映到片库页。 */
    fun setSources(map: Map<Long, SourceEntity>, enabled: Set<Long>) {
        sources = map
        enabledSourceIds = enabled
        // 空态要说得出空在哪一层（没有片库 / 片库被隐藏 / 片库是空的），见 VrUiState。
        uiState = uiState.copy(sourceCount = map.size, enabledSourceCount = enabled.size)
        loadItems(rawItems)
    }

    init {
        // 2026-12-10：这里原来调 `setViewLocked(settings.current.lockView)` —— 一旦上次退出时
        // 是锁定态，重建后**首帧就冻住头追**，准星不动、什么都点不了。锁定视角现在
        // 只关「自动重定」，不再碰头追（见 toggleViewLock）。
        syncVolumeFromSystem()
        reapplyWindowBrightness()
        RunLog.append("ui", "VR 亮度 → ${settings.current.vrBrightness}%（进 VR 即接管窗口）")
    }

    /**
     * 2.9.11：把 VR 那一档亮度按到宿主窗口上。
     *
     * 进 VR、从后台回来都要走一次 —— `onPause` 里交还了系统（避免退出后手机还被钉着），
     * 所以回来必须重新接管，否则「中途来电话再接回」屏幕会停在系统给的亮度上。
     */
    fun reapplyWindowBrightness() {
        applyWindowBrightness?.invoke(settings.current.vrBrightness)
    }

    /** 2.9.11：离开 VR（`onPause`）交还系统亮度，用户拿着手机看别处时它必须跟着环境光。 */
    fun releaseWindowBrightness() {
        applyWindowBrightness?.invoke(null)
    }

    /**
     * V2.14：进 VR 时以系统媒体音量为准。
     * 用户很可能在戴镜前就用侧键把音量调了，app 里存的那份早过期了。
     */
    private fun syncVolumeFromSystem(): Int {
        val actual = systemVolume.percent()
        if (actual < 0) return settings.current.volume
        // 2.5.0-alpha2：存的是**档位值**而不是原始百分比。10 档要对齐系统 15 刻度，
        // 原样存 47 这种值，界面按最近档显示、播放器按 47 生效，又会出现两套数。
        val snapped = VrSettings.VOLUME_STEPS[VrSettings.stepOf(VrSettings.VOLUME_STEPS, actual)]
        if (snapped == settings.current.volume) return actual
        val next = settings.update { it.copy(volume = snapped) }
        uiState = uiState.copy(settings = next)
        return actual
    }

    /**
     * 2.5.0-alpha2：系统侧改了音量（侧键 / 耳机线控 / 别的 App）→ 刷新档位显示。
     *
     * 不重绘整块界面，只把 `settings.volume` 换成最近档；档号没变就直接返回，
     * 免得系统音量条的每一次拖动都写一遍 prefs。
     */
    private fun onSystemVolumeChanged() {
        val actual = systemVolume.percent()
        if (actual < 0) return
        val level = VrSettings.stepOf(VrSettings.VOLUME_STEPS, actual)
        val snapped = VrSettings.VOLUME_STEPS[level]
        if (snapped == settings.current.volume) return
        uiState = uiState.copy(settings = settings.update { it.copy(volume = snapped) })
    }

    /**
     * V2.8：片源列表刷新时不再把游标打回第一页。
     *
     * 设计文档 08.5 明确要求 `loadItems()` 不再重置 `selectedIndex`。
     * 原来的 `copy(items = items, selectedIndex = 0)` 有个副作用：后台重扫、断点回写
     * 都会重新发射一次列表，用户正翻到第 30 页也会被弹回第 1 页。
     * 现在只要当前页还存在就原地不动，选中项尽量保住。
     */
    fun loadItems(items: List<MediaItemEntity>) {
        // alpha35：不管数据从哪条 Flow 来，进片库页之前都收口到同一份文件名升序，
        // 与集合内、自动连播完全一致。DAO 已经这么排了，这里再排一次是幂等保险。
        rawItems = FileNameOrder.sorted(items)
        // V2.17：隐藏的片库连它的片子一起不进片库页。索引与断点都还在库里，只是不显示。
        val allowed = enabledSourceIds?.let { ids -> rawItems.filter { it.sourceId in ids } } ?: rawItems

        // V2.18：柜子那一层。选中的柜子要是已经没片子了（片源被删/被隐藏），回落到「全部」，
        // 否则用户会看到一个空片库，而且不知道为什么会空。
        val cabinets = buildCabinets(allowed)
        val cabinet = uiState.cabinet
            .takeIf { id -> id == 0L || allowed.any { it.sourceId == id } }
            ?: 0L
        val visible = if (cabinet == 0L) allowed else allowed.filter { it.sourceId == cabinet }

        val keepId = uiState.selectedItem?.id
        val index = visible.indexOfFirst { it.id == keepId }
            .takeIf { it >= 0 }
            ?: 0
        // V2.16：叠跟着片子一起重算；原来待着的那一叠如果没了（换了片源、重扫后文件夹改名），
        // 就退回「全部叠」，不要留一个指向空列表的 activeStack。
        val stacks = if (debugSplitStacks && visible.size >= 2) {
            // 取证：模拟器上的测试片都在同一目录，StackBuilder 凑不出两叠。
            // 这里把片子对半拆成假集合，只为拍「集合在列表视图里长什么样」。
            visible.chunked((visible.size + 1) / 2).filter { it.isNotEmpty() }
                .mapIndexed { i, list ->
                    MediaStack(
                        key = "debug" + i,
                        label = "调试集合 " + (i + 1),
                        detail = "${list.size} 部 · 今天",
                        items = list
                    )
                }
        } else {
            StackBuilder.build(visible)
        }
        val activeStack = uiState.activeStack?.takeIf { key -> stacks.any { it.key == key } }
        val next = uiState.copy(
            items = visible,
            stacks = stacks,
            activeStack = activeStack,
            cabinets = cabinets,
            cabinet = cabinet,
            selectedIndex = index.coerceIn(0, maxOf(0, visible.size - 1))
        )
        // 页码要按「这一屏现在有几个格子」收敛：成叠之后页数会少一大截。
        uiState = next.copy(page = uiState.page.coerceIn(0, next.pageCount - 1))
        // 挂起的取证翻叠在这里补刀（见 [debugOpenStack]）：叠只有到这一步才真正算出来。
        debugOpenStackPending?.let { i ->
            debugOpenStackPending = null
            applyOpenStack(i)
        }
        probeUnsupportedForCurrentPage()
    }

    /**
     * 2.5.1-alpha18：改一档筛选，必须一次收口三件事。
     *
     * ① 页码回 0 —— 旧页码指向的可能是已经被筛掉的位置；
     * ② `selectedIndex` 夹进新集合 —— `OpenMedia` 用 `indexOfFirst` 落游标，
     *    越界值会让它落到 0（打开的不是用户看的那一格）；
     * ③ 重探当前页「本机解不了」角标 —— 那一批是按旧集合探的，换了集合就该重算。
     *
     * 筛选**不落盘**：昨天筛过「今天」，今天进 VR 就是空片库（见 `LibraryFilter`）。
     */
    private fun setLibraryFilter(timeIndex: Int? = null, lengthIndex: Int? = null) {
        val f = uiState.filter
        val next = LibraryFilter(
            timeIndex = (timeIndex ?: f.timeIndex)
                .coerceIn(0, LibraryFilter.TIME_LABELS.lastIndex),
            lengthIndex = (lengthIndex ?: f.lengthIndex)
                .coerceIn(0, LibraryFilter.LENGTH_LABELS.lastIndex)
        )
        val hit = uiState.copy(filter = next).visibleItems.size
        uiState = uiState.copy(
            filter = next,
            page = 0,
            selectedIndex = uiState.selectedIndex.coerceIn(0, maxOf(0, hit - 1))
        )
        RunLog.append("ui", "筛选 → ${next.timeLabel()} / ${next.lengthLabel()} · 命中 $hit 部")
        probeUnsupportedForCurrentPage()
    }

    /**
     * 2.5.1-alpha18：排序**落盘**（它是偏好，不是一次性视图状态）。
     * 改完页码回 0：按新序重新看，第一页才是「最新 / 最长」的那一批。
     */
    private fun setLibrarySort(index: Int) {
        val i = index.coerceIn(0, VrSettings.SORT_LABELS.lastIndex)
        val next = settings.update { it.copy(librarySortIndex = i) }
        uiState = uiState.copy(settings = next, page = 0, libMenu = "")
        RunLog.append("ui", "片库排序 → ${VrSettings.sortLabel(i)}")
        probeUnsupportedForCurrentPage()
    }

    /** 20:2x：已经问过一次的片子，失败也算问过，避免后台反复读 SMB 文件头。 */
    private val unsupportedProbed = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    /**
     * 20:2x：给片库当前页打「本机解不了」标记。
     *
     * 只探当前页 9 部 + 下一页 9 部做预取，后台串行读文件头，不阻塞 UI、不写 Room。
     * `FormatProber` 自带 LRU 缓存与 2.5s 墙钟上限，最坏一部坏片也只拖 2.5 秒，
     * 而且只拖后台线程。真实 mime 与宽高来自 **stsd**（不是文件名 —— 真机上
     * 标 `_4K_HEVC_` 的片子实际是 VP9 或 H.264），判定交给
     * `DecoderCaps.isUnsupported`，它只认平台明确说不支持的那一支。
     *
     * 这里不新增数据库列：设备能力是静态的，这是「片源规格 × 本机能力」的派生结果，
     * 加列要动 migration，本工程曾因手写 DDL 与 Room 生成结果不一致把库删了。
     */
    private fun probeUnsupportedForCurrentPage() {
        val p = prober ?: return
        val all = uiState.visibleItems
        val per = uiState.perPage
            val from = uiState.page * per
        if (from >= all.size) return
        val batch = all.subList(from, minOf(all.size, from + per * 2))
        // buildRef 读 sources 映射，必须在主线程先做好再交给 IO。
        val jobs = batch.mapNotNull { item -> buildRef(item)?.let { item to it } }
        if (jobs.isEmpty()) return
        scope.launch {
            val bad = withContext(Dispatchers.IO) {
                jobs.mapNotNull { (item, ref) ->
                    val key = mediaKeyOf(item)
                    if (!unsupportedProbed.add(key)) return@mapNotNull null
                    val probe = runCatching { p.probe(ref) }.getOrNull() ?: return@mapNotNull null
                    if (probe.width > 0 && probe.mime != null &&
                        DecoderCaps.isUnsupported(probe.mime, probe.width, probe.height)
                    ) key else null
                }.toSet()
            }
            if (bad.isNotEmpty()) {
                uiState = uiState.copy(unsupportedKeys = uiState.unsupportedKeys + bad)
                RunLog.append("codec", "片库标记 ${bad.size} 部：本机不支持")
            }
        }
    }

    /** 阶段二 FR-10：片库卡片据此显示「上次看到 mm:ss」。 */
    fun loadProgress(all: List<PlayProgressEntity>) {
        uiState = uiState.copy(progress = all.associateBy { it.mediaKey })
    }

    /**
     * V2.18：把「柜子」这一层算出来。第一个永远是「全部片库」。
     *
     * 只有一个片源时这一层没有意义，UI 会据此不画「换片库」按钮——
     * 多一层就是多一次要理解的选择，没有收益就别加。
     */
    private data class NamedCabinet(
        val id: Long,
        val count: Int,
        val type: SourceType,
        val source: SourceEntity,
        val label: String
    )

    private fun buildCabinets(items: List<MediaItemEntity>): List<Cabinet> {
        if (items.isEmpty()) return emptyList()
        val out = mutableListOf(Cabinet(0L, "全部片库", items.size))
        val groups = items.groupBy { it.sourceId }
        // V2.6.1：柜子标题只写片库名（不再从主机名开头），主机名只在「两台机器同名」时
        // 补进来 —— 卡片只有两行字，IP 占满第一行就等于把所有柜子画成同一张脸。
        val named = groups.mapNotNull { (id, list) ->
            val source = sources[id] ?: return@mapNotNull null
            val type = runCatching { SourceType.valueOf(source.type) }
                .getOrDefault(SourceType.LOCAL)
            NamedCabinet(id, list.size, type, source, SourceAddress.cardTitle(type, source.address, source.displayName))
        }
        val clashes = named.groupingBy { it.label }.eachCount()
        for (cabinet in named) {
            val label = if ((clashes[cabinet.label] ?: 0) > 1) {
                val host = SourceAddress.hostLabel(cabinet.type, cabinet.source.address)
                if (host.isBlank()) cabinet.label else "${cabinet.label} · $host"
            } else cabinet.label
            out += Cabinet(
                sourceId = cabinet.id,
                label = label,
                count = cabinet.count,
                chip = cabinetChip(cabinet.source.type)
            )
        }
        // 柜子按名字排，和戴镜前配置页里的顺序一致，用户不用重新建立方位感。
        return listOf(out.first()) + out.drop(1).sortedBy { it.label }
    }

    /** 卡片上不写协议缩写，写「这是什么」。与配置页 `chipFor` 保持同一套说法。 */
    private fun cabinetChip(type: String): String = when (type) {
        "LOCAL" -> "本机"
        "SMB" -> "共享"
        "WEBDAV" -> "网盘"
        "HTTP" -> "网页目录"
        "DLNA" -> "媒体服务器"
        else -> type
    }

    /**
     * 换整柜：一次凝视换一个片源，不弹菜单、不重新扫描。
     * 换柜之后回到「全部集合」，因为上一个柜子的集合和这个柜子没有关系。
     */
    private fun switchCabinet(sourceId: Long) {
        val label = uiState.cabinets.firstOrNull { it.sourceId == sourceId }?.label ?: "全部片库"
        uiState = uiState.copy(
            cabinet = sourceId,
            cabinetsOpen = false,
            activeStack = null,
            page = 0,
            selectedIndex = 0
        )
        loadItems(rawItems)
        RunLog.append("ui", "换柜 → $label")
        // 2.7.1-alpha15：这里不再往页码行写「现在是「某库」」。
        // 顶上那一行标题已经写着当前片库，页码那格只该回答「第几页」；
        // 换库本身已经有卡片重排这份反馈，再插一条 2.4 秒的提示只会在页码位置上闪一下，
        // 让「换库」看起来像「翻页出了什么事」。
    }

    /**
     * 「切换片库」翻页。
     *
     * 页数由柜子总数算（一页 [CABINETS_PER_PAGE] 个），越界直接夹住 —— 翻到头时
     * 按钮本来就已经是灰的，这里兜的是「柜子在两帧之间变少」那种情况
     * （比如 SMB 掉线后重算集合）。日志带页码，取证时能和板上的「1 / 2」对上。
     */
    private fun pageCabinets(delta: Int) {
        val pages = maxOf(1, (uiState.cabinets.size + CABINETS_PER_PAGE - 1) / CABINETS_PER_PAGE)
        val next = (uiState.cabinetPage + delta).coerceIn(0, pages - 1)
        if (next == uiState.cabinetPage) return
        uiState = uiState.copy(cabinetPage = next)
        RunLog.append("ui", "切换片库翻页 → 第 ${next + 1} / $pages 页")
    }

    fun handle(action: VrAction, channel: InputChannel) {
        // V2.38：倒计时期间整个输入面都让给它。
        //
        // 这一刻用户正在靠转头把姿态摆到想要的位置——低头、左右扫视都是调整本身，
        // 任何落在别处的动作（单击空白 = 暂停、点头 = 切播放）都是误伤。
        // 只留三个语义：单击 = 现在就定、长按/返回 = 取消、其余一律吞掉并留一行日志。
        if (uiState.alignCountdown != null) {
            when (action) {
                VrAction.ConfirmAlign -> confirmAlignNow()
                VrAction.CancelAlign, VrAction.Back -> cancelAlign()
                // V2.46 / P0：倒计时不该是模态牢笼。用户想退出 VR 时必须有出口，
                // 否则戴镜状态下要干等 10 秒才能离开。
                VrAction.Exit -> {
                    player.saveProgress()
                    onExit()
                }
                else -> RunLog.append(
                    "posture", "倒计时中忽略 ${action.javaClass.simpleName} via $channel"
                )
            }
            return
        }
        touch()
        // 2.5.5-alpha1：片库头行菜单的收起不再由若干分支各自负责。
        //
        // 上一版只在「切排序 / 打开筛选 / 换场景」三处把 libMenu 置空，
        // 于是翻页、换视图、重扫、进设置、开片、切主题……任何一个动作都会把一张菜单
        // 留在屏幕上 —— 用户的原话是「都操作其它按钮了，列表还不会自动隐藏」。
        // 这类「谁该关掉浮层」的清单永远补不全，所以收口到入口一处：
        // 除了「再点一次同一个按钮」（ToggleLibMenu 自己处理）之外，任何动作都先收起菜单。
        // 返回键按「关掉最上面那层」的常规语义办：菜单开着就只关菜单，不退片库。
        if (uiState.libMenu.isNotEmpty() && action !is VrAction.ToggleLibMenu) {
            closeLibMenu(action.javaClass.simpleName)
            if (action == VrAction.Back) return
        }
        // V2.33 / B13：「边看边调」只在「播放页 + 无浮层」成立。
        // 任何换屏 / 退出动作都先把音量键还回去，否则用户进了设置浮层，
        // 侧键还在偷偷改瞳距——这是最典型的「借用不归还」。
        // Back 例外：它由 back() 自己处理，先退调瞳距再谈退回片库。
        if (uiState.ipdTuning && !keepsIpdTuning(action)) stopIpdTuning()
        // V2.7.8：换片这类不可撤销的动作必须能追溯「是谁按的」。
        // 上一轮「播几秒自己跳下一个」排查了半天，就是因为日志里只有结果、没有来源。
        when (action) {
            VrAction.Next, VrAction.Previous, VrAction.TogglePlay, VrAction.Back ->
                RunLog.append("ui", "${action.javaClass.simpleName} via $channel")
            is VrAction.PageFlip ->
                RunLog.append("ui", "PageFlip ${action.delta} via $channel")
            // 2.5.1-alpha12：快进/快退本来一条日志都不留，连续推进是不是真在按节拍
            // 触发、触发的到底是 5s 还是 10s，实拍时完全无从判断（只能看缓冲抖动猜）。
            is VrAction.SeekBy ->
                RunLog.append("ui", "SeekBy ${action.seconds}s via $channel")
            is VrAction.OpenMedia ->
                RunLog.append("ui", "OpenMedia ${action.mediaId} via $channel")
            else -> Unit
        }
        when (action) {
            is VrAction.Confirm -> if (action.targetId == "open") openSelected()
            is VrAction.OpenMedia -> {
                uiState = uiState.copy(
                    selectedIndex = uiState.items.indexOfFirst { it.id == action.mediaId }.coerceAtLeast(0)
                )
                openSelected()
            }
            is VrAction.PageFlip -> flipPage(action.delta)
            is VrAction.OpenStack -> openStack(action.key)
            VrAction.CloseStack -> closeStack()
            // V2.18：换柜子整层（B2）
            VrAction.OpenCabinets -> uiState = uiState.copy(cabinetsOpen = true)
            VrAction.CloseCabinets -> uiState = uiState.copy(cabinetsOpen = false)
            is VrAction.SwitchCabinet -> switchCabinet(action.sourceId)
            is VrAction.PageCabinets -> pageCabinets(action.delta)
            // V2.19：姿态闭环
            VrAction.ConfirmPosture -> confirmPosture()
            VrAction.DismissPosture -> dismissPosture()
            // V2.38：「正前方」= 开始跟着视线走的倒计时；双击触发键 = 立刻重定。
            VrAction.AlignForward -> startAlignCountdown()
            VrAction.RecenterNow -> recenterNow()
            VrAction.ConfirmAlign -> confirmAlignNow()
            VrAction.CancelAlign -> cancelAlign()
            VrAction.ResumePlayback -> resumePlayback()
            VrAction.TogglePlay -> player.togglePlay()
            // V2.8：片库里 Next / Previous 只能是翻页。
            // 原来它直接 playRelative(±1)，任何在片库里发出的「下一部」都会当场开始播放，
            // 和「翻页」这个意图完全不是一回事。
            VrAction.Next ->
                if (uiState.screen == VrScreen.LIBRARY) flipPage(1) else playRelative(1)
            VrAction.Previous ->
                if (uiState.screen == VrScreen.LIBRARY) flipPage(-1) else playRelative(-1)
            // 2026-12-10：准星停在进度条上不动时，每 0.9s 会再确认一次，于是每秒往回跳一次
            // （实机日志 `confirm id=seekBar` 连打五条）。稿 1288 的口径是「换点重新计时」，
            // 原地不动不该重复落值 —— 同一位置（±2%）在 5s 内只落一次。
            is VrAction.SeekTo -> {
                val now = SystemClock.elapsedRealtime()
                if (Math.abs(action.fraction - lastSeekFraction) < 0.02f &&
                    now - lastSeekAt < SEEK_STICKY_MS
                ) {
                    RunLog.append("ui", "进度条原地复确认，不重复落值")
                } else {
                    lastSeekFraction = action.fraction
                    lastSeekAt = now
                    player.seekToFraction(action.fraction)
                }
            }
            // alpha35：输入层必须在 dispatch 前经 VrUiLayer.resolveAction() 把
            // SeekAt 换成带 fraction 的 SeekTo。能走到这里说明有第三条输入通道漏接线，
            // 宁可不跳也不要按猜的位置跳，日志留痕方便定位。
            VrAction.SeekAt -> RunLog.append(
                "ui", "SeekAt 未经 resolve 到达 coordinator，本次跳转已忽略"
            )
            is VrAction.SeekBy -> player.seekBy(action.seconds)
            // 2.5.1-alpha11：倍速与音轨。两者都即时生效，不需要重开片源。
            VrAction.CycleSpeed -> cycleSpeed()
            VrAction.CycleAudioTrack -> cycleAudioTrack()
            is VrAction.SetFormat -> applyFormat(action.format)
            VrAction.OpenFormat -> uiState = uiState.copy(overlay = VrOverlay.FORMAT)
            // 2.5.1-alpha18：片库检索层。只从片库左栏进；进来时不动任何筛选值，
            // 「再看看、再改一档」不该每次都被重置。
            VrAction.OpenFilter -> {
                RunLog.append("ui", "打开筛选层 · ${uiState.filter.timeLabel()} / " +
                    "${uiState.filter.lengthLabel()} / ${VrSettings.sortLabel(uiState.settings.librarySortIndex)}")
                uiState = uiState.copy(overlay = VrOverlay.FILTER, libMenu = "")
            }
            // 2.5.3-alpha2：头行 chip 的下拉菜单。再点同一个收起，点另一个换张。
            is VrAction.ToggleLibMenu -> {
                val next = if (uiState.libMenu == action.key) "" else action.key
                RunLog.append("ui", "片库头行菜单 · " + (next.ifEmpty { "收起" }))
                uiState = uiState.copy(libMenu = next)
            }
            is VrAction.SetFilterTime -> setLibraryFilter(timeIndex = action.index)
            is VrAction.SetFilterLength -> setLibraryFilter(lengthIndex = action.index)
            is VrAction.SetFilterSort -> setLibrarySort(action.index)
            VrAction.ResetLibraryView -> {
                setLibraryFilter(timeIndex = 0, lengthIndex = 0)
                setLibrarySort(VrSettings.LIBRARY_SORT_DEFAULT)
            }
            // 28:2x：只清筛选，排序原样保留（文案说的是「清除筛选」）。
            VrAction.ClearLibraryFilter -> setLibraryFilter(timeIndex = 0, lengthIndex = 0)
            // V2.5：设置现在有三页。打开/关闭都归零，否则在第 3 页点「完成」后
            // 下次打开还停在第 3 页，像卡住了。
            VrAction.OpenSettings -> uiState = uiState.copy(
                overlay = VrOverlay.SETTINGS, settingsPage = 0
            )
            VrAction.CloseOverlay -> uiState = uiState.copy(
                // 2.5.0-alpha2：字幕样式是从设置里进的，关掉要**回到设置**而不是整层退出，
                // 否则用户改完颜色就被踢回播放页，还得再点一次设置。
                overlay = if (uiState.overlay == VrOverlay.SUBTITLE_STYLE) {
                    VrOverlay.SETTINGS
                } else {
                    VrOverlay.NONE
                },
                settingsPage = 0
            )
            // 2.5.0-alpha2：字幕两条路。轨道层从控制台进、离场回播放页；
            // 样式层从设置进、离场回设置（见上一条 CloseOverlay）。
            VrAction.OpenSubtitleTracks -> uiState = uiState.copy(
                overlay = VrOverlay.SUBTITLE_TRACK,
                consoleVisible = true
            )
            VrAction.OpenSubtitleStyle -> uiState = uiState.copy(
                overlay = VrOverlay.SUBTITLE_STYLE, settingsPage = 0
            )
            is VrAction.SetSubtitleTrack -> selectSubtitleTrack(action.track)
            is VrAction.AdjustSubtitleDelay -> adjustSubtitleDelay(action.steps)
            is VrAction.SetSubtitleDelay -> setSubtitleDelay(action.ms)
            VrAction.OpenAllFilesAccess -> hintAllFilesNeedsPhone()
            VrAction.HintSoundNeedsPhone -> hintSoundNeedsPhone()
            VrAction.PickSubtitleFile -> pickSubtitleFile()
            VrAction.CycleTheme -> cycleTheme()
            is VrAction.SetTheme -> setThemeById(action.id)
            is VrAction.SetProjection -> setProjection(action.projection)
            VrAction.CycleLook -> cycleLook()
            is VrAction.SetLook -> setLook(action.id)
            VrAction.ToggleLibraryView -> toggleLibraryView()
            VrAction.ToggleLibraryPoster -> toggleLibraryPoster()
            is VrAction.SetLibraryView -> setLibraryView(action.mode)
            VrAction.RescanLibrary -> rescanLibraryNow()
            VrAction.Back -> back()
            // 2.5.1-alpha9：长按专用 —— 先回到「进入当前页的地方」，没有上一层才退出。
            VrAction.BackToOrigin -> backToOrigin()
            VrAction.Exit -> {
                // V2.46 / P0：退出前落盘断点。原来只有 back() 的 PLAYER→LIBRARY
                // 分支会存，直接凝视「退出」的用户下次进 VR 就从头播。
                player.saveProgress()
                onExit()
            }
            VrAction.Retry -> retryCurrent()
            // 19:3x：片尾「重看」—— 只 seek(0) + 播，不重开片源（见 VrAction.Replay 的说明）。
            VrAction.Replay -> {
                RunLog.append("ui", "片尾重播 · 回到 0 并起播")
                player.replay()
            }
            VrAction.ShowConsole -> uiState = uiState.copy(
                consoleVisible = true,
                lastActivityMs = SystemClock.elapsedRealtime()
            )
            /**
             * alpha11：单击的默认绑定。开合放在一起 —— 原来只有 ShowConsole，
             * 收起只能等 8 秒自动超时，用户把单击绑成「显示 / 隐藏」时第二下没东西可收。
             *
             * 浮层优先：设置 / 字幕 / 格式开着时，先收它（字幕样式回到设置，其余回播放页）；
             * 片库页没有控制台，退而收柜子 / 叠，别让用户按了以为坏了。
             */
            is VrAction.ToggleConsole -> {
                val now = SystemClock.elapsedRealtime()
                val s = uiState
                when {
                    s.overlay != VrOverlay.NONE -> uiState = s.copy(
                        overlay = if (s.overlay == VrOverlay.SUBTITLE_STYLE) VrOverlay.SETTINGS
                        else VrOverlay.NONE,
                        settingsPage = 0,
                        lastActivityMs = now
                    )
                    s.screen == VrScreen.PLAYER -> {
                        uiState = s.copy(
                            consoleVisible = !action.wasVisible,
                            lastActivityMs = now
                        )
                        // 落地一行：光看「手势 单击 → 切换控制台」分不出到底是开还是关，
                        // 上一轮排查「按了没反应」就是卡在这上面。
                        RunLog.append("ui", "控制台 ${if (action.wasVisible) "收起" else "展开"}")
                    }
                    s.cabinetsOpen -> uiState = s.copy(cabinetsOpen = false)
                    s.activeStack != null -> closeStack()
                    else -> showMessage("片库页没有控制台 · 凝视卡片即可打开")
                }
            }
            is VrAction.CycleBinding -> cycleBinding(action.slot)
            is VrAction.SetBinding -> setBinding(action.slot, action.binding)
            VrAction.ResetBindings -> {
                val next = settings.update { current ->
                    current.copy(
                        clickBinding = TriggerBinding.DEFAULT_CLICK,
                        doubleBinding = TriggerBinding.DEFAULT_DOUBLE,
                        longBinding = TriggerBinding.DEFAULT_LONG
                    )
                }
                uiState = uiState.copy(settings = next)
                RunLog.append("ui", "手势绑定 · 已恢复默认")
                showMessage("已恢复：单击控制台 · 双击重定 · 长按返回")
            }
            VrAction.ArmGaze -> {
                // V2.9：戴稳之后的第一次触发键。这里只负责解锁凝视，
                // 不顺带确认任何目标——准星此刻压着的东西要重新「进入」才算数。
                //
                // alpha35：这一刻同时**定正前方**。用户澄清过「按键」是纸盒上的
                // 物理触发键——纸盒已扣好、人已戴稳、正看着「戴稳了？」卡片，
                // 此刻的朝向就是他想看的方向。V2.23「基准绝不能取按键那一刻」
                // 说的是手机端入盒引导页按钮（按完还要往沙发里靠，几秒差 40°–50°），
                // 不是同一时刻、同一界面、同一输入通道，不冲突。
                val pose = headset.headRotation()
                RunLog.append(
                    "posture",
                    "戴稳 · 物理触发键定正前方 · 原偏离首帧基准 " +
                        "${degrees(posture.offsetOf(pose))}°"
                )
                headset.recenterTo(pose, RECENTER_NOW_MS)
                // 缓转期间必须把凝视停留与手势窗口清零；参考系一变，
                // 旧落点会在首帧当场误触发一次。
                onRecenter()
                posture.suppress(SystemClock.elapsedRealtime())
                forwardAnchored = true
                uiState = uiState.copy(gazeArmed = true, consoleVisible = true)
                RunLog.append("ui", "凝视已上膛 via $channel · 正前方已锚定")
                showMessage("已开始 · 凝视 ${settings.current.gazeDurationMs} 毫秒即确认", 2_200L)
            }
            VrAction.LockView -> toggleViewLock()
            is VrAction.Adjust -> adjust(action.key, action.delta, action.coarseOverride)
            // 2.5.0-alpha2：条上凝视落档（绝对位置）。也和 SeekAt 一样，
            // 未经 resolve 就到这里说明输入通道漏接线，宁可不动。
            is VrAction.SetAdjust -> setAdjustGaze(action.key, action.fraction)
            // 2026-12-12：`PreviewAdjust` 这条两段式已撤销 —— 停一次就落档，
            // 与进度条同一个契约。旧动作仍接住，直接落值，不再等 1.2s。
            is VrAction.PeekAdjust -> keepConsoleAlive()
            is VrAction.PreviewAdjust -> setAdjustGaze(action.key, action.fraction)
            // 2.5.2-alpha33：带范围的轨道动作必须先在 `resolveAction` 里按准星 x
            // 换算成 SetAdjust / SeekTo。走到这里说明输入通道漏了 resolve。
            is VrAction.TrackAt -> RunLog.append(
                "ui", "TrackAt(${action.key}) 未经 resolve 到达 coordinator，本次落档已忽略"
            )
            // 2.5.1-alpha8：设置卡点一下 → 直接出调节轨道，不等一级一级点。
            is VrAction.OpenAdjust -> openAdjustTrack(action.key)
            // 2.5.0-alpha2：AdjustAt 同样只该在 resolve 之后变成 SetAdjust。
            VrAction.AdjustAt -> RunLog.append(
                "ui", "AdjustAt 未经 resolve 到达 coordinator，本次落档已忽略"
            )
            is VrAction.SettingsPage -> uiState = uiState.copy(settingsPage = action.page)
            is VrAction.ApplyFisheye -> {
                // 预设只改张角与画面圆，不动当前片子的格式 —— 是否鱼眼由格式决定，
                // 预设是「我用的是哪支镜头」的全局偏好。
                // 19:2x：预设描述的是「圆 + 贴边」那条形态（180/190/200/220 四个镜头档），
                // 所以它顺带把全画幅关掉 —— 不然选了 MKX200 却仍是全画幅网格，
                // 张角写 200° 但画面不是这支镜头该有的样子。
                val next = settings.update {
                    it.copy(
                        fisheyeFovDeg = action.preset.fovDeg,
                        fisheyeCirclePercent = action.preset.circlePercent,
                        fisheyeFullFrame = false
                    )
                }
                uiState = uiState.copy(settings = next)
                RunLog.append("ui", "鱼眼预设 → ${action.preset.label} / ${action.preset.fovDeg}° · 圆形")
            }
            VrAction.ResetFisheye -> {
                val next = settings.update {
                    it.copy(
                        fisheyeFovDeg = VrSettings.FISHEYE_FOV_DEFAULT,
                        fisheyeCirclePercent = VrSettings.FISHEYE_CIRCLE_DEFAULT,
                        fisheyeFullFrame = false
                    )
                }
                uiState = uiState.copy(settings = next)
                RunLog.append("ui", "鱼眼已恢复默认 · ${VrSettings.FISHEYE_FOV_DEFAULT}° / 圆形 / 100%")
            }
            VrAction.DismissRefusal -> {
                // 「就这样看」：拒绝卡收起，画面继续按 2D 银幕原样放着。
                // 不改成鱼眼 —— 那正是这张卡要挡住的事。
                uiState = uiState.copy(refusal = null)
                RunLog.append("fmt", "拒绝卡已收起 · 按 2D 银幕原样显示")
            }
            is VrAction.ToggleOption -> toggleOption(action.key)
            is VrAction.SetOption -> setOption(action.key, action.on)
            is VrAction.PickBackdrop -> pickBackdrop(action.index)
            VrAction.StartIpdTuning -> startIpdTuning()
            VrAction.StopIpdTuning -> stopIpdTuning()
            VrAction.ToggleIpdMode -> toggleIpdMode()
            VrAction.DismissAdjust -> {
                adjustHovered = false
                uiState = uiState.copy(feedback = null)
            }
            VrAction.ClearFormatMemory -> {
                scope.launch(Dispatchers.IO) { library.clearFormatMemory() }
                showMessage("格式记忆已清除")
            }
        }
    }

    /** 只有「还在调」这一组动作能留在瞳距态里；其余一律先退出。 */
    private fun keepsIpdTuning(action: VrAction): Boolean = when (action) {
        is VrAction.Adjust, VrAction.ToggleIpdMode, VrAction.Back, VrAction.BackToOrigin -> true
        else -> false
    }

    /** V2.46 / P0：播放错误卡上的「重试」。重新打开当前这一部，不需要摘手机。 */
    private fun retryCurrent() {
        val id = uiState.currentMediaId
        uiState = uiState.copy(
            message = null,
            messageUntilMs = 0L,
            consoleVisible = true,
            lastActivityMs = SystemClock.elapsedRealtime()
        )
        if (id == 0L) {
            showMessage("返回片库重新选择")
            return
        }
        val index = uiState.items.indexOfFirst { it.id == id }
        if (index >= 0) uiState = uiState.copy(selectedIndex = index)
        RunLog.append("ui", "重试当前片 · mediaId=$id")
        openSelected()
    }

    /**
     * 真机验收专用：按片名片段点名起播，返回命中的标题；没命中返回 null。
     *
     * 走的是和「凝视点格子」完全同一条路（选中 → openSelected），所以验收看到的就是
     * 用户看到的：格式识别、拒绝卡、预设记忆一个都不绕过。只用一条 adb 命令替代翻页，
     * 免得手机在纸盒里、人却要伸手去点 3×3 格子。
     *
     * 命中失败一律返回 null 并由调用方写日志：**没有「大概就是这一部」**，
     * 验错片比没验更糟。柜子先回到「全部」，否则目标可能被当前柜子过滤掉。
     */
    fun playByTitle(query: String): String? {
        val q = ClipRequest.normalize(query) ?: return null
        val ordered = FileNameOrder.sorted(rawItems)
        val at = ClipRequest.pick(ordered.map { it.title }, q)
        if (at < 0) return null
        val target = ordered[at]
        uiState = uiState.copy(cabinet = 0L, activeStack = null)
        // 重算可见列表：刚才把柜子改回「全部」了，items 还是旧柜子的切片。
        loadItems(rawItems)
        val index = uiState.items.indexOfFirst { it.id == target.id }
        if (index < 0) return null          // 片源被隐藏了：片子还在库里，但不在这一屏
        uiState = uiState.copy(
            selectedIndex = index,
            page = index / uiState.perPage
        )
        openSelected()
        return target.title
    }

    /**
     * 2.5.0-alpha6 本地播放器：从外部「打开视频」直接起播。
     *
     * 与验收点名（[playByTitle]）的三点不同，每一点都是刻意的：
     *
     * 1. **不查片库**。这份文件可能根本不在片库里——用户是从相册、文件管理器、
     *    聊天记录里点进来的，片库是空的也应当能播。
     * 2. **不写片库**。文件还在不在、下次还认不认得，都不是本应用能保证的；
     *    往用户片库里塞一条来路不明的记录，比不塞更糟。
     * 3. **但格式记忆与断点照写**。`mediaKey = "0:<uri>"`（见 [EXTERNAL_SOURCE_ID]），
     *    同一个文件再打开一次仍然记得格式、接着上次播——对稳定的 MediaStore URI
     *    这正是想要的行为。
     *
     * 起播前先真的读一次：URI 是外部给的，必须假设它是假的。
     * 读不到只提示、不崩，也不把用户扔回一个空片库还不说话。
     */
    fun openExternal(uri: Uri) {
        // 2.5.2-alpha14 修：`file://` 进来时曾经整条 URL 当文件名存（path = uri.toString()），
        // 试读走 ContentResolver 能过、真正播放时 LocalRandomAccessSource 拿
        // File("file:///sdcard/…") 必然 ENOENT，表现为「播放没成功 Source error」。
        // 所以 file: 一律落成真实路径；content: 仍保留整条 URI 交给 ContentResolver。
        val path = if (uri.scheme == "file") (uri.path ?: uri.toString()) else uri.toString()
        scope.launch {
            val size = withContext(Dispatchers.IO) {
                runCatching {
                    context?.contentResolver?.openFileDescriptor(uri, "r")?.use { it.statSize }
                }.getOrNull()
            }
            if (size == null || size <= 0L) {
                RunLog.append("play", "external 读不到 ${path.takeLast(80)}")
                showMessage("这个视频打不开——文件可能已被移动，或没有读取权限")
                return@launch
            }
            val name = withContext(Dispatchers.IO) { externalDisplayName(uri) }
            val item = MediaItemEntity(sourceId = EXTERNAL_SOURCE_ID, path = path, title = name)
            val ref = MediaRef(sourceId = EXTERNAL_SOURCE_ID, type = SourceType.LOCAL, path = path)
            RunLog.append("play", "external open $name ${size}B path=${path.takeLast(60)}")
            val resolution = resolveFormatFor(item, ref)
            pendingOpen = Triple(item, ref, resolution.format)
            uiState = uiState.copy(
                screen = VrScreen.PLAYER,
                // alpha6：外部打开直接上膛。
                // 「戴稳了？按触发键开始」防的是**塞手机、调头带时蹭到触控片**，
                // 而这次播放是用户在文件管理器/相册里明确点「用凝影打开」发起的，
                // 意图已经确认过一遍；再要一次触发键，等于把「点了播放」又拦一次，
                // 短片（几秒到十几秒）进到可视态时往往已经播完。
                // 不在这里 recenter：此刻姿态还没稳，定基准交给 Provider 的「稳定后兜底」。
                gazeArmed = true,
                overlay = if (resolution.needsConfirmation) VrOverlay.FORMAT else VrOverlay.NONE,
                format = resolution.format,
                suggestedFormat = resolution.format,
                currentMediaId = EXTERNAL_SOURCE_ID,
                currentTitle = name,
                // 外部片不在 items 里，当前片只能靠这个字段带进 state，
                // 否则控制台标题与进度条都是空的（见 VrUiState.currentItem）。
                externalItem = item,
                refusal = resolution.refusal,
                subtitles = emptyList(),
                // alpha9：外部打开新片 = 换片，手选字幕随之作废。
                pickedSubtitleName = null,
                buffering = false,
                bufferedMs = 0L,
                lastActivityMs = SystemClock.elapsedRealtime()
            )
            if (!resolution.needsConfirmation) startPlayback()
        }
    }

    /**
     * 外部 URI 的显示名：优先问 provider 要 `DISPLAY_NAME`，拿不到才退回 URI 末段。
     * 这里不做任何「美化」——美化是渲染层 `prettyName()` 的事，这一层只取事实。
     */
    private fun externalDisplayName(uri: Uri): String {
        val fromProvider = runCatching {
            context?.contentResolver
                ?.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getString(0) else null }
        }.getOrNull()
        if (!fromProvider.isNullOrBlank()) return fromProvider
        return Uri.decode(uri.lastPathSegment ?: "")
            .substringAfterLast('/')
            .ifBlank { "外部视频" }
    }

    private fun openSelected() {
        scope.launch {
            val item = uiState.selectedItem ?: return@launch
            val ref = buildRef(item) ?: return@launch
            val resolution = resolveFormatFor(item, ref)
            pendingOpen = Triple(item, ref, resolution.format)
            uiState = uiState.copy(
                suggestedFormat = resolution.format,
                format = resolution.format,
                // 19:2x：拒绝是「这一次打开的结论」，必须跟片走 —— 换到别的片子要清掉，
                // 否则上一部片的说明卡会跟着出现在下一部上。
                refusal = resolution.refusal,
                overlay = if (resolution.needsConfirmation) VrOverlay.FORMAT else VrOverlay.NONE
            )
            if (!resolution.needsConfirmation) startPlayback()
        }
    }

    /**
     * V2.7.6：先问文件，再问几何，最后才看名字。
     * 探测本身失败不影响播放——拿不到就当没探测过。
     *
     * V2.7.7：已经记过格式的文件直接返回，不再探一次。
     * 否则每切一部片都要先读 1MB 才能起播，翻片会一直卡两秒。
     */
    private suspend fun resolveFormatFor(
        item: MediaItemEntity,
        ref: MediaRef
    ): LibraryRepository.FormatResolution {
        val cached = withContext(Dispatchers.IO) {
            runCatching { library.cachedFormat(ref) }.getOrNull()
        }
        if (cached != null) {
            // 命中记忆就不再探测：这一部片已经定过格式，结论直接可用。
            return LibraryRepository.FormatResolution(cached, false)
        }

        val probe = prober?.let {
            withContext(Dispatchers.IO) {
                runCatching { withTimeoutOrNull(8_000L) { it.probe(ref) } }.getOrNull()
            }
        }
        return withContext(Dispatchers.IO) { library.resolveFormat(ref, item, probe) }
    }

    private fun startPlayback() {
        val pending = pendingOpen ?: return
        pendingOpen = null
        val (item, ref, format) = pending
        // 换片即重置「进度条原位防抖」，别让上一部的位置吃掉这一部的第一次落值。
        lastSeekFraction = -1f
        lastSeekAt = 0L
        // alpha35：播放中的格式确认要靠它落记忆，不能只认 pendingOpen。
        currentRef = ref
        // 这次打开的格式只属于这部片：currentMediaId 是片库页断点与进度归属的依据。
        uiState = uiState.copy(
            screen = VrScreen.PLAYER,
            overlay = VrOverlay.NONE,
            format = format,
            suggestedFormat = format,
            currentMediaId = item.id,
            currentTitle = item.title,
            consoleVisible = true,
            subtitles = emptyList(),
            // alpha9：手选字幕只属于上一部片，换片必须一起清掉——
            // 留着会让新片一开头就套上旧片的时间轴，比没字幕更难发现问题。
            pickedSubtitleName = null,
            // 19:2x：换片要把上一部的缓冲信息清掉，否则新片起播前会看到旧片的缓冲段。
            buffering = false,
            bufferedMs = 0L,
            lastActivityMs = SystemClock.elapsedRealtime()
        )
        // V2.35：把「画面中心」钉在用户此刻看的方向上。
        //
        // 球面网格的正前方一直是左眼 u=0.25（180° SBS 左右两幅各自的正中），
        // 几何从来没算错——会偏的是**参考系**。基准是在「手机刚塞进纸盒」那一刻
        // 定的（日志里是「静止 0 帧」，说明 4 秒到点时手机还在动），只要那一刻的
        // 朝向和戴稳后差 90°，两幅的接缝就正好转到视野正中，这就是「打开总对着接缝」。
        //
        // 打开一部新片是唯一「整块画面被换掉」的时刻：在这里对齐方位角，
        // 前一帧还是片库、后一帧已经是视频，用户看不到任何跳变。
        // 只转 Y 轴，俯仰与横滚不动 —— 低头点开下一部时地平线也不会跟着歪。
        //
        // alpha35：正前方已由戴稳后的物理触发键定过时**跳过这一步**。
        // 那条修复的前提（基准定在塞手机那一刻）已经消失，再对齐一次会把
        // 刚定好的方向转走；没经过 ArmGaze 的异常恢复路径仍按旧逻辑兜底。
        if (forwardAnchored || settings.current.lockView) {
            RunLog.append(
                "posture",
                if (settings.current.lockView) "画面中心对齐 · 视角已锁定，跳过 recenterYaw"
                else "画面中心对齐 · 正前方已由触发键锚定，跳过二次 recenterYaw"
            )
        } else {
            val yawBefore = degrees(posture.yawOf(headset.headRotation()))
            headset.recenterYaw()
            // 参考系一变，凝视停留与手势窗口必须清零，否则会拿旧落点当场再触发一次。
            onRecenter()
            RunLog.append("posture", "画面中心对齐 · 打开前偏航 ${yawBefore}°")
        }
        scope.launch {
            val resume = withContext(Dispatchers.IO) { library.resumePosition(mediaKeyOf(item)) }
            // V2.14：播放器自身固定满增益，音量交给系统媒体音量，
            // 不再出现「app 存 75 / 系统是 0」这种两套数值打架的情况。
            player.setVolume(100)
            syncVolumeFromSystem()
            // 2.5.1-alpha11：倍速是播放器级参数，`release()` 之后就丢了；
            // 每次起播前按设置重新下一次，保证「上次设的 1.5×」这次也算数。
            player.setSpeed(VrSettings.speedOf(settings.current.speedIndex))
            player.open(item, ref, resume)
        }
        // 字幕走独立低优先级任务：同名字幕不存在时的网络超时不能拖慢起播。
        loadSubtitles(ref)
    }

    /**
     * 2.5.0-alpha8：加载一部片子的字幕（探测有哪些轨 + 按当前选定的轨取内容）。
     *
     * 抽成独立函数，是因为它现在有两个触发源：起播时、以及用户去系统设置
     * 开完「所有文件访问」回到前台时 —— 后者必须能重跑一次，否则用户授权完
     * 回来还是没字幕，等于白给。
     */
    private fun loadSubtitles(ref: MediaRef) {
        // alpha9：手挑的字幕优先。授权回来、或别的什么触发了重载，
        // 都不能把用户亲手选的那条换成「同名的另一条」。
        if (uiState.pickedSubtitleName != null) {
            RunLog.append("sub", "手选字幕在用手，跳过同名重载")
            return
        }
        scope.launch {
            val track = settings.current.subtitleTrack
            val found = withContext(Dispatchers.IO) {
                val tracks = runCatching { subtitles.probe(ref) }
                val cues = runCatching { subtitles.load(ref, track) }
                Triple(
                    tracks.getOrElse { emptyList() },
                    cues.getOrElse { emptyList() },
                    (tracks.exceptionOrNull() ?: cues.exceptionOrNull())
                        ?.let { "${it.javaClass.simpleName}: ${it.message}" }
                )
            }
            uiState = uiState.copy(subtitles = found.second, subtitleTracks = found.first)
            // 字幕加载结果必须可诊断。「没字幕」在 VR 里和「字幕是空的」长得一模一样，
            // 只有这里留一行，才分得清是没找到文件、编码不认、还是读被拒。
            if (found.second.isEmpty()) {
                RunLog.append(
                    "sub",
                    "字幕 0 条 · 轨=${found.first} · ${found.third ?: "同目录无同名 srt/vtt"} · 文件访问=${if (uiState.allFilesAccess) "开" else "关"}"
                )
            } else {
                RunLog.append("sub", "字幕 ${found.second.size} 条 · 轨=${found.first} · 首条「${found.second.first().text}」")
            }
        }
    }

    private fun applyFormat(format: com.gazereel.vr.core.VrFormat) {
        // alpha35：播放中改格式时 pendingOpen 已是 null，必须回落到当前片。
        // 原来只认 pendingOpen，于是「手选一次只管这一次」，下次打开又回到错判。
        val ref = pendingOpen?.second ?: currentRef
        if (ref != null) {
            scope.launch(Dispatchers.IO) { library.rememberFormat(ref, format) }
            RunLog.append("fmt", "手选格式已记住 · ${ref.mediaKey} → ${format.label}")
        }
        // 19:2x：手动选格式 = 用户明确表态，拒绝卡必须撤掉（他可能就想看那两个圆）。
        // 这不是「放行」而是「把决定权交回给他」——卡片的职责是说明，不是把关。
        val refusing = uiState.refusal != null
        uiState = uiState.copy(format = format, overlay = VrOverlay.NONE, refusal = null)
        if (refusing) RunLog.append("fmt", "用户手选格式，已撤掉拒绝卡 · ${format.label}")
        // 仅「首次选片」需要继续启动播放；播放中改格式不重开片源。
        if (pendingOpen != null) startPlayback()
    }

    /** 自动连播：不弹格式确认，直接套用识别结果并复用共享会话（PRD 5.2）。 */
    fun autoPlayNext(mediaId: Long) {
        if (!settings.current.autoNext) {
            uiState = uiState.copy(
                screen = VrScreen.LIBRARY, playing = false, wantPlay = false
            )
            return
        }
        scope.launch {
            val next = withContext(Dispatchers.IO) { library.nextOf(mediaId) }
            val ref = next?.let { buildRef(it) }
            if (next == null || ref == null) {
                // alpha6：没有下一部（片库最后一条、或外部打开的单片）时原来直接 return，
                // 播放态留在 playing=true，控制台一直显示「暂停」，进度条却停在末尾——
                // 已播完的片子看起来像还在播。
                uiState = uiState.copy(playing = false, wantPlay = false)
                RunLog.append("play", "没有下一部 · 停在当前片")
                return@launch
            }
            val resolution = resolveFormatFor(next, ref)
            pendingOpen = Triple(next, ref, resolution.format)
            // 自动连播也是一次「新打开」：格式按新片自己的证据重判，不继承上一部。
            uiState = uiState.copy(
                selectedIndex = uiState.items.indexOfFirst { it.id == next.id }.coerceAtLeast(0),
                format = resolution.format,
                suggestedFormat = resolution.format,
                refusal = resolution.refusal,
                overlay = VrOverlay.NONE,
                consoleVisible = false
            )
            startPlayback()
        }
    }

    private fun playRelative(delta: Int) {
        scope.launch {
            val currentId = uiState.currentMediaId.takeIf { it != 0L }
                ?: uiState.selectedItem?.id ?: return@launch
            val next = withContext(Dispatchers.IO) {
                if (delta > 0) library.nextOf(currentId) else library.previousOf(currentId)
            } ?: return@launch
            uiState = uiState.copy(
                selectedIndex = uiState.items.indexOfFirst { it.id == next.id }.coerceAtLeast(0)
            )
            openSelected()
        }
    }

    /**
     * V2.8：整页翻。到边界给一句人话，不要静默吞掉——
     * 摇头没反应和「已经最后一页」在戴镜时是分不出来的。
     */
    private fun flipPage(delta: Int) {
        val state = uiState
        val next = state.page + delta
        when {
            next < 0 -> showMessage("已经是第一页")
            next >= state.pageCount -> showMessage("已经是最后一页")
            else -> {
                uiState = state.copy(page = next)
                // 20:2x：翻到新的一页就补探那 9 部，角标才不会只出现在第一页。
                probeUnsupportedForCurrentPage()
            }
        }
    }

    // ── V2.16 成叠（B1 的第一层）与「回到播放」 ─────────────────────────

    private fun openStack(key: String) {
        val stack = uiState.stacks.firstOrNull { it.key == key } ?: return
        uiState = uiState.copy(activeStack = key, page = 0, consoleVisible = true)
        probeUnsupportedForCurrentPage()
        RunLog.append("ui", "进入集合 ${stack.label}（${stack.items.size} 部）")
    }

    private fun closeStack() {
        val state = uiState
        if (state.activeStack == null) return
        // 回到这一叠所在的页，而不是第 1 页——叠多的时候弹回第一页等于让人重新找。
        val index = state.stacks.indexOfFirst { it.key == state.activeStack }
        uiState = state.copy(
            activeStack = null,
            page = if (index >= 0) index / uiState.perPage else 0,
            consoleVisible = true
        )
    }

    /**
     * 播放中调出片库之后回到正在看的那一部。
     * 播放器一直把这一部开着（只是暂停），所以这里只切屏 + 继续播，不重新打开文件。
     */
    private fun resumePlayback() {
        val state = uiState
        // 2.5.1-alpha5：判据必须是 currentItem()，不能是 currentMediaId。
        //
        // 外部打开的片子不进 items（`openExternal` 有据），它的实体 id 就是 **0**。
        // 原来这里 `currentMediaId == 0L` 一挡，等于「凡是从外面打开的都回不去」：
        // 用户在片库凝视「继续观看」，弹出来的是「还没有在放的片子」——
        // 而播放器其实一直开着那一部，只是被 pause 了（DT-267）。
        val cur = state.currentItem()
        if (cur == null) {
            showMessage("当前无播放中的影片")
            return
        }
        uiState = state.copy(
            screen = VrScreen.PLAYER,
            playing = true,
            // 19:2x：键形看的是意图，这里要一起乐观置位，否则键会先闪一下「播放」。
            wantPlay = true,
            consoleVisible = true,
            lastActivityMs = SystemClock.elapsedRealtime()
        )
        player.resume()
        RunLog.append("ui", "回到播放：${state.currentTitle.ifEmpty { cur.title }}")
    }

    /**
     * alpha10：片库首页「退出 VR」的两段式闸门。
     *
     * 非 0 表示第一下返回已经按过，在这个时刻之前再按一次才真退。
     * 放在 `back()` 外面是因为它必须跨调用保持——这正是两段式的全部意义。
     */
    private var exitArmedUntilMs = 0L

    /**
     * 2.5.1-alpha9：现在这块片库是从播放页退回来的吗。
     *
     * 长按的语义是「从哪进来就回哪去」，而片库有两个来源：启动/配置页进来（没有上一层，
     * 长按只能问到退出），播放页退回来（上一层就是那一部，长按直接回播放）。
     * `back()` 的 PLAYER→LIBRARY 分支置 true，其余入口（冷启动、外部打开回片库）保持 false。
     */
    private var libraryFromPlayer = false

    /**
     * 2.5.1-alpha9：长按 = 回到进入点。
     *
     * 用户的原话是「『回到播放』本质上也是返回操作，所以长按的语义应该是返回——
     * 从哪里进入的，长按就返回到哪里，只是到了退出时要二次确认」。
     * 所以这里不新增目的地，只是把 [back] 的次序反过来问一句：**这一页是从哪来的**。
     *
     * - 瞳距 / 姿态卡 / 浮层 / 柜子 / 某一叠 / 播放页：上一处就是被它们盖住的那一层，
     *   直接交给 [back]（它已经按这个次序逐层收，并且带甩头防护）；
     * - 片库且从播放退回来：上一处是那一部，走 [resumePlayback]；
     * - 片库且没有可回的上一层：也交给 [back]，由它做「1.5 秒内按两次」的退出确认 ——
     *   长按在这里绝不一次退出去。
     */
    fun backToOrigin() {
        val now = SystemClock.elapsedRealtime()
        // 甩头防护与 back() 同源：纸盒里摇头会蹭出触发，长按同样要挡。
        if (now - lastHeadTurnAt < HEAD_TURN_GRACE_MS) {
            RunLog.append("ui", "长按返回被忽略 · ${now - lastHeadTurnAt}ms 前在快速转头")
            return
        }
        val state = uiState
        val layered = state.ipdTuning || state.postureCandidate != null ||
            state.overlay != VrOverlay.NONE || state.cabinetsOpen ||
            state.activeStack != null || state.screen == VrScreen.PLAYER
        if (layered) {
            RunLog.append("ui", "长按 → 收掉上一层（${state.screen}）")
            back()
            return
        }
        if (libraryFromPlayer && state.currentItem() != null) {
            RunLog.append("ui", "长按 → 回到播放（片库的进入点）")
            resumePlayback()
            return
        }
        // 片库首页 = 没有上一层；back() 会先上膛再等第二次，退出仍是两段式。
        RunLog.append("ui", "长按 → 没有上一层，转退出确认")
        back()
    }

    /** alpha10：最近一次「快速转头」的时刻；[back] 在它之后 400ms 内一律不响应。 */
    private var lastHeadTurnAt = 0L

    /**
     * alpha10：由 `VrActivity` 每帧喂进来——只有真的在快速甩头时才更新。
     *
     * 为什么要在状态机这一层拦，而不是只靠输入过滤：纸盒里「返回」有两条来源，
     * 一条是屏幕触摸（App 收得到，能在 `onTouchEvent` 拦），另一条是系统手势导航的
     * 边缘返回（**事件根本不到 App**，`onTouchEvent` 完全看不到）。两条都会落到
     * `onBackPressed` → 这里。所以真正的闸门必须放在这一层。
     */
    fun noteHeadTurn(now: Long) {
        lastHeadTurnAt = now
    }

    private fun back() {
        val now = SystemClock.elapsedRealtime()
        // alpha10：正在快速转头时的返回一律忽略。
        //
        // 用户反馈「左右摇头就看片会触发返回」：回头看画面两侧时甩头速度常在
        // 200–400°/s，而纸盒里屏幕被脸压着，摇头本身就会蹭出触摸与边缘手势。
        // 判据取「400ms 内有过甩头」而不是「恰好这一帧在甩」，因为返回事件的
        // 到达总比脸离开屏幕晚一点。
        if (now - lastHeadTurnAt < HEAD_TURN_GRACE_MS) {
            RunLog.append("ui", "返回被忽略 · ${now - lastHeadTurnAt}ms 前在快速转头")
            return
        }
        // V2.46 / P0：播放错误卡是模态层（会清空下层凝视目标）。用户点
        // 「回片库」时必须把错误一起撤掉，否则片库页也被这张卡锁住，
        // 只能在「重试 / 回片库」之间打转，连「退出」都点不到。
        if (uiState.message != null && uiState.messageUntilMs == 0L) {
            uiState = uiState.copy(message = null, messageUntilMs = 0L)
        }
        // 19:2x：拒绝卡同样是最上层，返回时一起撤，别让它跟着到片库去。
        if (uiState.refusal != null) uiState = uiState.copy(refusal = null)
        val state = uiState
        when {
            // V2.33 / B13：瞳距「边看边调」是最上层的一层，长按先退它，
            // 否则用户只想结束调瞳距，结果直接退出了正在看的片子。
            state.ipdTuning -> stopIpdTuning()
            // V2.19：姿态确认浮层在最上层，返回键先撤它。
            state.postureCandidate != null -> dismissPosture()
            state.overlay != VrOverlay.NONE -> uiState = state.copy(overlay = VrOverlay.NONE)
            state.screen == VrScreen.PLAYER -> {
                // alpha9：记下「片库是从播放退回来的」，长按才知道该回哪去。
                libraryFromPlayer = true
                player.saveProgress()
                player.pause()
                // V2.8：回到正在看的这一部所在的页，而不是第 1 页。
                // 「播放中按片库」十有八九是接着翻同一批，弹回第一页等于让人重新翻一遍。
                // V2.16：页码要按「当前这一屏」算——进了某叠，那一部在叠里的位置才是对的。
                val visible = state.visibleItems
                val index = visible.indexOfFirst { it.id == state.currentMediaId }
                val global = state.items.indexOfFirst { it.id == state.currentMediaId }
                uiState = state.copy(
                    screen = VrScreen.LIBRARY,
                    playing = false,
                    wantPlay = false,
                    consoleVisible = true,
                    selectedIndex = if (global >= 0) global else state.selectedIndex,
                    page = if (index >= 0) index / uiState.perPage else state.page
                )
            }
            // V2.18：柜子层按返回，退回片库，不要直接说「已在首页」。
            state.cabinetsOpen -> uiState = state.copy(cabinetsOpen = false)
            // V2.16：在某一叠里按返回，先退回「全部叠」，而不是直接说「已在首页」。
            state.activeStack != null -> closeStack()
            else -> {
                // V2.46 / P0：片库首页再按返回 = 退出 VR。
                // 原来这里只 showMessage("凝视「退出」可返回配置")，可播放页的「退出」
                // 会随 8 秒控制台淡出消失，而这条提示本身在播放页根本不显示——
                // 用户连按返回键永远出不去，只能把手机从纸盒里取出来。
                //
                // alpha10：改成「1.5 秒内按两次」。
                //
                // 纸盒里返回键/边缘手势会被脸和手误触（一次摇头就可能攒出一次返回），
                // 而原来这里是**直接退出 VR**——误触一次就整段进 VR 的代价全部白费，
                // 还得重新戴、重新找片。现在第一下只上膛并给一条提示，第二下才退。
                if (now < exitArmedUntilMs) {
                    player.saveProgress()
                    RunLog.append("ui", "片库首页再按返回 · 退出 VR")
                    onExit()
                } else {
                    exitArmedUntilMs = now + EXIT_CONFIRM_MS
                    showMessage("再按一次返回键退出 VR · 或凝视右上「退出」")
                    RunLog.append("ui", "片库首页返回 · 已上膛退出（${EXIT_CONFIRM_MS}ms 内再按一次）")
                }
            }
        }
    }

    /**
     * 2.5.0-alpha2：音量落**绝对档位**的唯一出口。
     *
     * ± 按钮走 [adjust]「+1 / −1」，条上凝视走 [setAdjustGaze]，两条路最后都到这里。
     * 拆出来是因为用户在真机上要的是「凝视条直接改」——如果两套各写一遍，
     * 一边写系统音量、一边只写本地设置，就又会变成双真相。
     */
    private fun setVolumeLevel(level: Int) {
        val steps = VrSettings.VOLUME_STEPS
        val lv = level.coerceIn(0, steps.lastIndex)
        systemVolume.setPercent(steps[lv])
        pushSliderState(settings.update { it.copy(volume = steps[lv]) }, "volume")
    }

    /**
     * 亮度同理：只写本 App 窗口亮度，不碰系统亮度。
     *
     * 2.9.11：改的是 **VR 自己那一档** `vrBrightness`，与手机页的「跟随系统 / App 亮度」无关。
     * 盒子里环境光被挡、系统自动亮度会把屏幕压暗，VR 期间必须由 App 钉住一个够亮的档；
     * 用户动这根条就是「我要这个亮度」，直接落窗口，屏幕上真会变。退出 VR 交还系统。
     */
    private fun setBrightnessLevel(level: Int) {
        val steps = VrSettings.BRIGHTNESS_STEPS
        val lv = level.coerceIn(0, steps.lastIndex)
        pushSliderState(settings.update { it.copy(vrBrightness = steps[lv]) }, "brightness")
        applyWindowBrightness?.invoke(steps[lv])
    }

    /**
     * 2.5.3-alpha2：把「侧键浮条驻留」按住一段时间（debug 转储通道用，见 VrActivity 的 `hold:`）。
     *
     * 只写 state，不改值 —— 它模拟的是「侧键刚按过、浮条还在」的那一帧，
     * 值必须由真实的侧键或凝视落档写入，否则这条通道就成了自己造数。
     */
    fun debugHoldPeek(key: String, ms: Long) {
        val now = SystemClock.elapsedRealtime()
        uiState = uiState.copy(peekHoldKey = key, peekHoldUntilMs = now + ms)
    }

    /** 侧键连按时，把已经按开的浮条再续这么久（不算短到会闪，不算长到挡视线）。 */
    private val ADJUST_HOLD_MS = 1_400L

    /**
     * 2.5.3-alpha2：音量 / 亮度改值之后，**只剩一条浮条**。
     *
     * 原来这条路调 `showAdjust()` → `AdjustFeedback` → 顶部那条横条，而凝视路径显示的是
     * 底部浮条 —— 同一个音量在同一屏上有两套画法，两套各有自己的淡入淡出与计时，
     * 于是「调一下闪一下」「条子忽隐忽现」。用户要的是「所有滑块一个逻辑」，
     * 所以这里不再造第二套界面：只更新值，然后把**底部那条浮条**按开一段时间
     * （`VrUiState.peekHoldKey`，绘制侧与悬停浮条共用同一段代码）。
     *
     * 顺带把所有 key 的 `AdjustFeedback` 收掉：音量/亮度已经没有需要横条的理由，
     * 留着只会在浮条淡出时突然冒出一条横条。
     */
    private fun pushSliderState(next: VrSettings, key: String) {
        val now = SystemClock.elapsedRealtime()
        // 2.5.5-alpha3：**只在浮条画得出来的界面驻留**。
        //
        // 浮条的锚点是播放页控制条上沿（`PEEK_TOP`），片库/设置页那条位置是面板正文；
        // 在那里画一条 280×56 的胶囊只会盖住格子。原来不管在哪一屏都无条件写
        // `peekHoldKey`，于是片库里按侧键 → 状态说「浮条开着」、屏幕上一片空白、
        // 日志每秒刷一行 a=0.0。现在驻留的准入与绘制条件写成同一个判据。
        val onPlayer = uiState.screen == VrScreen.PLAYER
        uiState = uiState.copy(
            settings = next,
            feedback = uiState.feedback?.takeIf { it.key != key },
            peekHoldKey = if (onPlayer) key else null,
            peekHoldUntilMs = if (onPlayer) now + ADJUST_HOLD_MS else 0L
        )
        RunLog.append(
            "ui",
            if (onPlayer) "浮条驻留 ← $key ${ADJUST_HOLD_MS}ms" else "浮条不驻留 ← $key（不在播放页）"
        )
    }

    /**
     * 2.5.0-alpha2：条上凝视落档（绝对值）。
     *
     * `fraction` 是本帧准星在轨道上的位置，实现在渲染侧按同一条映射画填充，
     * 所以「看到填充到哪」和「落到哪一档」永远是同一个数。百分比 → 最近档：
     * 音量按 0/11/22…/100 吸档，亮度按 10…100 吸档。
     */
    /**
     * 2026-12-10：稿 1288 —— 条上凝视**原地停 1.2s 才落值**。
     *
     * 原来这条链路是「确认即落档」（`SetAdjust` 直接写设置），用户看到的是
     * 「准星刚压上去值就变了」，而且读数没有预览阶段。现在确认只送 [previewAdjust]
     * 的预览位置：浮条开着、滑块吸附、读数跟着准星走，停满本常量才写设置。
     */
    private val ADJUST_COMMIT_MS = 1_200L

    /** 进度条同一位置的落值最短间隔：窄于这个窗口的「原地复确认」直接丢掉。 */
    private val SEEK_STICKY_MS = 5_000L

    private fun setAdjustGaze(key: String, fraction: Float) {
        if (key.isEmpty()) return
        val f = fraction.coerceIn(0f, 1f)
        // 2026-12-12：一行「落档回执」。滑块统一成轨道式之后，唯一能证明
        // 「看到的位置 = 落到的位置」的就是这三个数（key / 准星比例 / 结果值）。
        RunLog.append("ui", "轨道落档 ← $key f=${"%.3f".format(f)}")
        // 2.5.1-alpha8：档位型项（银幕宽度 / 画面缩放 / 鱼眼 / 界面大小 / 步长）
        // 按**序号**落档。它们的档位不均匀（80,85,…,110,125,…,250），按数值比例
        // 换算会让「凝视条中段」落到 160% 这种不是用户指的地方。
        VrSettings.indexedSteps(key)?.let { steps ->
            commitIndexed(key, steps[VrSettings.indexAt(steps, f)])
            refreshAdjustIfOpen(key)
            keepConsoleAlive()
            return
        }
        when (key) {
            "volume" -> setVolumeLevel(VrSettings.stepOf(VrSettings.VOLUME_STEPS, Math.round(f * 100f)))
            "brightness" -> setBrightnessLevel(VrSettings.stepOf(VrSettings.BRIGHTNESS_STEPS, Math.round(f * 100f)))
            // 2.5.2-alpha33：剩下这三项原来是「按一下 +1 档」的循环键，轨道只能看。
            // 档位表本来就有（3 档凝视 / 5 档倍速 / 3 档倒计时），按序号吸附即可，
            // 不必为它们各写一套手势。
            "gaze" -> {
                val levels = longArrayOf(600L, 900L, 1_200L)
                val i = Math.round(f * (levels.size - 1)).coerceIn(0, levels.lastIndex)
                uiState = uiState.copy(settings = settings.update { it.copy(gazeDurationMs = levels[i]) })
                RunLog.append("ui", "凝视时长 → ${levels[i]} ms（轨道落档）")
            }
            "speed" -> {
                val n = VrSettings.SPEED_STEPS.size
                val i = Math.round(f * (n - 1)).coerceIn(0, n - 1)
                uiState = uiState.copy(settings = settings.update { it.copy(speedIndex = i) })
                player.setSpeed(VrSettings.speedOf(i))
                RunLog.append("play", "倍速 → ${VrSettings.speedLabel(i)}（轨道落档）")
            }
            "alignCount" -> {
                val n = VrSettings.ALIGN_STEPS_MS.size
                val i = Math.round(f * (n - 1)).coerceIn(0, n - 1)
                uiState = uiState.copy(
                    settings = settings.update { it.copy(alignCountdownMs = VrSettings.ALIGN_STEPS_MS[i]) }
                )
                RunLog.append("pose", "重定倒计时 → ${VrSettings.alignSeconds(VrSettings.ALIGN_STEPS_MS[i])} 秒")
            }
            // 瞳距是连续量（没有档位表），但和上面一样按轨道比例落值；
            // 粗/微调只决定读数的吸附粒度，不再是「必须按音量键才能改」。
            "ipd" -> {
                val coarse = uiState.feedback?.takeIf { it.key == "ipd" }?.coarse ?: true
                val minH = VrSettings.IPD_MIN_HALF
                val maxH = VrSettings.IPD_MAX_HALF
                val raw = minH + f * (maxH - minH)
                val step = if (coarse) VrSettings.IPD_COARSE_HALF else VrSettings.IPD_FINE_HALF
                val snapped = (Math.round(raw / step) * step).coerceIn(minH, maxH)
                val next = settings.update { it.copy(ipdHalfMm = snapped) }
                val tuning = uiState.ipdTuning
                showAdjust(
                    next = next,
                    key = "ipd",
                    label = if (tuning) "瞳距 · 边看边调" else "瞳距",
                    detail = VrSettings.ipdLabel(next.ipdHalfMm) +
                        " · 每眼 ${"%.1f".format(Optics.lensShiftDeg(next.ipdMm))}°",
                    steps = 0,
                    fraction = ipdFraction(next.ipdHalfMm),
                    hint = if (tuning) ipdHint(coarse) else "凝视线上一档 · 音量键 ± 也行",
                    coarse = coarse
                )
                RunLog.append("ui", "瞳距 → ${VrSettings.ipdLabel(next.ipdHalfMm)}（轨道落档）")
            }
            else -> return
        }
        refreshAdjustIfOpen(key)
        keepConsoleAlive()
    }

    /**
     * 2.5.2-alpha33：轨道落档后**只在浮条本来开着时**刷新它。
     *
     * 设置页的行轨道现在是就地控件（`setSlider` 自己注册 `TrackAt`）。原来每次
     * 落档都无条件 `openAdjustTrack`，于是「拖一行设置」会顺带弹出一条盖住板底的
     * 浮条 —— 用户要的是「拖到哪就是哪」，不是「每拖一次弹一个窗」。
     */
    private fun refreshAdjustIfOpen(key: String) {
        val open = uiState.feedback?.key == key
        if (!open) return
        // 只管档位型设置项：它们的读数是 `openAdjustTrack` 从当前值重算的，安全。
        // 音量和亮度**不能走这里** —— `openAdjustTrack` 对它们调 `adjust(key, 0)`，
        // 而 `adjust` 是「以系统实时值为基准 ±1 档」的相对路径：0 就是
        // 「把当前系统值再写一遍」。一旦轨道落档把系统值写满，下一次落档读到的
        // 就是 100，于是自锁在 100（实测 2026-12-12：x=0.87 落 89，下一帧被这条
        // 重写成 100）。它们的浮条本来就由 `setVolumeLevel` / `setBrightnessLevel`
        // 里的 `showAdjust` 刷新，不需要二次调用。
        if (VrSettings.indexedSteps(key) != null) openAdjustTrack(key)
    }

    /**
     * 稿 1288 的第一段：**读数即预览**。
     *
     * 条上确认只到这里：浮条画成「预览」读数、滑块吸附到准星位置、值一个都不写。
     * 同一档内（fraction 变化 < 4%）继续计时，换点则重新计时 —— 稿的原话是
     * 「凝视一开始滑块立刻吸附到目标档，再在原地充能」「换点重新计时」。
     * 真正的落值在 [tick] 里按 [ADJUST_COMMIT_MS] 判定。
     */
    private fun previewAdjust(key: String, fraction: Float) {
        val f = fraction.coerceIn(0f, 1f)
        val now = SystemClock.elapsedRealtime()
        val prev = pendingAdjust
        if (prev != null && prev.first == key && Math.abs(prev.second - f) < 0.04f) return
        pendingAdjust = Triple(key, f, now)
        val percent = Math.round(f * 100f)
        val detail = when (key) {
            "volume" -> if (percent == 0) "静音"
            else VrSettings.levelLabel(VrSettings.stepOf(VrSettings.VOLUME_STEPS, percent))
            else -> VrSettings.brightnessLabel(VrSettings.brightnessStep(percent))
        }
        uiState = uiState.copy(
            feedback = AdjustFeedback(
                key = key,
                label = if (key == "volume") "音量" else "亮度",
                detail = "$detail · 预览",
                steps = 10,
                fraction = f,
                untilMs = now + ADJUST_ACTIVE_MS,
                hint = "停 1.2 秒落值 · 换点重新计时"
            )
        )
        RunLog.append("ui", "浮条预览 ← $key ${"%.2f".format(f)}")
    }

    /** 正在预览、还没落值的那一格；null = 没有待落值的预览。 */
    private var pendingAdjust: Triple<String, Float, Long>? = null

    /** 上一次真的落过的进度条位置与时刻，用来掐掉「原地复确认」的连环跳。 */
    private var lastSeekFraction = -1f
    private var lastSeekAt = 0L

    /**
     * 2.5.1-alpha8：打开一个档位项的调节轨道。
     *
     * 与音量 / 亮度**同一块 HUD、同一套落档机制**（`showAdjust` + `SetAdjust`），
     * 不另造一套手势：用户已经会「凝视条直接改」，这里只是把档位表换成 14 档。
     * 这是对「银幕宽度只能一级一级点」的回答——从 100% 到 250% 原来要 6 次凝视点击，
     * 现在一次凝视落位。
     */
    private fun openAdjustTrack(key: String) {
        // 2026-12-09（浮条按稿重做取证）：音量 / 亮度这两条没有「档位表」，
        // 它们的值是系统刻度（`VOLUME_STEPS` / `BRIGHTNESS_STEPS`），走的是 adjust()。
        // 早先 `adjust:volume` 只被当成「键名打错」拒绝 —— 于是没有实体侧键的环境
        // （模拟器 / 无按键设备）根本截不到这两张浮条。给调试通道补上这条直路。
        if (key == "volume" || key == "brightness") {
            adjust(key, 0)
            RunLog.append("debug", "浮层直达 adjust:$key（系统刻度浮条）")
            return
        }
        // 2026-12-09（全功能巡检）：`adjust:<key>` 打错一个字母，这里原来直接 return，
        // 日志里只剩「浮层直达 adjust:ipd」一句，之后什么都没有 —— 看起来像「点了没反应」。
        // 补一行明确拒绝，把「键名不对」和「真没生效」区分开。
        val steps = VrSettings.indexedSteps(key) ?: run {
            RunLog.append("debug", "adjust:$key 无此档位 —— 只认 volume/brightness/screenSpan/contentZoom/fisheyeFov/fisheyeCircle/uiScale/seekStep")
            return
        }
        val value = indexedValueOf(key, settings.current) ?: run {
            RunLog.append("debug", "adjust:$key 有档位表但没有当前值")
            return
        }
        showAdjust(
            next = settings.current,
            key = key,
            label = indexedLabel(key),
            detail = VrSettings.indexedValueLabel(key, value),
            steps = steps.size,
            fraction = VrSettings.indexFraction(steps, value),
            hint = indexedHint(key)
        )
    }

    private fun indexedValueOf(key: String, s: VrSettings): Int? = when (key) {
        "screenSpan" -> s.screenSpanDeg
        "contentZoom" -> s.contentScalePercent
        // 28:2x：按片覆盖优先 —— 轨道位置要停在这部片子实际生效的那一档。
        "fisheyeFov" -> uiState.format.fisheyeFovDeg ?: s.fisheyeFovDeg
        "fisheyeCircle" -> uiState.format.fisheyeCirclePercent ?: s.fisheyeCirclePercent
        "uiScale" -> s.uiScalePercent
        // 2.9.6：字阶与界面透明度也是「有档位的量」，走同一条分档轨通道。
        "uiFont" -> s.uiFontPercent
        "uiOpacity" -> s.uiOpacityPercent
        "seekStep" -> s.seekStepSeconds
        else -> null
    }

    private fun indexedLabel(key: String): String = when (key) {
        "screenSpan" -> "银幕张角"
        "contentZoom" -> "画面缩放"
        "fisheyeFov" -> "鱼眼张角"
        "fisheyeCircle" -> "鱼眼画面圆"
        "uiScale" -> "界面大小"
        "uiFont" -> "字号"
        "uiOpacity" -> "界面透明度"
        "seekStep" -> "快退/快进步长"
        else -> key
    }

    /**
     * 提示语必须说清「改了会不会有画面变化」。
     *
     * 这三族参数各自只进一条渲染分支：银幕宽度只进 PLANE_2D，画面缩放只进球面，
     * 鱼眼两项只进鱼眼。在别的片型底下拖这条，画面一个像素都不动——
     * 与其让人反复拖、最后归因成「坏了」，不如在条下面直接写明白。
     */
    private fun indexedHint(key: String): String {
        val projection = uiState.format.projection
        return when (key) {
            "screenSpan", "contentZoom" -> {
                val applies = if (key == "screenSpan") projection == Projection.PLANE_2D
                else projection != Projection.PLANE_2D
                when {
                    applies -> "凝视轨道直接落档 · 松眼即生效"
                    key == "screenSpan" -> "凝视轨道直接落档 · 当前不是 2D 片，改了只对 2D 片生效"
                    else -> "凝视轨道直接落档 · 当前是 2D 片，这几项不影响它"
                }
            }
            "fisheyeFov", "fisheyeCircle" ->
                if (projection == Projection.FISHEYE) "凝视轨道直接落档 · 松眼即生效"
                else "凝视轨道直接落档 · 当前不是鱼眼片，改了不生效"
            // 2.9.6：这两档的边界要写清楚，否则「调了片库没变」会被当成坏了。
            "uiFont" -> "凝视轨道直接落档 · 松眼即生效 · 片库卡片与海报的字不跟这档"
            "uiOpacity" -> "凝视轨道直接落档 · 松眼即生效 · 只透面板与卡片底，文字不透"
            else -> "凝视轨道直接落档 · 松眼即生效"
        }
    }

    /** 把一个档位值写进设置（含各 key 自己的附带语义），不动浮层计时。 */
    private fun commitIndexed(key: String, value: Int) {
        val cur = settings.current
        val wasFull = cur.fisheyeFullFrame
        // 28:2x：鱼眼两项**按片记忆** —— 写进 format 覆盖并落 format_override 表，
        // 不动全局默认（手机端设置页仍以全局那组值为准）。见 VrFormat 的字段注释。
        if (key == "fisheyeFov" || key == "fisheyeCircle") {
            val next = if (key == "fisheyeFov") {
                uiState.format.copy(fisheyeFovDeg = value)
            } else {
                // 19:2x：全画幅下画面圆不参与几何。来拨它 = 「我要圆那种形态」。
                uiState.format.copy(fisheyeCirclePercent = value, fisheyeFullFrame = false)
            }
            uiState = uiState.copy(format = next)
            rememberFormat(next)
            RunLog.append(
                "ui",
                "${indexedLabel(key)} → ${VrSettings.indexedValueLabel(key, value)}（按片记忆）" +
                    if (key == "fisheyeCircle" && wasFull) " · 已退出全画幅" else ""
            )
            return
        }
        val next = when (key) {
            "screenSpan" -> cur.copy(screenSpanDeg = value)
            "contentZoom" -> cur.copy(contentScalePercent = value)
            "uiScale" -> cur.copy(uiScalePercent = value)
            "uiFont" -> cur.copy(uiFontPercent = value)
            "uiOpacity" -> cur.copy(uiOpacityPercent = value)
            "seekStep" -> cur.copy(seekStepSeconds = value)
            else -> return
        }
        uiState = uiState.copy(settings = settings.update { next })
        RunLog.append(
            "ui",
            "${indexedLabel(key)} → ${VrSettings.indexedValueLabel(key, value)}"
        )
    }

    /** ± 一格：档位型项循环换档（到头绕回），并刷新轨道位置与读数。 */
    private fun cycleIndexed(key: String, delta: Int) {
        val steps = VrSettings.indexedSteps(key) ?: return
        val cur = settings.current
        val idx = VrSettings.stepOf(steps, indexedValueOf(key, cur) ?: return)
        commitIndexed(key, steps[(idx + delta + steps.size) % steps.size])
        openAdjustTrack(key)
    }

    /**
     * V2.11 建立、V2.33 / B14 重做：档位制调节 + **可操作的、交互感知的**调节条。
     *
     * 真机两条反馈都在这一层被推翻：
     * 1. 「音量和亮度条激活之后，用户来不及操作就消失了」——原来 2.6 秒是从激活
     *    那一刻起算的固定倒计时，而且那张卡一个凝视目标都没注册，等于不可操作。
     *    现在照 AOSP `VolumeDialogImpl.rescheduleTimeoutH()`：每次调节重排为
     *    [ADJUST_ACTIVE_MS]，准星停在条上时按 [ADJUST_HOVER_MS] 长保持，
     *    离开才回落到 [FEEDBACK_MS]。
     * 2. 「音量为 0 的时候也会显示一格」——原来把 1 基档号 `level + 1` 直接当成
     *    「点亮段数」，第 0 档（静音）也亮一段。现在**不再画段条**：一条轨道只按
     *    `fraction`（真实值 / 100）填充，静音 = 0 宽度，档位只由刻度线表达。
     */
    /**
     * 片库头行菜单的**唯一下闸口**。
     *
     * 2.5.5-alpha1 只把「收起」放在 `handle()` 的入口，实机一试就露馅：侧键音量/亮度
     * 走的是 `adjust()`，根本不经过 `handle()` —— 键按下去了、浮条跳出来了，菜单还挂着。
     * 用户说的「都操作其它按钮了，列表还不会自动隐藏」，指的就是这类「不算按钮的输入」。
     *
     * 所以判断标准不是「枚举哪些动作要关」，而是**除 ToggleLibMenu 之外的任何输入都关**：
     * 每个能改状态的外部入口（handle / adjust / 其它键路径）第一行都调这里。
     * 新加入口时忘了调，`tools/check_format_and_view.py` 里那条判据会红。
     */
    private fun closeLibMenu(why: String) {
        if (uiState.libMenu.isEmpty()) return
        val open = uiState.libMenu
        uiState = uiState.copy(libMenu = "")
        RunLog.append("ui", "片库头行菜单自动收起（$open）← $why")
    }

    /**
     * 音量/亮度/瞳距的侧键入口。
     *
     * 这是「非按钮输入」，但它一样是用户在操作界面 —— 菜单必须让位。
     */
    private fun adjust(key: String, delta: Int, coarseOverride: Boolean? = null) {
        closeLibMenu("侧键 $key")
        // 音量键走的是 InputChannel.SYSTEM，不经过 TriggerDispatcher，
        // 这里要自己把淡出计时推后，否则连按音量时控制台会中途消失。
        // 注意用 keepConsoleAlive 而不是 touch：按音量键不该把控制台叫出来。
        keepConsoleAlive()
        // 2026-12-09：加一行入口日志。音量/亮度浮条是唯一「没有可点入口」的界面，
        // 模拟器里只能靠实体侧键触发 —— 没有这行就分不清「浮条没画对」和
        // 「键根本没进应用」。
        RunLog.append("ui", "调节浮条 ← $key ${if (delta > 0) "+1" else if (delta < 0) "-1" else "0"}")
        when (key) {
            "volume" -> {
                val steps = VrSettings.VOLUME_STEPS
                // 2.5.0-alpha2：**绝对同步**。档位就是系统刻度，不是「相对当前值 ±1」：
                // 每次都以系统实时值为基准换档，所以戴镜前用侧键调过、或别的 App 改过，
                // 都不会出现「显示 4/5、系统其实是 33%」的双真相。
                val live = systemVolume.percent().takeIf { it >= 0 } ?: settings.current.volume
                setVolumeLevel(VrSettings.stepOf(steps, live) + delta)
            }
            "brightness" -> {
                setBrightnessLevel(VrSettings.brightnessStep(settings.current.vrBrightness) + delta)
            }
            "ipd" -> {
                val coarse = coarseOverride
                    ?: uiState.feedback?.takeIf { it.key == "ipd" }?.coarse ?: true
                val step = if (coarse) VrSettings.IPD_COARSE_HALF else VrSettings.IPD_FINE_HALF
                val next = settings.update {
                    it.copy(
                        ipdHalfMm = (it.ipdHalfMm + delta * step)
                            .coerceIn(VrSettings.IPD_MIN_HALF, VrSettings.IPD_MAX_HALF)
                    )
                }
                val tuning = uiState.ipdTuning
                showAdjust(
                    next = next,
                    key = "ipd",
                    label = if (tuning) "瞳距 · 边看边调" else "瞳距",
                    detail = VrSettings.ipdLabel(next.ipdHalfMm) +
                        " · 每眼 ${"%.1f".format(Optics.lensShiftDeg(next.ipdMm))}°",
                    steps = 0,
                    fraction = ipdFraction(next.ipdHalfMm),
                    // 设置浮层里不是「边看边调」态：音量键仍归音量、单击仍是切粗微之外的语义。
                    // 提示必须和这一刻真正能用的输入一致，否则又是一句假话。
                    hint = if (tuning) ipdHint(coarse)
                    else "一次 2.0mm · 想边看边调请点下方「瞳距 · 边看边调」",
                    coarse = coarse
                )
                // V2.39：日志里带上「每眼光轴位移几度」。瞳距是唯一一个
                // 看不到数字就看不出变化的参数——没有这一句，下次还是只能靠猜。
                RunLog.append(
                    "ui",
                    "瞳距 → ${VrSettings.ipdLabel(next.ipdHalfMm)}（${if (coarse) "粗调" else "微调"}）" +
                        " · 每眼光轴位移 ${"%.1f".format(Optics.lensShiftDeg(next.ipdMm))}°"
                )
            }
            "gaze" -> {
                // 2026-12-09：稿 `data-lv="600 ms;900 ms;1200 ms"` —— 就这三档，
                // 一键一格。原来是 600–2400 每 200 一档、共十档，用户点名过
                // 「VR 内大量档位」这件事；档位多了就是在让人一格一格试。
                val levels = longArrayOf(600L, 900L, 1_200L)
                val curIdx = levels.indices.minByOrNull {
                    Math.abs(levels[it] - settings.current.gazeDurationMs)
                } ?: 1
                val nextIdx = (curIdx + delta).coerceIn(0, levels.lastIndex)
                val next = settings.update { it.copy(gazeDurationMs = levels[nextIdx]) }
                uiState = uiState.copy(settings = next)
            }
            // 2.5.0-alpha2：字幕样式四项。按钮传的是「目标档 − 当前档」，
            // 所以要按**目标值**落档而不是 ±1：一眼从「小」跳到「大」也只点一下。
            "subSize", "subColor", "subBg", "subPos" -> {
                val cur = settings.current
                val next = when (key) {
                    "subSize" -> cur.copy(
                        subtitleSizeIndex = (cur.subtitleSizeIndex + delta)
                            .coerceIn(0, VrSettings.SUBTITLE_SIZE_LABELS.lastIndex)
                    )
                    "subColor" -> cur.copy(
                        subtitleColorIndex = (cur.subtitleColorIndex + delta)
                            .coerceIn(0, VrSettings.SUBTITLE_COLOR_LABELS.lastIndex)
                    )
                    "subBg" -> cur.copy(
                        subtitleBgIndex = (cur.subtitleBgIndex + delta)
                            .coerceIn(0, VrSettings.SUBTITLE_BG_LABELS.lastIndex)
                    )
                    else -> cur.copy(
                        subtitlePosIndex = (cur.subtitlePosIndex + delta)
                            .coerceIn(0, VrSettings.SUBTITLE_POS_LABELS.lastIndex)
                    )
                }
                uiState = uiState.copy(settings = settings.update { next })
            }
            // 2.5.1-alpha8：这四个档位项改走 cycleIndexed —— 循环换档，并且**刷新那块轨道**。
            // 旧注释写「不弹 showAdjust 浮层，浮层会盖住列表」；现在浮层就是从这一格
            // 打开的（OpenAdjust），用户点哪儿就浮在哪儿，不遮挡别的东西。
            "screenWidth", "contentZoom", "fisheyeFov", "fisheyeCircle" -> cycleIndexed(key, delta)
            // V2.5：这三项原来只有手机端能改。既然两端写同一份存储，
            // 戴镜后也应该能改，否则「改一下步长」得摘头回手机。
            // alpha8：界面大小与步长也是档位项，同为一次凝视落档。
            "uiScale", "seekStep" -> cycleIndexed(key, delta)
            "alignCount" -> {
                // 稿 `data-lv="3 秒;5 秒;8 秒"`：三档循环，不再 3→20 秒逐秒加 17 次。
                val cur = VrSettings.alignStepOf(uiState.settings.alignCountdownMs)
                val next = settings.update {
                    it.copy(
                        alignCountdownMs = VrSettings.ALIGN_STEPS_MS[
                            (cur + delta).coerceIn(0, VrSettings.ALIGN_STEPS_MS.lastIndex)
                        ]
                    )
                }
                uiState = uiState.copy(settings = next)
                RunLog.append("pose", "重定倒计时 → ${VrSettings.alignSeconds(next.alignCountdownMs)} 秒")
            }
        }
    }

    private fun ipdFraction(half: Int): Float =
        (half - VrSettings.IPD_MIN_HALF).toFloat() /
            (VrSettings.IPD_MAX_HALF - VrSettings.IPD_MIN_HALF).toFloat()

    private fun ipdHint(coarse: Boolean): String =
        (if (coarse) "粗调 2.0mm" else "微调 0.5mm") +
            " · 音量键 ± · 单击切粗微 · 长按完成"

    /** 一次真实调节 = AOSP 的一次 `rescheduleTimeoutH()`：取消旧计时、重排。 */
    private fun showAdjust(
        next: VrSettings,
        key: String,
        label: String,
        detail: String,
        steps: Int,
        fraction: Float,
        hint: String,
        coarse: Boolean = true
    ) {
        val tuning = uiState.ipdTuning
        adjustHovered = false
        uiState = uiState.copy(
            settings = next,
            feedback = AdjustFeedback(
                key = key,
                label = label,
                detail = detail,
                steps = steps,
                fraction = fraction.coerceIn(0f, 1f),
                // 调瞳距期间常驻：用户要反复抬头看画面能不能合上，条不能中途消失。
                untilMs = if (tuning) Long.MAX_VALUE
                else SystemClock.elapsedRealtime() + ADJUST_ACTIVE_MS,
                hint = hint,
                coarse = coarse
            )
        )
    }

    /**
     * V2.33 / B13：从设置浮层进入「边看边调」。
     *
     * 三条硬约束都由这里保证：**视频不暂停、不重开、不铺压暗层**。
     * 设置浮层用 0xEE 面板铺满 1024×512，一进去画面就被盖住，而瞳距必须
     * 看着左右两眼能不能合上才调得准——所以进态时直接把浮层关掉、把控制台收起，
     * 只留上方一条细调节条（视频正中仍然空着）。
     */
    private fun startIpdTuning() {
        if (uiState.screen != VrScreen.PLAYER) {
            showMessage("先播放一部片子 · 瞳距要看着画面才调得准")
            return
        }
        val s = settings.current
        adjustHovered = false
        uiState = uiState.copy(
            overlay = VrOverlay.NONE,
            ipdTuning = true,
            consoleVisible = false,
            lastActivityMs = SystemClock.elapsedRealtime(),
            message = null,
            messageUntilMs = 0L,
            feedback = AdjustFeedback(
                key = "ipd",
                label = "瞳距 · 边看边调",
                detail = VrSettings.ipdLabel(s.ipdHalfMm),
                steps = 0,
                fraction = ipdFraction(s.ipdHalfMm),
                untilMs = Long.MAX_VALUE,
                hint = ipdHint(true),
                coarse = true
            )
        )
        RunLog.append("ui", "进入瞳距边看边调 · 起始 ${VrSettings.ipdLabel(s.ipdHalfMm)}")
    }

    /** 退出调瞳距：音量键立刻归还，值已经每帧被渲染层读到、无需二次应用。 */
    private fun stopIpdTuning() {
        if (!uiState.ipdTuning) return
        val label = VrSettings.ipdLabel(settings.current.ipdHalfMm)
        adjustHovered = false
        uiState = uiState.copy(
            ipdTuning = false,
            feedback = null,
            consoleVisible = true,
            lastActivityMs = SystemClock.elapsedRealtime()
        )
        showMessage("瞳距已设为 $label")
        RunLog.append("ui", "退出瞳距边看边调 · $label")
    }

    /** 粗调 / 微调共用同一个 0.5mm 整数值：不是两套值，是两种步长。 */
    private fun toggleIpdMode() {
        if (!uiState.ipdTuning) return
        val fb = uiState.feedback ?: return
        val coarse = !fb.coarse
        uiState = uiState.copy(
            feedback = fb.copy(coarse = coarse, hint = ipdHint(coarse), untilMs = Long.MAX_VALUE)
        )
        RunLog.append("ui", "瞳距切到${if (coarse) "粗调 2.0mm" else "微调 0.5mm"}")
    }

    /**
     * 2026-12-10：「锁定视角」原来直接调 `headset.setViewLocked()` —— 那是**冻结头追输出**。
     * Cardboard 没有手柄，准星、命中、手势全头追驱动，冻结之后整个界面就动不了，
     * 用户的原话是「锁定之后直接没法操作了」。这一项现在只做它说得通的那一半：
     *
     * **锁住观看方向，不许 App 自动改。** 头追照常（所以还能操作），
     * 但打开新片时那条自动「把画面中心对齐到当前朝向」的 `recenterYaw()` 不再执行
     * （见 `startPlayback`），正前方也不会被姿态流程挪走。
     */
    private fun toggleViewLock() {
        val next = settings.update { it.copy(lockView = !it.lockView) }
        uiState = uiState.copy(
            settings = next,
            message = if (next.lockView) "视角已锁定 · 自动重定已停用（头追照常）" else "视角已解锁 · 换片会重新对齐"
        )
    }

    /**
     * 2.5.2-alpha14：**背景直选**（设置「画面」页那一行五格）。
     *
     * 走的是和循环卡完全相同的 `settings.update` 路径，只是从「+1」换成「落到第 i 项」。
     * 日志写清楚「落到哪一档、哪张图」—— 巡检时一行就能核出点中的是哪格，
     * 不用再从截图里数格子。
     */
    private fun pickBackdrop(index: Int) {
        val item = com.gazereel.vr.render.PanoSky.backdrops().getOrNull(index) ?: run {
            RunLog.append("debug", "背景直选下标越界：$index")
            return
        }
        val next = settings.update { cur ->
            cur.copy(
                environment = item.second.ordinal,
                panoIndex = if (item.third >= 0) item.third else cur.panoIndex
            )
        }
        uiState = uiState.copy(settings = next, libMenu = "")
        RunLog.append(
            "gl",
            "背景 → ${item.first}（直选 ${index + 1}/${com.gazereel.vr.render.PanoSky.backdrops().size} · " +
                "档 ${item.second.label}" + (if (item.third >= 0) " · 图 ${item.third + 1}" else "") + "）"
        )
    }

    /**
     * 2.5.5-alpha10：段选直落两态。只在目标态与当前态不同时才写，复用 [toggleOption]
     * 那条已经分好「lockView 要走 toggleViewLock、screenCurve 是布尔」的路径。
     */
    private fun setOption(key: String, on: Boolean) {
        val cur = when (key) {
            "screenCurve" -> settings.current.screenCurved
            "subtitles" -> settings.current.subtitlesEnabled
            "cursor" -> settings.current.cursorEnabled
            "autoNext" -> settings.current.autoNext
            "autoFade" -> settings.current.autoFade
            "wakeZone" -> settings.current.wakeZoneEnabled
            "shakePage" -> settings.current.shakePage
            "nodPlay" -> settings.current.nodPlay
            "nodConfirmFormat" -> settings.current.nodConfirmFormat
            "lockView" -> settings.current.lockView
            "spatialAudio" -> settings.current.spatialAudio
            "fisheyeFullFrame" -> uiState.format.fisheyeFullFrame ?: settings.current.fisheyeFullFrame
            else -> return
        }
        if (cur != on) toggleOption(key)
    }

    private fun toggleOption(key: String) {
        if (key == "lockView") {
            toggleViewLock()
            return
        }
        // 28:2x：全画幅也按片记忆 —— 写 format 覆盖，不动全局默认。
        if (key == "fisheyeFullFrame") {
            val now = uiState.format.fisheyeFullFrame ?: settings.current.fisheyeFullFrame
            val next = uiState.format.copy(fisheyeFullFrame = !now)
            uiState = uiState.copy(format = next)
            rememberFormat(next)
            RunLog.append("ui", "鱼眼全画幅 → ${if (now) "关" else "开"}（按片记忆）")
            return
        }
        val next = settings.update { current ->
            when (key) {
                "autoNext" -> current.copy(autoNext = !current.autoNext)
                "autoFade" -> current.copy(autoFade = !current.autoFade)
                "subtitles" -> current.copy(subtitlesEnabled = !current.subtitlesEnabled)
                "cursor" -> current.copy(cursorEnabled = !current.cursorEnabled)
                "wakeZone" -> current.copy(wakeZoneEnabled = !current.wakeZoneEnabled)
                // 2.5.1-alpha10：幕面只有两态（平面 / 曲面），曲率不是独立旋钮 ——
                // 曲面幕的圆心固定在眼，曲率由张角唯一决定（见 ProjectionMesh.arc）。
                "screenCurve" -> current.copy(screenCurved = !current.screenCurved)
                // 2.5.1-alpha14：环境按序号循环。不是布尔，所以走取模而不是取反。
                // 2.5.2-alpha13：四档都是摄影全景，任何幕型都能显示任意一档 ——
                // 原来「厅收起时不循环」的限制随程序化房间一起删掉了。
                "environment" -> current.copy(
                    environment = (current.environment + 1) % com.gazereel.vr.render.Environment.entries.size
                )
                // 2.5.1-alpha29：全景图同样按序号循环（不做上传，只在随包的两张里换）。
                // 2.5.2-alpha2：**在别的档上点它，先把环境落到全景，再轮到下一张**。
                // 起因是 2026-12-08 的复现：设备存着「幕面=平面 / 70°」时厅保留、背景是程序化
                // 影厅，而这张卡按旧判据只在 `envInView == PANO` 时画，整张不存在 ——
                // 「设置里没有换背景的地方」和「背景不对」于是同时成立。现在这张卡常驻，
                // 任何档点下去都先切全景再换图，一步到位。
                "panoImage" -> if (current.envInView != com.gazereel.vr.render.Environment.PANO) {
                    current.copy(environment = com.gazereel.vr.render.Environment.PANO.ordinal)
                } else current.copy(
                    panoIndex = (current.panoIndex + 1) % com.gazereel.vr.render.PanoSky.PICK_COUNT
                )
                // V2.5：三个手势动作分别开关，不再共用一个总闸。
                "shakePage" -> current.copy(shakePage = !current.shakePage)
                "nodPlay" -> current.copy(nodPlay = !current.nodPlay)
                "nodConfirmFormat" -> current.copy(nodConfirmFormat = !current.nodConfirmFormat)
                // 2.5.1-alpha15：空间音频（固定声场）。存的是「意愿」，
                // 真实生效值由 SpatialAudio 回读 —— 设备不支持时下次进设置页照样显示「本机不支持」。
                "spatialAudio" -> current.copy(spatialAudio = !current.spatialAudio)
                else -> current
            }
        }
        uiState = uiState.copy(settings = next)
        if (key == "screenCurve") {
            RunLog.append(
                "gl",
                "幕面 → ${VrSettings.screenCurveLabel(next.screenCurved)}" +
                    (if (next.screenCurved) "（曲面 · 绕眼铺开）" else " · 张角 ${next.screenSpanDeg}°")
            )
        }
        if (key == "environment") {
            RunLog.append("gl", "环境 → ${VrSettings.environmentLabel(next.environment)}")
        }
        if (key == "panoImage") {
            RunLog.append("gl", "全景图 → ${VrSettings.panoLabel(next.panoIndex)}")
        }
        if (key == "spatialAudio") {
            // 落点是 AudioAttributes 的 spatializationBehavior：公开 API 没有
            // `Spatializer.setEnabled`，所以我们只能声明「要/不要被空间化」。
            player.setSpatialAudio(next.spatialAudio)
            uiState = uiState.copy(
                settings = next,
                message = when {
                    !com.gazereel.vr.player.SpatialAudio.available -> "本机不支持空间音频"
                    next.spatialAudio -> "空间音频已开 · " + com.gazereel.vr.player.SpatialAudio.statusLabel()
                    else -> "空间音频已关"
                }
            )
        }
        // 2026-12-09（全功能巡检）：其余布尔开关原来一行日志都不留 —— 模拟器上「点没点上」
        // 只能靠截图比开关颜色，验一个开关成本极高且不可追溯。这里补一条统一日志：
        // 只记「哪个开关 → 什么状态」，不重复上面几条已经写得更细的（幕面 / 环境 / 全景 / 空间音频）。
        val boolState: Boolean? = when (key) {
            "autoNext" -> next.autoNext
            "autoFade" -> next.autoFade
            "subtitles" -> next.subtitlesEnabled
            "cursor" -> next.cursorEnabled
            "wakeZone" -> next.wakeZoneEnabled
            "shakePage" -> next.shakePage
            "nodPlay" -> next.nodPlay
            "nodConfirmFormat" -> next.nodConfirmFormat
            else -> null
        }
        if (boolState != null) {
            RunLog.append("ui", "开关 $key → ${if (boolState) "开" else "关"}")
        }
    }

    /**
     * 2.5.1-alpha10：调试通道 —— 直接切「张角 / 幕面」。
     *
     * 为什么需要：模拟器的准星钉在画面正中，`input tap` 也进不了 VR 的 onTouchEvent，
     * 设置页第二页左上角那两格根本瞄不到。没有这条通道，曲面幕与四档张角就只能
     * 靠真机验 = 零覆盖。只在 debuggable 包里由 `gazereel.debug.overlay` 调。
     */
    fun debugSetScreen(spanDeg: Int? = null, curved: Boolean? = null) {
        val next = settings.update { cur ->
            cur.copy(
                screenSpanDeg = spanDeg ?: cur.screenSpanDeg,
                screenCurved = curved ?: cur.screenCurved
            )
        }
        uiState = uiState.copy(settings = next)
        RunLog.append(
            "debug",
            "幕面 → 张角 ${next.screenSpanDeg}° ${VrSettings.screenCurveLabel(next.screenCurved)}"
        )
    }

    /**
     * 2.5.1-alpha14：调试通道 —— 直接落环境档。
     *
     * 和 [debugSetScreen] 同一个理由：环境卡在设置第 2 页，模拟器的准星钉在画面正中，
     * 三档环境否则只能靠真机验。这里走的是与卡片完全相同的 `settings.update` 路径。
     */
    fun debugSetEnvironment(index: Int) {
        val next = settings.update { cur ->
            cur.copy(environment = index.coerceIn(0, com.gazereel.vr.render.Environment.entries.lastIndex))
        }
        uiState = uiState.copy(settings = next)
        RunLog.append("debug", "环境 → ${VrSettings.environmentLabel(next.environment)}")
    }

    /** 2.5.1-alpha29：调试通道 —— 直接落内置全景图序号（模拟器瞄不到设置页那张卡）。 */
    fun debugSetPano(index: Int) {
        val next = settings.update { cur ->
            cur.copy(panoIndex = index.coerceIn(0, com.gazereel.vr.render.PanoSky.count() - 1))
        }
        uiState = uiState.copy(settings = next)
        RunLog.append("debug", "全景图 → ${VrSettings.panoLabel(next.panoIndex)}")
    }

    /**
     * 2.5.1-alpha15：调试通道 —— 直接切空间音频。
     *
     * 与 [debugSetEnvironment] 同一条理由：卡在设置首页最后一行，模拟器瞄不到。
     * 走 `settings.update` + `SpatialAudio.apply` 的同一条路，拍到的就是按下后的真实状态。
     */
    fun debugSetSpatial(on: Boolean) {
        val next = settings.update { it.copy(spatialAudio = on) }
        uiState = uiState.copy(settings = next)
        player.setSpatialAudio(on)
        RunLog.append(
            "debug",
            "空间音频 → 意愿 ${if (on) "开" else "关"} · 实际 " +
                com.gazereel.vr.player.SpatialAudio.statusLabel() + " · " +
                com.gazereel.vr.player.SpatialAudio.describe()
        )
        uiState = uiState.copy(
            message = when {
                !com.gazereel.vr.player.SpatialAudio.available -> "本机不支持空间音频"
                on -> "空间音频已开 · " + com.gazereel.vr.player.SpatialAudio.statusLabel()
                else -> "空间音频已关"
            }
        )
    }

    /**
     * 19:3x：调试通道 —— 直接摆出**独占说明卡**（无法播放 / 播放失败）。
     *
     * 为什么需要：这两张卡只在「片子打不开」时出现。模拟器里既没有 `.insv` 片源
     * （拒绝卡那条路），也很难稳定复现一个解不了的编码（失败卡），于是每次改完
     * 圆角、字号、折行，想看一眼前都得先造一个坏片 —— 一趟十几分钟，最后往往
     * 只看一次就放弃对稿。这里只把状态位摆好，render 走的是**同一条分支**
     * （`activeRefusal` / `messageUntilMs == 0`），不绕过任何绘制逻辑。
     *
     * 参数：`refusal` = 未缝合双鱼眼那张；`error` = 播放失败那张。
     */
    fun debugFatal(kind: String) {
        val base = uiState.copy(
            screen = VrScreen.PLAYER,
            overlay = VrOverlay.NONE,
            gazeArmed = true,
            consoleVisible = true,
            postureCandidate = null,
            postureRemainingMs = 0L
        )
        uiState = when (kind) {
            "refusal" -> base.copy(
                refusal = Refusal.DUAL_FISHEYE_360,
                message = null,
                messageUntilMs = 0L,
                currentTitle = "VID_20260712_160512"
            )
            "error" -> base.copy(
                refusal = null,
                message = "此编码当前设备不支持",
                errorHint = "这个尺寸下本机 VP9 最高 30fps，此片 60fps；转成 30fps 就能播，分辨率不用降。",
                messageUntilMs = 0L
            )
            else -> return
        }
        RunLog.append("debug", "独占说明卡取证 fatal:$kind")
    }

    /**
     * 2.5.1-alpha11：调试通道 —— 替用户按掉「格式确认卡」。
     *
     * 新片第一次打开必然停在这张卡上（这是设计），而模拟器的准星钉在画面正中、
     * `input tap` 又进不来，于是任何**新的**测试片都卡在确认卡前、连播放都不开始。
     * 这里走的是和卡片「就用这个」完全相同的一条路（[applyFormat] + 建议格式），
     * 不是另开一条绕过确认的旁路，所以拍到的就是用户按下之后的状态。
     */
    fun debugConfirmFormat(): Boolean {
        if (uiState.overlay != VrOverlay.FORMAT || pendingOpen == null) return false
        val format = uiState.suggestedFormat
        applyFormat(format)
        RunLog.append("debug", "格式卡 → 采用建议 ${format.label}")
        return true
    }

    /**
     * 2.5.1-alpha11：调试通道 —— 直接落倍速档。
     *
     * 与 [debugSetScreen] 同一条理由：模拟器的准星钉在画面正中，设置页那张
     * 「播放倍速」卡瞄不到，没有这条通道就只能靠真机验 = 零覆盖。
     * 只在 debuggable 包里由 `gazereel.debug.overlay` 调。
     */
    fun debugSetSpeed(index: Int) {
        val i = index.coerceIn(0, VrSettings.SPEED_STEPS.lastIndex)
        val next = settings.update { it.copy(speedIndex = i) }
        uiState = uiState.copy(settings = next)
        player.setSpeed(VrSettings.speedOf(i))
        RunLog.append("debug", "倍速 → ${VrSettings.speedLabel(i)}（档 $i）")
    }

    /**
     * 2.5.1-alpha12：调试通道 —— 直接上膛（等价于在纸盒里按一下触发键）。
     *
     * 为什么需要：凝视的一切（停留确认、按住连续推进）都以 [VrUiState.gazeArmed]
     * 为前提，而无头模拟器既按不到触发键、也没有稳定的头姿，于是这条链路
     * 在自动化里从来是「零覆盖」。配合 `gazereel.debug.overlay` 的 `gaze:x;y`
     * 把准星钉到某个按钮上，才算真的把「按住翻页」跑起来过。
     */
    fun debugArmGaze() {
        uiState = uiState.copy(gazeArmed = true, consoleVisible = true)
        RunLog.append("debug", "凝视上膛（调试通道）")
    }

    /**
     * 2.5.2-alpha18：调试通道 —— 跳过「戴稳了？」姿势提示层，直接把可交互界面放出来。
     *
     * 为什么需要：调节浮层排在 [postureUp] 之后（层序见 VrUiLayer 的 render），
     * 只要 `gazeArmed && postureCandidate != null`，屏幕上就是那张姿势提示卡，
     * **浮条本体永远不出现**。无头模拟器没有头姿，`postureCandidate` 又不会自己消失，
     * 于是「浮条长什么样」在自动化里一直是零覆盖。这里只清这两个状态位，
     * 不改其他任何东西，也不绕过任何业务动作。
     */
    fun debugPrepAdjust() {
        uiState = uiState.copy(
            gazeArmed = true,
            postureCandidate = null,
            postureYaw = 0f,
            postureRemainingMs = 0L,
            consoleVisible = true
        )
        RunLog.append("debug", "姿势提示层已让位（调试通道）")
    }

    /**
     * 2.5.1-alpha11：调试通道 —— 直接指定音轨组。
     *
     * 和 [debugSetSpeed] 同一条理由：音轨卡在模拟器上瞄不到，而「切轨」正是
     * 这一次最容易切静音的环节（override 指错组 = 一条都不选），必须能实测。
     */
    fun debugSelectAudio(index: Int) {
        player.selectAudioTrack(index)
        RunLog.append(
            "debug",
            "音轨 → 组 $index（共 ${uiState.audioTracks.size}：${uiState.audioTracks}）"
        )
    }

    /**
     * alpha11：设置页「触发键手势」三行，点一下切到下一个候选。
     *
     * 候选表由 [TriggerBinding.choices] 给：长按多两个破坏性动作，单击 / 双击没有。
     * 切完回一条短提示，让人确认绑定确实换了 —— 设置页那一行同时也会刷新文字。
     */
    private fun cycleBinding(slot: String) {
        val next = settings.update { current ->
            when (slot) {
                "click" -> current.copy(
                    clickBinding = TriggerBinding.next(current.clickBinding, forLongPress = false)
                )
                "double" -> current.copy(
                    doubleBinding = TriggerBinding.next(current.doubleBinding, forLongPress = false)
                )
                "long" -> current.copy(
                    longBinding = TriggerBinding.next(current.longBinding, forLongPress = true)
                )
                else -> current
            }
        }
        uiState = uiState.copy(settings = next)
        val (name, binding) = when (slot) {
            "click" -> "单击" to next.clickBinding
            "double" -> "双击" to next.doubleBinding
            "long" -> "长按" to next.longBinding
            else -> return
        }
        RunLog.append("ui", "手势绑定 · $name → ${binding.label}")
        showMessage("$name → ${binding.label}")
    }

    /**
     * 2.5.5-alpha10：段选直落绑定。与 [cycleBinding] 共用同一条写路径，只是不取「下一个」。
     * destructive（返回 / 退出 VR）不从设置页选，长按那条更不从这走 —— 各层都拦一次。
     */
    private fun setBinding(slot: String, binding: TriggerBinding) {
        if (binding.destructive) {
            RunLog.append("ui", "手势绑定 · 拒绝把 $slot 设为 ${binding.label}（破坏性动作）")
            return
        }
        val next = settings.update { current ->
            when (slot) {
                "click" -> current.copy(clickBinding = binding)
                "double" -> current.copy(doubleBinding = binding)
                "long" -> current.copy(longBinding = binding)
                else -> current
            }
        }
        uiState = uiState.copy(settings = next)
        val name = when (slot) {
            "click" -> "单击"
            "double" -> "双击"
            "long" -> "长按"
            else -> return
        }
        RunLog.append("ui", "手势绑定 · $name → ${binding.label}（段选落值）")
        showMessage("$name → ${binding.label}")
    }

    fun onPlaybackState(state: PlaybackState) {
        // 播放状态回调很频繁；只有在真的报错时才覆盖提示，
        // 否则 showMessage 的短反馈会在下一帧被 null 抹掉。
        val error = state.error?.takeIf { it.isNotBlank() }
        uiState = uiState.copy(
            playing = state.playing,
            // 19:2x：意图 / 缓冲 / 缓冲进度分开存，控制台按各自语义用。
            wantPlay = state.playWhenReady,
            buffering = state.buffering,
            bufferedMs = state.bufferedMs,
            positionMs = state.positionMs,
            durationMs = state.durationMs,
            message = error ?: uiState.message,
            messageUntilMs = if (error != null) 0L else uiState.messageUntilMs,
            // 2.1.0：错误卡第二行跟第一行走同一条「有错才覆盖、否则保留」的规则，
            // 否则下一帧的 emitState(null) 会把建议抹掉，只剩一句没有出路的结论。
            errorHint = if (error != null) state.errorHint else uiState.errorHint,
            // 2.5.1-alpha11：音轨表与当前组。播放器是唯一真相源，界面只读。
            audioTracks = state.audioTracks,
            audioTrackIndex = state.audioTrackIndex
        )
        // V2.39：第一次真的播起来时问一次方向。放在这里而不是进 VR 时，
        // 是因为「抬头看到什么」必须有画面才能判断。
    }

    /**
     * 一次「真操作」刷新时间戳并恢复控制台。
     *
     * V2.14 两个修正：
     * 1. 原来只有「距上次活动超过 1 秒」才更新时间戳。连按时每次间隔都不到 1 秒，
     *    时间戳一直停在第一次按键上，8 秒一到控制台照样消失——正是用户说的
     *    「还没来得及操作就没了」。现在无条件刷新。
     * 2. 头动不再算「操作」。准星落点抖动 8px 就调这里，而手机塞在纸盒里一直在抖，
     *    结果控制台永远等不到 8 秒静默，永远挡在画面上。
     */
    fun touch() {
        val tuning = uiState.ipdTuning
        // V2.38：倒计时期间按任何键都不许把控制台点亮。那一刻用户已经收起了控制台、
        // 正对着想定的方向——一按就弹出一整块面板，等于当场把目标盖住。
        val counting = uiState.alignCountdown != null
        uiState = uiState.copy(
            // B13：调瞳距时控制台不许被任何动作点亮，否则整块面板又把视频盖住。
            consoleVisible = if (tuning || counting) false else true,
            lastActivityMs = SystemClock.elapsedRealtime()
        )
    }

    /** 控制台已经显示时，把淡出计时推后；没显示 / 调瞳距时就不动它。 */
    private fun keepConsoleAlive() {        val state = uiState
        if (state.consoleVisible && !state.ipdTuning) {
            uiState = state.copy(lastActivityMs = SystemClock.elapsedRealtime())
        }
    }

    /**
     * B14：调节条的淡出是**交互感知**的，不是从激活那一刻起算的固定倒计时。
     *
     * 对齐 AOSP `VolumeDialogImpl`：hover 期间 16000ms、离开回落到 3000ms 量级；
     * 每次真实调节在 [showAdjust] 里重排一次。这里额外保证 hover 期间不会
     * 因为「一次长停留超过了 16 秒」而到期——每秒续一次，最多每帧一次 state copy。
     *
     * @param hoverId 当前准星压着的原始目标 id；只有 `adj*` 算「停在条上」。
     */
    fun tick(hoverId: String? = null) {
        val now = SystemClock.elapsedRealtime()
        val state = uiState
        // 2.5.5-alpha3：**驻留窗口过期即清**。
        //
        // 原来只写不清：侧键调一次音量，`peekHoldKey` 就永远留在 state 里，绘制侧每秒
        // 打一行 `[peek] hold=volume 剩 -2226ms a=0.0` —— 日志里看着像「浮条一直在闪」，
        // 而真实的后果是 state 在说谎：它声称「浮条正开着」，实际早已关闭。凡是
        // 「状态由 A 处写、只在 B 处按时间过滤」的写法，都会留下这种对不上账的窗口。
        // 现在窗口到期由**写它的同一层**负责收尾，绘制侧不再需要猜。
        val heldKey = state.peekHoldKey
        if (heldKey != null && now >= state.peekHoldUntilMs) {
            uiState = state.copy(peekHoldKey = null, peekHoldUntilMs = 0L)
            RunLog.append("ui", "浮条驻留结束 ← $heldKey")
        }
        if (state.message != null && state.messageUntilMs > 0L && now >= state.messageUntilMs) {
            uiState = state.copy(message = null, messageUntilMs = 0L)
        }

        val feedback = uiState.feedback
        if (feedback != null && !uiState.ipdTuning) {
            val hovering = hoverId?.startsWith("adj") == true
            val until = when {
                hovering && !adjustHovered -> now + ADJUST_HOVER_MS  // 刚进入 hover
                !hovering && adjustHovered -> now + FEEDBACK_MS      // 刚离开 hover
                hovering && feedback.untilMs - now < ADJUST_HOVER_MS - 1_000L ->
                    now + ADJUST_HOVER_MS                           // 持续 hover，每秒续一次
                else -> feedback.untilMs
            }
            adjustHovered = hovering
            if (until != feedback.untilMs) {
                uiState = uiState.copy(feedback = uiState.feedback?.copy(untilMs = until))
            }
            if (now >= (uiState.feedback?.untilMs ?: 0L)) {
                uiState = uiState.copy(feedback = null)
                adjustHovered = false
            }
        } else if (feedback == null) {
            adjustHovered = false
        }

        // 2026-12-10 / 稿 1288：预览停满 1.2s 才落值；准星明确移到浮条以外就作废
        // （「换点重新计时」由 [previewAdjust] 处理；「离开」在这里作废）。
        pendingAdjust?.let { pending ->
            val key = pending.first
            val fraction = pending.second
            val at = pending.third
            val fb = uiState.feedback
            val leftThePill = hoverId != null && !hoverId.startsWith("adj")
            when {
                fb == null || fb.key != key -> pendingAdjust = null
                leftThePill -> {
                    pendingAdjust = null
                    RunLog.append("ui", "浮条预览作废 ← $key（准星已离开浮条）")
                }
                now - at >= ADJUST_COMMIT_MS -> {
                    pendingAdjust = null
                    setAdjustGaze(key, fraction)
                }
            }
        }

        val current = uiState
        if (!current.ipdTuning &&
            current.screen == VrScreen.PLAYER && current.overlay == VrOverlay.NONE &&
            current.consoleVisible && current.settings.autoFade &&
            now - current.lastActivityMs > current.settings.consoleTimeoutMs
        ) {
            uiState = current.copy(consoleVisible = false)
        }
    }

    /** V2.4：短提示默认 2.4 秒后自动消失，不再常驻钉在画面底部。 */
    fun showMessage(message: String, durationMs: Long = 2_400L) {
        uiState = uiState.copy(
            message = message,
            messageUntilMs = SystemClock.elapsedRealtime() + durationMs
        )
    }

    /**
     * V2.46 / P0：临时离开前台（来电 / 锁屏 / 切后台 / 下拉通知栏）。
     *
     * 原来 `onPause()` 只调 `disarmGaze()`，播放照常继续：声音在后台外放、
     * 自动连播还在跑，回来后进度已经丢掉几十分钟。更糟的是 `disarmGaze` 把
     * `gazeArmed` 置 false，`VrUiLayer` 会铺一张全屏「戴稳了？」把正在看的片
     * 和进度全盖住，还要重新按触发键——文案和「刚才在看片」完全不符。
     *
     * 现在：暂停 + 落盘断点，但**不锁凝视**。准星进度由 `GazeDetector.reset()`
     * 在 `onResume` 里清掉并走 1 秒静默，这已经足够防误触，不需要整屏遮罩。
     */
    fun onLeaveForeground() {
        if (uiState.alignCountdown != null) {
            uiState = uiState.copy(alignCountdown = null)
            alignStartPose = null
            alignLastPose = null
            alignSteadyMs = 0L
            RunLog.append("posture", "重定倒计时作废（离开 VR）")
        }
        if (uiState.screen == VrScreen.PLAYER) {
            // 19:2x：看「意图」不看 `isPlaying` —— 缓冲中 isPlaying 也是 false，
            // 旧写法会放过一次暂停，用户回到前台时片子自己又放起来。
            if (uiState.wantPlay) player.pause()
            player.saveProgress()
            RunLog.append("ui", "离开前台 · 已暂停并保存断点")
        }
    }

    /** V2.46 / P0：回到前台。控制台叫回来，并用一条可见短提示说明已暂停。 */
    fun onReturnForeground() {
        // alpha8：从系统设置回来时，权限可能刚被打开。刷新状态并在「由无变有」时
        // 重跑一次字幕加载 —— 否则用户授权完回来，这一部还是没字幕。
        val granted = context?.let { MediaAccess.hasAllFiles(it) } ?: true
        val changed = granted != uiState.allFilesAccess
        if (changed) {
            uiState = uiState.copy(allFilesAccess = granted)
            RunLog.append("sub", "所有文件访问 → ${if (granted) "已开启" else "已关闭"}")
            if (granted) currentRef?.let { loadSubtitles(it) }
        }
        // 2.5.1-alpha16：从系统「声音」设置回来的另一半 —— 用户在那页把空间音频打开了，
        // 这里必须重读一次并把结果写进播放器属性，否则卡片还写着「系统未开启」，
        // 用户会以为刚才那一下没生效。状态没变时不打扰（不打提示、不写日志）。
        context?.let { ctx ->
            val before = com.gazereel.vr.player.SpatialAudio.statusLabel()
            com.gazereel.vr.player.SpatialAudio.refresh(ctx)
            val after = com.gazereel.vr.player.SpatialAudio.statusLabel()
            if (after != before) {
                player.setSpatialAudio(settings.current.spatialAudio)
                RunLog.append("audio", "回前台重读空间音频 · $before → $after")
                if (after == "固定声场") showMessage("系统已开启空间音频 · 现在是固定声场")
            }
        }
        uiState = uiState.copy(
            consoleVisible = true,
            lastActivityMs = SystemClock.elapsedRealtime()
        )
        // 常驻播放错误（messageUntilMs == 0）比「已暂停」重要，别用短提示盖掉它。
        val hasError = uiState.message != null && uiState.messageUntilMs == 0L
        if (!hasError && uiState.screen == VrScreen.PLAYER &&
            !uiState.wantPlay && uiState.gazeArmed
        ) {
            showMessage("已为你暂停 · 凝视「播放」继续")
        }
    }

    private fun buildRef(item: MediaItemEntity): MediaRef? {
        val source = sources[item.sourceId]
            ?: return MediaRef(item.sourceId, SourceType.LOCAL, path = item.path, mediaId = item.id)
        val type = runCatching { SourceType.valueOf(source.type) }.getOrDefault(SourceType.LOCAL)
        return when (type) {
            SourceType.SMB -> {
                val (host, share) = parseUnc(source.address)
                MediaRef(
                    sourceId = item.sourceId,
                    type = SourceType.SMB,
                    host = host,
                    share = share,
                    path = item.path,
                    credentialRef = source.credentialRef,
                    mediaId = item.id
                )
            }
            // 阶段二：网络源把 base URL 放 host、可直接访问的完整 URL 放 path，
            // HttpRandomAccessSource.networkUrl() 会直接使用后者。
            SourceType.WEBDAV, SourceType.HTTP, SourceType.DLNA -> MediaRef(
                sourceId = item.sourceId,
                type = type,
                host = source.address,
                path = item.path,
                credentialRef = source.credentialRef,
                mediaId = item.id
            )
            else -> MediaRef(item.sourceId, SourceType.LOCAL, path = item.path, mediaId = item.id)
        }
    }
}

