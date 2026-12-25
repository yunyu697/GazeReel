package com.gazereel.vr.ui

import com.gazereel.vr.core.Refusal
import com.gazereel.vr.core.StereoLayout
import com.gazereel.vr.core.TriggerBinding
import com.gazereel.vr.core.VrFormat
import com.gazereel.vr.data.db.MediaItemEntity
import com.gazereel.vr.data.db.PlayProgressEntity
import com.gazereel.vr.player.SubtitleCue
import com.gazereel.vr.render.Environment
import com.gazereel.vr.render.PanoSky
import com.gazereel.vr.render.ProjectionMesh
import java.util.Locale
import kotlin.math.roundToInt

/** PRD 4.5：主状态为片库 / 播放，格式确认与设置为覆盖浮层。 */
enum class VrScreen { LIBRARY, PLAYER }

enum class VrOverlay {
    NONE,
    FORMAT,
    SETTINGS,

    /** 2.5.1-alpha18：片库检索层（筛选 + 排序），从片库左栏进。 */
    FILTER,

    /** 2.5.0-alpha2：控制台「字幕轨」——选哪一条。 */
    SUBTITLE_TRACK,

    /** 2.5.0-alpha2：设置「字幕样式」——长什么样。 */
    SUBTITLE_STYLE;

    /** 是不是「字幕」这一层（两页共用一套返回语义，退出后回到原来的界面）。 */
    val isSubtitle: Boolean get() = this == SUBTITLE_TRACK || this == SUBTITLE_STYLE
}

/**
 * 2.5.1-alpha18：片库检索 = **档位化筛选**，不是文字搜索。
 *
 * 纸盒里没有键盘，也没有指针：唯一输入是「看住一个目标 1.2 秒」。文字检索在凝视下
 * 每输一个词要压 5–10 次，而片库里的名字本来就长这样 —— `VID_20260712_143022.mp4`、
 * `GOPR0231.MP4` —— 首字母几乎全同，输了也筛不出东西。所以这里给的是用户真正
 * 记得住的三件事：**什么时候拍的 / 多长 / 怎么排**。
 *
 * 时间与长度是**视图状态、不落盘**：昨天筛过「今天」，今天再进 VR 只会看到一个空片库，
 * 而空片库在这个工程里已经踩过一次坑（DT-267：空库把人锁在里面）。排序是偏好、
 * 落盘（[VrSettings.librarySortIndex]）——「我习惯最新在前」不该每次重选。
 *
 * 目标数说明：这一层 4 + 4 + 3 = 11 格 + 2 个底栏按钮，超过「单屏 ≤9」那条。
 * 那条是给**控制台**定的（并列的 11 个动作，误触代价是跳错位置）；这一层是一张
 * **表单**，三个维度各占一行、从上往下扫，每格 184×56px ≈ 11°×3.8°，没有「找」的成本。
 * 不照搬 ≤9 是因为按 ≤9 砍维度，砍掉的恰好是用户唯一能用来找片子的东西。
 */
data class LibraryFilter(
    /** 0 全部 / 1 今天 / 2 本周 / 3 本月。 */
    val timeIndex: Int = 0,
    /** 0 全部 / 1 短视频 / 2 中段 / 3 长片。 */
    val lengthIndex: Int = 0
) {
    val isDefault: Boolean get() = timeIndex == 0 && lengthIndex == 0

    /**
     * 长度分界：60 秒以内图书馆的「短视频」、10 分钟以上「长片」。
     *
     * `ms <= 0` = **不知道多长**（SMB / WebDAV 不读文件头就不知道）。这种片子不进任何
     * 具体长度档——「1–10 分钟」里混进一条片长未知的，看起来就是筛坏了；但它也不能
     * 因此消失，所以只在「全部长度」里出现，并且 [unknownLengthCount] 让界面上把
     * 「另 N 部片长未知」直接写出来。藏起来和假装知道，两个都不行。
     */
    private fun inLengthBucket(ms: Long): Boolean = when {
        lengthIndex == 0 -> true
        ms <= 0L -> false
        lengthIndex == 1 -> ms < 60_000L
        lengthIndex == 2 -> ms in 60_000L..600_000L
        lengthIndex == 3 -> ms > 600_000L
        else -> true
    }

    /** 片长未知的条数（筛选层要写在命中数旁边，否则用户以为筛丢了片子）。 */
    fun unknownLengthCount(items: List<MediaItemEntity>): Int = items.count { it.durationMs <= 0L }

    /**
     * 时间桶按**本地日历**算，不是「now − 24h」。
     * 「今天」在凌晨 1 点必须只剩 1 小时的内容，用滚动窗口会混进昨天的片子。
     */
    private fun timeFloor(nowMs: Long): Long {
        val cal = java.util.Calendar.getInstance().apply {
            timeInMillis = nowMs
            set(java.util.Calendar.HOUR_OF_DAY, 0)
            set(java.util.Calendar.MINUTE, 0)
            set(java.util.Calendar.SECOND, 0)
            set(java.util.Calendar.MILLISECOND, 0)
        }
        return when (timeIndex) {
            1 -> cal.timeInMillis
            2 -> {
                // 周一为一周之首（与国内日历一致）；Calendar 的 FIRST_DAY_OF_WEEK 依赖 Locale，
                // 不能信，这里按「今天是周几」自己退。
                val dow = (cal.get(java.util.Calendar.DAY_OF_WEEK) + 5) % 7   // 周一 = 0
                cal.timeInMillis - dow * 86_400_000L
            }
            3 -> {
                cal.set(java.util.Calendar.DAY_OF_MONTH, 1)
                cal.timeInMillis
            }
            else -> 0L
        }
    }

    /** 筛选 + 排序一次做完。排序在**已筛过**的集合上做，页码才不会指向被筛掉的项。 */
    fun applyTo(
        items: List<MediaItemEntity>,
        sortIndex: Int,
        nowMs: Long = System.currentTimeMillis()
    ): List<MediaItemEntity> {
        val floor = timeFloor(nowMs)
        val filtered = if (isDefault) items else items.filter { item ->
            // mtime <= 0 = 不知道什么时候的，同样不参与时间桶（理由同 [inLengthBucket]）。
            inLengthBucket(item.durationMs) && (floor == 0L || item.mtime <= 0L || item.mtime >= floor)
        }
        // sortedByDescending 是稳定排序：键相同时保留传进来的文件名顺序 ——
        // 那正是 alpha35 定的默认序，排序切换不该把「同一天拍的一批」打乱。
        return when (sortIndex) {
            1 -> filtered.sortedByDescending { it.mtime }
            2 -> filtered.sortedByDescending { it.durationMs }
            else -> filtered
        }
    }

    /**
     * 只数、不建表：检索层每帧都要显示「命中 n / 总数」，
     * 走 [applyTo] 会每帧复制 + 排序一遍整库（几千条），而这一行只要一个数。
     */
    fun countIn(items: List<MediaItemEntity>, nowMs: Long = System.currentTimeMillis()): Int {
        if (isDefault) return items.size
        val floor = timeFloor(nowMs)
        return items.count { item ->
            inLengthBucket(item.durationMs) && (floor == 0L || item.mtime <= 0L || item.mtime >= floor)
        }
    }

    fun timeLabel(): String = TIME_LABELS[timeIndex.coerceIn(0, TIME_LABELS.lastIndex)]
    fun lengthLabel(): String = LENGTH_LABELS[lengthIndex.coerceIn(0, LENGTH_LABELS.lastIndex)]

    /** 片库标题副行用的一句话；全默认时返回 null，副行就不提筛选。 */
    fun summary(): String? {
        if (isDefault) return null
        val parts = buildList {
            if (timeIndex != 0) add(timeLabel())
            if (lengthIndex != 0) add(lengthLabel())
        }
        return parts.joinToString(" · ")
    }

    companion object {
        val TIME_LABELS = arrayOf("全部时间", "今天", "本周", "本月")
        val LENGTH_LABELS = arrayOf("全部长度", "短视频", "1–10 分钟", "长片")
    }
}

