# GazeReel 界面自查台账

配合 `output/design/function-audit-*.html` 使用。规则：**每轮全量复核所有 open / deferred，不允许只报新增**；状态四值 `open` / `deferred` / `fixed` / `wontfix`；`deferred` 必须写理由 + 可判断的复查触发。

- 最近一轮：2026-12-04 深夜（三） · 2.5.0-alpha9（从文件选字幕 SAF + 字幕样式页第五行溢出修复）· 基线 `78a8cce` + `587515c`
- 本轮结论：新增两条并当轮修好 —— **G10（P1）** 字幕只有「同名查找」一条路，补上系统文件选择器这条零权限、不要求同名的第二条路，实测选不同名 GBK 字幕得 3 条并在双眼里出字；**G11（P2）** 「字幕样式」页第五行「时间」自 alpha8 上线起最右一格越出面板 180px，实拍「归零」只剩半个字，改 3 格后右缘与上面四行齐平
- **核对方式声明**：本轮全部装机实拍（`emulator-5554`，1080×2400 @420dpi，API 35；VR 内实际为横屏 2400×1080，adb 点击必须用横屏坐标）。浮层里的凝视类按钮在无头模拟器点不到，本轮用**一次性 intent 触发（验完即删，已确认工作树无残留）**打开浮层与文件选择器取证；证据存 `output/audit/20261204/`（`39`–`43`，均为旋转到正向的截图）
- 口径提醒：手机端无定稿设计稿，DPP-1.0 中仍为 `pending-baseline`；本台账所有「对齐」结论都不包含「像不像设计稿」这一项。

## 问题台账

