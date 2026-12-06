# GazeReel 设计合同 · visionOS 皮肤

[设计基准确认卡]

- 项目：GazeReel（Android Cardboard VR 本地播放器）
- 设计规范：Apple HIG — visionOS 26（新增皮肤，代号 `visionos`）
- 标准版本：DPP-1.0 **v1.6.5**（核对 2026-12-05 08:20，`kits.py check` 落后 0，HEAD `25caa3f`）
- 设计文件：**无定稿设计 HTML**。现有 `UI_VISUAL_DESIGN.html` / `UI_DESIGN_SPEC.html` 是规格说明书，不是可渲染的界面基准；VR 内界面全部由 Kotlin Canvas 手绘
- 设计视口：VR 内 2400×1080 横屏；UI 逻辑画布 1024×512（uiScale 115%）
- 应用视口：同上（纹理 ×2 后 2048×1024）
- 状态：中文 / 暗底 / 单皮肤
- 门禁命令：**无**。DPP 的 P6 门禁依赖 DOM 的 `getBoundingClientRect()`，自绘 OpenGL 界面无法接入
- 当前状态：**pending-baseline**（有界面、无定稿设计 HTML）

## 1. kit 登记（DPP §7.2 四项强制）

| 项 | 值 |
| --- | --- |
| kit 名称 | Apple Design Resources — visionOS 26 UI Kit |
| 版本 / 发布日期 | visionOS 26（Community），导出时间 2026-12-05T00:48:50Z |
| 获取地址 | https://developer.apple.com/design/resources/ → visionOS 26 → UI Kit（Figma） |
| 取值组件名 | Text Styles / Buttons / Lists / Toolbars / Tab Bars / Segmented Controls / Toggles and Checkboxes / Sliders / Tooltips / Window Controls / Materials / Examples |

本机就绪：`kits.py verify` → **4/5**（缺 ant，与本皮肤无关）；`hig-visionos` 已 `[ok]`。

取数方式：解包 `.fig` → `canvas.fig` → kiwi schema 解码 → 按页遍历节点，读 `size / fontSize / lineHeight / cornerRadius / rectangleCornerRadii / cornerSmoothing / fillPaints`。原始值见 `tokens.json`，每条带 `src`。

## 2. 换算基准

DPP 不允许凭比例估，换算必须有两端实数：

| 端 | 事实 | 出处 |
| --- | --- | --- |
| visionOS 标准窗口 | 1280×720 pt，圆角 46，`cornerSmoothing 0.6` | kit `Examples / Window and Window Controls` |
| 我们的浮层 | 824×488 px | `UI_GRID.md` §二 |
| 角度 | 1024 px = 69°，即 1 px = 0.0674° | `UI_GRID.md` §11.1（uiScale 115%） |

因此 **1 pt = 0.64375 px = 0.0434°**（824 ÷ 1280）。

> 这个换算是「把我们的 824 面板当作 visionOS 的一扇标准窗口」。换窗口尺寸，全部数值等比变。

## 3. 实测值与现值对照（本皮肤的核心结论）

| 项 | visionOS 26 原值 | 换算 px | alpha11 现值 | 差异 |
| --- | --- | --- | --- | --- |
| 正文 Body | 17 / 22 pt | 10.9 / 14.2 | 21 | **+93%** |
| 浮层标题 Title1 | 24 / 32 pt | 15.5 / 20.6 | 30 | **+94%** |
| 列表行 Regular | 60 pt | 38.6 | 56（H_ROW） | **+45%** |
| 图标按钮 Regular | 44×44 pt | 28.3×28.3 | 56×56 | +98% |
| 工具栏高 | 68 pt | 43.8 | 控制台整块 488 | 不可直接比 |
| 窗口圆角 | 46 pt | 29.6 | `R_PANEL` | 待比 |

两条硬结论：

1. **现有字号是 visionOS 默认档的约 1.9 倍**。这是"不像 visionOS"的量化主因——不是颜色，是字相对容器太大、密度太低。
2. 行高只大 45%，比字号差得少，所以现在每一行是「大字塞在偏矮的框里」，visionOS 是「小字躺在宽行里」。两者读感差别主要在这一点。

## 4. 可读性下限的冲突（必须裁决）

- 项目既定下限：`TINY` 15 px = **1.01°**（alpha11 实测认定可读的最下沿）。
- visionOS 默认档 Body 换算 = 10.9 px = **0.73°**，比下限低 28%。
- 要把正文抬到 15 px，等价于 visionOS 的 **23.3 pt**；kit 里没有这个档（只有默认档与 XL 两档）。
- kit 的 XL 档只有 `XLTitle1 48 / XLTitle2 38`，**没有 XL Body**，不能凭空推一个值顶上（§7.2「kit 未覆盖」）。

结论：**整套照搬 visionOS 默认字号，在 Cardboard 的像素密度下读不动**。这不是实现问题，是硬件分辨率问题（Vision Pro 单眼约 36 px/度，纸盒约 20 px/度）。所以本皮肤只允许两种合法走法：

- **A 档（推荐）**：字号维持 alpha11 现值（15/17/21/26/30），只换**形状与材质**——squircle、分层玻璃、药丸工具栏、行内边距比例。所有尺寸仍能在 kit 里找到对应关系（只是我们用了更大的视觉档）。
- **B 档**：按 §3 换算值全面下调（正文 10.9、行 38.6、按钮 28.3），密度提升约 40%。必须先在真机纸盒上验 0.73° 是否可读；验不过就退回 A。

## 5. 形状与材质（可直接落地的部分）

| 项 | kit 值 | 落地方式 |
| --- | --- | --- |
| 圆角曲率 | `cornerSmoothing 0.6` | 已落地：`render/VisionShape.kt`，每角一段三次贝塞尔，切点外扩 1.28×r、控制点取 0.42×切点距（实测见 §9） |
| 窗口面 | `rgba(255,255,255,0.07)` + `rgba(94,94,94,0.15)` | 两层实色叠底。当前 `VrTheme` 是单层不透明 `#19191A`，换成分层才有"通透"感 |
| 工具栏 | `rgba(128,128,128,0.30)`，高 68pt→43.8px，全圆 | 控制台条改成药丸，槽位 63.7px，按钮 28.3px |
| 控件玻璃 | `white 0.06` + `gray 0.18` | 按钮默认态 |
| 控件选中 | `white 0.96` | 与现在"高亮=强调色"不同：visionOS 靠亮度而非色相 |
| 控件禁用 | `white 0.04` + `gray 0.07` | 现在用降透明度，等价但更暗 |
| 列表行 | `214/0.45` + `0/0.08` | 行卡底 |
| 行选中 / 按下 | `white 0.06 + gray 0.16` / `white 0.16 + gray 0.36` | 按下态比选中态亮 2.6 倍，这是 visionOS 的"捏合反馈"语言 |
| 提示 pill | 64×32pt→41.2×20.6，`white 0.03 + gray 0.15` | 片尾 pill 可按此重做 |

材质必须遵守已有约定：**Liquid Glass 只用于导航与控制层，内容层哑光**。落到 GazeReel 就是：控制台条、工具栏按钮、设置浮层外壳可用分层玻璃；海报格、字幕、视频面保持哑光。

## 6. 不能落地的部分（kit 有、硬件无）

| kit 里的东西 | 为什么做不了 |
| --- | --- |
| Hover / Dwell 态（凝视停留） | 无眼动追踪；只能用凝视射线 + 停留计时近似，视觉上可仿，语义不同 |
| Pinch 态 | 无手部追踪；只能映射成单击 |
| 真实折射与背景模糊 | kit 是静态分层近似；OpenGL 单 pass 要真模糊得先渲染背景到 FBO 再模糊采样，成本高、720p 下会糊 |
| 窗口缩放 / 拖动控件 | 3DoF 下窗口是固定角坐标，没有"移动窗口"这件事 |
| Passthrough / 沉浸层级 | 硬件无摄像头透视 |
| Tab Bar 的展开/收起动画 | 可以实现，但 3DoF 里侧栏常驻更稳，动画收益低 |

## 7. 映射（GazeReel 组件 → visionOS 组件）

| GazeReel | visionOS 对应 | 取值组件 |
| --- | --- | --- |
| 设置浮层外壳 `panel()` | Window | Examples/Window（1280×720 / r46） |
| 设置行 `settingCard()` | Row - Inset（Regular 60 / Tall 72） | Lists/Row - Inset |
| 浮层底部按钮 `button()` | Button - Text and Symbol（Regular 120×44） | Buttons |
| 图标按钮（方形例外 56×56） | Button - Symbol（Large 52） | Buttons/Button - Symbol |
| 开关 | Toggle 56×32 | Toggles |
| 眼距 / 音量 / 亮度条 | Slider Large 288×44 | Sliders |
| 设置页分段切换 | Segmented Control 高 44 | Segmented Controls |
| 播放控制台条 | Toolbar 高 68、槽 99 / 60 | Toolbars |
| 片尾 pill | Tooltip 64×32 | Tooltips |
| 设置右上角页码/状态 | Document Title pill 44 | Window Controls |

## 8. 待定（每条都已给建议）

1. **A 档还是 B 档**——建议 A 档先做。理由：B 档 0.73° 的可读性没有任何真机数据，而真机纸盒验收目前仍 0/9，先按 B 铺开等于拿未验证的密度赌全局。
2. **是否要做 squircle**——建议做。`cornerSmoothing 0.6` 是 visionOS 观感差异最大的单项，成本是一个 `Path` 近似函数，可复用。
3. **强调色怎么处理**——建议保留 `ThemeStore`，不改系统蓝。kit 的蓝 `rgba(10,132,255)` 只是参照；照搬会让三套主题失去意义。
4. **门禁怎么办**——建议给自绘界面单独写一个「令牌断言」脚本（读 `tokens.json` 与 Kotlin 常量，比对数值），等 DPP 后续为自绘场景补一节再正式接 P6。在此之前本皮肤只能是 `pending-baseline`，不能宣称"已对齐"。
5. **DPP 的平台枚举有缺口**——§5 的 `parity.config.json` 只允许 `tauri-webview / web / embedded-webui`，原生 OpenGL 自绘不属于任何一项。我上一版按 `android-opengl-vr` 写过一份，被 `validate.mjs` 判为非法平台，已删除，没有改规范去迁就项目。建议给 DPP 升一次 minor（新增 `native-canvas` 枚举 + §5 一句说明），在用户确认后再动共享仓库。在此之前本皮肤不产出 `parity.config.json`，只保留令牌、合同与偏离三件。

