package com.gazereel.vr.core

import android.graphics.RectF

enum class InputChannel { GAZE, TRIGGER, GESTURE, SYSTEM }

/** PRD 6.5：三个输入模块产出统一的 VrAction，由 ActionDispatcher 分发。 */
sealed class VrAction {

    /** 数值越大越优先；播放状态相关动作高于设置类动作。 */
    open val priority: Int get() = 1
    open val isPlaybackRelated: Boolean get() = false

    data class Confirm(val targetId: String) : VrAction()
    data class OpenMedia(val mediaId: Long) : VrAction() {
        override val priority = 3
        override val isPlaybackRelated = true
    }
    data class SeekTo(val fraction: Float) : VrAction() {
        override val priority = 2
        override val isPlaybackRelated = true
    }

    /**
     * alpha35：进度条按**真实凝视点**连续跳转。
     *
     * `GazeTarget.action` 是注册目标时的静态值，那会儿还不知道准星会落在轨道的
     * 哪个 x。这个动作由输入层在 dispatch 那一刻经 `VrUiLayer.resolveAction()`
     * 换算成 [SeekTo]，凝视与触发键两条通道共用同一个换算点。
     *
     * 照 Android `SeekBar` / Material `Slider` 的契约：触点 x 连续映射 value，
     * 而不是把轨道切成 5 段、每段触发一个段中心的固定比例。
     */
    object SeekAt : VrAction() {
        override val priority = 2
        override val isPlaybackRelated = true
    }
    data class SeekBy(val seconds: Int) : VrAction() {
        override val priority = 2
        override val isPlaybackRelated = true
    }
    data class SetFormat(val format: VrFormat) : VrAction() {
        override val priority = 3
        override val isPlaybackRelated = true
    }

    /**
     * 2.5.1-alpha11：播放倍速走一档一步。
     *
     * 不做轨道：倍速只有 5 档、且是「拨到位就一直用」的性子，进设置页凝视一次
     * 切一档已经够；真要连续调，用户本来就是试听而不是看数值。
     * 档位表在 [com.gazereel.vr.ui.VrSettings.SPEED_STEPS]，与渲染侧共用一份。
     */
    object CycleSpeed : VrAction() {
        override val priority = 2
        override val isPlaybackRelated = true
    }

    /**
     * 2.5.1-alpha11：音轨切到下一组（`TrackSelectionOverride`）。
     *
     * 按「轮换」而不是列表，是因为轨的数量是**片源**给的、开片前不知道，
     * 设置卡上也没法预先排出版式。只有 1 条时协调器直接给一句提示，不动播放器。
     */
    object CycleAudioTrack : VrAction() {
        override val priority = 2
        override val isPlaybackRelated = true
    }
    /**
     * [coarseOverride]：12-19 瞳距浮条改成四个步进键（粗 −/细 −/细 +/粗 +）之后，
     * 步长不再由「当前模式」决定 —— 键自己就是模式。传 null 保持旧语义
     * （按 `feedback.coarse` 走，音量侧键与 peek 浮条仍是这样）。
     */
    data class Adjust(
        val key: String,
        val delta: Int,
        val coarseOverride: Boolean? = null
    ) : VrAction()

    /**
     * 2.5.0-alpha2：调节条按**真实凝视点**落档（音量 / 亮度）。
     *
     * 和 [SeekAt] 同一个道理：注册目标时还不知道准星会落在条的哪一段，
     * 这里只放一个占位动作，由 `VrUiLayer.resolveAction()` 在确认那一刻
     * 用准星 x 换算成 [SetAdjust]。
     */
    object AdjustAt : VrAction()

    /**
     * 2.5.2-alpha33：**一条轨自己带范围**的落档动作，所有滑块共用。
     *
     * alpha32 之前，轨道范围靠 `pendingAdjLeft/Right/Key` 这组「上一块画到哪儿」的
     * 全局变量传给输入层：浮条、设置行、瞳距胶囊各写一份，谁最后画谁生效。于是
     * 「你看的那条轨」和「值换算用的那条轨」随时可能不是同一条 —— 用户遇到的
     * 「看得见、点不动」「只能到 100」都出在这个缝里。
     *
     * 现在范围在**画这条轨的那一行代码里**直接算好（[left]/[right] 已是画布坐标，
     * 与命中矩形同一个 `canvasX`），随动作一起走：范围不可能和视觉分家。
     * `key` 用 `"seek"` 表示播放进度，其余是设置项 / volume / brightness / ipd。
     */
    data class TrackAt(val key: String, val left: Float, val right: Float) : VrAction()

