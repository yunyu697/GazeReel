package com.gazereel.vr.input

import android.content.Context
import com.gazereel.vr.core.TriggerBinding
import com.gazereel.vr.render.ProjectionMesh
import com.gazereel.vr.ui.VrSettings

/** 设置项内存态 + 轻量持久化；戴镜状态下的加减操作立即生效。 */
class SettingsRepository(context: Context) {
    private val prefs = context.getSharedPreferences("vr_settings", Context.MODE_PRIVATE)

    @Volatile
    var current: VrSettings = load()
        private set

    init {
        // 迁移只跑一次，落地成新 key 再删旧 key。
        // 只在 load() 里折算、不落地的话，每次启动都会重新推导一遍：
        // prefs 里永远躺着 `screen_width_percent`，日志与实拍都没法证明「改完就存住了」。
        if (prefs.contains("screen_width_percent")) {
            prefs.edit()
                .putInt("screen_span_deg", current.screenSpanDeg)
                .putBoolean("screen_curved", current.screenCurved)
                .remove("screen_width_percent")
                .apply()
        }
    }

    private fun load(): VrSettings {
        // 2026-12-09：凝视时长默认从 1200 收到稿的 **900ms**（`GazeReel-界面.html:1795`
        // 的 `p = Math.min(1, (now - t0) / 900)`）。旧装机里 `gaze_ms` 躺着 1200 ——
        // 那是旧默认，不是用户选的；直接继承会让「改完还是 1.2 秒」。用新键
        // `gaze_ms_v2` 重开一次：只有恰好等于旧默认的折算成 900，用户真调过的
        // 1.5 / 1.8 秒原样搬过来，不替他把手调过的值改掉。
        if (!prefs.contains("gaze_ms_v2")) {
            val legacy = prefs.getLong("gaze_ms", 1_200L)
            prefs.edit()
                .putLong("gaze_ms_v2", if (legacy == 1_200L) 900L else legacy)
                .apply()
        }
        return VrSettings(
        gazeDurationMs = prefs.getLong("gaze_ms_v2", 900L),
        autoNext = prefs.getBoolean("auto_next", true),
        autoFade = prefs.getBoolean("auto_fade", true),
        // V2.5：旧版只有 `gestures` 一个总闸。升级时三个新开关都继承它的值，
        // 关过手势的人不会被升级后突然打开；之后各存各的。
        shakePage = prefs.getBoolean("gesture_shake_page", legacyGestures()),
        nodPlay = prefs.getBoolean("gesture_nod_play", legacyGestures()),
        nodConfirmFormat = prefs.getBoolean("gesture_nod_confirm", legacyGestures()),
        // 2.10.5：`brightness` / `follow_system_brightness` 两个 key 不再读 —— 手机设置页的
        // 「App 亮度」与「跟随系统亮度」已删（它们只管设置对话框自己那个窗口）。
        // VR 内亮度见 `vr_brightness`，手机界面亮度跟随系统。
        // 2.9.11：VR 内亮度独立一份，默认满档。盒子里环境光被挡、系统自动亮度会把屏幕压暗，
        // 而 VR 内没办法跳系统设置，所以这一档必须由 App 自己记住（见 VrSettings.vrBrightness）。
        vrBrightness = prefs.getInt("vr_brightness", VrSettings.VR_BRIGHTNESS_DEFAULT),
        // V2.11：默认值落在档位上（音量 5 档里 75 是第 4 档，亮度 70 是「标准」）。
        // 存一个不在档位上的值，界面显示档位、播放器用另一个值，两边对不上。
        volume = prefs.getInt("volume", 75),
        // V2.33 / B13：旧版 `ipd_mm` 是整数毫米，只能 2mm 一跳。
        // 首次读到旧值时 ×2 迁到半毫米，并夹进合法范围；新值一律走 `ipd_half_mm`。
        ipdHalfMm = prefs.getInt("ipd_half_mm", legacyIpdHalf()),
        consoleTimeoutMs = 8_000L,
        lockView = prefs.getBoolean("lock_view", false),
        subtitlesEnabled = prefs.getBoolean("subtitles", true),
        cursorEnabled = prefs.getBoolean("cursor", true),
        // 18:5x：默认开（与旧行为一致）。关掉后唤醒热区连命中区都不注册。
        wakeZoneEnabled = prefs.getBoolean("wake_zone", true),
        // 2.5.1-alpha15：空间音频默认开；不支持的系统由 SpatialAudio 回读成关，
        // 这里只存「用户的意愿」，能力判定不放持久化 —— 换台设备就该重新判。
        spatialAudio = prefs.getBoolean("spatial_audio", VrSettings.SPATIAL_AUDIO_DEFAULT),
        // V2.38：旧安装没有这一项，默认 10 秒；读到的值一律夹进合法范围，
        // 免得某次写坏了（0 秒 / 999 秒）让倒计时变成「立刻定」或「永远不定」。
        alignCountdownMs = VrSettings.ALIGN_STEPS_MS[
            VrSettings.nearestAlignStep(prefs.getLong("align_countdown_ms", 3_000L))
        ],
        // 2.5.0-alpha11：触发键三手势绑定。旧安装没有这三个 key，落回默认
        // （单击=控制台 / 双击=重定 / 长按=返回）；读到不认识的串或把破坏性
        // 动作写在单击上也一律落回默认，坏配置不会把返回键接到最容易误触的手势上。
        clickBinding = TriggerBinding.parse(
            prefs.getString("trigger_click", null), TriggerBinding.DEFAULT_CLICK, forLongPress = false
        ),
        doubleBinding = TriggerBinding.parse(
            prefs.getString("trigger_double", null), TriggerBinding.DEFAULT_DOUBLE, forLongPress = false
        ),
        longBinding = TriggerBinding.parse(
            prefs.getString("trigger_long", null), TriggerBinding.DEFAULT_LONG, forLongPress = true
        ),
        // alpha43：两项新增设置。读到非档位值（写坏过 / 旧版本残留）一律落回默认值，
        // 免得 UI 加减按 index 走时指向不存在的档。
        //
        // 2.5.2-alpha3：默认 115% → 140%。只改默认值救不了已经的装过的机器 ——
        // 他们的 SharedPreferences 里存着 115，读到的就是 115。所以这里做一次性迁移：
        // 旧值整体抬 25 个百分点并夹到上限（115→140、90→115），迁完打标记不再动，
        // 用户自己后来改的档位不会被反复覆盖。
        uiScalePercent = migrateUiScale(prefs),
        // 2.9.6：字阶 / 界面透明度。读到的值一律**吸附到最近一档** —— 手改过 prefs、
        // 或者以后删档，轨道位置都不会指到一个表里没有的值上（那会让滑块停在缝里）。
        uiFontPercent = nearestStep(
            prefs.getInt("ui_font_percent", VrSettings.UI_FONT_DEFAULT), VrSettings.UI_FONT_STEPS
        ),
        uiOpacityPercent = nearestStep(
            prefs.getInt("ui_opacity_percent", VrSettings.UI_OPACITY_DEFAULT),
            VrSettings.UI_OPACITY_STEPS
        ),
        seekStepSeconds = prefs.getInt("seek_step_seconds", VrSettings.SEEK_STEP_DEFAULT)
            .takeIf { it in VrSettings.SEEK_STEP_CHOICES } ?: VrSettings.SEEK_STEP_DEFAULT,
        // 2.5.1-alpha10：档位从「宽度百分比」换成「等效横张角」，旧值必须迁移而不是丢弃。
        // 迁移规则：先把旧的百分比换算成它当时的横张角，再取最近的一档（ProjectionMesh 算，
        // 不在这里重写一份 atan）。曲面则按「旧值本来在不在暗场」继承 —— 旧暗场档（>110%）
        // 的幕本来就贴着黑场，给他们曲面正好是同一个观感意图的升级；旧影院档保留厅。
        screenSpanDeg = legacyScreenSpan(prefs),
        screenCurved = legacyScreenCurved(prefs),
        // 2.5.1-alpha14：环境变体。越界（写坏过 / 以后删档）夹回合法序号。
        environment = prefs.getInt("environment_index", VrSettings.ENVIRONMENT_DEFAULT)
            .coerceIn(0, com.gazereel.vr.render.Environment.entries.lastIndex),
        // 2.5.1-alpha29：内置全景图序号。越界（写坏过 / 以后删图）夹回合法序号 ——
        // 夹不回来就会去开一个不存在的资产，表现又是一片黑。
        panoIndex = prefs.getInt("pano_index", VrSettings.PANO_DEFAULT)
            .coerceIn(0, com.gazereel.vr.render.PanoSky.PANOS.lastIndex),
        contentScalePercent = prefs.getInt("content_scale_percent", VrSettings.CONTENT_SCALE_DEFAULT)
            .takeIf { it in VrSettings.CONTENT_SCALE_STEPS } ?: VrSettings.CONTENT_SCALE_DEFAULT,
        fisheyeFovDeg = prefs.getInt("fisheye_fov_deg", VrSettings.FISHEYE_FOV_DEFAULT)
            .takeIf { it in VrSettings.FISHEYE_FOV_STEPS } ?: VrSettings.FISHEYE_FOV_DEFAULT,
        fisheyeCirclePercent = prefs.getInt("fisheye_circle_percent", VrSettings.FISHEYE_CIRCLE_DEFAULT)
            .takeIf { it in VrSettings.FISHEYE_CIRCLE_STEPS } ?: VrSettings.FISHEYE_CIRCLE_DEFAULT,
        // 19:2x：全画幅鱼眼开关。旧安装没有这一项，默认关（圆形/贴边，与 alpha3 行为一致）。
        fisheyeFullFrame = prefs.getBoolean("fisheye_full_frame", false),
        // 2.5.0-alpha2：字幕拆轨/样式。轨只认 auto|off|srt|vtt，读到别的值落回 auto；
        // 样式三项按档号存，越界（写坏过 / 以后加档删档）一律夹回合法范围。
        subtitleTrack = prefs.getString("subtitle_track", VrSettings.SUBTITLE_TRACK_AUTO)
            .takeIf { it == VrSettings.SUBTITLE_TRACK_AUTO || it in VrSettings.SUBTITLE_TRACKS }
            ?: VrSettings.SUBTITLE_TRACK_AUTO,
        subtitleSizeIndex = prefs.getInt("subtitle_size", 1)
            .coerceIn(0, VrSettings.SUBTITLE_SIZE_LABELS.lastIndex),
        subtitleColorIndex = prefs.getInt("subtitle_color", 0)
            .coerceIn(0, VrSettings.SUBTITLE_COLOR_LABELS.lastIndex),
        subtitleBgIndex = prefs.getInt("subtitle_bg", 1)
            .coerceIn(0, VrSettings.SUBTITLE_BG_LABELS.lastIndex),
        subtitlePosIndex = prefs.getInt("subtitle_pos", 0)
            .coerceIn(0, VrSettings.SUBTITLE_POS_LABELS.lastIndex),
        // 2.5.0-alpha8：字幕延迟。旧安装没有这一项即 0；写坏的值夹回 ±5s 并对齐 0.5s 档，
        // 免得出现「+1.37s」这种界面上根本调不出来的值。
        subtitleDelayMs = VrSettings.clampSubtitleDelay(prefs.getInt("subtitle_delay_ms", 0)),
        // 2.5.1-alpha11：倍速档号。存的是序号不是倍率，读到越界值（写坏过 / 以后删档）
        // 一律夹回合法范围 —— 让「界面显示的档」与「播放器拿到的倍率」永远同一份。
        speedIndex = prefs.getInt("playback_speed_index", VrSettings.SPEED_DEFAULT_INDEX)
            .coerceIn(0, VrSettings.SPEED_STEPS.lastIndex),
        // 2.5.1-alpha18：片库排序档。**只有排序落盘**，时间/长度筛选不落盘
        // （昨天筛「今天」，今天进 VR 会看到空片库）。越界值夹回合法档 ——
        // 第 0 档必须仍是文件名升序，那是 alpha35 定的默认。
        librarySortIndex = prefs.getInt("library_sort_index", VrSettings.LIBRARY_SORT_DEFAULT)
            .coerceIn(0, VrSettings.SORT_LABELS.lastIndex),
        // 2.5.5-alpha8：片库视图档。以前这一项只在内存里，重开 App 就回卡片格，
        // 用户读成「视图设置没生效」。越界值夹回合法档，坏值不会落成第四个视图。
        libraryView = prefs.getInt("library_view", VrSettings.LIBRARY_VIEW_DEFAULT)
            .coerceIn(0, VrSettings.LIBRARY_VIEW_POSTER)
    )
    }