> **2026-12-05 已解决**：DPP 升 1.8.0，§5 新增 `platform=native-canvas`（`selectors` 填组件名/绘制函数名，门禁走令牌断言，不验运行时像素）。本皮肤已产出 `design/parity.config.json`（state=`pending-baseline`，4 个 selector），`node tools/parity/validate.mjs design/parity.config.json` 返回 `OK gazereel config valid`。

## 9. A 档落地记录（2026-12-05）

用户拍板先做 A 档：**字号维持 alpha11 现值，只换形状与材质**。本节记实现与实测，数值可与 `tokens.json → implementation` 对齐校验。

| 项 | 实现 | 落点 |
| --- | --- | --- |
| 连续曲率 | 切点 1.28×r / 控制点 0.42×切点距，Path 按「尺寸+圆角」缓存后 translate 绘制 | `render/VisionShape.kt` |
| 面板 | 不透明底 + 顶亮（`0x16FFFFFF`，16px 渐隐）+ 底沉（`0x26000000`）+ 1.5px 边 | `VrUiLayer.panel()` |
| 设置行 | 卡片底 + 顶部提亮 `0x0FFFFFFF`（10px）+ 1px `0x14FFFFFF` 亮边 | `VrUiLayer.settingCard()` |
| 按钮 | 同上分层；未高亮边 1.2px，高亮 2.5px 强调色 | `VrUiLayer.button()` |
| 圆角 | 面板 16 / 卡片 12 / 按钮 12（规范值 29.6 的 54%，原因见 DEVIATIONS） | `VrTheme.R_PANEL / R_CARD / R_BUTTON` |

实测证据（模拟器 2400×1080，双眼渲染，`input keyevent 66` 驱动）：

1. 片库页与左侧页签：圆角与层级已换，页签呈连续曲率药丸。
2. 播放页控制台：面板角从 12px 正圆弧变为连续曲率，边缘可见顶部提亮。
3. 设置第 2 页（用 `UiSnapshot` 真实绘制代码导出，1024×5138 长图中的设置段）：卡片圆角、提亮、亮边全部生效。

**A 档暴露的问题（未修，属布局层）**：行高 56 + 行缝 5 + 圆角 12 时，相邻行圆角几乎相接，整组看起来是「一串独立药丸」。kit 的分组列表是「首尾圆角、中间无圆角、行间无缝」。修它要动栅格与分组边界，列入 B 档。

验收口径：`python tools/check_visionos_tokens.py` 现 142 项断言（新增 A5 圆角一致、A6 玻璃分层一致、A7 三组件必须走 VisionShape 且不得用正圆弧画本体），全绿；`check_ui_grid.py`、`check_theme.py`（203 项）同时全绿。

## 10. 材质重做 · 图标 · 进度条（2026-12-05）

用户看过 A 档实拍后判定「材质差得太远，一股山寨味」，并明确两点：图标不允许自绘、更不允许用 Unicode 字符，要从有许可的图标集里找；进度条要换。

### 10.1 山寨感的真实来源

| # | 症状 | 根因 | 修法 |
| --- | --- | --- | --- |
| 1 | 控制台像一块纯黑板贴了条灰线 | 底板在 `drawPlayer()` 里硬编码 `0xF2101013` + `0xFF303036` 1.5px 描边，**根本没走** `panel()` | 改为 `VisionShape.drawGlass(consoleRect, 22f, …)` |
| 2 | 顶部一片白雾，不像光 | 旧实现是整幅 16px 白渐变 | 换成 2.5px「迎光带」，水平两端淡出 |
| 3 | 实机上亮边看不见 | 1024 逻辑宽的界面在 VR 里缩到约 1/4，1.2px 边≈0.3px | 光成片：≥2.5px，并按尺寸放大 |
| 4 | 面板与背景分不开 | VR 环境是纯黑，95% 黑面 + 灰边 = 只剩一圈线 | 面必须比环境亮（`#202025`） |

### 10.2 透光：3% → 25%，但真正的旋钮是模糊半径

第一版结论是「本层 UI 是独立 `Bitmap`，拿不到视频帧，真背景模糊做不到」，于是把透光压到 3%（`0xF7202025`）。这个结论错在只看了 UI 这一层：**GL 侧有视频纹理**。

现在按渲染器分档（真机 10 帧 / 软件 GL 30 帧）把左眼纹理中心 42% 降采样到 **48×24**、十字 5 点平均后 `glReadPixels` 读回成 `Bitmap`，UI 侧在面板圆角路径里放大绘制，再叠 75% 的面色（`0xC0202025`，25% 透光 —— 实测取舍见 §10.2）。

**尺寸从 96×48 降到 48×24 是 2026-12-05 的实测结论**：96×48 时 5 点平均抹得掉噪声、抹不掉几十像素宽的大结构 —— 面板后面仍认得出「那是一格一格的网格」。48×24 让单个 texel 覆盖面积翻四倍，背后结构才真的变成横向色带。读回字节数也从 18KB 降到 4.6KB，软件 GL 上更安全。实测对比：同帧同 veil（31% 透光）下，96×48 能看出格子的暗块边界，48×24 只剩色带。

**同一天又推翻一次：降分辨率不是加模糊，加大采样步长才是。** 48×24 之后，在高对比网格片（最严苛）上，`veil 0xB0 + step 0.22` 仍能看出蓝条的走向 —— 因为 5 点核的相邻 tap 只隔 1 texel，扩散半径不够。把 step 提到 **0.45**（tap 间距离拉开一倍），同帧网格彻底消失、只剩大块明暗，白字对比度反而因为 `veil 0xC0` 略升。三档同帧实测（每格为左眼面板 2× 放大）：`0xC0+0.45` 最接近 visionOS 的「厚毛玻璃」——感知得到背后亮暗，感知不到背后是什么。`0xD4+0.45` 已接近实心。

由此得出一条定稿原则：**模糊半径决定「像不像玻璃」，透光率只决定「沉不沉」。** 先拉满半径直到结构消失，再用 veil 配平观感；反过来先调透光率，永远会得到「透而脏」或「实而闷」两个极端。

**浮层单独一档（13%，`PILL_VEIL` / `CARD_VEIL`）**：浮层此前全是「纯色板 + 2~3px 描边」，写死 `0xF0`~`0xF5`（4% 透光）。接上背板后它们的模糊每帧都在算、肉眼却看不出来 —— 付了性能代价、没拿到材质。改成 `0xE8` 后既透得到「底下有画面」，又不足让白字被吃掉。**浮层比面板实一倍**（13% vs 25%）：它面积小、又压在视线正中，可读性优先于玻璃感。

**九处浮层全部玻璃化**：提示胶囊（消息 / 缓冲 / 片尾）、失败卡、拒绝卡、「戴稳了？」、亮度音量 HUD、定正前方倒计时、姿态确认卡。其中「戴稳了？」、HUD、倒计时、姿态卡这四处是后来补的 —— 上一轮按 `drawGlass` 的调用点数浮层，把「压根没走玻璃」的那些全漏了，而「戴稳了？」正是进 VR 看到的第一眼。判断范围必须反向枚举（`drawRoundRect` + 描边），不能用已改造的调用点。真机用 `tune_glass.sh float E8` 单独调，只动 alpha 不动色相 —— 浮层色调本来就不同（胶囊偏冷、卡片偏暖并带暖色环境光），整体覆盖 ARGB 会把冷暖抹平。

**但读回是同步的**：`glReadPixels` 会 flush 管线。模拟器是 SwiftShader 软件 GL，8 帧一次实测把帧率压到个位数并触发 ANR（`Input dispatching timed out`）。现按 `GL_RENDERER` 分两档：命中 swiftshader / software / llvmpipe / softpipe 走 **30 帧**（模拟器约 1.5 秒一次），其余硬件 GL 走 **10 帧**（20fps 下 0.5 秒）。认不出来按软件处理 —— 慢一档只是背板更新迟，快一档是会 ANR 的。`adb logcat -s GlassBackdrop` 可确认实际档位。

### 10.3 材质实现

`VisionShape.drawGlass(canvas, rect, radius, veil, ambientTop, innerBottom, rimTop, rimBottom, shadow, shadowDy, backdrop)`：
外投影（`BlurMaskFilter(radius*2+10)`，下偏 12）→ **背板**（clip 后 `drawBitmap` 放大）→ 面 `veil` → clip 内**整面提亮** `LIFT`（白 6%，玻璃永远比背后亮一档）→ 顶部环境光（高 72%）→ 底部内阴影（`min(20, h*0.14)`）→ 顶部 2.5px 迎光带 → 边缘分上下两半各 1.1px。

`VisionShape.drawMatte(...)`：内容层哑光，无高光边、无投影，只做顶部 10px 提亮 + 底部 10px 压暗。

| 令牌 | 值 | 用途 |
| --- | --- | --- |
| `PANEL_VEIL` | `0xC0202025` | 控制台 / 设置面板底（25% 透到背板） |
| `PILL_VEIL` / `CARD_VEIL` | `0xE8161A20` / `0xE8181113` | 提示胶囊 / 失败·拒绝卡底（13% 透到背板） |
| `LIFT` | `0x10FFFFFF` | 整面提亮（白 6%），所有玻璃共用 |
| `CARD_FACE` | `0xFF28282D` | 内容卡片面 |
| `GLASS_TOP` / `GLASS_BOTTOM` | `0x14FFFFFF` / `0x42000000` | 面内上下渐变 |
| `RIM_TOP` / `RIM_BOTTOM` | `0x66FFFFFF` / `0x4D000000` | 上亮下暗边缘 |
| `PANEL_SHADOW` | `0xB3000000` | 外投影 |
| `BTN_TOP` / `BTN_BOTTOM` | `0xFF303035` / `0xFF1B1B1F` | 按钮 |
| `BTN_RIM_TOP` / `BTN_RIM_BOTTOM` | `0x1CFFFFFF` / `0x33000000` | 按钮边（比面板边弱一档） |
| `CONTROL_VEIL` | `0x14FFFFFF` | 控制台底部图标行：浅片、不投影 |