    /**
     * 2026-12-10：稿 `GazeReel-界面.html:1288` 的浮条规则 ——
     * 「悬停按钮 150ms 浮出（不走凝视确认）→ 10 档，每档凝视 1.2s 才落值，读数即预览」。
     *
     * 原来只有 [Adjust]（按一下键 ±1 档），浮条是**落值之后**才闪一下，
     * 既没有预览、也没有 1.2s 的停留判据 —— 真机上就是「点一下就变、浮条一闪」。
     * [PeekAdjust] 只把浮条留在打开态，不动值。
     */
    data class PeekAdjust(val key: String) : VrAction()

    /**
     * 条上凝视的第一段：**只预览**（滑块吸附、读数跟着走），不写设置。
     * 原地停满 `ADJUST_COMMIT_MS`（1.2s）才由协调器落值 —— 见 [PreviewAdjust]。
     */
    data class PreviewAdjust(val key: String, val fraction: Float) : VrAction()

    /** 绝对落档：fraction 是本帧轨道位置（0..1），换算成档位由协调器负责。 */
    data class SetAdjust(val key: String, val fraction: Float) : VrAction()

    /**
     * 2.5.1-alpha8：档位型设置项**点一下就出调节轨道**，不再一级一级点。
     *
     * 原来「银幕宽度 · 2D」这类格子每点一次走一档：从 100% 到 250% 要凝视点 6 下，
     * 每次都要重新瞄那一格。真机戴上后这个代价远大于桌面点按钮——用户的原话是
     * 「在 VR 模式下做这些操作是非常费时间的」。
     *
     * 现在点开与音量/亮度同形的调节卡：一条轨道按档位等分，准星压到哪一格就是哪一档，
     * 一次凝视落位；± 仍留在卡里做精调。档位不均匀的项（银幕宽度的 80…250）
     * 按**序号**等分，不按数值比例，否则「看到的填充」和「落到的档」对不上。
     */
    data class OpenAdjust(val key: String) : VrAction()

    /** 18:2x：设置浮层两页切换（第 2 页放银幕宽度 / 内容缩放）。 */
    data class SettingsPage(val page: Int) : VrAction()

    /**
     * 2.5.0-alpha11：控制台开合。
     *
     * 原来只有 [ShowConsole]，收起只能等 8 秒自动超时 —— 用户把「单击」绑成
     * 「切换控制台」时，第二下按下去没有可收的东西。开合放在同一个动作里，
     * 浮层开着时先收浮层，否则切控制台。
     *
     * **[wasVisible] 必须由派发方带过来**：`TriggerDispatcher.onTrigger()` 会先调
     * `onActivity()`，而它会把控制台点亮；等动作真正落到 `VrCoordinator.handle()`
     * 时再看「当前可见吗」已经永远是「可见」，取反于是永远得到「收起」——
     * 实测按两次都收不起来，等于绑了个空动作。
     */
    data class ToggleConsole(val wasVisible: Boolean) : VrAction()

    /**
     * 2.5.0-alpha11：触发键手势绑定，点一下切到下一个候选。
     *
     * `slot` 只认 `click` / `double` / `long`。单击与双击的候选里不含破坏性动作
     * （见 [TriggerBinding]），所以这里不需要再判一次。
     */
    data class CycleBinding(val slot: String) : VrAction()

    /**
     * 2.5.5-alpha10：绑定**点到哪个是哪个**（设置页「界面与操作」的单击 / 双击两组段选）。
     *
     * [CycleBinding] 是按一下进一步，配两枚小箭头没问题；但段选把 4 个选项都摆在眼前，
     * 点「打开设置」却只前进一格（→「重定中心」），用户会以为点错了。
     * 只接受 [TriggerBinding] 里非 destructive 的值，长按那条固定规则不从这里改。
     */
    data class SetBinding(val slot: String, val binding: TriggerBinding) : VrAction()