| ID | 级别 | 问题一句话 | 状态 | 首见 | 最近核对 | 延后理由 | 复查触发 |
|---|---|---|---|---|---|---|---|
| A1 | P1 | VR 空片库文案指向「手机里的视频」与「换片库添加设备」两个不存在的动作；0 片源时换片库还不可点 | open | 2.4.0-alpha3 | 2026-12-04：VR 内首次实拍空库（`02-vr-external.png` / `06-back-clean.png`）——顶栏「片库 · 0 部 · 凝视一格即播放」+ 左栏「换片库」在 0 片源时仍显示；文案未改，仍 open | — | 每次动片库空态 / 放开空库进 VR 时 |
| A2 | P0 | 手势有实现、有持久化，但界面无任何开关 | fixed | 2.4.0-alpha3 | 2.5.0-alpha1，手机与 VR 第 3 页各三个独立开关，实测独立生效、重启保留 | — | 下次动 `GestureRecognizer` 时回归 |
| B1 | P1 | 「＋ 加片库」与「找不到设备？手动填地址」绑同一函数、弹同一对话框 | fixed | 2.4.0-alpha3 | 2.5.0-alpha5（2026-12-03）：已分流——「＋ 加片库」改为带路（滚到两张入口卡并脉冲），「手动填地址」仍弹 SMB 框；实拍 `41-b1-add` / `42-b1-manual`，两处不再同框 | — | 动首屏入口时回归 |
| B2 | P1 | 设置被拆成两半、互不告知 | fixed（单向） | 2.4.0-alpha3 | 2.5.0-alpha1：界面大小 / 步长 / 倒计时已进 VR 第 3 页；反向仍缺凝视时长（见 E4） | — | 补齐 E4 后转 fully fixed |
| B3 | P1 | 一屏两个「退出」：柜子页右上电源图标 = 退出 VR，与底栏「← 回片库」并存；浮层内「返回」与「← 返回设置」同义不同词 | 部分修 | 2.4.0-alpha3 | 2.5.0-alpha2：设置第 1 页「返回」→「关闭」已改；柜子页电源键 vs 「← 回片库」两条退出路径未动 | — | 下次动柜子页 / 播放页底栏时 |
| B4 | P2 | 「重定正前方」三处入口，其中控制台工具键与设置卡同义 | fixed | 2.4.0-alpha3 | 2.5.0-alpha2：控制台工具键与设置第 1 页的入口都删了，只剩播放页双击 | — | 动双击手势时回归 |
| C1 | P2 | 瞳距在同一浮层两套操作：卡片 ±0.5 与页脚「瞳距边调」 | open | 2.4.0-alpha3 | 2.5.0-alpha1，`2069 / 2089`，页脚仍是 highlighted 按钮 | — | 下次动瞳距时 |
| C2 | P2 | 同一「全画幅」：手机两个分段钮，VR 单开关 | open | 2.4.0-alpha3 | 2.5.0-alpha1，`VrUiLayer.kt:2007` 单开关未变 | — | 下次动鱼眼设置时 |
| C3 | P3 | 「最近加入」在最新一部即当前片时空成假空态「还没有新片」 | open | 2.4.0-alpha3 | 2.5.0-alpha1，`VrUiLayer.kt:1022-1031` 逻辑未变 | — | 下次动右栏两卡时 |
| D1 | P2 | 两端无共享令牌：手机三套 `gr_*` 主题，VR `VrTheme` 常量硬编码；字号阶梯无对应表 | open | 2.4.0-alpha3 | 2.5.0-alpha1，手机侧已抽色，VR 侧仍写死 | — | 下次加皮肤 / 改字号时 |
| E1 | P1 | 主题三选一只作用于手机端，VR 固定琥珀，界面上没有「仅手机端」的说明 | fixed | 2.5.0-alpha1 | 2.5.0-alpha2：`VrTheme.applyFor(themeId)` + 设置第 3 页「主题」卡 + `CycleTheme`，VR 强调色随手机主题 | — | 动 VrTheme 时回归三套色 |
| E2 | P1 | 音量双真相：手机只写档位（实测 4/5），VR 以系统实时值为基准（系统 5/15≈33%），VR 卡片显示存储值 | fixed | 2.5.0-alpha1 | 2.5.0-alpha2：口径定为「绝对同步」——10 档 ↔ 系统 15 刻度，`ContentObserver` 单向回推，手机设置页同用 10 档 | — | 动 SystemVolume 时回归 |
| E3 | P2 | 主题说明写「切换后这一页会立即重绘」，实际 `dialog.dismiss() + recreate()`，设置整页关闭 | fixed | 2.5.0-alpha1 | 2.5.0-alpha5（2026-12-03）：recreate 后自动重开设置页（`reopenSettingsAfterRecreate` + `post`）；三套主题实拍——点主题后设置页原地留存、颜色已新（`25` / `53` / `54`） | — | 动主题切换实现时回归 |
| E4 | P2 | 双端镜像缺反向：「凝视时长」（默认 1200ms）只在 VR 有，手机无对应控件 | open | 2.5.0-alpha1 | 2.5.0-alpha1，`VrUiLayer.kt:2070` / `dialog_settings.xml` 无该项 | — | 补齐 B2 反向时 |
| E5 | P2 | 设置内多数触摸目标 <48dp：主题键 109×40、预设 80×33、± 44×40、恢复默认 338×44 | fixed | 2.5.0-alpha1 | 2.5.0-alpha5（2026-12-03）：`dialog_settings.xml` 里 30–47dp 高度全部 48dp、± 键宽 44→48；实测 主题 109×48、鱼眼 ± 48×48、画幅 104×48、恢复默认 338×48、瞳距 ± 165×48（`50` / `51`） | — | 动设置布局时回归 |
| E6 | P2 | 空库主按钮「先加一个片库」仍满亮可点，点了只出一张同名错误卡，无禁用态 | fixed | 2.5.0-alpha1 | 2.5.0-alpha5（2026-12-03）：改为 `guideToEntries()` —— 滚回入口区 + 两张卡脉冲 + 状态条「先选一个入口 · 待选择」，实拍 `40-e6`；不再插同名卡 | — | 动首屏空态时回归 |
| E7 | P3 | `preview_ui_pages.py` 与实现脱节（曾 3 按钮页脚 vs 实现 4 个、11 格 vs 实现 8 格），仍打印「全部通过」 | 部分修 | 2.5.0-alpha1 | 2.5.0-alpha2：页脚 4 等宽、设置第 1 页改 8 格 2×4 已同步；仍缺设置第 3 页、字幕两个浮层、库里 6 柜以外的页，且脚本是静态复刻、不读真实层 | 静态复刻改造成本高于收益，改为「只复刻改动页 + 正文注明未覆盖页」 | 下次动设置第 3 页 / 字幕浮层时 |
| E8 | P3 | VR 灰字两档低于 4.5:1：Ink4/面板 4.27、Time/面板 3.92，Ink4 用在空态行动指令上 | open | 2.5.0-alpha1 | 2.5.0-alpha1，WCAG 公式实算 | — | 下次动 VrTheme 灰阶时 |
| F1 | P1 | 手机设置「播放与显示」页脚写「与 VR 内设置写同一份存储，两端改都立即生效」，但 VR 设置已删亮度 / 音量，用户找不到「VR 内」那一端 | fixed | 2.5.0-alpha4 | 2.5.0-alpha5（2026-12-03）：改文案为「字幕与显示开关和 VR 内设置共用一份存储；亮度、音量在这一页调，进 VR 后按这里的值走」；实拍 `23-fix-footer`。复核纠正：亮度压视频层、音量同步系统刻度，两项**确实共用同一份存储**，原判「说不成立」过度，实为承诺了两个端上都能改 | — | 动 VR 设置卡时回归 |
| F2 | P2 | 双端镜像反向缺口之二：「字幕样式」（小/中/大 + 底色）只在 VR 设置，手机设置「字幕」仅一个开关 | open | 2.5.0-alpha4 | 2026-12-03：`VrUiState.kt:294` `SUBTITLE_SIZE_LABELS` 在 VR；`dialog_settings.xml:1111` 手机只有 `playSubtitles` 开关 | — | 补齐 E4 时一并处理 |
| F3 | P1 | 首屏副标题「先加一个片库，再放进纸盒」是静态文案，有 1 个片库 8 个视频时仍照原样显示 | fixed | 2.5.0-alpha4 | 2.5.0-alpha5（2026-12-03）：按状态三分（无库 / 空库 / 已就绪）；实拍 空态「先加一个片库，再放进纸盒」→ 有库「片库已就绪，放进纸盒就能看」（`20` / `22`） | — | 动首屏标题区时回归 |
| F4 | P2 | 日志页顶栏四键仅 35dp 高（复制 / 清空 / 返回 53×35、界面快照 79×35）；且日志页整页纯黑无卡片，与其余页卡片化不一致 | 部分修 | 2.5.0-alpha4 | 2.5.0-alpha5（2026-12-03）：四键改 48×48——实测 复制 / 清空 / 返回 48×48、界面快照 72×48（`52-log-48`）；视觉一致性未动 | 日志页是等宽文本页，卡片化反而降可读性，且用户未提过观感 | 若用户提出日志页视觉 |
| F5 | P3 | 同页同一类动作三种尺寸：瞳距 ± 165×48 大钮、亮度/音量 ± 165×40、画面与鱼眼 ± 44×40 小方钮 | deferred | 2.5.0-alpha4 | 2.5.0-alpha5（2026-12-03）：高度已统一 48dp，宽度仍是两类（撑满 165 / 方钮 48） | 两类对应两种密度——鱼眼四项是密集列表用方钮、单行调节撑满一行，刻意保留 | 抽步进控件时 |
| G1 | P1 | 从文件管理器/相册「用凝影打开」，进 VR 先被「戴稳了？按触发键开始」整屏拦住；片其实已在后台起播，画面被浮层遮住——8 秒的自拍片进到可视态时已播完 | fixed | 2.5.0-alpha6 | 2026-12-04：`02-vr-external.png`（浮层盖在片库页）、`03-vr-playing.png`（浮层压着正在播的 180° SBS，帧计数已 159）为修复前。修法：`openExternal` 里 `gazeArmed = true` —— ArmGaze 防的是「塞手机、调头带时蹭到触控片」，而 ACTION_VIEW 是用户在别的 App 里明确点选，不该再拦。修后 `14-open-now.png`、`22-after-reboot.png` 均为直达播放、无浮层 | — | 动 ArmGaze / 外部打开路径时回归 |
| G2 | P2 | 从播放退回片库时，上一部片的最后一帧继续画在半透明面板背后（空片库页背后杵着定格网格） | fixed | 2.5.0-alpha6 | 2026-12-04：`VrRenderer` 视频层加 `state.screen == VrScreen.PLAYER` 前提。修复前 `04-vr-after-back.png`（网格透出），修复后 `06-back-clean.png`（纯黑底 + 面板） | — | 动视频层绘制条件 / 加叠层时回归 |
| G3 | P2 | 短片播完（ENDED）后按钮不复位、按了也不重播：控制台仍显示「暂停」，进度停在 `00:08 / 00:08`，单击落在空处没有任何反应 | fixed | 2.5.0-alpha6 | 2026-12-04：三处一起修 —— ① `autoPlayNext` 无下一部时 `playing/wantPlay` 收态（日志「没有下一部 · 停在当前片」）② `PlayerController` 在 `STATE_ENDED` 把 `playWhenReady` 一起放下（键形跟 `wantPlay` 走，不清就一直画「暂停」）③ `togglePlay` 遇到 ENDED 先 `seekTo(0)` 再播。修后 `23-ended-ok.png` 显示 ▶ + `00:08 / 00:08`；重播链路日志 `state=ENDED → TogglePlay → BUFFERING → READY` | — | 动 ENDED / 自动连播 / 控制台键形时回归 |
| G4 | P2 | 已经在 VR 里时再从别处「用凝影打开」另一部片，系统把 intent 投给现有实例（日志 `Activity not started, intent has been delivered to currently running top-most instance`），Activity 没有 `onNewIntent`，用户看到的是**什么都没发生**；若不加 `singleTop`，换 URI 还会在栈上再叠一个 VrActivity（日志里整套 `stage=` 重跑，GL 与片库重建，连点几次返回要按几次） | fixed | 2.5.0-alpha6 | 2026-12-04：`VrActivity.onNewIntent` + manifest `launchMode="singleTop"`。修后日志 `[play] external 热打开 1000000252` → `external open test-2d-grid-720p.mp4` → 判成 `2D 银幕 · Mono`，`stage=ready` 只出现一次（`21-hot-singletop.png`） | — | 动 `VrActivity` 生命周期或 launchMode 时回归 |
| G5 | P0 | 从外部打开视频，十几秒后界面整体落回桌面：`ForegroundServiceDidNotStartInTimeException`，进程被系统杀掉。极易被当成「截图拍早了」——`27-tail-hint.png` 当时就是这么被误读的 | fixed | 2.5.0-alpha6 | 2026-12-04 晚：`VrActivity.boot()` 末尾才 `startForegroundService`，而服务与 Activity 同进程，`Service.onCreate` 排在 GL / Cardboard / ExoPlayer 初始化之后，模拟器上 5 秒窗口被吃光。修法两条：① `startForegroundService` 提到 `boot()` **之前**（`startPlaybackService()`）；② `PlaybackService.onCreate` 里通知渠道 + `startForeground` 整段 `runCatching`，失败记 `[svc] startForeground 失败 …` 并 `stopSelf()`，不让异常把 5 秒耗到超时。实测 `adb reboot` 后外部打开跑满 8 秒到 ENDED，`crash` 缓冲为空 | — | 动 `PlaybackService` / `VrActivity.onCreate` 顺序 / manifest 前台服务声明时回归；真机（省电策略更狠）需补一次 |
| G6 | P2 | 短片播完后停在末帧，屏幕上没有一个字说明「播完了」；控制台收起时单击只叫出控制台、不重播——「片尾按一下重看」这条路在界面上完全不可发现，VR 里再让用户凝视 60px 的播放键也不现实 | fixed | 2.5.0-alpha7 | 2026-12-04：① `VrUiState.atTail` 做**唯一判据**（`durationMs > 0 && !playing && !buffering && positionMs >= durationMs - TAIL_MS`，`TAIL_MS = 300`），顶行文案 / 片尾提示 / 触发键短路三处共用，不再各写一遍；② `TriggerDispatcher` 片尾是 `ShowConsole` 的例外（`consoleWasHidden && !tuning && !before.atTail`），放行到 `TogglePlay`，由 ENDED 分支 `seekTo(0)` 重播；③ `VrUiLayer.drawTailHint` 居中偏下画一条 pill「播完了 · 按一下重看」（暗底 + 中性灰描边，不随主题变色），控制台显示时顶行追加「· 已播完」。实测 `28-tail-hint.png`（pill 出现）、`30-replay-playing.png`（按后 `t=1.75s`、进度条回 `00:01`），日志 `state=ENDED → TogglePlay → BUFFERING → READY` | — | 动 `atTail` 判据 / 控制台单击语义 / 播放层底部绘制区时回归 |
| G7 | P1 | GBK / GB18030 编码的 srt 在中文片子里极常见，此前一律按 UTF-8 解，结果是整条乱码或直接 0 条——用户看到的是「字幕文件明明在，播放器说没有」 | fixed | 2.5.0-alpha8 | 2026-12-04 深夜：`SubtitleTrack.decode` 拆成 `decode`/`decodeToText`/`decodeStrict`，顺序改为 BOM 三态（UTF-8 / UTF-16LE / UTF-16BE）→ **严格 UTF-8**（`CodingErrorAction.REPORT`，抛异常即判非 UTF-8）→ GB18030 宽松 → UTF-8 兜底。判据用「严格解码是否抛异常」而不是乱码率：UTF-8 的字节结构约束强，几乎不会假阴性；乱码率阈值在短句上判不准。实测 7 组编码：GBK / GB18030（含镕铄龘）/ UTF-8 / UTF-8+BOM / UTF-16LE+BOM / UTF-16BE+BOM / ASCII 各 1 条，设备端 `36-subtitle-gbk-ok.png` 实拍「第一句：中文应当正常显示」 | — | 无 BOM 的 UTF-16 仍解不出（0 条），已记入 CHANGELOG 已知项；动 `decode*` 时对照这 7 组回归 |
| G8 | P0 | **手机本地片子读不到外挂字幕**：从相册 / 文件管理器「用凝影打开」的片子是 `content://` URI，同目录的 `.srt` 不是媒体文件，分区存储下普通权限 App 查 `MediaStore.Files` 返回空——字幕永远是摆设。这是「给别人用的本地播放器」的致命缺口 | fixed | 2.5.0-alpha8 | 2026-12-04 深夜：用户当面裁定**方案 A（申请所有文件访问）**而非 SAF 选目录（B）。① manifest 加 `MANAGE_EXTERNAL_STORAGE`（`tools:ignore="ScopedStorage"`）；② 新增 `MediaAccess`（`hasAllFiles()` / `requestIntent()`，优先 `ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION`）；③ `SubtitleRepository.sidecar()` 对 `content://` 走 `mediaSidecar()`：查视频 `_data` → 算同名 `.srt`/`.vtt` 绝对路径 → 有权限就直读文件，否则退回 `MediaStore.Files` 精确等值查询（用 `_data = ?` 不用 LIKE，避免下划线通配）；④ 字幕轨道页在无权限时多一行「开启「所有文件访问」」按钮，底部改提示「只是被系统挡住，不是文件不存在」；⑤ `onReturnForeground` 比对权限变化，由无变有自动重试加载。实测：未授权 `字幕 0 条 · 文件访问=关`；`appops set … allow` 后回前台 → `所有文件访问 → 已开启` → `sidecar 直读 /storage/emulated/0/Movies/test-180-sbs.srt` → `字幕 3 条 · 轨=[srt]` | 权限被系统撤回时轨道页会重新出现入口（`allFilesAccess` 是运行时状态、不是设置项）；Google Play 上架需走「所有文件访问」申报例外 | 动 `SubtitleRepository` 构造签名 / `sidecar` 分支、或改 manifest 权限时回归；真机需实测「首次授权 → 自动重试」 |
| G9 | P2 | 字幕和声音差半拍时无处可调——只能自己改 srt 文件的时间轴 | fixed | 2.5.0-alpha8 | 2026-12-04 深夜：`VrSettings.subtitleDelayMs`（步长 500ms、上限 ±5000ms）+ `subtitleDelayLabel`（`+1.5s` / `−0.5s` / `0`），持久化 `subtitle_delay_ms`；渲染处改成 `cueAt(state.subtitles, positionMs - subtitleDelayMs)`。字幕样式页加第五行「时间」：`早 0.5s` | 当前值 | `晚 0.5s` | `归零`，到头一侧不画按钮改画「±5s 到底」（画了也点不动，等于假选项）。实测把值写 3000 后：`t=0.65s` 无字幕、`t=7.955s` 显示的是覆盖 3.5–5.5s 的**第二句**（`37-subtitle-delay-3s.png`），方向与幅度都对 | 第五行与提示语 / 关闭按钮的间距只有 6–10px，1080×2400 下不重叠但偏挤 | 动 `drawSubtitleStyle` 行距或 `SUBTITLE_DELAY_*` 常量时回归；三套主题未逐一实拍 |
| G10 | P1 | 字幕只有「同名查找」一条路：片子叫 `IMG_2031.mp4`、字幕叫「中英对照.srt」时读不到；没开「所有文件访问」时更是彻底没有入口——用户手里明明有字幕文件，界面上却没有任何办法把它给播放器 | fixed | 2.5.0-alpha9 | 2026-12-04 深夜（三）：加第二条路 `VrAction.PickSubtitleFile` + `ActivityResultContracts.OpenDocument`（MIME 放开成全通配，各 ROM 给 .srt 标的类型不一，按类型过滤会让文件变灰）。`SubtitleTrack.loadFromUri` 走 `resolver.openInputStream`（`RandomAccessSourceFactory` 按 path/URL 工作，不认 SAF 树 URI），仍受 512KB 上限，`OpenableColumns` 取显示名；`pickedSubtitleName` 不落盘，换片 / 外部打开新片 / 用户改选轨三处清空；`loadSubtitles` 加守卫，手选在用时不拿同名文件盖掉。浮层第 5 行（369–425）动作行：未授权左右半栏（「从文件选字幕…」+「开『所有文件访问』」），已授权全宽（「…（不同名也能用）」）。实测选 `Download/中英对照字幕.srt`（与片子不同名、GBK）→ 日志 `手选字幕 · 中英对照字幕.srt · 3 条 · 首条「第一句：中文应当正常显示」` → 双眼各一条字幕；两条权限分支的浮层均实拍 | — | 动 `SubtitleRepository` 加载顺序 / `pickedSubtitleName` 清理点时回归；真机纸盒下凝视点选未验 |
| G11 | P2 | 「字幕样式」页第五行「时间」最右一格被面板右缘裁掉，实拍里「归零」只剩半个「归」字压在裁切边上——这一行自 alpha8 上线起就没被人眼看过（凝视点不到，浮层无法在模拟器里操作） | fixed | 2.5.0-alpha9 | 2026-12-04 深夜（三）：根因是 `UiGrid.row(1, 4, …, 4, 1)` —— `cols` 是「占几栏宽」而不是「结束于第几栏」，从第 1 栏（x=320）起铺 4×184+3×16=784，终点 1104，越过面板右缘 924 整整 180。改成 3 格（早 0.5s / 晚 0.5s / 归零），正好落在 320..904；当前值挪进左侧标签「时间 · +1.5s」，读数比原来那个不可点的小格子更靠前。实测 `t4`（值 0）/ `t5`（+1.5s，日志 `+0.5 → +1.0 → +1.5`）两态，右缘与上面四行齐平 | 与提示语（基线 424）、关闭按钮（434）的间距仍偏挤，未在本轮调整 | 动 `drawSubtitleStyle` 行距时一并看间距 |