`iconButton()` 同步从「`C_PANEL` 实底 + 2px 灰边」换成 `drawGlass` —— 同层元素必须同材质，否则一眼看出是拼的。实拍后底色再降一档：`0xFF28282D` 的实底在亮背板上是六块砖，改成 8% 白片（`0x14FFFFFF`），只留图标与文字，与 visionOS 工具栏里「无底符号按钮」一致。

### 10.4 图标：Lucide 1.87.0（ISC）

- 选型：SF Symbols 的许可只覆盖 Apple 平台产品，不能用于 Android 分发，排除。取 **Lucide v1.87.0**，ISC（可商用、可修改，保留声明即可）。
- 18 个图标全部换成 Lucide 原始几何，`Icons.kt` 内以 24×24 视图盒的路径字符串存放，运行时 `PathParser.createPathFromPathData` 解析并按尺寸缩放，按名字缓存。
- 映射：`CHEVRON_LEFT/RIGHT→chevron-*`、`GEAR→settings`、`POWER→power`、`GRID→layout-grid`、`CLOCK→clock`、`CC→captions`、`FRAME→film`、`PLAY/PAUSE→play/pause`、`PREV/NEXT→skip-back/skip-forward`、`SEEK_BACK/FORWARD→rewind/fast-forward`、`MORE→ellipsis`、`SLIDERS→sliders-horizontal`、`SPEAKER→volume-2`、`SUN→sun`。
- `filled` 分支走 `FILL_AND_STROKE` 而不是纯 `FILL`：`skip-back` 这类图形是「实心三角 + 一条零面积的竖线（`M3 20V4`）」，纯填充会把竖线吃掉。
- 许可声明：`Icons.LICENCE` 常量 + 仓库根 `THIRD-PARTY-NOTICES.md`。

### 10.5 进度条

旧：8px 粗轨道（半圆头）+ 16px 裸白圆点 —— 像一个独立的「进度条组件」，不是「内容与时间」的关系。
新：4px 全圆角轨道（未播 `0x55FFFFFF`、缓冲 `0x38FFFFFF`、已播强调色），播放头 13.6px 白圆 + 16.4px 深色光晕（亮画面上保边界）。

### 10.6 三项改造（同日第二轮）

用户原话「三个都改」「既然有些东西不能直接用官方 kit，那就解析官方 kit，做得尽可能像」。

1. **控制台顶部的 8px 元信息行删掉**。它写的是「180° 半球 · SBS 左右 · 快退/快进 1 分钟」——规格信息挤在标题位、8px 灰字，实机读不出，只把面板顶压得很噪。控制台从此只剩时间；「缓冲中」并进时间行（左侧时间染强调色），时间 y 312→292、轨道 340→322。格式与步长移到设置页第 1 页那句说明（`当前 ${label} · 这几项只在鱼眼片生效`）。
2. **三处浮层统一玻璃**：提示胶囊、播放失败卡、拒绝卡原本是 `drawRoundRect` + 描边，与控制台不在一个层次，切页时会明显露出「是拼的」。现在都走 `drawGlass` 并接背板：胶囊 `0xF5161A20` + 强调色两档 rim；失败卡/拒绝卡 `0xF5181113` + 暖色环境光 `0x1AFF8A80` + `C_WARN` 两档 rim + `0xA6000000` 投影。
3. **真背景模糊**：见 10.2。`GlassBackdrop`（48×24、按渲染器 10/30 帧、5 点核、step 0.45）+ `drawGlass(backdrop=…)`。

### 10.7 验收

`python tools/check_visionos_tokens.py` → **236 项断言全绿**（A6 覆盖全部玻璃令牌；A8 图标集/许可/条目数/glyph 不得回退手绘；A9 进度条；**A10 背板尺寸/节流/取景比例/5 点核/`drawGlass` 真的把背板画进去/至少 5 处玻璃接背板**；**A11 配色见 §11.4**；**A12 亮度分场景 / 选中的形 / 图标形态 / 底栏可发现性 / 标签照 kit，见 §12.5 与 §13**）。
其余：`check_theme.py` 206 / `check_format_and_view.py` 160 / `check_structure.py` / `check_ui_grid.py` 全通过（`check_ui_grid` 的字号阶梯白名单新增 19）。

## 11. 配色：无彩优先（2026-12-05）

判词：**「黄色的配色很扎眼，尤其是高亮按钮，可读性很差」**，同时要求「总体配色也做到一致」。

### 11.1 琥珀不是对比度不够

实测（WCAG 2.1 相对亮度，脚本 `tools/_tmp_cr.py` 的口径，四舍五入到两位）：

| 前景 / 背景 | 对比度 | 判断 |
|---|---|---|
| 琥珀 `#FFD570` / 面板 `#202025` | **11.59:1** | 过 AAA，不构成「看不清」 |
| 深灰 `#333333` / 琥珀 | 9.03:1 | 同上 |
| 白 `#FFFFFF` / 面板 `#202025` | **16.22:1** | 当前可达最高一档 |
| `#1A1A1F` / 白 | **17.33:1** | 白底深字，最高一档 |
| 白 / 琥珀 | 1.40:1 | **这一组永远不能用** |

所以「扎眼」不是对比低，是**高饱和实心大面积**：播放按钮是一块 34px 半径的纯琥珀实心圆，在暗场里等于一个自发光色块；它与画面里的暖色（室内、日落、肤色）色相相同，叠上去互相污染，观感就显脏。visionOS 的 material 本身不携带色相，色相只允许出现在**被采样的背景**里 —— 这条是根因。

### 11.2 落地：第四套主题 `vision`（无彩），并为默认

- `VrTheme.applyFor("vision")`：`Accent 0xFFFFFFFF` / `AccentFill 0xFFF5F5F7` / `OnAccent 0xFF1A1A1F` / `AccentCache 0x66FFFFFF`。
  - `AccentFill` 比纯白压 4%：进度条是成片的白，纯白在 VR 里轻微过曝并在边缘晕开，`F5F5F7` 保住边界。
  - `OnAccent` 近黑：压在白底上的字，17.33:1，这是 visionOS primary button 的读法。
- `ThemeStore.ids = [vision, cyan, amber, indigo]`，默认 `vision`，兜底 `vision`；`VrUiState.themeId` 默认 `"vision"`。三套品牌色**保留**（用户仍可在设置里循环切），只是不再是第一眼。
- `themes.xml` 新增 `Theme.GazeReel.Vision`：全灰阶（`gr_bg #0D0D0F` / `gr_card #1B1B1E` / `gr_text #F5F5F7` / `gr_muted #9A9AA1` / `gr_accent #FFFFFFFF`）。
- 进度轨 `Track 0xFF555555` → `0x36FFFFFF`（21% 白）。不透明灰在玻璃上是一条实心灰棒，与「玻璃里的轨」不是同一种物质。
- 彩色只剩两个语义：`Warn`（再稳一下）与 `Danger`（失败/断开）。

### 11.3 踩到的真 bug：颜色被 val 快照

第一版改完令牌、重装、截图**仍然是黄圆按钮**。原因：`VrUiLayer` 的 companion object 里写的是

```kotlin
private val C_ACCENT = VrTheme.Accent   // 类加载时拷死初始值
```

`applyFor()` 在 `VrCoordinator` 初始化时调用，晚于类加载，于是所有 `C_*` 永远停在初始的琥珀。这也是「无论切哪套主题都像琥珀」的隐因。全部 10 个令牌改为自定义 getter：

```kotlin
private val C_ACCENT: Int get() = VrTheme.Accent
```

A11 里加了反向断言：`private val C_\w+ = VrTheme\.` 出现即失败。

### 11.4 A11 覆盖项

令牌 `palette`（默认主题 / 四支 accent 值 / 六组对比度 / 轨色 / 六个材质色）与实现双向比对；`vision` 分支的强调色必须 R=G=B 且 ≥ `0xF0`（带一点色相就退回品牌色）；默认值三处联动（`ThemeStore` 常量 / `ids` 首项 / `getString` 默认与 `set` 兜底、`VrUiState.themeId`）；快照反向断言；`themes.xml` 必须有 `Theme.GazeReel.Vision` 且 `gr_accent` 纯白。

### 11.5 与 visionOS 仍有的差距（不粉饰）

配色这一刀只解决「色相」。观感上还差三处，按影响排序：

1. **整体亮度**。visionOS 的窗口在暗环境里也是「亮一层的中性玻璃」，我们是「压暗的遮罩」——`PANEL_VEIL 0xC0202025` 只有 25% 透光，黑背景下等于近实心深灰。
2. **选中态的形**。visionOS 用「白色胶囊底 + 深字」表达选中；我们现在是「白字 + 白描边」。
3. **图标形态**。Lucide 是 2px 线性，SF Symbols 是圆头、更粗、光学对齐。

## 12. 向 visionOS 靠拢的三条（2026-12-05 · 2.5.1-alpha1）

§11.5 那三条在 2.5.1 一次做完。

### 12.1 亮度：按场景分，不是整体调亮

| 场景 | veil | 理由 |
| --- | --- | --- |
| 片库 / 设置 | `C036363C` | 没有视频垫底，25% 透光透到的是纯黑，板等于不存在 |
| 播放页 | `C0202025`（不动） | 控制台压在画面上，太亮抢画面 |

同帧三档受测（片库页，`settings put global gazereel_glass_veil` 强制覆盖，2.1s 后截）：`C0202025` 只剩轮廓、`C02C2C32` 成形偏闷、`C036363C` 板面独立成型且白字 13.0:1。判定点写在 `isLitScene()`：`currentState?.screen != VrScreen.PLAYER`。