    /** 旧版总闸；只用于升级时的三开关继承值。 */
    private fun legacyGestures(): Boolean = prefs.getBoolean("gestures", true)

    /**
     * 2.5.2-alpha3 迁移：界面默认 115% → 140%。
     *
     * 只改 `VrSettings.UI_SCALE_DEFAULT` 对老安装无效（prefs 里存着 115），所以做一次性抬高：
     * 旧值 +25 个百分点并夹到上限（115→140、90→115、130→140），写完打标记，
     * 之后用户自己调的档位不再被覆盖。为什么不直接无条件写 140：那会抹掉刻意的选择。
     */
    private fun migrateUiScale(p: android.content.SharedPreferences): Int {
        val key = "ui_scale_percent"
        val raw = p.getInt(key, VrSettings.UI_SCALE_DEFAULT)
        val bump = raw + 25
        if (p.getBoolean("ui_scale_bumped_v3", false)) {
            return raw.coerceIn(VrSettings.UI_SCALE_MIN, VrSettings.UI_SCALE_MAX)
        }
        val next = bump.coerceIn(VrSettings.UI_SCALE_MIN, VrSettings.UI_SCALE_MAX)
        p.edit().putInt(key, next).putBoolean("ui_scale_bumped_v3", true).apply()
        return next
    }

