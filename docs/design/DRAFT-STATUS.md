# 设计稿清单与改动方向台账

**这份文件回答两个问题：这份稿是不是当前基准、它上下次改动是谁批准的。**

判据在 `tools/check_draft_direction.py`。它读三样东西：本文件的表格、`guardSince`、
以及 `git log`。判据不看我怎么说，只看有没有标记。

## 为什么要有它（2026-12-20）

`bee68f6` 那条提交的说明写的是「画面与环境三档补『投影模式』行，**与实现对齐**」——
这就把顺序颠倒了：稿是基准，代码是派生；「与实现对齐」等于让基准服从派生，之后任何
「码跟稿一致」的检查都失去意义（因为稿已经被改成码的样子）。
而且这种颠倒从提交说明上看是**正常提交**，没有任何东西会红。

所以立三条：

1. 每份稿在本表里有且只有一行（新增稿不登记 → 红）。
2. `guardSince` 之后的提交，只要动了 `docs/design/*.html`，说明里必须带方向标记：
   - `[稿→码]`：先改稿，同一提交里改代码；这是正常方向。
   - `[待批准]`：代码先有、稿后补（或反过来），必须在下节登记，等用户裁决。
3. 「待批准」小节非空时**不许发版** —— release.sh 会跑到这支判据，红就中止。

## 基线

```
guardSince: 7c9b168
```

`7c9b168`（2.7.0-rc2 版本号）之前的 47 条历史提交不追溯：那时还没有这条规矩，
现在补标记等于伪造时间线。已知倒置的提交登记在下面「历史倒置」，不算通过，算留案。

## 稿清单

| 稿 | 状态 | 代码内引用（判定实际实现） |
|---|---|---|
| `_verify_proj.html` | 辅助 | 一次性投影校验页，不上屏 |
| `overlay-actions-draft.html` | 参考·已取代 | 浮层动作钮已被 `fltPill` 单通道取代（2.7.0-rc2 删 `ovCol/ovAct`） |
| `phone-ui.html` | 定稿·已实现（O 屏 2.9.10 补：亮度卡三行——跟随系统亮度开关 / App 亮度 / 音量；跟随时 App 亮度轨道 `.slw.off` 置灰只读。2.10.0 补：caption 改写四条——亮度分两处（本页只管手机界面，VR 内亮度在控制台、进 VR 默认满档）、跟随置灰、关掉跟随以系统此刻亮度作起点、音量双向订阅。3.0.0 补：31 屏逐屏归属落到 `parity-phone-27.md`——assert 17 / stage 2 / gap 12，判据 `tools/check_phone_cover.py`；四屏首页态与四屏更新态是 gap（代码无该形态），横屏四屏是 gap（只有结构判据），见 TODO-09/10/11） | `SetupActivity.kt`（31 屏逐屏归属见 `parity-phone-27.md`） |
| `visionos-align-sample.html` | 已对账（2.10.1，逐项读数见 `parity-D1.md` §一：环/描边/弧/数字/三行逐项同值；差异 D1-a 卡尺寸倍率、D1-c 状态行措辞） | VrUiLayer.kt:4240–4295 |
| `visionos-armed-sample.html` | 已对账（2.10.2，`parity-D2.md` §一：环 r37/描边 2/内点 7.2 逐项同值；差异 5 条：柔光晕缺、环 22%→62%、字重字距、环到字间距 54→8、圆心 +11） | VrUiLayer.kt:1614–1648 |
| `visionos-binding-sample.html` | 参考·已取代（2.9.3 并入「外观 + 手势」两页；由 `visionos-settings-293.html` 取代。2.10.2 对账见 `parity-D2.md` §二，旧渲染函数已删） | — |
| `visionos-cabinets-sample.html` | 定稿·已实现 | VrAction.kt:249、VrUiLayer.kt:4152… |
| `visionos-centerline-sample.html` | 已对账（2.10.1，`parity-D1.md` §二：九个可量项全部同值或 ≤0.1%，含 30%/96.5% 两端与 9/3 双层） | CenterLineView.kt:36–62 |
| `visionos-controls-draft-v1.html` | 参考·已取代 | 控制台总草稿，已被各分稿（cabinets/fatal/filter/format/toast…）取代 |
| `visionos-fatal-sample.html` | 定稿·已实现 | VrUiLayer.kt:1603、VrUiLayer.kt:1650 |
| `visionos-filter-sample.html` | 定稿·已实现 | VrUiLayer.kt:3280、VrUiLayer.kt:3344 |
| `visionos-format-sample.html` | 定稿·已实现 | VrUiLayer.kt:98、VrUiLayer.kt:5384… |
| `visionos-gesture-sample.html` | 参考·已取代（同上，2.9.3 合并；骨架与 binding 同稿，控件对账见 `parity-D2.md` §三） | — |
| `visionos-ipd-sample.html` | 已对账（2.10.1，`parity-D1.md` §三：胶囊/轨道/四键/完成键/滑块/充能/范围逐项同值；差异 D1-b 舞台倍率、D1-d 圆角、D1-e 四个号偏小 25–45%） | VrUiLayer.kt:1929–2576 |
| `visionos-lib-photo.html` | 已核对（3.0.2，逐项同值见 `VrUiLayer.kt` 内注释：缩略图裁圆角 9、`.rth` 100×56、行 466×82 r12、`.rtt` 20/26、`.rts`/`.rtd` 15/21；与 placeholder 稿几何完全一致，差别只在缩略图画封面还是占位图） | VrUiLayer.kt:8529（`drawPosterInto` 半径 9）、VrUiLayer.kt:4334（`stackRow`） |
| `visionos-lib-placeholder.html` | 已核对（3.0.2，同 lib-photo 七项逐项同值；稿不分明暗，落地按 `VrTheme.onLight` 两档） | VrUiLayer.kt:8529（`drawPosterInto` 占位分支）、VrUiLayer.kt:8464（`cellRow`） |
| `visionos-libmenu-sample.html` | 定稿·已实现 | VrUiLayer.kt:2909 |
| `visionos-library-empty-sample.html` | 定稿·已实现 | VrUiLayer.kt:2712 |
| `visionos-library-sample.html` | 定稿·已实现 | VrUiLayer.kt:3033、VrUiLayer.kt:3045 |
| `visionos-library-views-sample.html` | 已核对（3.0.2，同上七项；本轮订正注释里的「圆角 14」→12，并把缩略图裁剪 12→9 与 `drawPosterInto` 对齐，贴角不再露底色） | VrUiLayer.kt:8464（`cellRow`）、VrUiLayer.kt:4334（`stackRow`） |
| `visionos-playstate-sample.html` | 定稿·已实现 | VrUiLayer.kt:4580、VrUiLayer.kt:7464 |
| `visionos-posture-sample.html` | 已核对（3.0.2，稿 610×280 r40 顶 180 / 标题 30@28 / 说明 20@94 / 两键 250×70 gap30@152 / 轨道 200×2@258 填62%；落地 488×224 = ×0.8、顶 144、两键 200×56 gap24、轨道贴卡底 350，三处有意不同已写进注释；字号走 `VrType.canvas()` 的 STAGE 0.768，几何按 0.8，族内一致） | VrUiLayer.kt:4627（`drawPosturePrompt`） |
| `visionos-screen-fisheye-sample.html` | 定稿·已实现 | VrUiLayer.kt:6694（码内以 `-fisheye-` 简写引用，全名未出现） |
| `visionos-screen-sample.html` | 定稿·已实现 | VrUiLayer.kt:6694 |
| `visionos-settings-sample.html` | 参考·已取代（行 72 / 三页 / 20 号字，2.9.3 起由 293 稿取代） | VrUiLayer.kt 旧骨架，仅历史对照 |
| `visionos-settings-293.html` | 定稿·已实现（2.9.4 补：`.nav` 改为带区 74..634 居中，`.nav a` 60/间 4；2.9.5 补：四页名收两字——播放 / 画面 / 外观 / 手势；2.9.6 补：外观页两行改半宽成对——字号｜界面透明度、明暗｜主题，仍 5 行；2.9.7 补：段选宽由内容算（.seg 96..220，删 .seg.wide）、左栏内边距 24 / 标题 36，修「明暗压主题」重叠；2.9.8 补：段组统一右对齐到行内距（.segs margin-left:auto），只有右对齐会压回标签才退回贴标签；2.9.9 补：手势候选 `重定` → `视角复位`、外观行与手机卡统一 `复位倒计时`；2.9.10 补：亮度两条拆开——手机 O 屏加「跟随系统亮度」开关、VR 控制台亮度条落到窗口；2.10.0 补：VR 亮度改为独立一档（默认满档、进 VR 接管、离开交还），手机页那套只管手机界面） | VrUiLayer.kt settingsHomePage / settingsScreenPage / settingsUiPage / settingsHandPage（行 92·108、段 44×220、基线 +0.05em）；左栏首行由带区算 228 |
| `visionos-stack-detail-sample.html` | 定稿·已实现 | VrUiLayer.kt:2628 |
| `visionos-subtitle-sample.html` | 定稿·已实现 | VrUiLayer.kt:5042、VrUiLayer.kt:5055 |
| `visionos-subtitle-style-sample.html` | 定稿·已实现 | VrUiLayer.kt:5150 |
| `visionos-toast-sample.html` | 定稿·已实现 | VrUiLayer.kt:1566 |
| `visionos-uiops-sample.html` | 定稿·已实现 | VrUiLayer.kt:6211、VrUiLayer.kt:6993 |