浮层跟着走：`sceneVeil()` 在亮场景把基色 RGB 每通道 +0x22（`PILL 0x161A20→0x383C42`、`CARD 0x181113→0x3A3335`），alpha 与色相不变。不抬的话面板升到 #36363C 而提示卡仍是 #161A20，卡片像在板上抠了个洞。热调仍下沉到 `VrTheme.floatVeil`，`float <AA>` 照旧只改不透明度。

### 12.2 选中的形：容器变亮，不画竖条

- 卡片选中/悬停：卡面叠白 9%（`0x18FFFFFF`）+ 1.5px `0xCCFFFFFF` 描边，**删掉左侧 5~6px 强调竖条**。
- 底栏 tab 选中：淡白胶囊底 `0x29FFFFFF`（44×56，r=14）+ 白图标白字。
- 高亮按钮：见 12.3，是唯一的纯白实心。

竖条是 Material / Windows 的标记法；visionOS 里选中的容器自己是亮的。描边一律 1.5px，加粗会让卡「胀」。

### 12.3 顺手修掉的回归：白底白字

换成无彩强调色之后，`button(highlighted=true)` 是 `C_ACCENT` 填充 + `C_TEXT` 文字 = 白底白字 **1:1**。这是换色带出来的回归，同一刀修掉：底 `AccentFill 0xFFF5F5F7`（成片 `#FFFFFF` 在 VR 里过曝）、字 `OnAccent 0xFF1A1A1F`（17.3:1）、副标题 `0xB31A1A1F`（约 7.5:1）。

### 12.4 图标：圆头 + 2.4px

`Icons.paint` 已经是 `Cap.ROUND` / `Join.ROUND`，这轮把默认 `strokePx` 从 Lucide 原生的 2.0 提到 **2.4**。依据：SF Symbols 的圆头笔画在光学上比 Lucide 方头重一档，同尺寸并排 2.0 显细发灰；23px 的图标行里 2.4 立得住，2.8 开始糊。显式传值（如播放键 3.4）不受影响。

### 12.5 验收

`check_visionos_tokens.py` → **236 项全绿**。A12 新增 12 项：`PANEL_VEIL_LIT` 存在、`panel()` 按 `isLitScene()` 选底、`isLitScene()` 以播放页为界、高亮底必须是 `AccentFill`、高亮字必须是 `OnAccent`、副标题走 `SUB_ON_ACCENT`、竖条坐标不得回潮、卡面提亮 ≥2 处、底栏胶囊底存在、图标默认 2.4 且圆头圆角；A12 后续又加 2 项：播放页必须存在可见的「片库」入口、底栏不得再出现 `toolButton("tExit"`。

实拍：`output/panel_lit_cmp.png`（同一帧只改 veil 的 A/B，片库页）、`output/shot_console_lit.png`（播放页控制台，图标加粗后）。

## 13. 底栏可发现性与标签（2026-12-05 · 2.5.1-alpha2）

### 13.1 问题不是「忘了做」，是「说明被删了」

用户在播放页找不到回片库的路。代码里并不缺：长按触发键 → `VrAction.Back` 一直是通的。但那句「拿掉的『片库』没有丢功能，长按触发键回片库」写在**板顶状态行**里，而状态行在上一轮「删掉顶部说明行」时被一并删掉。只剩隐藏手势、没有可见载体 = 功能对用户不存在。VR 里没有 hover / tooltip / 右键菜单，一行说明就是全部可发现性。

取舍：播放页是「看片」的场合，误触退出整机会让整副眼镜黑掉重开，代价远高于多点一步。所以第 6 键给「片库」（`VrAction.Back`，进播放页时 `saveProgress()` + `pause()`，回当前片所在页），退出整机退回片库左栏 `railExit`，两步可达。这符合 visionOS 的「Tab 里不放入口类的破坏性动作」。

### 13.2 标签：两字化 + 亮度 + 字号字重照 kit

第一版（alpha2）改的是文案、字色、字距、间距，字号没动。用户看过后仍说不好看，并给出方向：**参考 vision pro 的 kit**。于是不再凭手感调，直接去 kit 里取 tab 标签的值。

**取值路径（可复核）**

| 步 | 对象 | 值 |
| --- | --- | --- |
| 1 | `D:\DesignKits\hig\visionOS 26 (Community).fig`（kit 缓存 `hig-visionos`，64.4 MB） | 用 `tools/parity/fig/fig.mjs` 解包 |
| 2 | FRAME `Tab Bar` `[3:70967]` | 1880×1760 的组件页 |
| 3 | SYMBOL `Tabs=2, Selected=1, Hover=True` `[3:72719]` | 150×124、r=34、stackSpacing 12、padding 12 |
| 4 | FRAME `_Tab Button - Expanded - Unselected` `[128:102112]` → SYMBOL `State=Idle` `[121:91558]` | 单元 126×44、r=100、gap 4、竖直 padding 10、右 padding 28 |
| 5 | 其下两个 TEXT | `Symbol` 44×24、`Label` 50×24 |

**TEXT 实测**：`fontSize = 19`、`fontName = SF Pro / Medium`、`lineHeight = 24`、`letterSpacing = 0`（未设）。
整个 kit 的字体统计也印证这一点：1362 个 TEXT 里 `SF Pro/Medium` 775 次居首，`Regular` 只有 148 次；字距 1234 处为 0，负字距（-0.4）只出现在大字号标题上。

**落地的三项**：`19` / `Medium` / `字距 0`。

| 项 | alpha2 | alpha3 | 依据 |
| --- | --- | --- | --- |
| 文案 | 音量/亮度/**字幕轨**/格式/设置/退出 | 音量/亮度/**字幕**/格式/设置/片库 | 六项等宽才排得齐；三字项是整行唯一的节奏断点 |
| 字号 | `META 17` | **`LABEL 19`**（新增档位） | kit `fs=19` |
| 字重 | Regular（`small` paint） | **Medium**（新增 `medium` paint，`Typeface.create("sans-serif-medium")`） | kit `SF Pro Medium`；中文对应思源黑体 Medium |
| 字距 | 0.4px | **0**（撤掉） | kit `letterSpacing` 未设 = 0；0.4 是上一轮自己发明的 |
| 字色 | `C_MUTED #C9C9C9` | `#E0E0E5`（选中纯白） | 与图标 `#FFFFFF` 拉近但不齐平，保层级 |
| 图标↔标签 | ~2px | **8px** | 见下 |

**没照搬的两条，及原因**：

1. **图标不跟 19**。kit 的 `Symbol` 虽然是 `fs=19` 的 TEXT，但 SF Symbol 是图形占满 em box；Lucide 在 24 视口里只画到 18/24，同数字号会轻一档。所以图标维持 22（≈19×1.16 的补偿）。
2. **gap 不用 4 而用 8**。kit 的 4 是**横排**（图标在左、字在右）的行内间距；换成竖排后汉字 em box 上方自带留白，行盒间隔 4 会让字顶啃到图标底边。第一版实测 gap 1.5px 时「音量」二字顶端已经贴住喇叭图标。

**竖向预算**：图标 22 + gap 8 + 字身 19 = 49，单元从 `448..504`（56）加高到 **`440..504`（64）**，上下留 8/5；图标 cy 464→459、标签基线 496→495；胶囊 `441..503`、圆角 14→16；分组竖线 y `456..502`→`450..500`。

### 13.3 满宽 ≠ 对齐

六项中心原为 `176…848`，而控制台 `x0=132 / x1=892`：两端命中区（`cx±45`）正好压在板缘上，选中胶囊底 `848+44=892` 与 22px 圆角挤在一起，「片库」看着像贴在角上。改成 `188…836`，两端各留 **56px**，间距 129.6，命中区 90 宽、间隙 39.6。

「设置 | 片库」之间加 1px 竖线（`x=771.2`，`0x1FFFFFFF`）分组 —— 前五项调当前这支片，最后一项离开这支片，是两类动作。visionOS 用分隔而非间距表达分组。

实拍：`output/kit_final2.png`（六项全行，19/Medium/字距 0）。

**仍未验证**：真机双眼下 19px 与 8px 间距是否被透镜畸变吃掉；纸盒 9 项验收 0/9。


**未覆盖**：高亮按钮白底深字只有断言与代码保证，没有实拍 —— 它出现在设置页与消息卡，模拟器无输入通道进不去（`input tap` 对 VR 面无效，`NO_INPUT_CHANNEL`）。留到真机。



实拍：模拟器 2400×1080 双眼渲染。`00:00` 缓冲态（批次 3 张）与 `00:07` 播放态，控制台内背板为模糊色雾、图标行无实底、顶边迎光带可辨。`UiSnapshot.build()` 1024×5138 长图覆盖全部 10 个状态（含拒绝卡）。

---

## 14. 玻璃背板与视频画面对齐（2026-12-05 · 2.5.1-alpha4）

### 14.1 用户的判词与第一次误判

> 「播放的时候这个半透明怪怪的，半透明区域的画面和视频画面对不上。」

第一个假设是「面板位置没对应上」。查下来确实存在：`GlassBackdrop` 抓帧窗口是 `format.eyeTextureRegion(LEFT)` 再内缩 `CROP=0.42`，只抓画面**正中 42%**，而控制台在画布 `y 240..508`（下半部）；`drawGlass` 又把这张缩略图 `src=null` 整张铺满每个面板。于是所有面板都在显示画面正中那一块。纯色/渐变测试片看不出来，网格片一眼穿帮。

### 14.2 改完第一版，位置对了但还是一层雾

改法：抓整幅（`CROP=1.0`），`drawGlass` 按面板 `rect` 从缩略图裁切。装机实拍（`output/_g1.png`）网格走向确实连续了，但整块面板比外面亮一档、网格彻底抹平，像贴了一张灰纸。