    /** alpha11：三个手势一键回默认（控制台 / 重定中心 / 返回）。 */
    object ResetBindings : VrAction()


    /** 19:0x：鱼眼预设。点一下同时改张角与画面圆大小，不写库里的「按片记忆」。 */
    data class ApplyFisheye(val preset: FisheyePreset) : VrAction()

    /**
     * 19:2x：鱼眼三项**一起**回默认（200° / 圆形 / 圆 100%）。
     *
     * 三个旋钮挨个拨回去要十几下凝视，而且顺序错了会看到一堆中间态；
     * 试完镜头参数想「回到我上次那支镜头」是高频动作，给一个明确的出口。
     */
    object ResetFisheye : VrAction()

    /**
     * 19:2x：拒绝卡上的「就这样看」。
     *
     * 收起说明卡、画面继续按 2D 银幕原样放着。**不**顺手改成鱼眼 ——
     * 那正是这张卡要挡住的事；用户真想强开，路径是格式页手选（见 applyFormat）。
     */
    object DismissRefusal : VrAction()
    data class ToggleOption(val key: String) : VrAction()

    /**
     * 2.5.5-alpha10：两态开关**落到指定态**，而不是取反。
     *
     * 段选只有两档时（银幕形状：平面 / 曲面），用 [ToggleOption] 点哪个都只是「切一下」——
     * 已经是曲面时点「平面」，结果还是曲面。协调器侧只在目标态与当前态不同时才写，
     * 所以重复点同一档不会产生多余的状态广播。
     */
    data class SetOption(val key: String, val on: Boolean) : VrAction()
    /**
     * 2.5.2-alpha14：**背景直选**。
     *
     * 原来「环境」与「全景图」两张卡都是「点一下换下一个」的索引档：四档背景 + 两张图，
     * 想回到某一档得点 3~5 次，屏幕上还只看得见当前值 —— 用户原话「按档分本来就是个
     * 很蠢的设计，应该列出所有的让用户直接选想要的」。所以改成选项表，一档一格。
     *
     * [index] 是 [com.gazereel.vr.render.PanoSky.backdrops] 的下标，不是环境序号：
     * 表里前两项是「全景」档下的两张图，后三项是固定铺图的档。
     */
    data class PickBackdrop(val index: Int) : VrAction()

    /**
     * V2.8：片库整页翻。
     *
     * 设计文档第 528 行：「摇头翻页从 1 部改为 10 部一页」。这里不把翻页塞进
     * [Next] / [Previous]，是因为那两个是「换一部片」，属于播放相关动作，
     * 在片库里被执行就会直接开始播放——翻页不能有这种副作用。
     */
    data class PageFlip(val delta: Int) : VrAction()

    /**
     * V2.16：片库成叠视图（B1 的第一层：柜子 → **叠** → 片）。
     *
     * 832 部平铺是 104 页，翻页翻到手酸。按「一次拍摄 / 一个文件夹」先聚成叠，
     * 一屏就能看到全部拍摄批次；点进某一叠才看那一批的片子。
     */
    data class OpenStack(val key: String) : VrAction()

    object CloseStack : VrAction()

    /**
     * V2.18：换柜子整层（B2）。
     *
     * 「柜子」= 一台设备或一个片源。戴镜后不取手机，所以要换片源只能在这里换：
     * 一屏摆出全部柜子（含「全部」），凝视一次就换整柜，不弹菜单、不重新扫描。
     * 这是设计 08.2 的三层里唯一还空着的一层。
     */
    object OpenCabinets : VrAction()

    object CloseCabinets : VrAction()

    /** `sourceId = 0` 表示「全部片库」。 */
    data class SwitchCabinet(val sourceId: Long) : VrAction()

    /**
     * 「切换片库」翻页。
     *
     * 稿把翻页钮放在板**外**左右两侧、页码收到顶部中间（`visionos-cabinets-sample.html`），
     * 一页 9 个柜子 —— 所以翻页必须由柜子总数算页数，不能像片库那样按可见条目翻。
     */
    data class PageCabinets(val delta: Int) : VrAction()