    /** 2.9.6：档位吸附 —— [VrSettings.stepOf] 就是「最近一档」那张表，不另写一份。 */
    private fun nearestStep(raw: Int, steps: IntArray): Int = steps[VrSettings.stepOf(steps, raw)]

    /**
     * 2.5.1-alpha10 迁移：老安装存的是 `screen_width_percent`（80~250）。
     * 新值优先；没有新值但**有旧值**时按等效横张角折算到最近一档；
     * 两者都没有（全新安装）就用默认 90°。
     */
    private fun legacyScreenSpan(p: android.content.SharedPreferences): Int {
        p.getInt("screen_span_deg", -1).takeIf { it in VrSettings.SCREEN_SPAN_STEPS }?.let { return it }
        if (!p.contains("screen_width_percent")) return VrSettings.SCREEN_SPAN_DEFAULT
        val old = p.getInt("screen_width_percent", 100)
        return ProjectionMesh.spanOfLegacyPercent(old)
    }

    /** 旧暗场档（>110%）继承「曲面」；旧影院档继承「平面」，保住厅。 */
    private fun legacyScreenCurved(p: android.content.SharedPreferences): Boolean {
        if (p.contains("screen_curved")) return p.getBoolean("screen_curved", VrSettings.SCREEN_CURVE_DEFAULT)
        if (!p.contains("screen_width_percent")) return VrSettings.SCREEN_CURVE_DEFAULT
        return p.getInt("screen_width_percent", 100) > 110
    }

