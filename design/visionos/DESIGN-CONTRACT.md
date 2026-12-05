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