/** 戴镜状态下可改的全部参数（PRD 4.4 设置浮层 / FR-12）。 */
data class VrSettings(
    // 2026-12-09：1200 → 900。稿 `GazeReel-界面.html:1795` 的蓄力是
    // `p = Math.min(1, (now - t0) / 900)`，屏上「凝视时长」也是 900 ms 那一档。
    // 代码里 1.2 秒是自定的，不是确认过的口径。
    val gazeDurationMs: Long = 900L,
    val autoNext: Boolean = true,
    val autoFade: Boolean = true,
    /**
     * V2.5：手势拆成三个独立开关，不再是一个总闸。
     *
     * 原来只有 `gestures` 一个布尔值，结果是想关「片库里随便扭头就翻页」的人
     * 连「点头暂停」一起失去；反过来想留点头的人只能忍着误翻页。
     * 三个动作在真机上误触率完全不同，必须能分开关。
     *
     * - [shakePage]：片库里摇头 ≥15° = 下一页（播放页本来就不响应）
     * - [nodPlay]：播放页点头 ≥16° = 播放 / 暂停
     * - [nodConfirmFormat]：格式浮层里点头 = 采用建议格式
     */
    val shakePage: Boolean = true,
    val nodPlay: Boolean = true,
    val nodConfirmFormat: Boolean = true,
    /**
     * 手机设置页「App 亮度」的档位值。
     *
     * 2.9.11 起这一份**只管手机界面**（设置对话框自己的窗口）。VR 里那份见 [vrBrightness]：
     * 两处窗口的可见条件完全不同，共用一个值必然互相踩。
     */
    val brightness: Int = 70,
    /**
     * 2.9.11：**VR 内亮度**，默认满档 100。
     *
     * 为什么不跟随系统：手机放进 Cardboard 后，环境光传感器被盒子挡住，系统自动亮度会把
     * 屏幕压到很低 —— 抬手看不到、画面发灰，而用户没有任何办法在 VR 里跳系统设置去改。
     * 所以 VR 期间由 App 钉住一个自己选的亮度（`window.screenBrightness`，不是系统设置），
     * 进 VR 立刻接管，退出（`onPause`）立刻交还。用户原话：「放进纸盒之后系统亮度会自动降低，
     * 而低亮度会使得 VR 内的体验非常不好」。
     */
    val vrBrightness: Int = VR_BRIGHTNESS_DEFAULT,
    /**
     * 2.9.10：**是否跟随系统亮度**（默认跟随）。
     *
     * 2.9.1 只在系统自动亮度时不接管窗口，但界面仍把「读数」画在那根滑块上 ——
     * 于是出现「滑块 70%、屏幕 40%」「打开设置突然变亮」这类自相矛盾的画面。
     * 把两件事拆成两个控件：跟随时本 App **完全不写**窗口亮度（`-1f` 交还系统），
     * 关掉之后 [brightness] 才真正作用于本 App 窗口，退出即恢复系统值。
     */
    val followSystemBrightness: Boolean = true,
    val volume: Int = 75,
    /**
     * V2.33 / B13：瞳距的**唯一真相源**，单位是 0.5mm。
     *
     * 原来存的是整数 mm，只能 2mm 一跳，粗调与微调没有共同落点；
     * 改成半毫米整数后，粗调 4 个单位（2.0mm）与微调 1 个单位（0.5mm）
     * 直接叠加到同一个值上，既能一步跨到大致范围，也能修到 0.5mm。
     * 持久化从 `ipd_mm` 迁移到 `ipd_half_mm`，见 SettingsRepository。
     */
    val ipdHalfMm: Int = IPD_DEFAULT_HALF,
    val consoleTimeoutMs: Long = 8_000L,
    val lockView: Boolean = false,
    val subtitlesEnabled: Boolean = true,
    /**
     * V2.14：视线光标（准星）开关。
     * 真机反馈「没有光标很难定位，经常要靠触发临近的按钮去猜」，
     * 但纯看片时画面正中多一个点也烦，所以做成可关、且控制台收起时自动不画。
     */
    /** 稿里 .swt（虚拟光标）不带 data-on：默认关，不用光标就不该画它。 */
    val cursorEnabled: Boolean = false,
    /**
     * 18:5x：播放页的「凝视唤出控制台」热区开关。
     *
     * 它是一块**看不见的**可交互区（视觉只在悬停时出现一条细线），
     * 而用户看片时本来就会长时间盯着画面上下缘 —— 所以必须能关。
     * 关掉后 `drawConsoleWakeHint` **连命中区都不注册**：只藏视觉、判定还在，
     * 等于「看不见却仍会误触发」，比不做开关更糟。
     *
     * 关掉不影响触发键单击唤出控制台（`TriggerDispatcher` 那条近路仍然有效）。
     */
    val wakeZoneEnabled: Boolean = true,
    /**
     * 2.5.1-alpha15：**固定声场的空间音频**（visionOS 清单第 4 条）。
     *
     * 默认开：设备支持时戴上就该是「影院在正前方」，不该先去设置里找开关。
     * 设备不支持（API < 33 / 模拟器 / 无支持的输出）时由 [com.gazereel.vr.player.SpatialAudio]
     * 回读成 false，设置页直说「本机不支持」——「设了但没生效」不能靠用户自己发现。
     *
     * 只做固定声场：不做头追（纸盒无 6DoF），也不接管音轨与解码。
     */
    val spatialAudio: Boolean = SPATIAL_AUDIO_DEFAULT,
    // V2.44：原「抬头方向」开关整段删除。alpha39 起方向由官方 Cardboard SDK
    // 的 HeadTracker 姿态与 HeadSpace 的唯一转置约定保证，不是用户拨出来的。
    // alpha24–alpha30 四轮开关全是在错误坐标系里打补丁，越拨越坏，不再留字段。
    /**
     * V2.38：重定「正前方」的倒计时时长（毫秒）。
     *
     * 用户要「在限定时间内调整并稳定姿态」，这个「限定时间」得能调：
     * 10 秒对多数人刚好（摆好 + 停住），躺下再找角度的人可能想给 15 秒，
     * 已经摆好只想确认的人想给 5 秒。手机端设置里以秒为单位加减。
     */
    val alignCountdownMs: Long = 3_000L,

    /**
     * 2.5.0-alpha11：触发键三种手势各绑什么。
     *
     * 纸盒里只有一块触控片，单击 / 双击 / 长按是它全部的表达力，所以绑什么交给用户。
     * 默认值就是最常用的三件事：单击叫控制台、双击重定中心、长按返回。
     *
     * 破坏性动作（返回 / 退出 VR）只允许出现在 [longBinding] 上；读取时由
     * [TriggerBinding.parse] 兜住，写的时候由设置页的候选表兜住。
     */
    val clickBinding: TriggerBinding = TriggerBinding.DEFAULT_CLICK,
    val doubleBinding: TriggerBinding = TriggerBinding.DEFAULT_DOUBLE,
    val longBinding: TriggerBinding = TriggerBinding.DEFAULT_LONG,

    /**
     * alpha43：UI 整体缩放（百分比）。真机反馈「UI 有点小，看清文字非常费劲」。
     *
     * 实现不是改 1024×512 画布里的像素，而是把 UI 平面的**物理尺寸**乘这个比例
     * （见 `VrUiLayer.panelSpec`）。这样每个画布像素在视野里占的角度等比变大，
     * 所有硬编码坐标、`GazeTarget.rect` 都不用动；`gazePoint()` 用同一份
     * `spec.width/height` 反算落点，命中判定自动跟着缩放。
     */
    val uiScalePercent: Int = UI_SCALE_DEFAULT,

    /**
     * 2.9.6：**字阶档**（百分比）。与 [uiScalePercent] 是两个不同的题目，不要混：
     * - 界面大小改的是「面板在眼前占多大」（物理尺寸整块缩放，命中跟着走）；
     * - 字号改的是「同一块面板里，字相对占多大」（只乘 [com.gazereel.vr.render.VrType]
     *   那六档令牌，行高/间距不动）。
     *
     * 为什么两件事都要有：面板推到 180% 时字确实大了，但边也被推出视场；反过来，只想让
     * 字大一点而不想画面变挤，就只能动令牌。片库卡片/海报/列表内部的字走 `LIB_FS_*`，
     * 不跟这一档 —— 那几处的字号是用户明确说过「没问题」的。
     */
    val uiFontPercent: Int = UI_FONT_DEFAULT,

    /**
     * 2.9.6：**界面透明度**（百分比）。只乘「面」的 alpha（面板 veil、卡片底、浮层底），
     * 文字保持满不透明 —— 降到 76% 时背后画面能看见在动，白字仍按原对比读得到。
     */
    val uiOpacityPercent: Int = UI_OPACITY_DEFAULT,

    /** alpha43：控制台「前进 / 后退」一次跳多少秒。真机上 60 秒不一定合用。 */
    val seekStepSeconds: Int = SEEK_STEP_DEFAULT,

    /**
     * 2.5.1-alpha10：**2D 银幕的等效横张角**（°）。
     *
     * alpha9 及以前这里是「宽度百分比」（80~250%），相对一块 5.4 米的基准幕。
     * 用户指出这条路走不通：百分比既不描述画面在眼前占多大，也没法描述弧面 ——
     * 而「继续加档」到 250% 只是把平面幕的透视拉伸推到 107°。
     * 现在档位就是眼睛能量出来的角度（70 / 90 / 110 / 130），距离恒 5 米、16:9 恒定，
     * 尺寸由 `ProjectionMesh` 现算；中心高度也由它按「地板 + 半高 + 墙裙」推导。
     */
    val screenSpanDeg: Int = SCREEN_SPAN_DEFAULT,

    /**
     * 2.5.1-alpha10：**幕面形态**（平面 / 曲面），只有一档曲率，不是连续滑杆。
     *
     * 曲率不是独立参数：曲面幕的圆心固定在眼睛（半径 = 观看距离），
     * 所以「曲率」由张角唯一决定，用户只剩「要不要曲面」这一个决定。
     * 两档对应两种意图，一般用户各取所需：
     * - 平面（默认关）：幕挂在厅里，有幕框与侧幕，像坐在影院；
     * - 曲面：厅整组收掉，画面绕着眼球铺开，边缘不再被透视拉长。
     */
    val screenCurved: Boolean = SCREEN_CURVE_DEFAULT,

    /**
     * 2.5.1-alpha14：**环境变体**（0 影院 / 1 暗室 / 2 夜露天台）。
     *
     * 存序号不存名字：名字给界面看（[Environment.label]，唯一真相源在渲染层），
     * 序号给渲染层选几何。读到越界值一律夹回合法序号 —— 以后删掉一档时，
     * 旧安装里那个已经不存在的序号不能把预览变成黑屏。
     *
     * 2.5.2-alpha1：**这个序号是「偏好」，不是「现在看到的东西」**。厅收起时
     *（曲面，或平面幕超过 [ROOM_MAX_SPAN_DEG]）背景只能是全景，界面要显示 [envInView]
     * 而不是这一项 —— 否则卡片写着「影院」、背后却是全景，用户没法判断自己点的是什么。
     * 存下来的偏好保留着：把幕展平收窄回 70° 以内，影厅回来，影院也就回来了。
     */
    val environment: Int = ENVIRONMENT_DEFAULT,

    /**
     * 2.5.1-alpha29：**内置全景图序号**。只在 [environment] = 全景 时生效：
     * 设置页第 1 页环境卡右边多一张「全景图」，点一下在 [PanoSky.PANOS] 里轮换。
     *
     * 不做用户上传（用户 2026-12-07 明确否掉）：全景是环境底，不是片源，
     * 让用户塞一张自己的图进来，等于把这个档位变成第二个相册。序号表随包发，
     * 以后加图只需往后追加，旧安装存下的序号仍然指向原来那张。
     */
    val panoIndex: Int = PANO_DEFAULT,

    /**
     * 18:2x：**球面内容缩放**（%，数字变焦）。只对 180/220/270/360 生效，
     * 2D 恒传 1.0 —— 那边已经由银幕宽度调张角，叠两层会互相打架。
     * <100 档是「推远」，边缘会有极轻微拉伸（片源没有画面外内容）。
     */
    val contentScalePercent: Int = CONTENT_SCALE_DEFAULT,

    /**
     * 19:0x：**鱼眼张角**（°）。这是镜头的属性、不是片子的属性，所以放全局设置，
     * 不跟 `VrFormat` 一起按片记忆 —— 同一支 MKX200 拍的所有片子都是 200°。
     * 只对 `Projection.FISHEYE` 的片源生效，其它投影读都不读。
     */
    val fisheyeFovDeg: Int = FISHEYE_FOV_DEFAULT,

    /**
     * 19:0x：**鱼眼画面圆大小**（%）。圆没占满整幅时（黑边裁切、相机机内裁切），
     * 采样半径要按比例缩，否则会把圆外的黑边也卷进画面。
     * 只往小调（≤100）：圆比画面还大的情况是裁切，靠张角补偿，不是靠这个。
     */
    val fisheyeCirclePercent: Int = FISHEYE_CIRCLE_DEFAULT,

    /**
     * 19:2x：**鱼眼全画幅**（圆超出画幅、四角也被影像填满）。
     *
     * 与 [fisheyeCirclePercent] 是互斥的两种画幅形态，不是两个可叠加的旋钮：
     * - 关（默认）：画幅里能看见**完整的圆**，圆外是黑边/机身框 —— 网格是圆盘，
     *   采样只取圆内，圆外不生成几何；
     * - 开：圆大到被画幅**切掉四角**，整幅都是画面 —— 网格要改成铺满的矩形，
     *   半径按**半对角线**归一（四角正好 r=1），否则按圆盘铺会在四角留黑、
     *   边缘把像素拉成条纹。
     *
     * 大多数消费级鱼眼（VR180 相机、MKX / VRCA 的圆图）属于前者；
     * 单反/微单上装鱼眼镜头、机内裁成 16:9 或 3:2 的片子属于后者。
     */
    val fisheyeFullFrame: Boolean = false,

    /**
     * 2.5.0-alpha2：字幕拆成「轨」与「样式」两条路。
     *
     * 控制台的「字幕轨」选**哪一条**（自动 / 外挂 srt / 外挂 vtt / 关）；
     * 设置里的「字幕样式」管**长什么样**。两处不重复同一个开关。
     * `AUTO` = 沿用 PRD 的顺序（同名 .srt 优先，其次 .vtt）。
     */
    val subtitleTrack: String = SUBTITLE_TRACK_AUTO,
    /** 字号三档（小 / 中 / 大），存档号而不是倍率，改算法时旧值仍有效。 */
    val subtitleSizeIndex: Int = 1,
    /** 颜色三档（白 / 暖白 / 黄）。 */
    val subtitleColorIndex: Int = 0,
    /** 底衬三档（无 / 半透 / 实底）。 */
    val subtitleBgIndex: Int = 1,
    /** 位置三档（下 1/4 / 下 1/8 / 居中）。 */
    val subtitlePosIndex: Int = 0,

    /**
     * 2.5.0-alpha8：字幕整体时间偏移，单位毫秒，正数 = 字幕**推后**。
     *
     * 为什么必须有它：外挂字幕与片源的帧率/版本经常差一截（23.976 与 25 的片源混用、
     * 蓝光与 WEB 版剪辑不同），表现为「字幕总是比说话早半秒」。这不是片源坏了，
     * 是两条时间轴对不齐 —— 用户唯一能做的就是把字幕整体挪一下。
     *
     * 步长 500ms、上限 ±5s：小于 0.5s 的差异人耳也分不清，超过 5s 基本是拿错了字幕文件。
     */
    val subtitleDelayMs: Int = 0,

    /**
     * 2.5.1-alpha11：**播放倍速**的档号（不是倍率）。
     *
     * 存档号而不是 `Float`：0.75 / 1.0 / 1.25 / 1.5 / 2.0 都是有限小数没错，但
     * 存档是会写坏的（浮点序列化、以后加档），存 "1.25" 读到 1.2499999 就永远
     * 匹配不上任何档。档号是整数，越界了就夹回合法范围，坏值不会变成一份
     * 「界面上显示 1.25×、播放器按 1.2499 走」的两套真相。
     */
    val speedIndex: Int = SPEED_DEFAULT_INDEX,

    /**
     * 2.5.1-alpha18：片库排序档号（落盘）。
     *
     * 0 = **文件名升序**，就是 alpha35 定的默认序，不能改：产品本体是相机/手机片段，
     * 用户靠「文件名连不连得上」找东西，而 `VID_20260712_143022` 这个名字本身就带时序。
     * 1 = 最近修改在前（刚拍的先看到）；2 = 时长最长在前（找正片，不找零碎片段）。
     *
     * 存档号不存枚举名：以后加档、删档都不会让旧安装读到一个不认识的字符串。
     */
    val librarySortIndex: Int = LIBRARY_SORT_DEFAULT,

    /**
     * 2.5.5-alpha8：片库视图档（落盘），见 [LIBRARY_VIEW_GRID] / [LIBRARY_VIEW_LIST] /
     * [LIBRARY_VIEW_POSTER]。进 VR 时由协调器回填到 `libraryList` / `libraryPoster`。
     */
    val libraryView: Int = LIBRARY_VIEW_DEFAULT
) {
    /**
     * 2.5.2-alpha13：**这一刻真正在用的环境档**。
     *
     * alpha13 之前这里还要判「厅在不在」：曲面 / 平面幕 >70° 时程序化房间装不进去，
     * 背景只能退回全景，于是卡片值也得跟着写成全景。四档改成摄影全景之后
     * 「厅」这个概念不存在了 —— 任何幕型都是「幕浮在一张全景里」，档位与画面一一对应，
     * 这里就退化成直接读存值（保留这个派生量是因为渲染层、卡片、日志都在读它）。
     */
    val envInView: Environment
        get() = Environment.of(environment)

    /** 米制毫米，供渲染层每帧读取；不另存，避免两套数值打架。 */
    val ipdMm: Float get() = ipdHalfMm / 2f

    companion object {
        /**
         * V2.11 立档位制，2.5.0-alpha2 改 10 档并与系统刻度对齐。
         *
         * 旧版 5 档存的是 0/25/50/75/100，跟系统音量（15 刻度）对不上：
         * 界面显示「4 / 5」，系统里其实是 5/15 ≈ 33%，两个真相源。
         * 现在**档位即系统刻度**：档 4 = 44% ≈ 系统 7/15，`setStreamVolume` 写的是同一份值。
         *
         * 百分比取整到整数档（11 / 22 / 33 …），不是 10 的倍数 —— 10 等分 100 会出现
         * 90 / 100 末尾两档只差 10%，而开头 0→11 又跨得太大，改成等分后每档都是 1/9。
         */
        val VOLUME_STEPS = intArrayOf(0, 11, 22, 33, 44, 56, 67, 78, 89, 100)

        /**
         * 2.5.0-alpha2：亮度 3 档（暗/标准/亮）→ 10 档 10%…100%。
         *
         * 亮度不是系统亮度，只压视频层的 `uBrightness`（见 `VrRenderer`），
         * 所以不存在「退出后手机变暗」的问题；10 档是为了和音量同一套手感，
         * 也为了在暗片 / 亮片之间能细调。
         */
        val BRIGHTNESS_STEPS = intArrayOf(10, 20, 30, 40, 50, 60, 70, 80, 90, 100)

        /**
         * 2.9.11：VR 内亮度的默认档 = 满档。
         *
         * 盒子里环境光被挡，系统自动亮度往往把屏幕压到最低；新装的用户第一次戴上就得看见
         * 一块够亮的画面，不该先去摸浮条。之后按用户自己调的那一档记住（`vr_brightness`）。
         */
        const val VR_BRIGHTNESS_DEFAULT = 100

        /** 系统音乐流的刻度上限（`AudioManager` 的 max 一般就是 15）。 */
        const val SYSTEM_VOLUME_MAX = 15

        /**
         * 系统刻度 → 档号（四舍五入）。系统值变了（侧键 / 耳机 / 别的 App）要能落到档上。
         * 返回 0..[VOLUME_STEPS].lastIndex。
         */
        fun levelOfSystemVolume(level: Int, max: Int = SYSTEM_VOLUME_MAX): Int {
            if (max <= 0) return VOLUME_STEPS.lastIndex
            val ratio = level.toFloat() / max
            return (ratio * VOLUME_STEPS.lastIndex).roundToInt()
                .coerceIn(0, VOLUME_STEPS.lastIndex)
        }

        /** 档号 → 系统刻度。写回系统时用它，保证「档 9 = 满格」。 */
        fun systemVolumeOfLevel(level: Int, max: Int = SYSTEM_VOLUME_MAX): Int =
            (level.toFloat() / VOLUME_STEPS.lastIndex * max).roundToInt()
                .coerceIn(0, max)

        /** 「6 / 10」这种**档位**文案；不再显示百分比，避免与系统刻度打架。 */
        fun levelLabel(level: Int): String = "${level + 1} / ${VOLUME_STEPS.size}"

        // B13：50.0–75.0mm，覆盖成人与儿童纸盒的常见范围。
        const val IPD_MIN_HALF = 100
        const val IPD_MAX_HALF = 150
        const val IPD_DEFAULT_HALF = 124      // 62.0mm
        const val IPD_COARSE_HALF = 4         // 2.0mm / 步，全程 13 步
        const val IPD_FINE_HALF = 1           // 0.5mm / 步

        /** V2.38：重定倒计时的范围。3 秒是「已经摆好了，只想确认」的下限。 */
        const val ALIGN_MIN_MS = 3_000L
        const val ALIGN_MAX_MS = 20_000L
        /** 稿 `data-lv="3 秒;5 秒;8 秒"`：三档，不逐秒加（用户明确拒绝「VR 内大量档位」）。 */
        val ALIGN_STEPS_MS = longArrayOf(3_000L, 5_000L, 8_000L)
        /** 落在哪一档；旧存储里的 6/7/9… 秒就近吸附到第一档。 */
        /** 就近吸附：3–5 秒之间落 3 档、5–6.5 秒之间落 5 档，旧存的 6/7/9/10 秒都能落位。 */
        fun nearestAlignStep(ms: Long): Int =
            ALIGN_STEPS_MS.indices.minByOrNull { kotlin.math.abs(ALIGN_STEPS_MS[it] - ms) } ?: 0

        fun alignStepOf(ms: Long): Int =
            ALIGN_STEPS_MS.indexOfFirst { it == ms }.takeIf { it >= 0 } ?: nearestAlignStep(ms)

        // ── alpha43：UI 缩放 ────────────────────────────────────────────
        /**
         * 缩放档位（%）。上限 140% 是**视场约束**，不是随便定的：片库平面
         * 2.4m × 1.4 = 3.36m，放在 2m 外横向 79.9°，再放大边缘会被纸盒裁掉。
         *
         * 2.5.2-alpha3：默认从 115% 提到 140%（= 上限）。实机反馈「UI 有些小」，
         * 115% 时 1 画布 px 只有 0.0674°，正文 21px≈1.42°、片库行名 20px≈0.87°
         * —— 都低于 VR 里 1.5°/1.0° 的舒适线。140% 下变成 0.078°/px，
         * 同样字号直接大 15.7%，且这是不裁边的最后一档，再大就得改面板几何。
         *
         * 2026-12-10：七档收到三档（115/130/140）。140 保留 —— 它是实机反馈后定的
         * 「不裁边最后一档」，收掉等于把字改小；砍掉的是 90/100/110/120 这些凑数档。
         *
         * 2.8.8：用户要求上限再往上走，加 155 / 170 / 180 三档。**代价写在这里，不藏**：
         * 140% 已经是「横向 79.9°、不裁边」的位置，140 以上每多 10% 就把面板边多推出
         * 视场约 5°。155 只在视场边缘擦掉一点留白，170/180 会切到面板两侧内容 —
         * 这两档给「宁可看不见边，也要把字放大」的场景，不会替用户默认选上（默认仍是 140）。
         * 真要 140 以上也不裁边，只能改面板几何（1024×576 画布里放更大的字），
         * 那是重排版，不是调一个倍数能解决的。
         */
        val UI_SCALE_STEPS = intArrayOf(115, 130, 140, 155, 170, 180)
        const val UI_SCALE_DEFAULT = 140
        const val UI_SCALE_MIN = 115
        const val UI_SCALE_MAX = 180

        // ── 2.9.6：字阶档 / 界面透明度档 ─────────────────────────────────
        /**
         * 字号档：**4 档、±20% 以内**。
         *
         * 用户原话「范围做成几档就可以了，范围太大了也没什么用」。上限 120% 不是随手截的：
         * 设置页行高 108、段选胶囊 44，正文 28 × 120% = 34 在 44 高的胶囊里上下各留 5px，
         * 再往上就到 36+，胶囊里的字会先贴边；要更大的字该动行高与胶囊，不是把倍数推上去。
         * 95% 只给「嫌挤、想一屏多看一行」的人，不超过一档，避免把字缩回 2.8.8 之前的观感。
         */
        val UI_FONT_STEPS = intArrayOf(95, 100, 110, 120)
        const val UI_FONT_DEFAULT = 100

        /**
         * 界面透明度档：**只做 100 / 92 / 84 / 76 四档，不连续**。
         *
         * 乘的是「面」的 alpha（面板 veil 与卡片底），**文字不跟着透** —— 这是可读性的底线：
         * 面板 76% 时背后画面已经能看见在动，白字仍是满不透明度。76% 是实测下限：
         * 再往下（例如 60%）暗场景里白字对比会掉到 3:1 附近，戴镜读小字开始费劲。
         */
        val UI_OPACITY_STEPS = intArrayOf(100, 92, 84, 76)
        const val UI_OPACITY_DEFAULT = 100

        fun uiFontLabel(percent: Int): String = "$percent%"
        fun uiOpacityLabel(percent: Int): String = "$percent%"

        // ── alpha43：快进 / 快退步长 ─────────────────────────────────────
        /** 稿 `data-lv="15 秒;30 秒;60 秒"` 三档；5/120/300 是凑数档，已收掉。 */
        val SEEK_STEP_CHOICES = intArrayOf(15, 30, 60)
        const val SEEK_STEP_DEFAULT = 15

        // ── 18:2x：银幕档位 / 内容缩放 ──────────────────────────────────
        /**
         * 2.5.1-alpha10：档位 = **等效横张角**，四个档：70° / 90° / 110° / 130°。
         *
         * 换掉百分比的两条理由（用户 2026-12-05 拍板）：
         * 1. 百分比说不清画面多大。「140%」不是任何一个能量出来的量，而张角是；
         * 2. 曲面幕没法用百分比定义 —— 弧面上「宽 140%」指弧长还是弦长？
         *    张角给定后曲面幕只有一个正确答案（圆心在眼、半张角 = θ/2）。
         *
         * 四档的取舍：70° 是**厅能装下的最后一档**（幕框顶 3.32 m，天花按幕推到 3.62 m），
         * 90° 是单眼有效视场的门（Cardboard 约 90°，到这一档才真正「看不到边框」），
         * 110° 与 130° 只对曲面有意义 —— 平面幕在 130° 时边缘透视拉伸已经很硬。
         */
        const val ROOM_MAX_SPAN_DEG = 70
        // 2.5.2-alpha13：**档位下移到 Cardboard 真实视场**。
        // 之前是 70/90/110/130 —— 70° 在纸盒里已经等于「每眼只看到画面的一块」：
        // 手机单眼镜片的水平视场普遍只有 40~45°，幕比视场宽，两眼的像对不上，
        // 实机反馈「整个画面铺满视野、每只眼睛只看到局部」就是它。
        // 新档从 40° 起、每档 +10°，40° 在 45° 视场里左右各留 ~2.5°，是「坐在厅里看幕」的比例。
        // 这里不要写行尾注释 —— 门禁用 intArrayOf\(([^)]+)\) 抓这段数字。
        // 2.8.8：用户要 90°。70° 以上影院形态装不下（`isImmersive` 走幕布+压暗），
        // 80/90 就是「整块画面铺满视场」的两档，留 90（Cardboard 单眼镜片的门）。
        val SCREEN_SPAN_STEPS = intArrayOf(40, 50, 60, 70, 80, 90)
        /** 默认 40°：装上即见一个不撑满视场的正常银幕，要更沉浸自己往上调。 */
        const val SCREEN_SPAN_DEFAULT = 40
        /**
         * 2.5.2-alpha13：**曲面默认关**。
         *
         * 曲面幕当年是按「影院包住人」批的，但 2D 片源铺到圆柱弧上就是几何拉弯：
         * 测试卡的直线网格在实机上变成桶形，字也被拉斜。平面片源就该是平面幕，
         * 曲面留给 3D/沉浸档自己开（开关还在设置里）。
         */
        const val SCREEN_CURVE_DEFAULT = false

        /**
         * alpha14：环境默认影院。
         * 2.5.2-alpha10：改成**全景**（[Environment.PANO] 的序号 3）—— 用户明确
         * 「这张背景图太丑了，重新生成一张」，丑的那张就是程序化影院厅；
         * 现在默认直接落在新生成的 360 全景上（见 `PanoSky.PANOS`），三档房间仍可选。
         */
        const val ENVIRONMENT_DEFAULT = 3

        fun environmentLabel(index: Int): String = Environment.of(index).label

        /**
         * 2.5.1-alpha29：**内置全景图序号**（只对「全景」档生效，默认第 0 张 = 影院厅）。
         *
         * 只存序号、不存路径：图是随包发的资产，用户不能上传（用户 2026-12-07 明确否掉
         * 上传），所以序号表在 `PanoSky.PANOS` 里，这里只负责名字，避免出现第二份清单。
         */
        fun panoLabel(index: Int): String = PanoSky.labelOf(PanoSky.pickIndexOf(index))
        /** 2.5.2-alpha10：默认落在第 1 张「放映厅」—— 即用户要求重做的那张背景。 */
        const val PANO_DEFAULT = 1

        /** alpha15：空间音频默认开；不支持的系统由 SpatialAudio 回读为关。 */
        const val SPATIAL_AUDIO_DEFAULT = true

        /** 95% 是「轻微推远」，越界只有 2.6%，clamp 后的边缘拉伸几乎看不见。 */
        val CONTENT_SCALE_STEPS = intArrayOf(95, 100, 105, 110, 115, 120)
        const val CONTENT_SCALE_DEFAULT = 100

        // ── 19:0x：单镜头鱼眼 ────────────────────────────────────────────
        /** 180~230°，5° 一档。230 以上没有消费级单镜头鱼眼，不做无效档位。 */
        val FISHEYE_FOV_STEPS = intArrayOf(180, 185, 190, 195, 200, 205, 210, 215, 220, 225, 230)
        const val FISHEYE_FOV_DEFAULT = 200
        /** 70~100%，5° 一档。只往小调，见字段注释。 */
        val FISHEYE_CIRCLE_STEPS = intArrayOf(70, 75, 80, 85, 90, 95, 100)
        const val FISHEYE_CIRCLE_DEFAULT = 100

        fun uiScaleLabel(percent: Int): String = "$percent%"
        // 2.5.1-alpha10：档位直接写角度，不再写百分比 —— 框里那个数字就是用户
        // 眼睛能量出来的量。暗场后缀不写在这里：暗场是「幕面 / 张角」共同的结果，
        // 卡片下面那一行说明会讲清楚，标题里再塞两个字只会挤掉角度本身。
        fun screenSpanLabel(spanDeg: Int): String = "$spanDeg°"
        fun screenCurveLabel(curved: Boolean): String = if (curved) "曲面" else "平面"
        fun contentScaleLabel(percent: Int): String = "$percent%"
        fun fisheyeFovLabel(deg: Int): String = "$deg°"
        fun fisheyeCircleLabel(percent: Int): String = "$percent%"
        /** 稿 data-lv="15 秒;30 秒;60 秒"：一律按「秒」写，60 不折成「1 分钟」。 */
        fun seekStepLabel(seconds: Int): String = "$seconds 秒"

        // ── 2.5.1-alpha11：播放倍速 ─────────────────────────────────
        /**
         * 倍速档。**1.0 必须在表里**，否则「回到正常速度」得绕一圈才落得回来；
         * 上限定在 2.0、下限 0.75：再往上音画都开始糊，再往下自拍视频的呼吸声
         * 会被拉得不像人声。
         */
        val SPEED_STEPS = floatArrayOf(0.75f, 1f, 1.25f, 1.5f, 2f)
        const val SPEED_DEFAULT_INDEX = 1

        fun speedOf(index: Int): Float = SPEED_STEPS[index.coerceIn(0, SPEED_STEPS.lastIndex)]        /** `1×` / `0.75×` / `1.25×`：整数倍不带小数点，其余按需要保留两位。 */
        /** 稿 `.sv` 写 `1.0×` / `1.5×` / `2.0×`：**一位小数，整数倍也带 `.0`**。 */
        fun speedLabel(index: Int): String = String.format(Locale.US, "%.1f×", speedOf(index))

        // ── 2.5.1-alpha18：片库排序 ────────────────────────────────────
        /** 顺序即 [LibraryFilter.applyTo] 里的 sortIndex，第 0 档必须仍是文件名升序。 */
        val SORT_LABELS = arrayOf("文件名", "最近修改", "时长最长")
        const val LIBRARY_SORT_DEFAULT = 0

        // ── 2.5.5-alpha8：片库视图档（落盘）────────────────────────────
        /**
         * 三档视图 = 页头那三个图标键，顺序与图标一致：卡片格 / 列表 / 海报墙。
         *
         * 为什么必须落盘：`libraryList` / `libraryPoster` 只活在 `VrUiState` 里，
         * 进程一杀就回到构造默认（= 卡片格）。用户选过海报墙，重进又被摁回卡片，
         * 读起来就是「设置没生效」。存**档号**不存布尔对：两档互斥关系由档号天然保证，
         * 不会再出现「列表和海报墙同时亮」这种坏状态。
         */
        const val LIBRARY_VIEW_GRID = 0
        const val LIBRARY_VIEW_LIST = 1
        const val LIBRARY_VIEW_POSTER = 2
        const val LIBRARY_VIEW_DEFAULT = LIBRARY_VIEW_GRID

        fun libraryViewLabel(view: Int): String = when (view) {
            LIBRARY_VIEW_LIST -> "列表"
            LIBRARY_VIEW_POSTER -> "海报墙"
            else -> "卡片格"
        }

        fun sortLabel(index: Int): String = SORT_LABELS[index.coerceIn(0, SORT_LABELS.lastIndex)]

        /**
         * 音轨卡上的常显文案。
         *
         * 「—」而不是「0 条」：没开片和没音轨在戴镜时是同一件事——点一下会得到
         * 同一句提示，把两种空态写成两个词只会让人多想。
         */
        fun audioTrackLabel(tracks: List<String>, index: Int): String = when {
            // 2.5.2-alpha33：只有一条轨时原来显示「1 条」—— 用户读到的信息量为零
            // （「1 条什么？」），空表又显示「—」（看起来像坏了）。有一条就报它的名字。
            tracks.isEmpty() -> "—"
            tracks.size == 1 -> tracks[0]
            else -> {
                val i = index.coerceIn(0, tracks.lastIndex)
                "${i + 1}/${tracks.size} · ${tracks[i]}"
            }
        }

        fun alignSeconds(ms: Long): Long = (ms / 1_000L).coerceIn(ALIGN_MIN_MS / 1000, ALIGN_MAX_MS / 1000)

        /** 找到当前值最接近的档位序号；越界的旧值也能落到最近的档上。 */
        fun stepOf(steps: IntArray, value: Int): Int {
            var best = 0
            var bestGap = Int.MAX_VALUE
            for (i in steps.indices) {
                val gap = kotlin.math.abs(steps[i] - value)
                if (gap < bestGap) {
                    bestGap = gap
                    best = i
                }
            }
            return best
        }

        fun volumeStep(volume: Int): Int = stepOf(VOLUME_STEPS, volume)
        fun brightnessStep(brightness: Int): Int = stepOf(BRIGHTNESS_STEPS, brightness)

        // ── 2.5.1-alpha8：档位型项走「凝视轨道直接落档」 ────────────────
        /**
         * 哪些设置项有自己的档位表、且走等距轨道。
         *
         * 与音量 / 亮度的区别：这两项的档位是 0/11/…/100 与 10…100，都是均匀铺满的
         * 百分比，轨道位置 = 数值/100 就对了。而银幕宽度是 80,85,…,110,125,…,250，
         * **不均匀**；若仍按数值画，250% 会顶到条最右、125% 却挤在 40%，凝视时
         * 「看到的位置」与「落到的档」就对不上。
         *
         * 所以这几项一律按**序号**等分：14 档就是轨道上 14 个等距点。
         * 渲染侧与协调器共用这一张表，不各写一份。
         */
        fun indexedSteps(key: String): IntArray? = when (key) {
            "screenSpan" -> SCREEN_SPAN_STEPS
            "contentZoom" -> CONTENT_SCALE_STEPS
            "fisheyeFov" -> FISHEYE_FOV_STEPS
            "fisheyeCircle" -> FISHEYE_CIRCLE_STEPS
            "uiScale" -> UI_SCALE_STEPS
            "uiFont" -> UI_FONT_STEPS
            "uiOpacity" -> UI_OPACITY_STEPS
            "seekStep" -> SEEK_STEP_CHOICES
            else -> null
        }

        /** 档位 → 轨道位置（按序号，0..1）。单档表返回 0。 */
        fun indexFraction(steps: IntArray, value: Int): Float =
            if (steps.size <= 1) 0f else stepOf(steps, value).toFloat() / (steps.size - 1)

        /** 轨道位置 → 档位序号（按序号，四舍五入）。 */
        fun indexAt(steps: IntArray, fraction: Float): Int =
            if (steps.size <= 1) 0
            else Math.round(fraction.coerceIn(0f, 1f) * (steps.size - 1)).coerceIn(0, steps.size - 1)

        /** 档位表里当前值的展示文案——设置卡与调节卡共用，避免两处写法漂移。 */
        fun indexedValueLabel(key: String, value: Int): String = when (key) {
            "screenSpan" -> screenSpanLabel(value)
            "contentZoom" -> contentScaleLabel(value)
            "fisheyeFov" -> fisheyeFovLabel(value)
            "fisheyeCircle" -> fisheyeCircleLabel(value)
            "uiScale" -> uiScaleLabel(value)
            "uiFont" -> uiFontLabel(value)
            "uiOpacity" -> uiOpacityLabel(value)
            "seekStep" -> seekStepLabel(value)
            else -> "$value"
        }

        /** 亮度档文案：直接写百分比，3 档那套「暗/标准/亮」在 10 档里已经说不清。 */
        fun brightnessLabel(level: Int): String = "${BRIGHTNESS_STEPS[level]}%"

        // ── 2.5.0-alpha2：字幕轨 / 字幕样式 ────────────────────────────
        const val SUBTITLE_TRACK_AUTO = "auto"
        const val SUBTITLE_TRACK_OFF = "off"
        /** 可选的轨 ext；与 `SubtitleRepository` 的嗅探顺序一致。 */
        val SUBTITLE_TRACKS = listOf("srt", "vtt")

        val SUBTITLE_SIZE_LABELS = arrayOf("小", "中", "大")
        /** 相对 30px 基准的倍率。小档 0.85 是为了长句两行也放得下。 */
        val SUBTITLE_SIZE_SCALES = floatArrayOf(0.85f, 1f, 1.2f)

        val SUBTITLE_COLOR_LABELS = arrayOf("白", "暖白", "黄")
        val SUBTITLE_COLORS = intArrayOf(
            0xFFFFFFFF.toInt(),
            0xFFF3E9D2.toInt(),
            0xFFFFD570.toInt()
        )

        val SUBTITLE_BG_LABELS = arrayOf("无", "半透", "实底")
        /** 底衬 alpha：无 = 0（不画底），半透 / 实底见下。 */
        val SUBTITLE_BG_ALPHAS = intArrayOf(0, 0x99, 0xF0)

        val SUBTITLE_POS_LABELS = arrayOf("下 1/4", "下 1/8", "居中")
        /**
         * 字幕块上沿（画布 y，画布高 576）。
         *
         * 2.6.0-rc1：原来这三档是 186 / 258 / 300 —— 三档全落在画面中上部（32% / 45% / 52%），
         * 且 **「下 1/4」反而是最靠上的那个**，与标签完全相反，切档在主画面里也只看得出
         * 一点点位移，字幕样式浮层的预览于是只能读成「一直是居中」。
         * 按标签的字面意思重排：字幕块**底**距画布底 1/4 与 1/8，加一档真居中。
         * 单行块高约 32（16px × 1.27 + 0.72 基线），故上沿 = 576 − 距底 − 32。
         */
        val SUBTITLE_POS_TOPS = floatArrayOf(400f, 472f, 272f)

        fun subtitleTrackLabel(track: String): String = when (track) {
            SUBTITLE_TRACK_OFF -> "关"
            "srt" -> "外挂 SRT"
            "vtt" -> "外挂 VTT"
            else -> "自动"
        }

        /** 设置页那张卡上常显当前组合，如「中 · 白 · 半透」。 */
        fun subtitleStyleLabel(s: VrSettings): String =
            "${SUBTITLE_SIZE_LABELS[s.subtitleSizeIndex]} · " +
                "${SUBTITLE_COLOR_LABELS[s.subtitleColorIndex]} · " +
                SUBTITLE_BG_LABELS[s.subtitleBgIndex]

        /** 延迟步长与上下限（毫秒）。0.5s 一档、±5s 封顶，见 [VrSettings.subtitleDelayMs]。 */
        const val SUBTITLE_DELAY_STEP_MS = 500
        const val SUBTITLE_DELAY_LIMIT_MS = 5000

        fun clampSubtitleDelay(ms: Int): Int =
            (ms / SUBTITLE_DELAY_STEP_MS * SUBTITLE_DELAY_STEP_MS)
                .coerceIn(-SUBTITLE_DELAY_LIMIT_MS, SUBTITLE_DELAY_LIMIT_MS)

        /**
         * 延迟文案：`+1.5s` = 字幕推后 1.5 秒，`−0.5s` = 字幕提前，
         * `0` 就是原样。正负号必须写出来 —— 只写「1.5s」没人知道往哪边挪。
         */
        fun subtitleDelayLabel(ms: Int): String = when {
            ms == 0 -> "0"
            ms > 0 -> String.format(Locale.US, "+%.1fs", ms / 1000f)
            else -> String.format(Locale.US, "−%.1fs", -ms / 1000f)
        }

        fun ipdHalfOf(mm: Float): Int =
            (mm * 2f).roundToInt().coerceIn(IPD_MIN_HALF, IPD_MAX_HALF)

        fun ipdLabel(half: Int): String =
            String.format(Locale.US, "%.1f mm", half / 2f)
    }
}