    /**
     * V2.19 / B4：姿态闭环的确认。
     *
     * 检测到「换了姿势」只标记候选、画面一帧不动；凝视这个目标才用 0.8s 缓转过去。
     * 不确认就什么都不发生——3DOF 分不清「换姿势」和「头转了一下」，
     * 自动重定会抢走用户正在看的内容。
     */
    object ConfirmPosture : VrAction() { override val priority = 2 }

    object DismissPosture : VrAction()

    /**
     * V2.19 修订：**主动**把正前方挪到现在的姿势。
     *
     * 真机反馈「B4 完全没功能」——查下来是设计假设错了：
     * 检测「换了姿势」要求用户先戴着看一会儿再换姿势，而真实场景是
     * **先躺好、再把手机塞进纸盒**。那一刻初始重定已经把「正前方」
     * 定成了躺姿，之后永远不会有 40° 的偏差，检测一辈子不触发。
     *
     * 所以必须有这条明路：控制台上的「正前方」。
     *
     * V2.38 改掉了它原来的后半段：以前是「凝视一次就按那一刻的朝向重定」，
     * 而用户为了点这个按钮，头已经转到按钮那边去了——被记下的其实是按钮的位置。
     * 现在它只**开始**一次倒计时，真正被记下的是倒计时结束时头朝的方向。
     */
    object AlignForward : VrAction() { override val priority = 2 }

    /**
     * V2.38：重定「正前方」的两条路，互不冲突。
     *
     * 1. [AlignForward] → 跟着视线走的倒计时，归零那一刻头朝哪儿，哪儿就是正前方；
     * 2. [RecenterNow]（双击触发键）→ 此刻就对齐，不要倒计时。
     *
     * 两条都**不需要瞄准任何按钮**——旧版「凝视按钮再凝视确认」之所以一直差几度，
     * 就是因为瞄准动作本身把视线从「想要的正前方」挪开了（见 VrCoordinator 的注释）。
     * 这条语义下，被记下的永远是用户**看向的方向**，不是按钮的位置。
     */
    object RecenterNow : VrAction() { override val priority = 3 }

    /** 倒计时里单击 = 「现在就定在这里」，不用等它走完。 */
    object ConfirmAlign : VrAction() { override val priority = 3 }

    /** 倒计时里长按 / 返回 = 取消，正前方一点不动。 */
    object CancelAlign : VrAction() { override val priority = 2 }

    /**
     * V2.16：播放中调出片库之后，一个动作回到正在看的那一部。
     *
     * 原来从播放页按「片库」只有长按触发键或重新凝视那一格才能回去，
     * 而「我就想看一眼片库、然后接着看」是高频动作，必须有个明摆着的出口。
     */
    object ResumePlayback : VrAction() {
        override val priority = 3
        override val isPlaybackRelated = true
    }

    object TogglePlay : VrAction() {
        override val priority = 3
        override val isPlaybackRelated = true
    }
    object Next : VrAction() {
        override val priority = 3
        override val isPlaybackRelated = true
    }
    object Previous : VrAction() {
        override val priority = 3
        override val isPlaybackRelated = true
    }
    object Back : VrAction() { override val priority = 2 }

    /**
     * 2.5.1-alpha9：长按触发键 = 「回到进入点」。
     *
     * alpha8 把长按在片库页固定成 [ResumePlayback]，用户指出这在逻辑上不成立：
     * 「回到播放」本身就是一种返回，长按的语义应当是「我从哪进来就回哪去」，
     * 而不是给某一页单配一条特例。现在长按一律发这个动作：
     *
     * - 播放页 → 片库（播放是从片库进来的）；
     * - 片库（从播放退回来的）→ 回到那一部；
     * - 浮层 / 瞳距 / 姿态卡 / 柜子 / 叠 → 收掉这一层（沿用 [Back] 的次序）；
     * - 已经在片库首页、且没有可回的上一层 → 才走退出，而退出本身仍是
     *   「1.5 秒内按两次」的两段式，长按不会一下就把 VR 退掉。
     */
    object BackToOrigin : VrAction() { override val priority = 2 }

    object Exit : VrAction() { override val priority = 4 }