原因不是位置，是**信息量被抽干**：面板只占画布 74%×52%，扣到 180° 画面上是 **46°×17.5°**；96×48 的缩略图上这块只有 **24×5 个 texel**，放大到 760×268 后一个 texel 铺 32×54 像素。再叠上 step 0.06（=10.8°、5 点总跨 21.6°）的 5 点平均——比控制台自己的高度还大——必然退化成整块均值。

### 14.3 第二个、也是真正的错：UV 尺度差 3 倍

`panelSpec()` 里 UI 平面是 `2.4 m × 1.2 m`，`ProjectionMesh.uiQuad` 把它固定放在 **2 m**（`cx = 2f * fx`）。所以：

```
横向张角 = 2·atan(1.2 / 2) = 61.9°   → 1024 px 画布，0.0604°/px
纵向张角 = 2·atan(0.6 / 2) = 33.4°   → 512 px 画布，0.0652°/px
```

而视频是 **180° 半球**（`ProjectionMesh.curved(fov.degrees ?: 180)`，`FOV_180 = 180`）。也就是说 UI 画布 u 走 1.0 只对应 **61.9°** 视野，视频 u 走 1.0 对应 **180°** —— 两者差 **2.9 倍**。

把「UI 画布归一化坐标」直接当「视频 UV」用，等于把 62° 的画面拉伸成 180° 去取样：取到的区域大 3 倍、内容被压小、且因为面板在下半部而整体偏下约 50°。这才是「对不上」的主因，前面那两条只是把它糊住了。

正确换算（`VisionShape.degPerPxU/V` + `videoFovDeg`）：

```
u = 0.5 + (rect.left / right − canvasW/2) × (degPerPxU / videoFovDeg)
v = 0.5 − (rect.top / bottom − canvasH/2) × (degPerPxV / videoFovDeg)
```

系数每帧由 `VrUiLayer.render()` 从 `panelSpec()` 现算（切 `uiScale` 档位时平面尺寸会变，写成常量就会在 115% 下又错 15%），`videoFovDeg` 取 `state.format.fov.degrees`。

### 14.4 落地三项

| 项 | 旧 | 新 | 依据 |
|---|---|---|---|
| 抓帧尺寸 | 96×48 | **192×96** | 面板从 24×5 texel 提到 49×9 |
| 抓帧窗口 | 中心 42% | **整幅** | 每面板按自己的角度裁 |
| 模糊跨度 | 0.06 × 180° = 10.8° | **0.02 × 180° = 3.6°** | 跨 3.8 texel，磨砂玻璃半径 |
| 软件 GL 节流 | 30 帧 | **40 帧** | 读回 18KB→73KB，摊到每帧 1.8KB（事故线 2.25KB/帧） |

### 14.5 门禁（233 → 236）

新增 3 条，都是把这次的坑固化成断言：

1. `drawGlass` 必须出现 `degPerPxU` / `videoFovDeg`（退回画布比例就报错）
2. `u` 必须以 `0.5f + (rect.left - cxu) * cu` 绕视线中心换算
3. 模糊跨度必须落在 **2°–8°**（与分辨率解耦：<2° 等于没模糊，>8° 退化成整块均值）

抓帧尺寸断言从「必须等于 48×24」改成「≥160×80 且 2:1」，否则一改分辨率就红。

### 14.6 实测与残留

实拍 `output/_g3.png`（2400×1080，需 `Rotate90FlipNone` 转正）：控制台内两条竖网格线与外面同名线在边缘处连续，横向偏差 ≈1.2%（<7 源 px / 600 px 面板）。扭曲来自球面投影在 ±23° 处的边角拉伸，线性近似未补偿（tan23° = 0.42 vs 线性 0.40，差 5%）。

**已知未解**：UI 是 `headLocked`（相机空间）、视频是世界锁定球面。当前一律按「视线中心 = 视频 UV 0.5」换算，**转头后玻璃后面的内容会错**，错量 = 转头角。模拟器无传感器，此项无法实拍验证，留到真机；若要彻底解决需按姿态做射线-球面求交。

---

## 15. 导航双向闭合（2026-12-05 · 2.5.1-alpha5）

> 用户判词：「怎么又把老问题带回来了……现在入口有了，又没有从片库返回播放画面的入口；
> 能不能不要出现这种逻辑上的问题。」
> 这一节不是在记「补了哪个按钮」，而是在收掉**为什么同一类问题会重复出现**。

### 15.1 两次抱怨，一个成因

| 轮次 | 抱怨 | 当时的修法 | 修完之后 |
|---|---|---|---|
| alpha2 | 播放时没有回片库的入口 | 第 6 键 `tExit/退出` → `tLib/片库` | 进得去 |
| alpha5 | 从片库回不到播放画面 | 片库右栏本来就有「继续观看」 | 出不来 |

两次都**不是写错了一行**，而是「这条边没人负责」：门禁 236 条里，199 条看令牌、
20 条看栅格、17 条看结构，**没有一条看「这一屏能不能走出去」**。补一个按钮
只关掉当下这个洞，下一个洞照样会开。

### 15.2 这一轮的洞在哪（两处，缺一不可）

**洞一：空库分支把出口一起吞了。**
`drawLibrary()` 里 `if (state.items.isEmpty()) { … return }` 直接返回，
而 `drawResumeColumn(state)` 写在函数**末尾** —— 于是片库一空，右栏「继续观看」
整块消失。而外部打开的片子（`openExternal`）**不进 `items`**，它的实体 id 就是 0，
所以「播外部文件」时片库恒空：按「片库」= 把自己锁进一间没有门的空房间。

**洞二：判据把外部片子判成「没在放」。**
`resumePlayback()` 原本 `if (state.currentMediaId == 0L) { showMessage("还没有在放的片子"); return }`。
外部片子的 id 正好是 **0**，于是按钮画出来了、按下去却弹「还没有在放的片子」。
判据必须是 `currentItem()`（`items.firstOrNull { it.id == currentMediaId } ?: externalItem`），
它认得 `externalItem` 这条路。

### 15.3 落地

- `drawResumeColumn(state)` 提到 `drawLibrary()` **最前**，任何 `return` 之前；末尾那次调用删除（避免重复注册同 id 的凝视目标）。
- 空库且 `currentItem() != null` 时，中栏给高亮大按钮：
  `button("resumeBig", "回到播放", RectF(262,214,742,330), VrAction.ResumePlayback, highlighted = true, sub = "接着原来那一帧")`，
  上方两行「片库是空的 / 正在播放：<片名>」，下方 META 指左栏出口。
- `resumePlayback()` 判据改 `currentItem()`，RunLog 用 `state.currentTitle.ifEmpty { cur.title }`。

### 15.4 门禁：`tools/check_navigation.py`（30 条）

不看语义，只看六类可静态判定的文本事实：

1. `drawResumeColumn(state)` 必须在 `drawLibrary` 的**第一个 `return` 之前**，且只调一次；
2. 片库必须同时有 `resumePlay`（右栏）与 `resumeBig`（空态）两个 `ResumePlayback`；
3. 播放页必须有 `toolButton("tLib"…)`，且**不得**出现 `tExit`；
4. `resumePlayback` 必须用 `currentItem()`，且**不得**出现 `currentMediaId == 0L`；
5. 四个浮层（格式/设置/字幕轨/字幕样式）各自函数体内必须有 `CloseOverlay` 注册点；
6. `LIBRARY` 必须有 `OpenMedia` 与 `ResumePlayback`，`PLAYER` 必须有 `Back`。

**这条门禁自己被坑过一次**：第一版判定直接在原文上 `find("return")`，被「空库分支直接
`return`」这句**注释**命中，代码明明是对的却报红。改为先剥注释再判定 —— 凡是用文本
当判据的门禁，都要先剥注释和字符串。

**反向验证**（不是「跑绿就算数」）：把 `drawResumeColumn(state)` 那行临时替换掉，
门禁报 3 条 FAIL；还原后 30/30 绿。

### 15.5 实测

- `output/_l3a.png`：回片库后，中栏白底深字「回到播放 / 接着原来那一帧」，右栏「继续观看」卡显示 `test-18…` + 「刚看到 00:08」，顶部无「还没有在放的片子」横幅。
- `output/_l3b.png`：按 ENTER 后回到播放页（蓝色网格 + 红圆点 + 「前 FRONT」），底部提示「播完了 · 按一下开控制台」——8 秒测试片已到尾部，属正常。

### 15.6 仍未闭合的边（显式记账，不再当「没这回事」）

| 边 | 现状 | 处置 |
|---|---|---|
| 播放页 → 退出 VR | 自 alpha2 起挪走，须「片库 → 左栏 `railExit`」两步 | 待用户表态是否需要直达 |
| 片库（非空）→ 继续观看 | 只有右栏 META 17px 小卡 | 大按钮只在空库场景有；是否常驻待定 |
| 设置/手势/字幕样式页 | 模拟器无输入通道，进不去 | 无实拍 |
| 玻璃背板转头错位 | 14.6 未解 | 需真机 |

---

## §16 2D 银幕宽度 · 两段制（影厅 / 暗场）

### 16.1 诉求，以及一种错解

用户原话：「2D 银幕宽度的调节范围太小了，有些人就是喜欢看不到银幕边框的沉浸感」。

先说清楚**不能怎么做**：把幕框做细、把幕帘收窄，都消不掉边框。边框能不能被看见取决于
**张角**，不取决于框有多粗。旧档位上限 110% 时横张角 **61.4°**，而这台设备单眼横向
成像圆边界对应约 **108°** —— 只要张角不到 108°，框就永远在视野里。

也正因为如此，110% 不是「我们小气」，是**天花板**：幕头顶 = `FLOOR_Y + H + SKIRT +
FRAME_W`，110% 时 2.723 m，离天花 2.90 m 只剩 18 cm；再放大就穿顶。**影厅是硬约束**。

### 16.2 两段制

档位从 7 档扩到 **14 档**，以 110 为界分两段：