/**
 * V2.11 建立、V2.33 / B14 重构：**可操作的调节条**，不再是纯反馈浮层。
 *
 * 真机反馈两条，都指向「它看着像能点、其实不能点、还来不及看就消失」：
 * 1. 原来 2.6 秒固定淡出，且 `drawAdjustFeedback` 没注册任何 `GazeTarget`；
 * 2. `level = 档号 + 1` 把 **1 基档号**当成「点亮段数」，音量 0 仍亮一格。
 *
 * 成熟方案（附录 §6）：AOSP `VolumeDialogImpl.rescheduleTimeoutH()` 用「交互感知」的
 * 倒计时——每次交互取消旧计时重排，hover 期间 16000ms，离开回落到 3000ms；
 * Android `SeekBar` / Material `Slider` 用真实值比例填充轨道，`value=0 → 长度为 0`。
 *
 * 修法不是「把段数改对」，而是**不再画段条**：离屏对照图里连续轨道 + 一排小点
 * 既重复又挤，静音时四个全灭还像坏了。现在只有一条按 [fraction] 填充的轨道，
 * 档位用刻度线表达，连续值（瞳距）用滑块表达。VR 是 Canvas 手绘，没有 View 可复用，
 * 所以照契约实现：本对象带 `key` 让绘制层把 `−` / `+` / 模式注册成凝视目标，
 * coordinator 按准星原始落点判断 hover 续时。
 */