    /**
     * V2.46 / P0：播放报错时在 VR 里直接重试当前这一部。
     *
     * 原来 `PlayerController` 的错误文案写「回片库重试一次」，但 VrAction 全表
     * 没有任何重试动作——戴镜状态下唯一的恢复路径是摘手机、退回配置页、重扫。
     * 错误卡现在是可见的模态层，「重试」必须真的能点。
     */
    object Retry : VrAction() {
        override val priority = 4
        override val isPlaybackRelated = true
    }

    /**
     * 19:3x：片尾那枚「重看」。
     *
     * 和 [Retry] 是两件事：[Retry] 是「这一部打不开，把打开流程重走一遍」——
     * 它会重开解码器、重读格式、重铺海报，用于真正坏掉的那次；而片尾时片子
     * 好好放着、只是到头了，重开整条链纯属浪费，还会闪一下黑。所以这里只做
     * `seek(0) + 播`。
     */
    object Replay : VrAction() {
        override val priority = 3
        override val isPlaybackRelated = true
    }
    object OpenFormat : VrAction()
    object OpenSettings : VrAction()
    object CloseOverlay : VrAction()
    object ShowConsole : VrAction()

    // ── 2.5.1-alpha18：片库检索（筛选 + 排序）────────────────────────
    /**
     * 打开检索层。纸盒里没有键盘，所以「检索」= 三组档位，不是文字输入
     * （取舍写在 `LibraryFilter` 的 KDoc 里）。
     */
    object OpenFilter : VrAction()

    /** 时间桶：0 全部 / 1 今天 / 2 本周 / 3 本月。越界由协调器夹回。 */
    data class SetFilterTime(val index: Int) : VrAction()

    /** 长度桶：0 全部 / 1 短视频 / 2 中段 / 3 长片。 */
    data class SetFilterLength(val index: Int) : VrAction()

    /** 排序档：0 文件名 / 1 最近修改 / 2 时长最长。这一档**落盘**。 */
    data class SetFilterSort(val index: Int) : VrAction()

    /** 三个维度一起回默认（时间全部 · 长度全部 · 文件名排序）。 */
    object ResetLibraryView : VrAction()

    /**
     * 28:2x：只清筛选（时间 / 长度回「全部」），**不动排序**。
     *
     * 筛选层那两个胶囊的口径是「清除筛选」，而排序是另一件事：它落盘，是眼睛的习惯，
     * 不是这一次想找什么。用 [ResetLibraryView] 顶上会把用户的排序一起打回文件名序，
     * 文案与行为对不上。
     */
    object ClearLibraryFilter : VrAction()

    /**
     * 2.5.0-alpha2：字幕拆成两条路，各开各的浮层。
     *
     * - [OpenSubtitleTracks]：控制台「字幕轨」→ 选哪一条（自动 / 外挂 srt / 外挂 vtt / 关）；
     * - [OpenSubtitleStyle]：设置「字幕样式」→ 长什么样（字号 / 颜色 / 底衬 / 位置）。
     *
     * 两个入口不重复同一件事：控制台不出现样式项，设置不出现选轨项。
     */
    object OpenSubtitleTracks : VrAction()
    object OpenSubtitleStyle : VrAction()
    data class SetSubtitleTrack(val track: String) : VrAction()

    /**
     * 2.5.0-alpha8：字幕整体挪时间（±0.5s 一档）。
     *
     * 用步数而不是绝对值，和音量/亮度的 `Adjust` 一致：调用方只说「往晚挪一格」，
     * 夹边界和档位对齐都在设置层做，不会出现两处各算一套。
     */
    data class AdjustSubtitleDelay(val steps: Int) : VrAction()

    /** 直接把延迟设成某个值（「归零」用），同样在设置层夹边界与对齐档位。 */
    data class SetSubtitleDelay(val ms: Int) : VrAction()

    /**
     * 2.5.0-alpha8：去系统设置开「所有文件访问」。
     *
     * 只在「字幕本来该有、却因为读不到文件而没出来」时出现在字幕轨浮层里，
     * 不做首启强弹：没这个权限播放照旧，只是手机本地的字幕读不到。
     */
    object OpenAllFilesAccess : VrAction()