| 段 | 档位 | 厅 / 幕框 / 幕帘 | 中心高度 |
|---|---|---|---|
| 影院段 | 80 · 85 · 90 · 95 · 100 · 105 · 110 | 有 | `FLOOR_Y + h/2 + SKIRT` 推导 |
| 暗场段 | 125 · 140 · 160 · 180 · 200 · 225 · 250 | **全不画** | `0`（回到视线） |

判据只有一个常量：`ProjectionMesh.ROOM_MAX_PERCENT = 110`，与
`VrSettings.SCREEN_WIDTH_ROOM_MAX` 必须相等，两道门禁核对。

跨段时厅消失、画面下移约 7.1°，**必须在标签上标出来**（`screenWidthLabel()` 在 >110
时返回 `"250% 暗场"`），否则用户会以为渲染坏了。

### 16.3 逐档几何（门禁现场计算，非手抄）

| 档 | 横张角 | 竖张角 | 影院推导下幕头顶 / 天花 2.90 |
|---|---|---|---|
| 80% | 46.7° | 27.3° | — |
| 100% | 56.7° | 33.8° | 2.62（不穿） |
| 110% | 61.4° | 37.0° | **2.723（临界）** |
| 125% | 68.0° | 41.6° | 3.18（**穿顶**，故必须去厅） |
| 160% | 81.7° | 51.8° | — |
| 200% | 94.4° | 62.6° | — |
| 250% | 106.9° | 74.4° | — |

125% 起「影院推导」必然穿顶，这是暗场段存在的**几何原因**，不是设计偏好。

### 16.4 门禁

`tools/check_format_and_view.py` 的 §六 改成两段判据，共 **179 项**：

- 影院段：墙裙恒定 0.35125 m、底边不陷地、幕头不穿顶、侧幕不出厅；
- 暗场段：验「按影院推导会穿顶」（`FLOOR + h/2 + SKIRT + h/2 + FRAME_W > CEIL`）
  与「中心对视线」（`screenCenterY == 0`）；
- 静态断言 4 条：UI 的 110 与 `ROOM_MAX_PERCENT` 一致、渲染层用 `isImmersive` 把关、
  `screenCenterY` 有 `isImmersive` 早退、两段各 7 档、最高档横张角 ≥ 90°。

`tools/check_cinema_geometry.py` 加「暗场档（25:1x）」一节，打印厅的物理上限与两项把关。

**踩坑**：`SCREEN_WIDTH_STEPS` 数组**行内不能写注释** —— 门禁用
`intArrayOf\(([^)]+)\)` 抓数字，注释里的中文和逗号会被一起抓进去导致 `int()` 失败。

### 16.5 实测（模拟器，2D 平面片）

| 档 | 画面尺寸（左眼） | 占眼宽 | 占眼高 | 厅 |
|---|---|---|---|---|
| 100% | 674 × 400 px | 56.2% | 37.0% | 完整（幕帘/地板/幕框） |
| 250% | 942 × 877 px | 78.5% | 81.2% | **整组消失** |

250% 时画面横向 **x 233..1174** —— 与这台设备 180° 球形片的内容包络**逐像素相同**，
即已顶到透镜成像圆的物理边界。**再加档不会更满，只会裁掉边缘内容。**

### 16.6 已知边界（照实说）

1. **250% 是平面幕的物理上限**。平面幕在 107° 张角下，画面四角存在透视拉伸（越靠边
   越明显）—— 这是平面几何的必然，不是实现的 bug。
2. 若还要「更满且不变形」，唯一正解是**曲面幕**：把 2D 画面贴到球面扇区，边缘的
   透视拉伸随之消失。工作量大于调档位，且会动到既有的 2D 采样路径，待用户拍板。
3. 暗场档不画厅这一条，在模拟器上**可验证**（厅整组消失，见 16.5），但「影厅在真机
   上的存在感」仍无真机数据。

### 16.7 档位标签跟着投影类型走（2.5.1-alpha7）

**缝在哪。** 档位只进 `ProjectionMesh.build()` 的 `PLANE_2D` 分支。球面 / 鱼眼片读它、
存它、日志里也打印它，但画面一个像素都不动。而设置卡片在任何片型下都照写
「250% 暗场」—— 用户在 180° 片底下把档位从 100 拉到 250，画面毫无变化，最后归因成
「坏了」。这正是 16.1 里「三次实拍一模一样」时踩过的同一个坑，只不过那次坑在验证，
这次坑在界面。

**修法。** 画面页第一格（`setView0`）按当前投影二选一：

| 当前片 | 值位显示 |
| --- | --- |
| `Projection.PLANE_2D` | `VrSettings.screenWidthLabel(percent)`（如 `250% 暗场`） |
| 其余（360 / 180 / 鱼眼） | `仅 2D 生效` |

档位本身**仍可调、仍持久化**：切到 2D 片立刻按它生效。这里只换标签，不锁交互 ——
锁掉会变成另一种「改不动，像坏了」。

布局不动：格子 2 栏 = 384px，减两侧 `PAD 20` 可用 344px；标题「银幕宽度 · 2D」约
150px + 「仅 2D 生效」约 90px，余 100px 以上。

**门禁 3 条**（`check_format_and_view.py` §六，179 → 182）：

1. 银幕宽度格的窗口内必须同时出现 `Projection.PLANE_2D` 与 `仅 2D 生效`；
2. 同一窗口内必须仍有 `VrSettings.screenWidthLabel`（2D 片下不能只剩提示）；
3. `仅 2D 生效` 全项目只出现一次（防止文案被复制到别处而判据没跟过去）。

**反向验证**：把 `else "仅 2D 生效"` 改成 `else "不生效"`，门禁立刻报 2 条 FAIL；还原后 182/182。

**这条为什么必须新增通道才验得了。** 模拟器没有头部传感器，凝视点被钉在画面正中；
「画面 / 手势」两页的入口是控制台上的一颗键 —— 瞄不到就永远进不去。于是这两页的排版
从来没被实拍校验过（16.5 里那三张「暗场档实拍」其实是在播放页拍的，压根没进设置页）。
新增 debug 通道：

```
adb shell am start -a android.intent.action.VIEW \
  -d "content://media/external/video/media/<id>" -t video/mp4 \
  --grant-read-uri-permission --es gazereel.debug.overlay settings:1
```

`VrActivity.debugOpenOverlay()` 只认 debuggable 包，不改任何用户路径；正式包里这个
extra 读都不读。

**通道本身踩了两次时序坑（都留了日志）。** 浮层是被 `openExternal` 的协程重置掉的
（`VrCoordinator` 的 `uiState.copy(overlay = VrOverlay.NONE)`），起播前还会再清一次：

| 做法 | 结果 |
| --- | --- |
| `onCreate` 里同步开 | `[debug]` 写了，2 秒后 overlay 回到 NONE，浮层没出现 |
| 固定延时 7 秒 | 那一次正好落在 `startPlayback()` 之前，0.9 秒后又被清 |
| **等 `buffering` 落回 false** | 第 3–4 次探测命中（`[ui] PLAYER/SETTINGS`），浮层稳住 |

**实拍**（`gazereel-2d-width-label-scope.png`）：同一份设置（档位 250%），
180° 半球 SBS 片下第一格写「仅 2D 生效」，2D 平面 Mono 片下写「250% 暗场」。


## §17 设置一层 + 档位一凝视落档 + 片库零瞄准回程（2.5.1-alpha8）

### 17.1 三条诉求与它们的共同点

用户在实拍后连提三件：片库有进无回（长按该怎么按）、设置分页要一层、档位只能一级一级点。
表面是三件事，共同点是同一个 —— **VR 里每一步都要用「转头 + 等凝视」来付账**，
而这三处都在让用户重复付账：回播放要瞄中一颗按钮、换页要先回上一页、调银幕要从 100% 点 6 下。

### 17.2 片库页长按 = 回到播放

- TriggerDispatcher.onTrigger 在 CLICK 命中判定**之前**插一条长按分支，四个前提全中才生效：
  efore.screen == LIBRARY / efore.overlay == NONE / efore.currentItem() != null /
  vent.kind == LONG_PRESS。少一个都会在某种形态下抢掉用户绑定（片库空着、浮层开着、没有当前片）。
- 页面级语义优先于用户绑定：这是**有意**的不对称，代价写在 按键 页第 4 行提示里
  （"片库页长按固定＝回到播放"）—— 规则必须长在用户看得见的地方，不能只活在注释里（DT-256 的教训）。
- 实体键补齐：onKeyDown 对 ENTER / DPAD_CENTER 起 600ms 定时器，onKeyUp 收尾；
  longPressFired 拦住「按住再松手」产生的第二次单击。

### 17.3 设置四页签

- settingsFooter(page)：五格等分 784（四个页签 + 完成），当前页 highlighted。
- 强调只有一个：白填充只给「当前页签」；第 0 页「瞳距 · 边看边调」由白填充改为普通卡面
  —— 实拍里两颗白块并排，用户读不出「我在哪」。
- 页签是回程本身：任意页都可离开，check_navigation 的「浮层必须有可见出口」改成
  「settingsFooter 体内有 CloseOverlay，且四页都调它」——判据跟着结构走，不钉死字符串。

### 17.4 档位一凝视落档

- OpenAdjust(key) 打开调节轨道；setAdjustGaze 先查 indexedSteps(key)，命中就按**序号**落档，
  否则回落到音量/亮度那种百分比语义。
- 序号等分的原因：银幕宽度 14 档是 80,85,…,110,125,140,…,250 —— 数值不等距。
  按数值比例画，250% 的位置会挤在最右 1.6% 里；按序号画，"看到的填充"与"落到的档"一一对应。
- 复用现有 HUD（showAdjust / drawAdjustFeedback），没有第二套调节界面。

### 17.5 门禁（57 + 182）

check_navigation.py 30 → 57：四页签、完成、长按四前提、六项必须 OpenAdjust
（且不得残留逐级 Adjust）、esumeBig 不得压准星原点（512,256）。
check_format_and_view.py 182：SettingsPage(1) 字面量换成 settingsFooter(1)。
四条反向验证全部报红后还原。

### 17.6 实拍（模拟器，2D 平面片）