data class AdjustFeedback(
    /** "volume" | "brightness" | "ipd" —— 调节条上按钮回带的 key。 */
    val key: String,
    val label: String,
    val detail: String,
    /**
     * 把轨道均分几段并画 `steps - 1` 条刻度线；`0` = 连续值，不画刻度。
     * 音量 5 档去掉「静音」正好 4 段，刻度落在 25/50/75；亮度 35/70/100 不均分，
     * 所以不画假刻度；瞳距是连续值，也不画。
     */
    val steps: Int,
    /** 真实值比例 0–1，轨道填充的唯一依据；0 → 完全不填充。 */
    val fraction: Float,
    /** 过期时刻（SystemClock.elapsedRealtime）。 */
    val untilMs: Long,
    /** 瞳距专用：粗/微模式与按键说明。 */
    val hint: String? = null,
    val coarse: Boolean = true
)

/**
 * V2.38：重定「正前方」的倒计时状态。
 *
 * 旧路径是「凝视『正前方』按钮 → 再凝视『挪到这里』」。这两步都要瞄准，
 * 而瞄准的动作本身就把视线从「我想要的正前方」挪到了按钮那边——
 * 于是被记下的永远是按钮的位置。真机上「怎么调都差一点」的根子在这里，
 * 不在重定算法里（`recenterTo` 的数学在 V2.19c 就核对过）。
 *
 * 现在的语义：**看哪儿，哪儿就是正前方。** 用户在倒计时里把姿态摆好、
 * 停住，归零那一刻的朝向直接成为新基准。全程只需要「看」，不需要瞄准。
 *
 * [yaw] / [pitch] 每帧由 VrCoordinator 写成**当前视线方向**，`VrUiLayer.panelSpec`
 * 据此把整块面板摆到视线正前方——卡片因此贴着眼睛走，不会「跑到一边去」，
 * 也不会像世界锁定的控制台那样要求用户转头去找它。
 */