## 已修项（保留记录，供回归）

| ID | 原问题 | 修于 | 验证 |
|---|---|---|---|
| A2 | 手势有实现无入口 | 2.5.0-alpha1 | 手机 + VR 各三开关；只关摇头其余照常；重启保留 |
| B2 | 设置两端各半 | 2.5.0-alpha1（单向） | VR 第 3 页含界面大小 / 步长 / 倒计时，与手机同值；反向缺口转 E4 |

## 本轮 PACES 缺口（不进台账，但每轮重报）

- Path：VR 设置三页、播放层 6 项**部分解除** —— alpha6 起 `VrActivity` 已导出，模拟器可直达；触发键（屏幕点击 = `VrActivity.onTouchEvent`）已实测可用，播放/暂停、返回、片库空态都走通了。仍缺：凝视类交互（选格式格、条上落档、切页）——无头模拟器无法转头，凝视落点固定死在正前方。
- Context：仅 1080×2400 @420dpi 一个视口；平板 / 横屏 / 其它 DPI 全缺。**注意 VR 内是横屏 2400×1080，adb 点击必须用横屏坐标**。
- Edge：1 部片、100+ 部片、超长文件名、SMB 失败重试未测。本轮新增覆盖：片库 0 部时从外部 intent 起播（`items=0`）、`content://` 无授权位（拒绝路径）。
- 证据：真机纸盒验收 0/9（`tools/verify_device.sh` 未跑）。
- 2026-12-03 记：VR 内界面当时 **Blocked**（`am start` 报 `SecurityException: not exported`）。
- 2026-12-04 解除：`VrActivity` 已导出并有 `ACTION_VIEW` filter，VR 片库空态 / 2D 影院 / 180° 半球 SBS 播放 / 控制台 6 键 / 格式确认 12 格 均已实拍（`02`–`10`）。
- 2026-12-04 晚追加：外部打开 → 播完（ENDED）→ 单击重播 全链路实拍（`22` 起播 / `23` 结束态 ▶ / `25` 重播）；热打开换片（`21`）。**仍缺凝视类交互**：无头模拟器准星固定死在正前方，控制台上的具体按钮点不到，只能靠触发键的「空白处单击」语义。