| 项 | 证据 |
| --- | --- |
| 140% 档轨道 | 值「140% 暗场」，填充 8/13（61.5%） |
| 250% 档轨道 | 填满，落档到最后一档 |
| 片库停留 4 秒 | 仍在片库（改前 1.2 秒被自动弹回） |
| 长按回播放 | LIBRARY/NONE → 长按 → 回到播放 → PLAYER/NONE |
| 设置四页 | 页签高亮随页走，页脚不与内容重叠 |

### 17.7 已知边界

- 纸盒触控片的长按**在模拟器里注入不了**（input tap 进不到 onTouchEvent），
  input keyevent --longpress 只带 flag、按住时长不到 600ms。所以长按这条链路是用
  --es gazereel.debug.overlay longpress 走「先进片库再注入 LONG_PRESS」验的；
  真机手指按压时长仍未验（真机 0 台）。
- 暗场段 250% 垂直张角 74.4°，距 Cardboard 垂直有效视场仍有约 10° 余量；
  再往上开是曲面幕的活，平面幕放大会加剧边缘透视拉伸。

## §18 长按 = 返回进入点 · 设置按格式门控（2.5.1-alpha9）

### 18.1 三条返工意见

用户对 alpha8 逐条驳回，第一条是**逻辑上的**，不是手感上的：

1. 「回到播放」本质上也是返回操作 —— alpha8 把长按在片库页特判成「回播放」，
   等于给同一个手势按页面开了两个特例。真正该统一的语义是「从哪进来就回哪去」，
   只有到首页没有上一层时才转退出确认。
2. 250% 平面幕已顶到透镜成像圆，再加档只会裁内容 → 采纳**曲面幕**方向（未实现）。
3. 「根据格式来直接让不适用的项目不显示或者不可操作」—— alpha7 的「仅 2D 生效」
   是在承认这一项没用，而不是解决问题。

### 18.2 长按 = 返回进入点

- `VrAction.BackToOrigin`（priority 2）替代原来的页面级特判。`TriggerDispatcher.onTrigger`
  在 align / posture / ipd 三个**独占层之后**、CLICK 命中之前统一发它 ——
  那三层的长按语义（拖角度、候选姿势、瞳距微调）保持不变，其余场景一律走新语义。
- `VrCoordinator.backToOrigin()` 的判定顺序就是这句话本身：
  1. 甩头防护（`now - lastHeadTurnAt < HEAD_TURN_GRACE_MS` 直接丢弃，与 back() 同源）；
  2. `layered`（ipd / 姿势候选 / 浮层 / 抽屉 / 栈 / 播放页）→ 记日志并走 `back()`；
  3. `libraryFromPlayer && currentItem() != null` → `resumePlayback()`（片库的进入点就是那一部）；
  4. 否则 → `back()`，**复用**两段式 `exitArmedUntilMs`：长按在首页也只上膛，绝不一次退出。
- `back()` 的 PLAYER → LIBRARY 分支置 `libraryFromPlayer = true`，这就是「进入点」的记忆。
  不新开一套返回逻辑，是为了不让两条回程在同一个状态机上分叉（alpha5 的教训）。

### 18.3 设置第 1 页按格式门控

三个判据互斥，各画各的，不画的那一项**不出现**：

| 判据 | 条件 | 页 1 内容 |
| --- | --- | --- |
| `widthApplies` | `projection == PLANE_2D` | 银幕宽度（整行 `cell(0,4,BODY_TOP,H_ROW)`） |
| `sphereZoomApplies` | 非 2D 且非鱼眼 | 画面缩放 · 球面（同一整行） |
| `fishActive` | `projection == FISHEYE` | 鱼眼四项 + 四个预设（张角/画面圆 `BODY_TOP`，全画幅/恢复 `125`，预设 `186`） |

非鱼眼时在 `320 / 346` 补两句说明「这一页为什么只剩一项」，而不是留一片空白让人以为没画完。
`CardSpec` 新增 `enabled: Boolean = true`；`settingCard` 在 `enabled = false` 时**不注册**
`GazeTarget` 且标题降 `C_MUTED` —— 按键页的「长按」行用它变成只读行（值「返回进入点 · 固定」）。

### 18.4 实拍抓到门控只做了一半

第一张 2D 页实拍里，卡片确实只剩一张，但 320 / 346 两行是**两套说明叠在一起**：
`if (fishActive)` 只包住了四张卡，两句鱼眼说明（眼画幅补偿那段）仍是无条件绘制。
修法两条：① 两句说明整体进门控；② 玻璃面板 86% 透光，说明句正压在白色测试卡上时会被吃干净，
新增 `notePlate(304..366)` 先铺哑光底再写字。门禁补两条钉住（见 18.5）。

### 18.5 门禁（65 + 186）

- `check_navigation.py` 57 → **65**：§7 从「片库长按四前提」整体重写 —— 长按必须发
  `BackToOrigin`、不得再出现 `ResumePlayback` 或 `VrScreen.LIBRARY` 条件、
  `backToOrigin` 必须复用 `back()`、必须判 `libraryFromPlayer` 与 `currentItem()`、
  不得直接 `onExit()`；`back()` 必须写 `libraryFromPlayer = true` 且存在 `exitArmedUntilMs`。
- `check_format_and_view.py` 182 → **186**：三判据包裹 + 不再出现「仅 2D 生效」+
  鱼眼两句说明必须在 `fishActive` 内 + `notePlate` 存在且被页 1 调用。
- 反向验证（各报 1 条红，随后还原）：长按改回 `VrAction.Back`；`if (fishActive)` 改 `if (true)`；
  `backToOrigin` 里插入 `onExit()`。

### 18.6 实拍（模拟器 · alpha9 包）

| 项 | 证据 |
| --- | --- |
| 2D 片 · 页 1 | 只剩「银幕宽度 · 2D / 140% 暗场」+ 两句说明，无叠字 |
| 180° 半球 · 页 1 | 只剩「画面缩放 · 球面 / 100%」，银幕宽度与鱼眼四项均不出现 |
| 按键页 | 「长按 / 返回进入点 · 固定」为只读行（无开关、无高亮） |
| 长按往返链 | 片库 →（长按）播放 →（长按）片库 →（长按）播放，日志逐跳可对 |

截图方向仍是老问题：`screencap` 出来的方向随启动翻转（90/270 随机）。本轮的有效做法是
**先 `wm user-rotation lock 1`、再冷启动**，之后直接截图不再二次旋转；三张证据图同一裁切框。

### 18.7 未做 / 已知边界

- 曲面幕（用户已采纳方向）尚未实现：`ProjectionMesh.plane` 的 UV 与顶点要按曲率重排，
  且要与「超过 110% 进暗场」合流；曲率与档位上限待定。
- 真机手指长按仍未验（模拟器只能用 debug 通道注入 LONG_PRESS）。

---

## §19 曲面幕 + 等效横张角分档（2.5.1-alpha10）

§18 把「曲面幕」留成待办，理由是「曲率与档位上限待定」。alpha10 把这三件事一起定死：
**档位改成角度、曲率只留一档、暗场阈值合并成一条**。用户对这一版的三条口径逐条「接受建议」，
但对第一版建议里的 `R = 幕宽 × 0.75` 只说了接受方向，没有接受那个数字 —— 下面 19.1 说明为什么换掉它。

### 19.1 三条口径，以及一处偏离

| 口径 | 落法 |
| --- | --- |
| 档位用**等效横张角**，不用宽度百分比 | 70 / 90 / 110 / 130°，`SCREEN_SPAN_STEPS` |
| 曲率只给**一档**，不做连续滑杆 | 曲面恒为「圆心在眼睛」的圆柱弧，`R = SCREEN_DISTANCE = 5.0 m` |
| 暗场只留**一条**判据 | `isImmersive(spanDeg, curved) = curved \|\| spanDeg > 70` |

第一版建议写的是 `R = 幕宽 × 0.75`（对应约 76° 张角）。实现时改成「圆心固定在眼睛」，
因为两者在这里是同一件事的两端：圆心在眼时 `R` 由张角**唯一决定**（`R/弧长 = 1/θ`），
幕面才是「到哪都是 5 米」的等距弧 —— 边缘不被透视拉长，这正是曲面幕唯一要解决的问题。
`0.75` 只是 θ≈76° 时 `1/θ` 的数值巧合，写成参数反而会造出「圆心不在眼」的弧，
那样的弧上各点到眼不等距，等于把平面幕的透视拉伸换了个形状。代码注释里已写明这一点。

### 19.2 几何（16:9 · 5 m）

平面：`宽 = 2d·tan(θ/2)`，`高 = 宽 × 9/16`；曲面：`弧长 = d·θ(rad)`，`高 = 弧长 × 9/16`。

| 张角 | 平面 宽×高 | 曲面 弧长×高 | 竖张角（平面） | 厅 |
| --- | --- | --- | --- | --- |
| 70° | 7.00 × 3.94 m | 6.11 × 3.44 m | 43.0° | **保留** |
| 90° | 10.00 × 5.63 m | 7.85 × 4.42 m | 58.7° | 暗场 |
| 110° | 14.28 × 8.03 m | 9.60 × 5.40 m | 77.6° | 暗场 |
| 130° | 21.45 × 12.07 m | 11.34 × 6.38 m | 100.7° | 暗场 |

### 19.3 厅必须随幕长（本轮唯一改结构的地方）

70° 平面幕的幕框顶在 **3.32 m**，而厅的旧天花是固定 `CEIL_Y = 2.9 m`。差 0.42 m 不是小数：
前墙洞口的 `oT`（3.04）已经高过天花，于是「洞上方那块墙」的 y 范围会变成反向 ——
那块墙直接不存在，厅看起来像被掀了顶。

所以天花改成由幕推导：`ceil = max(CEIL_Y, 幕框顶 + VALANCE_MIN(0.30))`，70° 时为 **3.62 m**，
幕头留 0.30 m 可封。其余墙面（后墙、左右墙、洞上方、幕头）全部改用 `ceil`，
`SceneRoom.ceilingFor(spanDeg)` 是**唯一**算法，建造与界面共用（见 19.6）。