data class AlignCountdown(
    val totalMs: Long,
    val remainingMs: Long,
    /** 视线方向（弧度，参考系内），面板朝向跟它走。 */
    val yaw: Float,
    val pitch: Float,
    /** 从倒计时开始到现在视线一共挪了多少度 —— 让用户确认「我刚才那下被记下了」。 */
    val movedDeg: Int,
    /** 最近半秒是否稳住。false 时界面会提示「还在动」，不改变倒计时本身。 */
    val steady: Boolean
)

data class VrUiState(
    val screen: VrScreen = VrScreen.LIBRARY,
    val overlay: VrOverlay = VrOverlay.NONE,

    /**
     * 2.5.0-alpha2：当前生效的主题 id（与手机端 `ThemeStore` 同一份）。
     *
     * 只为了让设置页那张「主题」卡显示名字（「放映琥珀」）；真正换色在
     * `VrTheme.applyFor()`，这里不参与绘制。
     */
    val themeId: String = "vision",
    /**
     * 2.5.1-alpha22：明暗档 id（与 ThemeStore 同一份存储）。只表达「用户选的」；
     * 播放页由绘制层压回暗色，见 VrUiLayer.render。
     */
    val look: String = "dark",
    /** 2.5.1-alpha25：片库视图。false = 4 列海报格（稿默认），true = 2 列列表（稿 .vs 的另一档）。 */
    val libraryList: Boolean = false,
    /**
     * 2.5.2-alpha15：片库第三档「海报墙」——竖版 2:3 卡、封面铺满卡面。
     *
     * 与 [libraryList] 互斥（切到海报墙时自动把列表关掉）。为什么不换成三值枚举：
     * `libraryList` 已经被渲染层、调试通道、UiSnapshot 十几处读着，改类型是纯风险；
     * 两档互斥 + 一个新位，绘制侧 `when` 出来就是三路。
     */
    val libraryPoster: Boolean = false,
    /**
     * 2.5.3-alpha2：片库头行 chip 的下拉菜单 —— `""` 收起，`"scene"` 场景表，`"sort"` 排序表。
     *
     * 头行只放 40×36 的 chip，四个场景名/三个排序名塞不进 chip 本身，所以菜单挂在
     * 点开的那个 chip 正下方（绘制见 `VrUiLayer.drawLibMenu`）。一个字段装两种菜单：
     * 同一时刻只可能有一张，另开一个字段就是两份要同步的状态。
     */
    val libMenu: String = "",    /** 18:2x：设置浮层页码。第 1 页 11 格排满，两项新参数放第 2 页，不压字号。 */
    val settingsPage: Int = 0,
    val items: List<MediaItemEntity> = emptyList(),
    /**
     * 2.7.3-alpha3：片库页空态要说得出「空在哪一层」。
     *
     * 原来只有「未发现影片 + 重新扫描」一种空态：一个片库都没加、片库全被隐藏、
     * 片库加了但里面确实没片，三件事在 VR 里长得一模一样，而唯一的出口「重新扫描」
     * 在前两种情况下毫无作用。这里只带两个数，判断留给绘制层，不再多一份状态。
     *
     * `-1` = 还不知道（片源表比媒体表晚到，首帧就是这种情况）；此时空态退回
     * 「未发现影片」，宁可少说一句也别先把「还没有片库」摆出来再改口。
     */
    val sourceCount: Int = -1,
    val enabledSourceCount: Int = -1,
    /**
     * 2.5.1-alpha18：片库检索的档位（时间 / 长度）。
     *
     * **不落盘**，理由见 [LibraryFilter]：昨天筛「今天」，今天进来就是空片库。
     * 排序不在这里 —— 它是偏好，落在 [VrSettings.librarySortIndex]，避免两处各存一份。
     */
    val filter: LibraryFilter = LibraryFilter(),
    /**
     * 20:2x：片库「本机解不了」标记，key = `mediaKeyOf(item)`。
     *
     * 后台按当前页探测 stsd（真实 mime + 宽高）后交给 `DecoderCaps.isUnsupported` 判定，
     * 只把**确定解不了**的片子放进来。**故意不写进 Room**：设备能力是静态的，
     * 这是「片源规格 × 本机能力」的派生结果；新增列要动 migration，而本工程曾因
     * 手写 DDL 与 Room 生成结果不一致触发 `fallbackToDestructiveMigration()` 把库删了。
     */
    val unsupportedKeys: Set<String> = emptySet(),
    val selectedIndex: Int = 0,
    /**
     * V2.8：片库分页。
     *
     * 设计文档第 408 行把「一次只露三张卡、摇头翻 1 部，832 部就要摇 832 次」列为要解决的问题，
     * 第 528 行给的答案是「摇头翻页从 1 部改为 10 部一页」，第 471 行要求「顶部常驻位置感」。
     * 这里一页放 [PAGE_SIZE] 格，摇头 / 上一页 / 下一页都整页翻。
     */
    val page: Int = 0,
    /**
     * V2.16：成叠视图。
     * - [stacks] 为空表示这个片源不值得成叠（部数少或看不出规律），片库直接平铺；
     * - [activeStack] 为空且在成叠模式时，片库显示的是「一叠一叠」；
     * - 进了某一叠，片库显示的就是那一叠里的片子。
     */
    val stacks: List<MediaStack> = emptyList(),
    val activeStack: String? = null,
    /**
     * V2.18：换柜子整层（B2）。
     * - [cabinetsOpen] 为真时，片库页整层换成「柜子」；
     * - [cabinet] 是当前柜子的 sourceId，`0` 表示全部片库。
     */
    val cabinetsOpen: Boolean = false,
    val cabinet: Long = 0L,
    val cabinets: List<Cabinet> = emptyList(),
    /**
     * 「切换片库」的第几页（0 起）。
     *
     * 稿把这一层做成 3×3 = 9 格的栅格 + 板外左右两枚翻页钮 + 顶部中间的页码
     * （`visionos-cabinets-sample.html`）。9 是栅格算出来的，不是偏好：
     * 板宽 636 − 两侧 32 内距 = 572，正好 3×180 + 2×16。
     */
    val cabinetPage: Int = 0,
    /**
     * V2.19 / B4：非 null 表示「检测到新姿势，等一次凝视确认」。值是候选俯仰角。
     *
     * 注意这里**没有** comfortPitch。舒适中心不是靠「把 UI 平面往上挪」实现的，
     * 那样只会让 UI 单独飞走、视频留在原地。真正的做法是缓转整个参考系
     * （`VrHeadsetProvider.recenterSmooth`），视频 / UI / 字幕 / 准星一起转。
     */
    val postureCandidate: Float? = null,
    /**
     * V2.19c：候选方向的**偏航**分量（左右）。
     *
     * 只有俯仰不够。用户躺下时最常偏的是「仰头」，但侧躺着看、或者沙发上半靠着，
     * 偏的可能是左右——只说「抬头 32°」会把「偏左 40°」说成「你现在不是正对画面」，
     * 那就等于没告诉他任何事。
     */
    val postureYaw: Float = 0f,
    /** 候选还剩多久消失（毫秒），用来画那条细进度条。 */
    val postureRemainingMs: Long = 0L,
    val currentMediaId: Long = 0L,
    val currentTitle: String = "",
    /**
     * 2.5.0-alpha6 本地播放器：从外部「打开视频」进来的那一部。
     *
     * 它**不在 [items] 里**（不进片库，理由见 `VrCoordinator.openExternal`），
     * 所以任何「按 currentMediaId 去 items 里找当前片」的地方都会找不到：
     * 控制台标题空着、进度条停在满格。统一走 [currentItem]，不要再各自写一遍查找。
     */
    val externalItem: MediaItemEntity? = null,
    /**
     * 2.5.1-alpha13：**解码器实际报出的片源像素尺寸**（整幅，未按 SBS/TAB 拆）。
     *
     * 为什么不能只信条目里的 `item.width/height`：外部打开的片子不进片库，条目是
     * 临时造的、宽高为 0；老条目也可能是入库时没读到尺寸。而画幅自适应要拿它去算
     * 幕面宽高 —— 拿 1.0 当兜底的结果就是「竖屏片仍显示成一块 16:9 的横幕，两侧黑边」，
     * 正是这一版要消灭的东西。`PlayerController.onVideoSizeChanged` 一枪一枪报的是
     * 解码器真解码出来的尺寸（已按容器旋转角摆正），是这条链上唯一的地面真值。
     */
    val videoWidth: Int = 0,
    val videoHeight: Int = 0,
    val format: VrFormat = VrFormat.DEFAULT,
    val suggestedFormat: VrFormat = VrFormat.DEFAULT,
    /**
     * 19:2x：**明确拒绝**的片源（未缝合双鱼眼 360）。非 null 时播放页会盖一张独占说明卡，
     * [format] 同时已被降级成 2D 银幕原样显示。
     *
     * 只在「本侧判定拒绝」时置位；用户手动在格式页选了鱼眼就清掉（他要比我们更清楚）。
     */
    val refusal: Refusal? = null,
    val playing: Boolean = false,
    /**
     * 19:2x：**用户的播放意图**（`playWhenReady`），与 [playing]（画面真的在走）分开。
     *
     * 缓冲时 `playing` 是 false、它仍是 true。控制台的键形与键名必须看它，否则
     * 「按了播放 → 缓冲 → 键变回三角形 → 再按一下反而暂停」。离开前台要不要暂停、
     * 回来该不该说「已为你暂停」，也一律看它。
     */
    val wantPlay: Boolean = false,
    /** 19:2x：正在缓冲。控制台显示「缓冲中」，别让用户以为卡死。 */
    val buffering: Boolean = false,
    /** 19:2x：已缓冲到的时间位置，进度条据此画缓冲段。0 = 未知。 */
    val bufferedMs: Long = 0L,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val consoleVisible: Boolean = true,
    val lastActivityMs: Long = 0L,
    val settings: VrSettings = VrSettings(),
    /** mediaId → 断点续播记录（阶段二 FR-10）。 */
    /** V2.18：键是 `sourceId:path`，不再是可以变的自增 id。 */
    val progress: Map<String, PlayProgressEntity> = emptyMap(),
    /** 当前片源的同名字幕，GL 线程按 positionMs 取当前行。 */
    val subtitles: List<SubtitleCue> = emptyList(),

    /**
     * 2.5.0-alpha2：这一部真实探到的外挂字幕轨（"srt" / "vtt"）。
     *
     * 只在打开「字幕轨」浮层时探测一次，用来**决定列出哪些选项** ——
     * 片子旁边没有 .srt，就不该出现「外挂 SRT」这一行让人按下去没反应。
     */
    val subtitleTracks: List<String> = emptyList(),

    /**
     * 2.5.0-alpha8：有没有「所有文件访问」。
     *
     * 只影响一件事：手机本地片子的外挂字幕读不读得到（.srt 是非媒体文件，
     * 分区存储下普通权限看不见）。false 时字幕轨浮层给一个去授权的入口，
     * 不在这里做任何强制。
     */
    val allFilesAccess: Boolean = true,

    /**
     * 2.5.1-alpha11：这一部片源真实带的音轨组（`C.TRACK_TYPE_AUDIO`），顺序即 ExoPlayer 的组顺序。
     *
     * 空表有两个意思：还没开始播、或者这片压根没有音轨。UI 两者都画「—」，
     * 因为戴镜的人不关心是哪种，点下去都会得到同一句「这一部只有 1 条音轨」。
     */
    val audioTracks: List<String> = emptyList(),
    /** 当前选中的音轨组序号；越界时消费端按 0 处理，不在这里夹。 */
    val audioTrackIndex: Int = 0,

    /**
     * 2.5.0-alpha9：用户手挑的那条字幕的文件名，null 表示当前没有手选字幕。
     *
     * 它不是设置项：换片即清空（那条字幕是配那一部片的），也不落盘。
     * 存在只为两件事——字幕轨浮层显示「当前用你选的字幕：xxx.srt」，
     * 以及日志里能说清「这几句是从哪来的」。
     */
    val pickedSubtitleName: String? = null,
    val message: String? = null,
    /** V2.4：0 表示常驻；否则为提示自动淡出的时刻（SystemClock.elapsedRealtime）。 */
    val messageUntilMs: Long = 0L,
    /**
     * 2.1.0：常驻错误卡的第二行「那我能做什么」。
     *
     * 原来这句写死「检查设备是否在线、账号是否过期」，对解码失败完全跑题 ——
     * 网络好好的，用户照着做一遍什么也没变。现在由 [com.gazereel.vr.player.PlaybackState.errorHint]
     * 按错误类型给：解码超限就说上限多少、该换什么版本。
     */
    val errorHint: String? = null,
    /** V2.11 / V2.33：可操作的调节条；存在时绘制层注册凝视目标。 */
    val feedback: AdjustFeedback? = null,
    /**
     * 2.5.3-alpha2：**硬件侧键调音量时的浮条驻留**。
     *
     * 侧键这条通道不经过准星，也就没有「悬停 150ms 才浮出」的入口 —— 原来它走的是
     * 另一套 `AdjustFeedback` 横条，同一个音量于是有两套画法（一条悬停浮条 + 一条顶部
     * 横条），谁淡入谁淡出凑在一起就是「闪」。
     *
     * 现在侧键只做一件事：把**同一条浮条**按住一段时间。视觉、墨色、读数、档位
     * 全与凝视使用的那条共用（见 `VrUiLayer.drawPeekHover`），不再有第二套界面。
     * 连按侧键就把截止时刻往后推，条子不闪、不清零。
     */
    val peekHoldKey: String? = null,
    /** 驻留截止时刻（SystemClock.elapsedRealtime）；0 表示没有驻留。 */
    val peekHoldUntilMs: Long = 0L,
    /**
     * V2.33 / B13：瞳距「边看边调」态。为真时调节条不自动淡出、音量键临时借用、
     * 触发键单击切粗/微；长按退出后音量键立刻归还。
     */
    val ipdTuning: Boolean = false,
    /**
     * V2.38：非 null 表示正在「调整正前方」的倒计时里。
     *
     * 这一层是**独占**的：面板只画它、不注册任何凝视目标、其他动作一律被吞掉。
     * 理由和姿态确认卡一样——这是打断，打断上不该再摆一排按钮；
     * 而且此时用户正在靠转头找方向，任何「顺手点一下」都会落在错的地方。
     */
    val alignCountdown: AlignCountdown? = null,
    /**
     * V2.9：凝视是否已上膛。
     *
     * 进 VR 时是 false —— 塞手机、调头带的过程里手机一直在动，准星会扫过整个片库，
     * 这时候任何「停留即确认」都等于随机点击。必须由用户戴稳后按一次触发键解锁。
     * 离开 VR（onPause）时重新置 false，所以拿出来再放回去要重新按一次。
     */
    val gazeArmed: Boolean = false,
    /**
     * alpha35 / 02 起**废弃**：「戴稳了？」已改为头锁定层（相机空间渲染），
     * 不再需要把视线写进状态。这两个字段保留只为兼容旧构造调用，值恒为 0、无消费者。
     */
    val armPromptYaw: Float = 0f,
    val armPromptPitch: Float = 0f
) {
    val selectedItem: MediaItemEntity? get() = items.getOrNull(selectedIndex)

    /**
     * 2.5.0-alpha6：**当前正在播的那一部**，唯一取法。
     *
     * 先找片库，找不到才回落到外部打开的那一部。这个顺序不能反：
     * 从外部片切回片库里的片子时，`currentMediaId` 变成真实 id、`items` 命中，
     * 必须返回片库那部；而 `externalItem` 此时还留着（不清），只是没人再问它。
     */
    fun currentItem(): MediaItemEntity? =
        items.firstOrNull { it.id == currentMediaId } ?: externalItem

    /**
     * 19:1x：**该眼区域的像素宽高比**，鱼眼圆度补偿要用（SBS 取半幅、TAB 取半高）。
     *
     * 放在状态里而不是渲染器私有：设置第 2 页要把「补偿了没有、按多少补偿」写给人看，
     * 两处必须用同一个数 —— 各算一遍迟早会不一致。
     * 拿不到尺寸（条目没到 / 入库时没读到宽高）一律返回 1.0，即退回「不补偿」，
     * 宁可对正方形片源少做，也不能把规范片源改坏。
     */
    fun eyeAspect(): Float {
        // alpha13：优先用解码器报出的真实尺寸（外部打开的片子只能靠它）；
        // 条目里的宽高只作兜底 —— 同一部片两处都有时，以解码器为准。
        var w = videoWidth
        var h = videoHeight
        if (w <= 0 || h <= 0) {
            val item = currentItem() ?: return 1f
            w = item.width
            h = item.height
        }
        if (w <= 0 || h <= 0) return 1f
        when (format.layout) {
            // 2.5.1-alpha20：正常 SBS 整幅至少 2.67:1（每眼 4:3）。整幅不到 2:1，说明
            // 上报的**已经是单眼尺寸**，再除一次半会得到 8:9 的竖幕，16:9 内容被横向
            // 压掉一半 —— 就是「2D SBS 宽度被压缩」。宁可少减一次，也别把幕算成竖的。
            StereoLayout.SBS -> if (w.toFloat() / h >= 2f) w /= 2
            // TAB 对称：正常整幅是竖的（每眼 16:9 → 整幅 16:18，h > w）。
            StereoLayout.TAB -> if (h >= w) h /= 2
            StereoLayout.MONO -> Unit
        }
        if (w <= 0 || h <= 0) return 1f
        return w.toFloat() / h.toFloat()
    }

    private fun hasVideoSize(): Boolean {
        if (videoWidth > 0 && videoHeight > 0) return true
        val item = currentItem() ?: return false
        return item.width > 0 && item.height > 0
    }

    /**
     * 2.5.2-alpha14：**幕面画幅**。与 [eyeAspect] 分开，只为「尺寸还没到」这一种情况。
     *
     * [eyeAspect] 拿不到尺寸时返回 1.0，语义是「不做圆度补偿」，对鱼眼是对的；
     * 幕面照着 1.0 建出来却是一块方幕（40° 档 → 2.05×2.05 m、实张角 23.1°），
     * 外部打开的新片首帧会糊一脸，而且格式确认卡停着时不会重建，一直方着。
     * 幕面宁可先按 16:9 建：标准片源本来就是 16:9，真值到了也只是长度变一点。
     */
    fun screenAspect(): Float = if (hasVideoSize()) eyeAspect() else ProjectionMesh.BOX_ASPECT

    /** 当前在看的这一叠；没进叠时为 null。 */
    val currentStack: MediaStack? get() = stacks.firstOrNull { it.key == activeStack }

    /** 片库这一屏真正要显示的片子：进了叠就是那一叠，否则是全部；再按 [filter] 筛与排。 */
    val visibleItems: List<MediaItemEntity>
        get() = filter.applyTo(currentStack?.items ?: items, settings.librarySortIndex)

    /**
     * 2.5.1-alpha18：这一屏「本该有几部」—— 副行要写「12 / 340 部」时用它。
     * 只算筛选前的基数，不含排序。
     */
    val sourceItemCount: Int get() = (currentStack?.items ?: items).size

    /**
     * 片库这一屏显示的是「一叠一叠」而不是片子。
     *
     * 2.5.1-alpha18：筛选生效时**强制平铺**。集合是按日期/前缀聚起来的，
     * 而筛「今天 + 短视频」的人是在找具体那一段，不是在看有哪些集合；
     * 让集合层盖着筛选，用户会看到「筛了但格子没少」。
     */
    val showingStacks: Boolean
        get() = stacks.isNotEmpty() && activeStack == null && filter.isDefault

    /** 这一屏要画多少个格子：成叠时是一叠一个。 */
    val cellCount: Int
        get() = if (showingStacks) stacks.size else visibleItems.size

    /** 总页数；没有片源时也算 1 页，避免页码出现「第 1 / 0 页」。 */
    val pageCount: Int get() = ((cellCount + perPage - 1) / perPage).coerceAtLeast(1)

    /**
     * 2.5.2-alpha15：当前视图一页几格。
     *
     * 海报墙是 5 列 × 2 行 = 10，另两档都是 12 —— 所以「一页几格」不能是常量，
     * 分页、页码、翻页、索引定位全要跟着视图走。切视图时 `VrCoordinator`
     * 会按「当前第一格的下标」重锚页码（见 `pageForIndex`）。
     */
    val perPage: Int get() = if (libraryPoster) WALL_PAGE_SIZE else PAGE_SIZE

    /**
     * alpha7：播到结尾且没在走 —— 「播完了」的唯一判据。
     *
     * 三个条件缺一不可：有总时长、不在播、不在缓冲，且位置落在最后 [TAIL_MS] 之内。
     * 暂停在末尾也算：对用户是同一件事（画面定格、进度满格、按键没在走），
     * 而 `togglePlay` 在 ENDED 与「末尾暂停」两条路上都会 `seekTo(0)` 重播。
     *
     * 为什么要收在这里：这个判据至少有三个消费者——控制台顶行的「· 已播完」、
     * 控制台收起时的片尾提示、以及触发键「片尾单击直接重播」的短路。
     * 三处各写一遍，就是台账里反复出现的那种「同一状态多处各写一套」的漂移源。
     */
    val atTail: Boolean
        get() = durationMs > 0L && !playing && !buffering &&
            positionMs >= durationMs - TAIL_MS

    companion object {
        /** 「片尾」的容差：最后 300ms 内都算已经到头（截图/回调常有几十毫秒误差）。 */
        const val TAIL_MS = 300L

        /**
         * alpha43：一页 9 格 = 中栏 **3 列 × 3 行**（`VrUiLayer.LIB_COLS`）。
         *
         * 从 4 列 × 3 行（12 格）改过来，是因为真机反馈「一行排 4 个图标有点挤」：
         * 4 列时每格 116px，3 列后 157px。格数从 12 降到 9 是为了给「卡外的名字」
         * 留出 42px 行距 —— 4 行时最后一行名字会压进底栏，见 `VrUiLayer.LIB_TOP` 注释。
         *
         * **订正旧注释**：这里原来写「一页 8 格 / 2×4 让正中 (512,256) 落在十字缝」，
         * 在 V2.50 换三栏时就已经不成立（4 列里 510–626 那格本来就盖住 x=512，
         * 常量也早改成了 12）。现在防误开靠 `gazeArmed` 上膛 + `GazeDetector.mustLeave`
         * （上膛那一刻压着的格子必须先移开、再回来才算一次选择），**不依赖格子排布**。
         * alpha42 真机未再出现「进 VR 自动打开视频」。
         */
        // 2.5.1-alpha25：回到稿面默认的 4 列 × 3 行海报格 —— 稿 `.grid`
        // `grid-template-columns:repeat(4,225px)` / `auto-rows:168px`，一页 **12** 格。
        // 选择列表视图时一页仍是 12 条（2 列 × 3 行只会用到 6 格，其余留白），
        // 翻页口径不随视图变，避免切视图时页码跳。
        const val PAGE_SIZE = 12
        /**
         * 2.5.2-alpha15：海报墙的列数与行数 —— 5 × 2 = 10 格/页。
         *
         * 为什么不是 6 列：6 列时卡宽只能给到 148（栏宽 948 减 5 条 12 的间距再除 6），
         * 竖版海报进去后片名和封面都太小；5 列是 176×264，整张海报立起来能看清。
         * 代价是一页比另两档少两格，所以页码要按 [perPage] 重算（切档不漂页）。
         */
        const val WALL_COLS = 5
        const val WALL_ROWS = 2
        const val WALL_PAGE_SIZE = WALL_COLS * WALL_ROWS
    }
}