    /**
     * 2.5.0-alpha9：让用户自己挑一条字幕文件。
     *
     * 这是「同名查找」之外的第二条路，也是唯一**不需要任何权限**的那条：
     * SAF 交给 App 的 `content://` 自带一次性读权限，与分区存储、与
     * 「所有文件访问」都无关。片子叫 `IMG_2031.mp4`、字幕叫 `中英对照.srt`
     * 这种不同名的情况，只有这条路能走通。
     */
    object PickSubtitleFile : VrAction()

    /**
     * 2.5.1-alpha17：空间音频「系统未开启」时，**只在 VR 内说清楚怎么开**。
     *
     * alpha16 曾把它做成一次「跳系统声音设置」的凝视。那是错的：这是 Cardboard，
     * 离开本 Activity 就等于退出 VR，用户得把手机从盒子里取出来才能看见那个页面，
     * 装回去还要重新对位。所以这条路只能停在本屏——给一句「取出手机去开、回来会自动认出」，
     * 由用户决定什么时候退出，不由我们替他退出。
     *
     * 公开 API 里没有 `Spatializer.setEnabled`（system API，见台账 alpha15 条），
     * 应用只能声明「这条音频要不要空间化」；真正的总闸在系统「声音 → 空间音频」。
     * 用户取出手机开完之后，回到前台 `VrCoordinator.onReturnForeground` 会重读一次，
     * 卡片值自己变成「固定声场」。
     */
    object HintSoundNeedsPhone : VrAction()

    /**
     * 2.5.0-alpha2：主题进 VR。控制台 / 设置里循环切三套手机主题，
     * VR 侧只换强调色，面板与卡片仍是哑光中性面。
     */
    object CycleTheme : VrAction()

    /**
     * 2.5.2-alpha20：按**名字**直选主题（稿 `.pg2` 主题四段那种四选一）。
     *
     * 和 [CycleTheme] 并存：cycle 是控制台那枚单键「下一套」，这里是设置页里点哪套是哪套。
     * 只接受 ThemeStore.ids 里的 id，非法 id 直接忽略（不做静默回落，免得点了没反应还不知道为什么）。
     */
    data class SetTheme(val id: String) : VrAction()

    /**
     * 2.5.2-alpha20：按投影直选（稿 `.pg1` 投影模式三枚 chip）。
     *
     * 与 [SetFormat] 的分工：SetFormat 是「整套格式」（含立体布局与张角），必须带完整 VrFormat；
     * 这里是**只换投影**、保留当前立体布局与张角，用于设置页那三枚 chip。
     */
    data class SetProjection(val projection: Projection) : VrAction()

    /**
     * 2.5.1-alpha22：明暗（夜 / 日）。与 [CycleTheme] 是两条独立的路 ——
     * 强调色管「哪支笔」，明暗管「写在哪种纸上」。
     *
     * 只落 UI 玻璃与文字，**不动 3D 环境**：环境由 SceneRoom 的三档几何决定，
     * 不随明暗变（这是 alpha14 的口径 —— 换环境是换地方，不是换灯）。
     */
    object CycleLook : VrAction()