## 变更记录

| 时间 | 任务 | 条目 |
|---|---|---|
| 2026-12-02 | 2.5.0-alpha2 界面收口 | 新增 E1–E8 中的 E1、E2、E5–E8；B3、E7 转「部分修」；B4 转 fixed |
| 2026-12-03 | GazeReel 界面自查（模拟器实拍） | B1 / E3 / E5 / E6 补实拍证据；新增 F1–F5；刷新「最近一轮」与核对方式声明 |
| 2026-12-03 晚 | GazeReel 界面自查修复轮（alpha5） | B1、E3、E5、E6、F1、F3 转 fixed；F4 转部分修（尺寸已修、视觉延后）；F5 转 deferred；刷新「最近一轮」与核对方式声明 |
| 2026-12-04 | 本地播放器第一批（alpha6）：导出 VrActivity + 外部打开 | 新增 G1（外部打开被 ArmGaze 拦）、G2（退播放残影，当轮修好）、G3（ENDED 后按钮不复位）；A1 补 VR 实拍、状态仍 open；PACES 的 VR Blocked 解除并补「横屏坐标」提醒；刷新「最近一轮」与核对方式声明 |
| 2026-12-04 晚 | 第一批收口（alpha6 追加修复，装机二测） | G1 转 fixed（`gazeArmed`，`14` / `22`）；G3 转 fixed（`autoPlayNext` 收态 + ENDED 置 `playWhenReady=false` + `togglePlay` seekTo(0)，`23`，日志 ENDED→BUFFERING→READY）；新增 G4（热打开不生效 / 换片叠栈，`onNewIntent` + `singleTop` 修好，`21`）；「本轮结论」刷新 |
| 2026-12-04 深夜 | 片尾提示（alpha7）+ 前台服务超时崩溃 | 新增 G5（`ForegroundServiceDidNotStartInTimeException` 把进程带走，服务启动挪到 `boot()` 之前 + `onCreate` 全兜住，`adb reboot` 后复测无 crash）、G6（片尾无提示且单击不重播，`atTail` 单一判据 + 触发键例外 + pill，`28` / `30`）；「最近一轮」与核对方式刷新 |
| 2026-12-04 深夜（二） | 字幕第二批（alpha8）：GBK 兜底 + 延迟微调 + 所有文件访问 | 新增 G7（GBK 乱码，严格 UTF-8 判据 + GB18030 兜底，7 组编码实测）、G8（手机本地片子读不到外挂字幕，方案 A `MANAGE_EXTERNAL_STORAGE` + 直读路径 + 授权入口 + 返回自动重试，`appops` 实测 0 条 → 3 条）、G9（字幕延迟无处可调，第五行「时间」±5s，渲染改 `positionMs - subtitleDelayMs`，写 3000 实测 t=7.955 显示第二句）；删除控制台顶行「· 已播完」，片尾说法只留 pill 一处；补 `36` / `37` / `38` 三张证据 |
| 2026-12-04 深夜（三） | 字幕第三批（alpha9）：从文件选字幕（SAF）+ 第五行溢出修复 | 新增 G10（字幕只有同名查找一条路，OpenDocument 手选 + `loadFromUri` + `pickedSubtitleName` 三处清理，实测不同名 GBK 字幕 3 条）、G11（第五行「时间」第 4 格越出面板 180，`row(1,4,…,4,1)` 误用，改 3 格 + 值进标签）；G9 的「偏挤」保留为待观察 |