    private fun legacyIpdHalf(): Int {
        if (!prefs.contains("ipd_mm")) return VrSettings.IPD_DEFAULT_HALF
        val oldMm = prefs.getInt("ipd_mm", 62)
        return VrSettings.ipdHalfOf(oldMm.toFloat())
    }

    fun update(transform: (VrSettings) -> VrSettings): VrSettings {
        // 2.10.5：**先重读 prefs，再改、再写**。
        //
        // 原来这里是 `transform(current)` —— `current` 是本实例上一次见到的那份快照。
        // 设置页和 VR 各有一个 SettingsRepository 实例（各自 new、各自 load），
        // VR 里把 `vrBrightness` 调到 40 并落盘之后，回到设置页的那个实例手里还攥着
        // 进 VR 之前的整份快照（vrBrightness = 100）；这一页只要动任何一项
        // （哪怕只是开页时同步一次系统音量），`update` 就会把**整份**旧快照写回 prefs，
        // 把刚调好的 VR 亮度悄悄改回 100 —— 用户看到的就是「VR 里的亮度没记住」。
        //
        // 修法不是「写完再同步另一个实例」（那只是把窗口缩小到一个时序），而是让写入
        // 永远以磁盘上的最新值为基线：每次 update 先 load 一遍，`transform` 拿到的是
        // 真实现状，没被这次改动的字段原样保持最新值。设置变更频率是「人手一下」，
        // 多读几十个 key 的代价可以忽略。
        current = transform(load())
        val next = current
        prefs.edit()
            .putLong("gaze_ms_v2", next.gazeDurationMs)
            .putBoolean("auto_next", next.autoNext)
            .putBoolean("auto_fade", next.autoFade)
            .putBoolean("gesture_shake_page", next.shakePage)
            .putBoolean("gesture_nod_play", next.nodPlay)
            .putBoolean("gesture_nod_confirm", next.nodConfirmFormat)
            // 迁移完成即删除旧总闸：留着会被以后「读不到新值就回落」的代码误读。
            .remove("gestures")
            .putInt("vr_brightness", next.vrBrightness)
            .putInt("volume", next.volume)
            .putInt("ipd_half_mm", next.ipdHalfMm)
            // 迁移完成后不再保留旧 key：否则它永远躺在那里，
            // 以后任何「读不到新值就回落」的代码都会拿到过时的整数 mm。
            .remove("ipd_mm")
            .putBoolean("lock_view", next.lockView)
            .putBoolean("subtitles", next.subtitlesEnabled)
            .putBoolean("cursor", next.cursorEnabled)
            .putBoolean("wake_zone", next.wakeZoneEnabled)
            .putBoolean("spatial_audio", next.spatialAudio)
            // V2.44：两个旧方向开关键一并清掉，避免旧安装的残留值被以后的代码误读。
            .remove("flip_vertical")
            .remove("invert_pitch")
            .putLong("align_countdown_ms", next.alignCountdownMs)
            .putString("trigger_click", next.clickBinding.name)
            .putString("trigger_double", next.doubleBinding.name)
            .putString("trigger_long", next.longBinding.name)
            .putInt("ui_scale_percent", next.uiScalePercent)
            .putInt("ui_font_percent", next.uiFontPercent)
            .putInt("ui_opacity_percent", next.uiOpacityPercent)
            .putInt("seek_step_seconds", next.seekStepSeconds)
            .putInt("screen_span_deg", next.screenSpanDeg)
            .putBoolean("screen_curved", next.screenCurved)
            .putInt("environment_index", next.environment)
            .putInt("pano_index", next.panoIndex)
            // 迁移完成后删掉旧 key：留着会被以后任何「读不到新值就回落」的代码误读。
            .remove("screen_width_percent")
            .putInt("content_scale_percent", next.contentScalePercent)
            .putInt("fisheye_fov_deg", next.fisheyeFovDeg)
            .putInt("fisheye_circle_percent", next.fisheyeCirclePercent)
            .putBoolean("fisheye_full_frame", next.fisheyeFullFrame)
            .putString("subtitle_track", next.subtitleTrack)
            .putInt("subtitle_size", next.subtitleSizeIndex)
            .putInt("subtitle_color", next.subtitleColorIndex)
            .putInt("subtitle_bg", next.subtitleBgIndex)
            .putInt("subtitle_pos", next.subtitlePosIndex)
            .putInt("subtitle_delay_ms", next.subtitleDelayMs)
            .putInt("playback_speed_index", next.speedIndex)
            .putInt("library_sort_index", next.librarySortIndex)
            .putInt("library_view", next.libraryView)
            // 2.10.5：手机页的「App 亮度 / 跟随系统亮度」已删，这两个旧 key 一并清掉 ——
            // 留着会被以后任何「读不到新值就回落」的代码误读（同 `screen_width_percent`）。
            .remove("brightness")
            .remove("follow_system_brightness")
            .apply()
        return next
    }
}