状态列口径：
- `定稿·已实现`：代码注释里按文件名引用了它 —— 有据可查。
- `未核对`：代码里找不到按名引用。不代表没实现，代表**我没核对过**，不许当成已实现用。
- `参考·已取代` / `辅助`：见备注，由人补。

## 历史倒置（留案，不追溯判红）

| 提交 | 日期 | 做了什么 | 为什么算倒置 |
|---|---|---|---|
| `bee68f6` | 2026-12-20 | 给 `visionos-screen-sample.html` 与 `visionos-screen-fisheye-sample.html` 补「投影模式」行 | 说明写「与实现对齐」：稿服从码。事后核查该行确实是先有代码（`16739cf`）、后补稿，属真漂移后补，方向可接受；但说明必须写「补录漂移」，不能写「与实现对齐」 |

## 待批准（未裁决 · 非空即不许发版）

暂无。

## 已裁决（用户已确认方向）

历史提交漏写方向标记、改稿与改码其实在同一次提交里，方向可接受。改写历史去补标记
等于伪造时间线，所以登记在这里；判据读到会打 `[已裁决]` 放行，不是沉默通过。
每行必须有日期与理由，缺一项不算数（判据只认这两列都非空的行）。

| 提交 | 日期 | 为什么算方向可接受 |
|---|---|---|
| `e3a2056` | 2026-12-21 | 同一次提交里先改稿（`phone-ui.html` 8 处开关类名 `swt`→`sw`）再改码（开关按 `.sw` 自绘 46×27 / 圆钮 21）；码是照改后的稿写的，属 `[稿→码]`，只是提交说明漏了标记。该包已作为 2.7.1-alpha11 发出，用户此后继续以这份稿为基准 |

## 用法

```
python tools/check_draft_direction.py     # 红=有稿没登记 / 有提交没标记 / 有待批准未裁决
```