    /**
     * 2.5.5-alpha10：明暗**点到哪档就是哪档**。
     *
     * 原来只有 [CycleLook]：片库右上两枚小图标点哪个都往后翻一格（那里是「图标对」
     * 的语义，翻页没错）。但设置页「界面与操作」的「外观」是**段选**，段选的语义是
     * 点哪个是哪个 —— 两档还要用户自己算下一格，等于白摆两个按钮。
     * 图标那边继续用 CycleLook 不动。
     */
    data class SetLook(val id: String) : VrAction()
    /** 2.5.1-alpha25：片库视图在「4 列海报格 / 2 列列表」之间切（稿 .vs 那一组）。 */
    object ToggleLibraryView : VrAction()
    /**
     * 2.5.2-alpha15：片库第三档「海报墙」（竖版 2:3 封面墙）。
     *
     * 与 [ToggleLibraryView] 分开两支而不是合成一个 `SetLibraryView(mode)`：片库
     * 工具栏是三个各自高亮的图标键，点谁就进谁，不是循环按钮 —— 合成一支的话，
     * 用户点「列表」时如果当前正是列表，会莫名其妙跳到海报墙。
     */
    object ToggleLibraryPoster : VrAction()
    /**
     * 2.5.5-alpha8：直接「进第 N 档视图」（[com.gazereel.vr.ui.VrSettings.LIBRARY_VIEW_GRID] /
     * `_LIST` / `_POSTER`）。
     *
     * 上面两支 Toggle 是「在某一档上再点一次 = 退到另一档」的循环语义，配在三枚**各自
     * 高亮**的图标键上就有一个真错：从海报墙点「卡片格」时 `!libraryList` 为 true，
     * 结果落到**列表**——点谁没进谁。三枚键改成各发一支 Set，点谁就是谁。
     */
    data class SetLibraryView(val mode: Int) : VrAction()
    /**
     * 2.5.3-alpha2：片库头行 chip 的下拉菜单（`"scene"` / `"sort"`）。
     *
     * 参数是菜单名而不是布尔：同一时刻只有一张菜单，再点同一个 chip 要收起
     * （`key` 相等 → 置空），点另一个 chip 要换张 —— 这两条都在协调器一处表达。
     */
    data class ToggleLibMenu(val key: String) : VrAction()
    /**
     * 2.5.2-alpha15：VR 内「重扫片库」。
     *
     * 一直没有这个入口，是因为扫描只长在配置页上：想扫新片就得把手机取出盒子、
     * 退出 VR、跑一遍配置页、再装回去重新对齐。这条动作把「收尾」留在 VR 里。
     */
    object RescanLibrary : VrAction()

    /**
     * V2.9：把凝视「上膛」。
     *
     * 只由触发键单击发出。它是进 VR 之后的第一个动作，在此之前准星不确认任何目标，
     * 所以配戴过程中的晃动不会误开视频。
     */
    object ArmGaze : VrAction() { override val priority = 4 }
    // V2.28：ResetForward 已移除。按钮在面板下方，凝视它时视线必然离开舒适中心，
    // 而它又是瞬跳 re-center，等于把「低头看按钮」写成了新的正前方。
    // 现在正前方只在进 VR 时定一次，需要微调请用 AlignForward（带确认卡）。
    object LockView : VrAction()
    object ClearFormatMemory : VrAction()

    /**
     * V2.33 / B13：设置浮层「瞳距 · 边看边调」。
     *
     * 进这个态时视频不暂停、不重开、不铺压暗层——瞳距要看着左右画面能不能合上才调得准，
     * 而原来的设置浮层用 0xEE 面板铺满画布，一进去画面就被盖住了。
     */
    object StartIpdTuning : VrAction()

    /** 退出「边看边调」：立刻把音量键还给音量，调节条淡出。 */
    object StopIpdTuning : VrAction()

    /** 粗调 2.0mm ↔ 微调 0.5mm；两者叠加到同一个 0.5mm 单位的值上。 */
    object ToggleIpdMode : VrAction()

    /** B14：音量 / 亮度调节条上的「完成」——主动收起，不等它自己淡出。 */
    object DismissAdjust : VrAction()
}

/** 世界锁定 UI 上的可凝视区域；坐标用 UI 画布像素，左右眼共用同一份布局。 */
data class GazeTarget(
    val id: String,
    val label: String,
    val rect: RectF,
    val action: VrAction,
    /**
     * 2.5.1-alpha12：这个目标支持「按住不放连续推进」（见 `GazeRepeat`）。
     *
     * 只给**幂等且方向明确**的动作：翻页、快进快退。
     * 「打开一部片」「切开关」绝不能标 —— 多停两秒就会连开两部 / 反复开关。
     */
    val repeatable: Boolean = false,
    /**
     * 2026-12-09：凝视「蓄力」要照亮的是**元素自己那张卡**，不是命中区。
     *
     * 命中区常带外扩（见 `libHit` / `adjTrack` 的 padding），拿它去画光层会比卡
     * 大一圈、看着像描错了对象。这里单独记视觉矩形与圆角；不传就退回 [rect]。
     *
     * 口径来自稿 `GazeReel-界面.html` 的 `.gz`：`left/top/width/height` 取元素
     * bounding box、`border-radius` 取 `borderTopLeftRadius`，与元素完全重合。
     */
    val liftRect: RectF? = null,
    val liftRadius: Float = 0f
)