反过来这条也给出了「为什么 90° 以上必须暗场」的几何依据，而不是审美选择：
90/110/130 的幕框顶分别是 **5.01 / 7.41 / 11.44 m**，在 2.9 m 的厅里穿顶无解。

### 19.4 暗场：一条判据

`ProjectionMesh.isImmersive(spanDeg, curved) = curved || spanDeg > ROOM_MAX_SPAN_DEG(70)`。
渲染层、幕中心高度、影厅绘制三处都读它，不再维护「>110%」那套第二阈值。
结果：**有厅的档只剩 70° 平面**；90/110/130 与任意曲面档全部暗场，幕落在纯黑里。
暗场时幕中心回视线（`screenCenterY` 返回 0），否则抬头看暗场幕会看到它挂在半空。

### 19.5 默认值与旧值迁移

- 默认 `SCREEN_SPAN_DEFAULT = 90`、`SCREEN_CURVE_DEFAULT = true`（装上即见曲面）。
- 旧值 `screen_width_percent` → `spanOfLegacyPercent()`：≤62° → 70，≤86° → 90，≤104° → 110，否则 130；
  曲面按「旧值本来在不在暗场」继承（`> 110 → true`），旧影院档保厅。
- 迁移**在启动时落地**（`SettingsRepository.init`）：写 `screen_span_deg` / `screen_curved`、
  删 `screen_width_percent`。只在 `load()` 里折算不落地的话，prefs 里永远躺着旧 key，
  「改完有没有存住」这件事既没法从日志看、也没法从实拍证。
- 本机旧值 140 → **90° + 曲面**。

### 19.6 设置第 1 页（2D）：三行 + 一张结论卡

| 行 | 内容 | 交互 |
| --- | --- | --- |
| `setView0` | 银幕张角 · 2D = 70/90/110/130° | 凝视落档（`OpenAdjust("screenSpan")`） |
| `setView0b` | 幕面 = 平面 / 曲面 | `ToggleOption("screenCurve")` |
| `setView0c` | `宽 × 高 · 5 m` 或 `弧长 × 高 · 5 m` = 米数 | 只读（`enabled = false`） |
| `setView0d` | 影厅 = 保留 · 天花 x.x m / 已收起 · 幕落在纯黑里 | 只读 |

两条容易漏的口径：

1. **尺寸卡的标题必须随幕面变**。曲面量的是弧长、平面量的是宽，同一个「7.85 m」在两态下
   不是同一根线段；沿用「幕面 · 5 m」一个词，等于让人拿两个不同的量互相对照。
2. **补一张「影厅」结论卡**。这一页只剩三张卡时底下会空掉一大块，而「换档」与「厅消失」
   本来是同一件事的两面 —— 摆在同一屏，比让人先读两句说明再自己推要直接。

说明句（`notePlate` 哑光底之上）按三态切换：曲面 / 平面 > 70° / 70° 平面。

### 19.7 门禁

- `check_format_and_view.py` 186 → **187**：第一节的几何日志、迁移 key、`uiSignature` 已换新；
  第六节整段按张角模型重写（逐档平面/弧、`halls == [70]`、`darks == [90,110,130]`、
  70° 幕框顶必须 > 2.9 以证明「天花必须由幕推导」、曲面 65 个采样点到眼距离恒 5.0、
  边缘正好 ±θ/2）；页 1 结构断言改四行 + 标题随幕面变 + `SceneRoom.ceilingFor` 唯一来源。
- `check_cinema_geometry.py` 整体重写为张角模型：不再读已删除的 `SCREEN_WIDTH` /
  `SCREEN_HEIGHT` / `SCREEN_CENTER_Y` / `ROOM_MAX_PERCENT`，改为读 `SCREEN_DISTANCE` /
  `ROOM_MAX_SPAN_DEG` / `SCREEN_SKIRT` / `CEIL_Y` / `VALANCE_MIN`，逐档断言幕不陷地、
  下幕框不穿地、墙裙 > 0.15 m、推导后的天花封住幕头、侧幕不出厅。
- `check_navigation.py` 65（档位 key `screenWidth` → `screenSpan` 后复绿）、
  `check_wake_zone.py`（影院轴改由 70° 现算，不再读 `SCREEN_WIDTH`）、
  `check_theme.py` 206 / `check_visionos_tokens.py` 236 / `check_ui_grid.py` / `check_structure.py` 全绿。

### 19.8 实拍（模拟器 · alpha10 包）

| 项 | 证据 |
| --- | --- |
| 70° 平面 | 厅在：幕 7.00×3.94 m、天花板 3.62 m、侧幕与木地板都在 |
| 90° / 110° / 130° 曲面 | 全暗场：弧长 7.85 / 9.60 / 11.34 m，边缘 ±45 / ±55 / ±65° |
| 设置页 2D | 三行 + 「影厅 保留（天花 3.6 m）」/「已收起」两态 |

调试通道扩到可一次带多项：`span:70,curve:off,settings:1`。分隔符**必须用逗号** ——
`adb shell` 把 `|` 当管道，反斜杠转义后 `\|` 会原样进 extra，`span` 的值变成 `70\` 解析失败
（本轮踩过，见台账 DT-281）。

### 19.9 已知边界

- 有厅的档只剩 **70° 平面**一档：影院形态是否显得太窄，需要真机看，模拟器只说明几何成立。
- 真机曲面观感未验（模拟器只能注入事件与截图）。
- `tools/preview_cinema_frame.py` / `preview_wake_badge.py` 仍读已删除的 `SCREEN_WIDTH`，
  属非门禁工具，本轮未修，跑起来会崩。

## §20 Examples 页当版式基准，不是尺寸仓库（2.5.1-alpha19）

### 20.1 用户判词

> 「fig 文件里的 examples 有那么好的 UI 示例，为什么不参考一下呢」

先认账：**kit 读过了，但只当尺寸仓库用**。`tokens.json` 里 90% 的条目能指回具体节点，
`window 824×463.5 / listRow 38.6 / toolbar 43.8` 全是从 `Examples/Window and Window Controls`
一帧上量的 —— 而 Examples 页另外 11 帧（侧栏+表格、Tab Bar 两种、Toolbar、Alert、
Plain Table、Share Sheet、Home View、Gestures）**一次都没进过设计判断**。
分数值不等于是照版式做，这正是「照着 kit 做」和「量了 kit 几个数」的区别。

### 20.2 Examples 页实测（fig 节点直接量，非估算）

12 帧均 1920×1080 画布，帧内窗口 1280×720pt。

| 帧 | 关键节点 | 数值（pt） | 占宽 / 占高 |
| --- | --- | --- | --- |
| Sidebar and Table | Sidebar | 320×1120 | 25.0% W |
| 〃 | Content Area / Nav Bar | 960×720 / 960×92 | 13.3% W / 12.8% H |
| 〃 | Table / Section Header / Row / Footer | 780×694 / 780×32 / 780×60 / 780×26 | 60.9% / 2.5% / 4.7% / 2.0% W |
| Window and Navigation Bar | Navigation Bar | 1280×92 | 12.8% H |
| 〃 | 返回/符号按钮、标题框、右侧按钮组 | 44×44、562×35、104×44 | — |
| Home View | App Icon / Tab Bar / Tab / 图标 / 页点 | 240×208 / 68×183 / 44×44 / 32×32 / 8 | — |
| Segmented Controls | 容器 4 段 / 5 段 | 372×44 / 464×44 | — |
| 〃 | 单段 / 内距 / 段间缝 | 88×36 / 4 / 4 | — |

三条可以直接当骨架判据的比例：**侧栏 25% 宽、导航条 12.8% 高、inset 行 4.7% 宽**。

### 20.3 本轮落地：分档控件改回「分段控件」的形

alpha18 的检索层把三组档位画成**四个独立圆角块 + 16px 缝**。kit 的对应物不是一个
「按钮行」，而是 **Segmented Control**：一条整胶囊容器包住全部段，段间只有 4pt 缝，
选中段是容器内的一块白色 platter。差别不是好看难看，是**空间关系**：我们那版没有
「容器」，四块各自为政，选中只是换底色，读起来是四个开关而不是「一个值在一组里被选中」。

换算（`pxPerPt = 0.64375`）：容器高 44→**56**、段高 36→**44**、内距 4→**6**、
缝 4→**6**、圆角取半高（容器 28 / 段 22）。段宽按容器满宽均分（784 内容宽 → 每段 188.5），
比 kit 的 88pt 宽得多 —— 这一条是为凝视目标做的放大，不是抄漏。

同时修掉 `tokens.json` 里一处**抄错的数**：`controls.segmented.segPx` 原登记 59.2，
它等于 92pt×0.64375，而 kit 的段宽是 88pt（应为 56.7）。错的数留在册子上比没有更坏。

### 20.4 未落地的两条（都要用户拍板，附建议）

1. **左栏 164px（19.9%）→ 206px（25%）**。代价是中栏从 560 收到 518，每张贴片窄 14px
   （约每格 8% 面积）。**建议做**：19.9% 是我们自己拍的，25% 是 kit 的骨架数；贴片窄 14px
   在 3×3 里看不出来，而栏宽差 5 个点是整页观感差异的来源。
2. **补一条独立导航条（92pt → 59.2px）**。现在是标题直接画在内容区顶部，kit 是
   「一条带 + 左/右 44pt 按钮」。**建议做，但排在 1 之后**：它会动到设置页、检索层、
   播放页三处的标题基线，属于整页重排，不该和这次一起塞进 alpha19。

### 20.5 门禁

`check_format_and_view.py` 244 → **248**：第四节新增四条 —— 分档控件必须是**一个容器**
（源码里 `filterRow` 不再逐档调用 `button`）、容器与段的几何来自同一处常量、
`tokens.json` 的 `examples.frames` 必须列满 12 帧、`controls.segmented` 必须带
`containerPt/segmentPt/padPt/gapPt`（缺一项就是「只登记了宽度」的旧状态）。
