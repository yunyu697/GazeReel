# 变更记录 / CHANGELOG

> **范围说明**：本文件从 `2.0.0` 起重写，按「批次主题」记录**可交付的包**。
> `1.1.0` 及更早的版本史在提交历史里已不可逐版追溯（工作树曾长期未提交），
> 因此不在此处补写，避免倒推出来的版本史比没有更误导。
> 判定依据：每一条都能在 `.workbuddy/memory/GAZEREEL.md` 或 `git log` 里找到对应记录。

版本号规则见 `version.properties` 顶部注释：`major.minor.patch[-alphaN]`，正式完工前只发 alpha。

---

## 2.5.2 · 环境改直选（2026-12-09 起）

### alpha14 — 2026-12-09

**背景从「按档翻」改成一行四格直选**

- 用户裁决原话：「环境卡按档分本来就是个很蠢的设计，应该列出所有的让用户直接选想要的」。
  原「环境」「全景图」两张循环卡各自 `(i+1) % n`，卡面只写当前值，四档要连点三次才回到原档。
- `PanoSky.backdrops()` 出选项表（起居厅 / 放映厅 / 夜露天台 / 暗室），`backdropOf()` 反解当前项；
  `VrAction.PickBackdrop(i)` → `VrCoordinator.pickBackdrop()` 直接落 `settings`；设置页第 1 页两分支
  都换成一行 `背景` + 四格胶囊，选中格 AccentFill 实心。
- 原「影院」档并入「放映厅」：alpha13 已把影院档固定图换成 `pano_cinema`，两格点下去画面完全一样，
  留着只会让人以为点了没反应。旧存档 `CINEMA` 由 `backdropOf()` 映射到「放映厅」格。

**修：外部打开首帧方幕**

- `VrUiState.eyeAspect()` 在尺寸未到位时返回 `1f`，语义本是「鱼眼不做圆度补偿」；幕面拿它当画幅，
  于是 40° 档建出 `2.05×2.05 m` 方幕（实张角 `23.1°`），且格式确认卡停着时不重建。
- 新增 `VrUiState.screenAspect()`：有真尺寸走 `eyeAspect()`，否则 `BOX_ASPECT` 16:9；`screenAspect`
  进 `VrRenderer` 几何签名。实测同一场景变 `幕 3.64×2.05 m 实张角 40.0°`。

**诊断（不影响使用）**

- `toggleOption()` 给九个布尔键补 `开关 <key> → 开/关`：原来一行日志都没有，无头巡检只能比截图颜色。
- `openAdjustTrack()` 对未知键不再静默，日志列出合法键；实测片库态下发 `adjust:ipd` 打出
  `adjust:ipd 无此档位 —— 只认 screenSpan/contentZoom/fisheyeFov/fisheyeCircle/uiScale/seekStep`。

**发布**：`v2.5.2-alpha14`（`ce25270` + 版本提交 `67dd4c8`），包 18,398,792 B，
sha256 `b2465f23…ba7da`，清单 2 条镜像；六条地址（3 清单 + 3 包体）字节数与摘要一致。
升级路径实测（emulator-5554，alpha13 覆盖装 alpha14 保留存档）：旧值 `DARK_ROOM` 落「暗室」格高亮，
点「放映厅」→ 全景换成空场影厅，重启后仍是「放映厅」。

## 2.5.1 · 向 visionOS 26 收敛（进行中）

> 主题：把 VR 内界面从「看着像」推到「按规范取值」，并在实机使用中逐条收掉
> 体验缺陷。每条的数值出处与实测证据在 `design/visionos/DESIGN-CONTRACT.md`。

### alpha1 — 2026-12-05

- 亮度分场景：新增 `PANEL_VEIL_LIT`，`isLitScene()` 按 `screen != PLAYER` 判定（契约 §12）。
- 浮层跟着走：`sceneVeil(base)` 在亮场景每通道 +0x22，9 处调用点统一。
- 选中的形：卡面叠白 9% + 1.5px 白描边，tab 胶囊 `0x29FFFFFF`；图标 `strokePx` 2.0 → 2.4。
- 顺手修一处白底白字（1:1）回归。门禁 214 → 226。

### alpha2 — 2026-12-05

- 播放页第 6 键 `退出` → `片库`（`Glyph.GRID` / `VrAction.Back`），`toolCenters` 重排为 188…836，
  新增 1px 竖分隔线；「字幕轨」→「字幕」。根因是「长按触发键 = 回片库」的说明与板顶状态行一起被删（见 DT-256）。
- 退出仍可从片库左栏 `railExit` 两步可达。

### alpha3 — 2026-12-05

- 底栏标签按官方 kit 取值：`LABEL 19px / sans-serif-medium / 字距 0`（kit 实测 `fontSize=19`、`SF Pro/Medium`、`letterSpacing=0`），
  图标 22 + gap 8 + 字身 19，单元 `440..504`、基线 495、胶囊 `441..503` r=16。
- 推翻上一版凭空加的 0.4 字距与 17px Regular（见 DT-258）。门禁 226 → 233。

### alpha4 — 2026-12-05

- **控制台玻璃背板与视频画面对齐**（用户原话「半透明区域的画面和视频画面对不上」）。三层问题：抓帧只取画面正中 42%；
  UI 平面 62° 却按 180° 球面的归一化坐标取样，尺子差 2.9 倍；96×48 缩略图上控制台只占 24×5 texel，模糊跨度 10.8° 比控制台自身还高。
- 落地：抓整幅、抓帧 192×96、模糊跨度 3.6°（step 0.02）、软件 GL 节流 40 帧（每帧摊 1.8KB，低于当年 ANR 的 2.25KB/帧）；
  `VisionShape` 新增 `degPerPxU / degPerPxV / videoFovDeg`，`drawGlass` 按面板自身角度算 UV。门禁 233 → 236。

### alpha5 — 2026-12-05

- **播放页 ↔ 片库 双向闭合**（用户原话「怎么又把老问题带回来了……能不能不要出现这种逻辑上的问题」）。
  两处独立缺陷：① `drawLibrary()` 的 `items.isEmpty()` 分支 early `return`，把写在末尾的 `drawResumeColumn(state)` 一起吞掉，
  而外部打开的片子不进 `items`，播它时片库恒空；② `resumePlayback()` 用 `currentMediaId == 0L` 判空，而外部片子的 id 正好是 0。
- 落地：续播列提到 `drawLibrary()` 最前（一切 `return` 之前，末尾调用删除）；空库且有 `currentItem()` 时中栏给高亮大按钮
  `resumeBig「回到播放 / 接着原来那一帧」`；`resumePlayback()` 判据改 `currentItem()`。
- **新增 `tools/check_navigation.py`（30 条）**：把「每屏每条进入路径都有回程」变成静态门禁 —— 续播列位置、
  两个 `ResumePlayback` 注册点、`tLib` 必须存在且 `tExit` 不得存在、`resumePlayback` 不得用 `currentMediaId == 0L`、
  四个浮层各有 `CloseOverlay`、每个 `VrScreen` 都有离开动作。门禁自身先被注释骗过一次，改为先剥注释再判定；
  反向验证（临时删掉续播调用）报 3 条 FAIL，还原后 30/30 绿。
- 实拍：回片库有「回到播放」大按钮 + 右栏「继续观看」卡，按 ENTER 回到播放页。契约 §15、台账 DT-268。

### alpha6 — 2026-12-05

- **2D 银幕宽度档位 7 → 14 档，新增「暗场段」**（用户原话「2D 银幕宽度的调节范围太小了，有些人就是喜欢看不到银幕边框的沉浸感」）。
  根因不是范围小气：110% 已顶到天花板（幕头顶 2.723 / 天花 2.90），且 110% 只有 61.4° 横张角，
  而边框可见与否只取决于**张角**是否越过设备约 108° 的成像圆边界，与框做多细无关。
- 两段制：影院段 80…110 保持原样（有厅、有幕框、有幕帘，中心高度按地板+半高+墙裙推导）；
  暗场段 125…250 **整组不画厅**，画面落在纯黑里，中心高度回到视线（0），
  标签后缀标出「暗场」（跨段时厅消失、画面下移 7.1°，不标像 bug）。
- 落地：`VrSettings.SCREEN_WIDTH_ROOM_MAX = 110`、`ProjectionMesh.ROOM_MAX_PERCENT = 110`
  /`isImmersive()`/`screenCenterY()` 分段、`VrRenderer` 的 `scene.draw` 加 `!isImmersive(...)` 把关。
- 门禁：`check_format_and_view.py` §六 改两段判据（影院段验墙裙/不陷地/不穿顶/侧幕，暗场段验「影院推导必穿顶」
  与「中心对视线」）+ 4 条静态断言，**160 → 179 项**；`check_cinema_geometry.py` 加「暗场档」一节。
- 实测：100% 画面占眼宽 56.2%、厅完整；250% 画面占眼宽 78.5%、**厅整组消失**，
  横向边界 x 233..1174 与 180° 球形片的内容包络逐像素相同 —— 已顶到透镜成像圆，再加档只会裁内容。
- 契约 §16、台账 DT-271。

### alpha7 — 2026-12-05

- **档位标签跟着投影类型走**（用户原话「在球面片下把这行标成『仅 2D 生效』」）。
  档位只进 `ProjectionMesh.build()` 的 `PLANE_2D` 分支，球面 / 鱼眼片读它存它但画面不动；
  而设置卡片在任何片型下都照写「250% 暗场」—— 用户会对着一个不生效的数字找变化，最后归因成「坏了」。
  这与 alpha6 里「三次实拍一模一样」是同一个坑：那次在验证环节，这次在界面。
- 设置画面页第一格：`state.format.projection == Projection.PLANE_2D` 才显示
  `screenWidthLabel(...)`，否则显示 `仅 2D 生效`。档位**仍可调、仍持久化**，切到 2D 片立即生效；
  布局不动（2 栏 384px，标题约 150px + 值约 90px，可用 344px）。
- 门禁：`check_format_and_view.py` §六 加 3 条（判据与文案必须同窗、2D 下仍显示档位、
  文案全项目只此一处），**179 → 182 项**；反向验证把文案改成「不生效」→ 报 2 条 FAIL。
- **新增 debug 浮层直达通道**：`--es gazereel.debug.overlay settings:<page>`，只认 debuggable 包。
  根因是模拟器无头部传感器、凝视点钉在画面正中，「画面 / 手势」两页在模拟器上**从来没被实拍过**。
  通道踩了两次时序坑（同步开被 `openExternal` 协程重置；固定延时 7 秒正好落在 `startPlayback()` 之前），
  最终改为等 `buffering` 落回 false，第 3–4 次探测命中。
- 实测：同一档位 250% 下，180° 半球 SBS 片第一格写「仅 2D 生效」，2D 平面 Mono 片写「250% 暗场」。
- 契约 §16.7、台账 DT-272。

### alpha8 — 2026-12-05

用户三条诉求：片库页要有一条**不用瞄准**的回程、设置分页要**一层**、档位要**一次落位**。

- **片库页长按触发键 = 回到播放**（`TriggerDispatcher`）：长按在片库页有页面级语义，
  优先于用户绑定；四个前提缺一不可（`LIBRARY` / 无浮层 / `currentItem() != null` / 非 CLICK）。
  ENTER / DPAD_CENTER 也补了长按（`VrActivity.onKeyDown` 起 600ms 定时器 + `onKeyUp` 收尾），
  遥控与键盘不再是「这条回程对它们不存在」。
- **设置四页压成一层**：页脚拆成 `settingsFooter(page)`，`设置 / 画面 / 界面 / 按键` 四页签
  加一颗 `完成`（五格等分 784），任意页直跳，不再 `0 → 1 → 0 → 2` 往返。
  第 0 页「瞳距 · 边看边调」搬到 `cell(0,4,345,H_ROW)` 独占整行，**不再白填充**
  —— 白只留给「当前页签」，一屏两个白块等于主次不分（实拍发现）。
- **档位改「一凝视落档」**：新增 `VrAction.OpenAdjust(key)`；`VrUiState` 加
  `indexedSteps / indexFraction / indexAt / indexedValueLabel`，银幕宽度、画面缩放、
  鱼眼视角、鱼眼圆、界面大小、快进步长六项点一下开轨道，凝视哪里落哪档，
  不再「100% → 250% 点 6 下」。轨道按**序号**等分而不是按数值比例 ——
  档位不均匀（80…110 步长 5，125…250 步长 12–25），按比例画会让填充位置与落档对不上。
- **实拍抓到两个真缺陷（都不是本轮新写的 UI，而是旧布局在新语义下暴露）**：
  ① 片库中栏「回到播放」大按钮原来正中压住准星原点（画布 512,256 落在 `214..330`），
  凝视 1.2 秒自动确认 → **一进片库就被弹回播放**；整块下移到 `330..442`，原点在上方 4.2°。
  ② 设置第 2 页截图整页转了 90° —— 不是 UI bug，是模拟器 `ROTATION_90`
  （`dumpsys window` 的 `mDisplayRotation`），修法是 `settings put system user_rotation 0`。
- 门禁：`check_navigation.py` 30 → **57**（设置页脚四页都要调 `settingsFooter`、页脚里必须有
  `完成`、长按回播放四前提、六项档位必须 `OpenAdjust` 且不能残留逐级 `Adjust`、
  `resumeBig` 不得压准星原点）；`check_format_and_view.py` 182（`SettingsPage(1)` 字面量
  换成 `settingsFooter(1)`）。反向验证：删 `VrOverlay.NONE` → 报 1 条；把一项改回 `Adjust`
  → 报 2 条；把 `resumeBig` 挪回 214..330 → 报 1 条；全部还原后 57/57、182/182。
- debug 通道扩到三种：`settings:<page>` / `adjust:<key>` / `longpress`（先进片库再注入
  `LONG_PRESS`），仍然只认 debuggable 包。`substringBefore(':', "settings")` 在不含冒号时
  返回 fallback 而非原串，把 `longpress` 硬判成了设置页 —— 改成 `substringBefore(':', spec)`。
- 实测：140% 档轨道填充 8/13（61.5%）；250% 填满；片库停 4 秒不再被弹回；
  长按日志链 `LIBRARY/NONE → 长按 → 回到播放 → PLAYER/NONE`；设置四页页签逐页实拍。
- 契约 §17、台账 DT-273 / DT-274 / DT-275。

### alpha9 — 2026-12-05

用户对 alpha8 提了三条返工意见，第一条是逻辑问题：**「回到播放」本质上也是返回操作**，
所以长按的真正语义是「从哪进来就回哪去，只有到首页才二次确认」；第二条采纳曲面幕方向；
第三条要求「根据格式直接让不适用的项目不显示或不可操作」。

- **长按改「返回进入点」**：新增 `VrAction.BackToOrigin`（priority 2），
  删掉 `TriggerDispatcher` 里「片库 + 无浮层 + 有当前片 → ResumePlayback」的四前提特判，
  改在 align / posture / ipd 三个独占层之后、CLICK 命中之前统一发。
  `VrCoordinator.backToOrigin()` 的判定顺序就是这句话：甩头防护 → `layered` 走 `back()`
  → `libraryFromPlayer && currentItem() != null` 回那一部 → 否则 `back()`（复用两段式
  `exitArmedUntilMs`，长按在首页也只上膛、绝不一次退出）。`back()` 的 PLAYER 分支置
  `libraryFromPlayer = true`，这就是「进入点」的记忆，不另开一套返回逻辑。
- **按键页「长按」改成只读行**：`CardSpec` 新增 `enabled`（默认 true），`settingCard`
  在 false 时不注册 `GazeTarget`、标题降 `C_MUTED`；值写「返回进入点 · 固定」，
  说明补成「长按不参与绑定：它是页面语义 —— 从哪进来就回哪去，到首页才问退出」。
- **设置第 1 页按格式门控**：`widthApplies`（只 2D）/ `sphereZoomApplies`（非 2D 非鱼眼）/
  `fishActive`（只鱼眼）三个互斥判据，适用的那一项独占整行，其余**不画**；
  鱼眼块整体上移一行（`BODY_TOP` / `125` / `186`）；非鱼眼时在 320 / 346 说明「为什么只剩一项」。
  删掉 alpha7 的「仅 2D 生效」占位文案。
- **实拍抓到门控只做了一半（本轮新坑）**：卡片进了 `if (fishActive)`，但两句**鱼眼说明**
  （眼画幅补偿那段）仍是无条件绘制 —— 2D 页上两套说明压在同一行（320 / 346），字叠字读不出。
  修法：说明句整体进门控 + 新增 `notePlate(304..366)` 哑光底（玻璃面板 86% 透光，
  说明压在白测试卡上会被吃掉）。
- 门禁：`check_navigation.py` 57 → **65**（§7 整体重写：长按必须发 BackToOrigin、
  不得再出现 ResumePlayback / LIBRARY 条件、`backToOrigin` 必须复用 `back()` 且判
  `libraryFromPlayer` 与 `currentItem()`、不得直接 `onExit()`）；`check_format_and_view.py`
  182 → **186**（三判据包裹 + 鱼眼说明必须进门控 + `notePlate` 被调用）。
  反证三条各报 1 红后还原。
- 实测（alpha9 包）：2D 片页 1 只剩「银幕宽度 · 2D / 140% 暗场」；180° 半球页 1 只剩
  「画面缩放 · 球面 / 100%」；按键页长按为只读「返回进入点 · 固定」；长按三次注入链
  `LIBRARY → PLAYER → LIBRARY → PLAYER` 逐跳可对。截图方向的处理见契约 §18.6。
- 契约 §18、台账 DT-277 / DT-278。

### alpha10 — 2026-12-05

上一轮末尾给了三条曲面幕实施口径，用户回「接受建议」：① 档位改按**等效横张角**分档
（70/90/110/130），曲率半径由张角反解；② 曲率只给一档，不做连续滑杆；③ 与暗场阈值合流，
不维护两套阈值。本轮把这三条落地，并在实现中发现一处必须改结构的硬约束（见第三条）。

- **档位：宽度百分比 → 等效横张角**。`screen_width_percent` 删除，新增
  `screenSpanDeg` + `screenCurved`；`ProjectionMesh` 新增 `screenWidth / screenHeight /
  arcLength / curvedHeight / screenCenterY / spanOfLegacyPercent`，删掉 `SCREEN_WIDTH /
  SCREEN_HEIGHT / SCREEN_CENTER_Y / ROOM_MAX_PERCENT`。平面 `宽 = 2d·tan(θ/2)`、
  曲面 `弧长 = d·θ`。逐档（16:9 · 5 m）：70° 7.00×3.94 / 6.11×3.44，90° 10.00×5.63 /
  7.85×4.42，110° 14.28×8.03 / 9.60×5.40，130° 21.45×12.07 / 11.34×6.38。
- **曲率只有一档：圆心在眼**（`R = SCREEN_DISTANCE = 5.0 m`）。这样弧上每点到眼等距、
  边缘不被透视拉长；`R` 由张角唯一决定，不再是一个可调参数。上轮建议里的
  `R = 幕宽 × 0.75` 只是 θ≈76° 的数值特例，已在代码注释与契约 §19.1 写明为何换掉。
- **天花板必须由幕推导（本轮硬约束）**：70° 平面幕的幕框顶在 3.32 m，而旧厅天花固定 2.9 m
  —— 前墙洞口的顶边（3.04）会高过天花，「洞上方那块墙」y 范围反向、整块消失。
  改为 `ceil = max(2.9, 幕框顶 + 0.30)`，70° 时 3.62 m；`SceneRoom.ceilingFor(spanDeg)`
  是唯一算法，建造与界面共用。90/110/130 的幕框顶 5.01 / 7.41 / 11.44 m 反过来证明
  「这四档里有三档在 2.9 m 厅里必然穿顶」，暗场不是审美选择。
- **暗场只剩一条判据**：`isImmersive(span, curved) = curved || span > 70`。渲染层、
  幕中心高度、影厅绘制三处同读它。结果有厅的档只剩 **70° 平面**；暗场时幕中心回视线。
- **旧值迁移在启动时落地**：`SettingsRepository.init` 写 `screen_span_deg` / `screen_curved`
  并 `remove("screen_width_percent")`。只折算不落地的话旧 key 永远躺在 prefs 里，
  「改完有没有存住」从日志与实拍都证不了。本机旧值 140 → 90° + 曲面。
- **设置第 1 页（2D）四行**：张角（凝视落档）/ 幕面（平面·曲面）/ 只读米数 / 全新**影厅结论卡**
  （「保留 · 天花 3.6 m」或「已收起 · 幕落在纯黑里」）。两点容易漏：尺寸卡标题必须随幕面
  在「宽 × 高」与「弧长 × 高」间切换（7.85 m 在两态下不是同一根线段）；三张卡时页面下半
  会空掉一大块，第四行正好把「换档」与「厅消失」摆进同一屏。
- **调试通道可带多项**：`span:70,curve:off,settings:1`。分隔符必须用逗号 ——
  `adb shell` 把 `|` 当管道，反斜杠转义后 `\|` 原样进 extra，`span` 值变成 `70\` 解析失败
  （第一次实拍只拍出默认值就是这个原因，见台账 DT-281）。
- 门禁：`check_format_and_view.py` 186 → **187**（第六节按张角模型整段重写 + 页 1 四行结构）；
  `check_cinema_geometry.py` 整体重写（不再读已删常量，逐档断言幕不陷地 / 墙裙 > 0.15 m /
  推导后的天花封住幕头 / 侧幕不出厅 / 曲面 65 点到眼恒 5.0）；`check_navigation.py` 65、
  `check_wake_zone.py`、`check_theme.py` 206、`check_visionos_tokens.py` 236、
  `check_ui_grid.py`、`check_structure.py` 全绿。
- 反证补了一处盲区：`check_ui_grid.py` 前五节只查「常量自洽 + 不许裸坐标 + 字号阶梯」，
  把设置页的 `cell(0, 4, …)` 写成 `cell(1, 4, …)`（卡片右沿 984 越出内容区 904、压到面板外）
  五节仍全绿 —— 说明「落格位置」从来没有判据。新增第六节「落格不出内容区」：
  解算每处 `UiGrid.cell(col, cols, top, h)` 的左右沿并断言不越 `CONTENT_L/CONTENT_R`，
  解不出的调用单列「跳过」并报覆盖率，不假装覆盖（见台账 DT-282）。
- 实测（alpha10 包）：70° 平面有厅（幕 7.00×3.94、天花 3.62、侧幕与地板在）；
  90/110/130 曲面全暗场（弧长 7.85 / 9.60 / 11.34，边缘 ±45 / ±55 / ±65°）；
  设置页 2D 「保留 · 天花 3.6 m」与「已收起」两态。
- 契约 §19、台账 DT-280 / DT-281。

### alpha11 — 2026-12-05

长期待办 #8「音轨切换 + 播放倍速」。两项都落在设置第 0 页：倍速轮换一档、
音轨切到下一组，都在原页生效，不新开浮层（门禁对该页无硬编码，改动面最小）。

- **倍速**：`VrSettings.speedIndex`（存**档号**不存倍率，越界一律夹回，避免
  「界面 1.25×、播放器 1.2499」两套真相）；档 `0.75 / 1 / 1.25 / 1.5 / 2`，
  默认 1×。`PlayerController.setSpeed` → `setPlaybackSpeed`，播放器级参数，
  换片不用重下；`release()` 后丢失，所以起播前按设置再下一次。
- **音轨**：`currentTracks` 里按 `C.TRACK_TYPE_AUDIO` 枚举，用
  `TrackSelectionOverride` 指名选组（先 `clearOverridesOfType` 清上一次，
  否则多次切会堆 override、优先级一变就跳轨）。名字取 `label` → 语言码 → 编号，
  语言码转中文（`zh` 中文 / `en` 英语 / `yue` 粤语 …）。只有一组时只提示不动播放器。
- **两处防哑**：① 换片清空音轨表与选择（override 指向上面的 TrackGroup，
  留着会让「卡上写 2/2、耳朵里是第 1 条」）；② 轨道未就绪时的选择**挂起**，
  等 `onTracksChanged` 补收，不静默丢弃。
- **设置第 0 页 8 卡 → 10 卡**（5 行，末行下沿 364），`ipdTune` 下移
  `cell(0, 4, 372f, 48f)`（下沿 420，仍在正文区 425 内、按钮行 434 之上）；
  新两卡排在最后一行，前 6 格位置不变，肌肉记忆不受影响。
- **调试取证通道扩到四项**：`speed:<档>`、`aud:<组>`、`confirm`。
  前两项在模拟器上瞄不到（准星钉在正中）；`confirm` 是因为**新片第一次打开必然
  停在格式确认卡上**，不替它按一下，任何新测试片都连播放都不开始（这一条是实测撞出来的）。
- 实测（emulator-5554，双音轨 `test-2d-2aud.mp4`：视频同 2D 测试片 + 中文 / 英语两条 AAC）：
  `音轨 2 组 [中文, 英语]` → `aud:1` → `音轨 → 英语`、界面 `2/2 · 英语`，切轨后
  `state=READY` 继续播到 `ENDED`（没静音、没崩）；`speed:3` → `倍速 → 1.5×`，界面显示 `1.5×`。
- 门禁全绿（`check_ui_grid` / `check_format_and_view` 187 / `check_navigation` 65）。

### alpha12 — 2026-12-05

**新：凝视按住 → 连续推进（visionOS 26 Look to Scroll 的纸盒版）**

上一轮盘了 visionOS 26 的五项可搬功能，排期是 alpha12 = 凝视滚动 + 画面自适应。
动手后把「画面自适应」拆到 alpha13：它要改 `ProjectionMesh → SceneRoom.ceilingFor →
VrRenderer 重建判定 → 设置页天花文案 → 三个门禁脚本`整条几何链，和输入层混在一版
出问题无法归因。本版只做输入侧。

- **`input/GazeRepeat.kt`（新，纯类，可 JVM 单测）**：`settleMs = 350`（确认那一帧到
  第一枪的空档，防「一次凝视打两枪」）、`cadenceMs = 800`；`begin / due / cancel`，
  `due(stillOn, now)` 的 `stillOn` 为假即 `cancel` —— 视线离开、目标消失、翻到边界
  共用同一个出口，不再叠「必须离开再回来」那套时间窗。
- **只给幂等且方向明确的动作开重复**：`GazeTarget` 增 `repeatable`（默认 false），
  只有片库 `libPrev/libNext` 与播放页 `rew/fwd` 标记；打开片、切开关一律一次性，
  多停两秒不会连点两次。
- **`GazeDetector` 接入**：重复分支放在「1 秒静默」之后、「离开 / 先看空白」两道闸门
  之前（推进期间用户本来就一直压着同一目标）；上膛、换屏（含翻页本身）、目标消失
  三处 `cancel()`；`canRepeat` 用 `page + delta in 0 until pageCount` 挡边界，否则末页
  会每 800ms 弹一次「已经是最后一页」。
- **分发层开一条节拍口子**：`ActionDispatcher.dispatch(..., repeatTick = true)` 跳过
  300ms 去重与 900ms 凝视冷却。**这是实拍撞出来的**——节拍 800ms 比冷却短，走普通
  路径时第一枪之后全被静默丢掉，日志里只剩一条 `SeekBy`，从界面上看就是「按住没反应」。
- **调试取证通道扩两项**：`gaze:x;y`（`gaze:off` 交回头姿）把准星钉在画布某点，
  `arm:1` 等价按一下触发键。另加一条：`debugPoint` 非空时跳过 `mustLeave / mustClear`
  —— 钉死的视线永远满足不了「先移开再回来」，不绕过去这条链路一次都确认不了。
- **快进/快退补日志**：`ui SeekBy <n>s via <通道>`。原来一条不记，连续推进是不是真按
  节拍在走只能靠缓冲抖动猜。
- **实测（emulator-5554，`arm:1` + `gaze:380;400` 钉在「后退」上）**：
  `SeekBy -60s via GAZE` 连击，间隔 439 / 812 / 818 / 857 / 792 ms；片尾
  `onEnded → autoPlayNext` 换屏当帧即停。
- **单测**：`GazeRepeatTest` 6 条（静默期不触发 / 按节拍触发 / 离开即停且不复活 /
  末页停 / 重开重置节拍 / cancel 后不触发），6/6 通过。
- 未做：推进速度不可调（设置第 0 页 10 卡已满，无位置加档）；片库仍是 9 格分页，
  Look to Scroll 在这里是「按节拍连续翻页」而不是滚动容器。
- 门禁 8 项全绿（`check_ui_grid` / `check_format_and_view` 187 / `check_navigation` 65 /
  `check_theme` 207 / `check_visionos_tokens` / `check_cinema_geometry` / `check_wake_zone` /
  `check_structure`）。

### alpha13 — 2026-12-05

**画面随内容自适应：幕按源画幅在 16:9 上限框内内接**

- `ProjectionMesh` 不再假定源是 16:9：取源宽高比在 16:9 上限框内做内接，窄画幅收窄、
  宽画幅收高，9:16 竖片与 21:9 宽片都不再被拉伸（幕高随片源变，张角只由档位决定）。
- 眼画幅按短边补偿；鱼眼 / 180 非全画幅时圆外不采样，画面有黑边只能把画面圆调小。
- 门禁 `check_cinema_geometry.py` 补内接断言；三态实拍见 `gazereel-a13-aspect-fit.png`。

### alpha14 — 2026-12-05

**环境变体三档（影院 / 暗室 / 夜露天台）+ 播放时压暗到 40%**

- 影厅材质、墙裙与灯光随档位切换，三档共用同一套几何（`SceneRoom`）；播放页环境亮度
  统一下压 40%，暗场更沉，界面浮层亮度不受影响。
- 门禁 `check_cinema_geometry.py` 逐档断言幕不陷地、侧幕不出厅；三档对照见
  `gazereel-a14-environments.png`。

### alpha15 — 2026-12-05

**空间音频 = 固定声场（应用只掌握自己这一层）**

- `player/SpatialAudio.kt` 只读 `isAvailable / isEnabled / getImmersiveAudioLevel`；
  唯一写入口是 Media3 `AudioAttributes.setSpatializationBehavior(AUTO | NEVER)`
  （`USAGE_MEDIA` + `AUDIO_CONTENT_TYPE_MOVIE`）。
- `android.media.Spatializer.setEnabled` 是 system API，公开 `android-35/android.jar`
  里没有这个方法（javap 核过，台账 DT-301），所以系统总闸在「设置 → 声音 → 空间音频」，
  应用改不了。
- 设置第 11 格三态：`固定声场` / `系统未开启` / `本机不支持`（后者只读）。
- 竖屏遮挡实测无需改：单眼 1200×1080，幕底 672、控制台玻璃首行 683，间隙 11 px。
- 门禁 8 项全绿；四格证据 `gazereel-a15-spatial-audio.png`。

### alpha19 — 2026-12-06

**Examples 页当版式基准：分档控件改回 Segmented Control 的形**

用户看完 alpha18 的筛选层，甩来 `visionOS 26 (Community).fig` 并问：「examples 有那么好的
UI 示例，为什么不参考一下呢」。先认账：kit 读过了，但只当尺寸仓库用 —— `tokens.json` 里
90% 的条目能指回节点，而 Examples 页 12 帧里有 11 帧从没进过设计判断。

- **分档控件改形**（契约 §20）：alpha18 把三组档位画成四个独立圆角块 + 16px 缝，
  kit 的对应物是 Segmented Control —— 一条整胶囊容器包住全部段、段间只有 4pt 缝、
  选中段是容器内的白色 platter。换算 44→56 容器 / 36→44 段 / 4→6 内距 / 4→6 缝，
  形照抄、尺寸按凝视放大。`filterRow` 不再逐档调 `button()`。
- 修 `tokens.json` 一处抄错的数：`controls.segmented.segPx` 59.2 → **56.7**（88pt×0.64375，
  59.2 是 92pt 的换算值，当时抄串了行）。
- `tokens.json` 新增 `examples` 段：12 帧名单 + 逐节点实测值 + 三条骨架比例
  （侧栏 25% 宽 / 导航条 12.8% 高 / inset 行 4.7% 宽），并列明我们尚未采纳的两条。
- 门禁 `check_format_and_view.py` 244 → **248**（容器是唯一容器、几何同源、
  examples 必须列满 12 帧、segmented 必须带四项尺寸）。

### alpha25 — 2026-12-07（片库真正按设计稿重排，取代 alpha24 的两列列表）

alpha24 把片库做成了「两列列表行」，但设计稿 GazeReel-界面.html 的默认形态是 **4 列海报格**，
列表只是 ody[data-view="list"] 的可选视图。本节是把应用改回稿面结构：

- 窗口：从「左轨 + 中栏 + 右栏」三块改成 **一个窗口 = 侧栏 + 内容**（稿 260 + 1020，×0.64375 → 167 + 657）。
  右栏整块取消，drawLibrary 重写，旧三栏版改名为 drawLibraryLegacy 暂留对照。
- 侧栏：片库 + 「N 部」两行标题（稿 .side .sh）；5 行导航（换片库 / 全部集合 / 筛选 / 设置 / 退出，
  退出走警示色）；筛选 右端带「N 项」计数（稿 .rit .key）；底部分隔线 + 「继续观看」胶囊（稿 232×72 → 149×46，
  实高 56 保可点性）。
- 内容区：标题 全部影片 + 右上两组开关（列表/网格、月亮/太阳）各 2 枚（稿 .vs / .lv）；
  网格 4×3 = 12 格/页（VrUiState.PAGE_SIZE 6 → 12），格 225×168 → 145×108、列距 16→10、行距 14→9；
  底栏居中圆形 chevron 翻页钮 + 「第 x / y 页」（稿 .pager）。
- 卡片：名字与元信息画在**卡内渐变条**上（稿 .cell .tt / .ts），时长改右下角标（稿 .d2），
  「续 mm:ss」改蓝底角标（稿 adge），不支持的片子右上红角标「不支持」，选中/悬停画卡外蓝色描边环。
- 新增 VrAction.ToggleLibraryView + VrCoordinator.toggleLibraryView() + VrUiState.libraryList，
  列表视图复用 alpha24 的 cellRow()；新增 Lucide LIST / MOON 两个图标（Icons.kt）。

**与稿的已知偏差（可点性优先，非随手改）**：稿的 rail 行高约 38、图标钮 36，落在「单目标 ≥4°」之下，
所以行高实给 46、钮视觉 44 而命中区 56；稿的字号 12.5 在 VR 里换成本项目已验收的 11–20 一档。

实测：模拟器 mulator-5554 装机截图，片库 4×3 海报格与稿面同构；四道门禁待跑。

### alpha24 — 2026-12-07（片库按稿重做：两列列表行）

- 片库从「3 列海报格（9 格 / 页）」改成**两列列表行**：行 352×82、列距 16、行距 8，一页 3 行 = 6 条。
  行内 = 64×48 封面缩略 + 片名 21px 单行截断 + 元信息 15px（时长 · 续 mm:ss · 本机解不了 · 正在看），
  断点进度压在这行底边。`cell()` 在格子宽 ≥300 时转交新函数 `cellRow()`，窄格子（集合卡）保持海报格原样。
- **右栏整块删掉**（继续观看 / 最近加入）。中栏 560 → 768（222…990），「继续观看」压成中栏底部一行 768×44，
  带 3px 强调竖条 + 断点进度线；仍在所有 early return 之前（DT-267：播外部文件时片库恒空，这行是唯一常驻出口）。
  `drawResumeColumn` → `drawResumeRow`；`check_navigation.py` 改认新函数并新增「右栏不许回流」断言（65 → 67 项）。
- 片库页不再叠顶部短提示胶囊：底栏正中本来就在报同一句话，胶囊把标题「全部片库」压掉半行（alpha24 首版实拍）。
- `PAGE_SIZE` 9 → 6（3 行 × 2 列）。副行文案「凝视一格即播放」→「凝视一行即播放」。
- 实测链路：模拟器 `gazeline`（`wm size` 1080×2400，VR 截图 2400×1080）装 alpha24 → `VrActivity` → 触发键上膛 → `screencap`。
- 门禁：`check_theme` 208 / `check_ui_grid` 全通过 / `check_navigation` 67 项 0 失败 / `check_visionos_tokens` 241 项。

### alpha23 — 2026-12-07

**扫掉亮色的行内字面量死角**

alpha22 只做到 token 级明暗，绘制代码里还有一批「只为暗底写死」的 ARGB
字面量 —— 亮色下它们要么在白底上等于没画（顶光、外投影），要么留下深灰块
（开关关态轨道）。这版给 `VrTheme` 加 `onLight(dark, light)`，按当前 `mode`
就地选值，33 处调用点全部改走它，不再为每个点堆新 token。

- 玻璃顶光 / 外投影（7 处 `sceneVeil` 调用）：`0x1AFFFFFF` → 亮 `0x0A000000`，
  `0x33000000` → 亮 `0x1F000000`；拒绝卡另有一对琥珀顶光 `0x1AFF8A80` → `0x0AB4700C`。
- 行卡 hover 填充 `0x18FFFFFF` → `0x0A000000`（2 处）、描边 `0x24FFFFFF` → `0x1F000000`；
  片库行选中描边 `0xCCFFFFFF` → `0xCC14161B`（2 处），半透明白边在白卡上不可见。
- 光标环 `0xCCEAF2FA` → `0xCC14161B`（白环在白底上消失）。
- 未上膛整屏遮罩 `0xB3101013` → `0xB3F3F4F8`（暗遮罩在亮色下会把整屏压回黑）。
- 缓冲 pill 底 `0xFF3A3A40` → `0xFFCFD4DC`；设置开关关态轨道同值；
  滑块 `0xFF101013 / 0xFF9E9EA6` → `0xFFFFFFFF / 0xFF8A9099`。
- 唤出热区 `0x66FFFFFF` → `0x6614161B`；卡面投影 `0x1A000000` → `0x14000000`（2 处）。
- 播放控制台内部（进度轨道、播放头、运输键文字）**保持暗写**：这些屏恒定暗色，
  不参与明暗，没必要为它们造亮值。
- 门禁：`check_visionos_tokens` 241/241、`check_theme` 208/208、
  `check_ui_grid` 全通过、`check_navigation` 65/0。

### alpha22 — 2026-12-07

**明暗两档真正进代码（此前只在稿上）**

稿上的「日夜双主题」一直是设计推演：源码里 `ThemeStore` 只有四档强调色，
没有任何明暗字段。这一版把它做成与强调色并列的第二条轴。

- 新增 `ThemeStore.DARK / LIGHT`（同一个 `ui_theme` prefs 里的 `look` 键）、
  `VrAction.CycleLook`、`VrUiState.look`、`VrCoordinator.cycleLook()`。
- `VrTheme` 的中性面 / 文字 / 玻璃 / 按钮 / 语义色共 29 个 token 从 `const val`
  改成带 `private set` 的 `var`，由 `applyPalette()` 按明暗整表赋值；
  强调色另走 `applyAccentLight()` —— 原色是给暗底调的，放在 #FAFBFD 上
  青只有 1.34:1、琥珀 1.30:1、靛蓝 2.11:1，等于看不见；
  压深后是 #0B6F86 5.35:1 / #B4700C 3.69:1 / #3E56C4 5.83:1。
- **播放页强制暗色**（`VrUiLayer.render` 每帧 `VrTheme.applyMode`）：
  白玻璃压在电影画面上，暗场面里板子比幕还亮，对比被吃掉。
  只在 `screen == PLAYER && overlay == NONE` 时压回暗；播放页上打开设置 / 字幕 /
  格式浮层时仍按用户选的明暗画。
- 设置页「界面」页新增 `setLook「外观」`，与「主题」并排；「触发键手势」从右半格
  改成整行（`UiGrid.cell(0, 3, 308f)`），该页说明行 312 → 372，仍在页签行 434 之上。
- 亮色 WCAG 实测（面板 #FAFBFD）：正文 #14161B **16.75:1**、次要 #4B515B **7.4:1**、
  弱提示 #6F7681 **4.24:1**、Warn #B4700C **3.69:1**、Danger #D14343 **4.23:1**。
- 已知未覆盖：绘制代码里仍有十余处行内 ARGB 字面量（提示胶囊的 `0x1AFFFFFF` 顶光、
  外投影 `0x33000000` 等）不随明暗翻，亮色下这些高光在白底上等于没画 —— 下一版扫。

### alpha21 — 2026-12-07

**决策清单落地：三条改代码，四条当场撤回**

用户对 16 条待定清单回「不用勾了，全按你建议的方向推进」。逐条回源码核了一遍，
真正改得动的只有三条；另四条的「现状依据」在清单发出时就已经过时或者没有落点，
当轮撤回并记进台账 DT-415。

- **缓冲时不再画字幕**（`drawPlayer`）：字幕与 `drawBufferingHint` 都压在画面中线，
  源码里是两处独立调用、彼此没有互斥 —— 所以缓冲一出现，pill 就盖在字幕上。
  缓冲态本来听不清也看不清，字幕直接让位。
- **换片库空态补「← 回片库」**（`drawCabinets`）：空库分支原本直接 `return`，
  屏上只剩右上那个电源钮，而那是**退出播放器**。戴着头显的人第一反应是找「回去」。
- **默认银幕张角 90° → 70°**（`SCREEN_SPAN_DEFAULT`）：90° 时 4×3 片库最外侧两列
  已经贴到视口边缘、要转头才看得全。格宽像素不变，只是融合更稳。回退只改这一个数。
- 撤回：A3 原写「88% → 72%」用的是 alpha10 之前的百分比语义（源码早换成
  70/90/110/130° 等效横张角）；C3「音量亮度改按住连续调」源码 alpha2 起就支持
  凝视条直接落档；C5 保留 `原结构` 对照（它是「改前长什么样」的唯一可视化证据）；
  A2 没有落点（页脚 4×144 + 4×16 + 完成 144 = 784 正好铺满，页 0 也已满 10 格）。

### alpha20 — 2026-12-07（本地构建，未单独发版）

- **像素宽高比折进宽度**（`PlayerController`）：`VideoSize.pixelWidthHeightRatio` 不为 1 时，
  真实显示宽 = width × par。忽略它，anamorphic / SBS 片源（每眼按 1920×1080 存、
  播放时横向拉成 2:1）会按 16:9 去算幕，内容被横向压窄。折进来之后，帧纹理 / UV /
  幕面画幅三处读的都是「显示尺寸」。
- 本版没有单独发 release，改动随 alpha21 一起进了包。

### alpha18 — 2026-12-06

**片库检索：档位筛选 + 排序（不做文字输入），poster.jpg 优先**

纸盒里唯一的输入是「凝视 1.2 秒」，没有键盘、没有指针。片名又几乎全是
`VID_20260712_143022` / `GOPR0231` 这种相机自动命名，首字母检索筛不出东西。
所以检索做成三组**大目标档位**，不做虚拟键盘。

- **左栏第 5 行「筛选」**：4 行 → 5 行（片库 58 / 全部集合 146 / 筛选 234 / 设置 322 / 退出 410），
  行高仍 70，间距从 36 收到 18 —— 用空间换一行，不为多一行缩小可点高度。筛选生效或排序非默认时，
  这一条的标签与箭头走强调色（片子变少时能看出是自己筛的）。
- **筛选层 `VrOverlay.FILTER`**：时间（全部/今天/本周/本月，本地 Calendar 算周一起算周、月初起算月，
  不是 `now − 24h`）、长度（全部/短视频 <60s/1–10 分钟/长片 >600s）、排序（文件名/最近修改/时长最长）
  三行，每行四块 184×56。右上返回钮、底栏「← 回片库 / 恢复默认」、命中数「命中 n / N 部」。
- **筛选不落盘、排序落盘**：筛选是一次性视图（昨天筛「今天」，今天进 VR 就是空片库），
  排序是偏好，写 `library_sort_index`。排序第 0 档仍是文件名升序，不许被新档挤掉。
- **筛选生效时强制平铺集合**：否则「筛了但格子没少」。
- **筛空态不画空格子**（DT-267 空库锁人）：写明「筛的是：…」+ 唯一出口「清除筛选」。
  实拍三次定下基线 190/230 —— 中性头姿的准星落在画布 y≈263（不是几何中心 288），
  原来 226/268/300 时准星正好压在「筛的是…」的字脚上，空态最要紧的那句被自己挡掉。
- **poster.jpg 优先（Jellyfin 约定）**：候选 `<名>-poster.jpg` → `<名>.poster.jpg` → `<名>.jpg`；
  **仅当目录只有这一条视频**时再用 `poster.jpg` / `folder.jpg` / `cover.jpg`（相机目录几十条
  会变成「几十格同一张封面」）。网络侧只加 `<base>-poster.<ext>`，不列目录。`GENERATION` g2 → **g3**。
- **顺手修了两个把功能建在 0 上的缺陷**（都是这次拍证据才暴露的）：
  ① 扫描期从不取时长，`MediaItemEntity.durationMs` 从来没被赋值 ——「时长最长」排序不动、
  「1–10 分钟」永远 0 部、「最近加入」卡恒显示 `00:00`。现在投影加 `DURATION`、
  `DATE_MODIFIED`（秒→毫秒），入库写真实时长与文件 mtime。
  ② 原来 `mtime = System.currentTimeMillis()`（扫描时刻），「今天/本周/本月」筛的其实是
  「今天扫到的」。现在用文件自己的修改时间，拿不到才退回「现在」。
  增量判据同时加入 duration / mtime 比对，否则老库「大小没变」就永远停在 0。
- **片长未知（SMB/WebDAV 不读文件头）不进具体长度档，但命中数旁写「另 N 部片长未知」**：
  装不知道是骗人，让它从所有长度档里消失也是骗人。
- **门禁 232 → 244**：`check_format_and_view.py` 新增 alpha18 一节 11 条（无 EditText/输入法、
  三组档位、5 行左栏坐标、accent、筛选不落盘/排序落盘、0 档仍文件名升序、强制平铺、
  未知片长不进档且必须写出、空态让出准星横带、poster 约定 + g3、取证通道），
  `check_visionos_tokens.py` 图标覆盖加 `FILTER`（Lucide filter 漏斗）。八项全绿。
- **取证**：`act:filter` 开层、`filter:<时间>;<长度>;<排序>` 设档（冷启动首帧 4–6 秒，故延后 5–6 秒）。
  五格证据 `gazereel-a18-library-filter.png`：左栏第 5 行、筛选层、命中 0 + 未知提示、
  筛空态、按时长最长（30 秒打头，顺序真的变了）。

### alpha17 — 2026-12-06

**撤回 alpha16 的跳转：VR 内部不再把用户送去系统设置**

alpha16 把「空间音频 → 系统未开启」做成了一次凝视即跳系统声音页。用户当场指出这是错的，
而且错得不小：**这是 Cardboard，离开本 Activity 就等于退出 VR** —— 双眼画面没了、瞳距与
朝向要对位重来，用户还必须把手机从盒子里取出来才能看见那个系统页面。

- **删掉跳转**：`VrAction.OpenSoundSettings`（`Intent(Settings.ACTION_SOUND_SETTINGS)` +
  `FLAG_ACTIVITY_NEW_TASK`）与 `openSoundSettings()` 一并移除，`VrCoordinator` 里的
  `Intent` / `Settings` import 也删了。
- **改成 VR 内一句话**：`VrAction.HintSoundNeedsPhone` → `hintSoundNeedsPhone()`，
  只用 `showMessage` 给「取出手机 · 设置 › 声音 › 空间音频」（3.2 秒），并记一条
  `[audio] 空间音频提示 · <当前态> · 仅提示，不跳系统设置`。什么时候退出 VR 由用户决定。
- **卡片文案跟着改**：值从「未开启 · 去设置」改成「未开启 · 手机里开」——它描述的是
  「这个开关不在本机」，不是「点我跳走」；强调色（`CardSpec.cta`）保留。
- **同一类错一并修**：「所有文件访问」原来是 `startActivity(ACTION_MANAGE_APP_ALL_FILES_
  ACCESS_PERMISSION)`，同样会把人送出 VR。改成 `hintAllFilesNeedsPhone()`（一句话提示），
  授权状态的比对与「由无变有自动重跑字幕加载」仍由 `onReturnForeground` 负责。
  字幕还有 SAF 单选那条零权限路径，不需要为授权退出 VR。
- **门禁从「能不能跳」反成「绝对不许跳」**：`check_format_and_view.py` 新增一条结构判据 ——
  `VrCoordinator` 去掉注释后的代码里 `startActivity(` 与 `Settings.ACTION` 必须为 0 处；
  动作名、卡片文案、两条提示句、`enabled = available`、回台重读三件套各一条。230 → **232**。
  （注释里写「alpha16 曾经 startActivity」不算违规，判定一律走去注释后的代码。）
- **实测**：`act:sound` 打出去之后 `mCurrentFocus` 仍是
  `com.gazereel.vr/com.gazereel.vr.ui.VrActivity`（alpha16 那版是 `SoundSettingsActivity`），
  日志 `空间音频提示 · 本机不支持 · 仅提示，不跳系统设置`；提示条完整显示不截断。
- **取证通道顺带修一处**：`act:sound` 改为延后 6 秒再打 —— 冷启动首帧要 4–6 秒，
  而提示只活 3.2 秒，立刻打出去等画面出来时它已经过期（第一次拍就是拍了个空）。
- 已定（2026-12-06，用户拍板「按建议维持现状」）：「未开启」时这一格**只提示、不做就地开关**。
  系统总闸本来就不归应用，装一个点了也没声的假开关只会多一层界面谎话；真要给操作感，
  该给的是「上次检测时间」，不是开关。另外提示条沿用全局顶部胶囊位置，在设置页会压在
  标题行上方那一带，暂不为此改图层。

### alpha16 — 2026-12-06

**空间音频「系统未开启」补直达按钮 + 设置页说明做减法**

- **直达**：新增 `VrAction.OpenSoundSettings` → `Intent(Settings.ACTION_SOUND_SETTINGS)`
  加 `FLAG_ACTIVITY_NEW_TASK`；打不开时提示「系统设置打不开 · 请到「设置 → 声音」里
  打开空间音频」，跳转前记一条 `[audio]` 日志。该态卡片值改「未开启 · 去设置」并上强调色
  （`CardSpec.cta`），「本机不支持」仍只读。
- **回台重读**：`onReturnForeground` 取 `before → refresh → after`，变了就按新状态重设
  播放器并记日志；回到前台已变成「固定声场」时提示「系统已开启空间音频 · 现在是固定声场」。
- **说明减法（DPP §7.5 CL2 / CL4 / CL6）**：说明行 10 → 3，每页最多一行、只讲后果——
  画面页讲「曲面档没有影厅 / 超 70° 影厅收起 / 圆外不采样」，界面页讲「三个手势各自独立」，
  按键页讲「单击会晚 0.3 秒生效」。张角定义、曲面圆心、平面 70° 末档、眼画幅与短边补偿、
  长按三层语义等原理句全部撤掉（`eyeAspectText()` 一并删除）。
- **说明行必须左对齐**：新的 `settingNote()` 用哑光底片 + 左对齐标签；准星静止点落在画布
  正中偏下那条空带，居中排会被圆环吃掉中间两字（第一批实拍即此形态，见 DT-304）。
- **门禁反过来写**：删掉 5 条「必须讲清原理」的旧断言，新增减法断言（`settingNote` 恰好
  4 次 = 1 定义 + 3 调用、底片靠左、9 条原理句不得回归，判定用**去注释后的代码**）+ 6 条
  直达按钮断言；213 → **230** 全过，其余七项全绿。
- **取证**：改前/改后各三页 2×3 对照 `gazereel-a16-settings-slim.png`；卡片两态
  `gazereel-a16-spatial-cta.png`。其中「未开启 · 去设置」是**状态注入**拍摄（临时把
  `SpatialAudio.refresh()` 的可用性写死），拍完已还原重建——模拟器 `isAvailable()` 恒假，
  这一态在模拟器上没有原生路径。`act:sound` 通道实测拉到
  `com.android.settings/SoundSettingsActivity`。
- 未做：说明只留后果，规则原文与推导仍在 `design/visionos/DESIGN-CONTRACT.md`，
  界面内不再提供入口；「未开启」时卡片只能去设置、不能就地开关，待用户表态。

---

## 2.5.0 · 主题 / 手势分开关 / 双端设置（进行中）

> 主题：把「戴镜前」这一层从写死的配色里解出来，让用户自己选；同时把手势从
> 一个总闸拆成三个动作，把两端设置从「各管一半」变成同一份值的两个入口。
> 三件事都来自 2.4.0 的自查报告，不是新功能扩张。

### alpha1 — 2026-12-02

**手机端：三套主题，只换色不改结构**

- 新增 `res/values/attrs.xml` 的 14 个 `gr_*` 颜色令牌；`colors.xml` 里原来被直接引用的
  189 处 `setup_*` 全部改成 `?attr/gr_*`，布局与 drawable 不再认识具体色号。
- 三套主题在同一份 `themes.xml` 里各写一份令牌：品牌青（默认，现状）、放映琥珀
  （`#FFD570`，与 VR 面板同温）、靛蓝（`#8FA8FF`）。三套都是暗场，切换不改间距与字号。
- `ui/ThemeStore.kt`：主题存独立 prefs（`ui_theme`），不混进 `VrSettings`；
  `SetupActivity` / `LogActivity` 在 inflate 前 `setTheme`，换主题走 `recreate()`。
- 设置对话框顶部「外观 · 主题」三选一；Kotlin 里手写颜色的地方（日志页、状态行、
  对话框底色）统一走 `Context.grColor()`。
- 对比度实测（WCAG，正文/次要文字对底）：青 17.0 / 7.2，琥珀 16.9 / 8.0，靛蓝 17.2 / 7.8；
  强调色对卡片 11.3 / 12.3 / 7.6，都在 AA 以上。

**手势：一个总闸拆成三个独立开关**

- `VrSettings` 删 `gesturesEnabled`，换成 `shakePage` / `nodPlay` / `nodConfirmFormat`。
- 升级迁移：三个新 key 都以旧 `gestures` 为默认值，读完即删旧 key —— 关过手势的人
  不会因为升级被重新打开。
- `GestureRecognizer`：全关才整段跳过；只关其中一个时，其余动作照常。
  格式浮层里的点头归 `nodConfirmFormat`，与播放页的 `nodPlay` 分开。
- 手机端与 VR 设置第 3 页各给三个开关，写同一份 `SettingsRepository`。

**设置：两端都保留，互为镜像（回答自查第 3 项「二者并不冲突」）**

- 手机端补「播放与显示」：亮度三档、音量五档、字幕、自动连播、自动淡出、
  虚拟光标、唤出热区、锁定视角。
- VR 设置新增第 3 页「界面与手势」：界面大小、快退/快进步长、重定倒计时 +
  三个手势开关。原来这三项只有手机端能改，戴着头想调步长得摘下来。
- VR 设置首页页脚改为四个等宽按钮（4×184 + 3×16 = 784，正好铺满内容区）：
  返回 / 瞳距边调 / 画面 → / 手势 →。

**断言**：新增 `tools/check_theme.py`（200 条），扫令牌齐全、三套主题赋值、
布局不再直引旧色、主题应用顺序、手势三开关与两端入口；全量断言从 668 条增至 868 条。

**上机后修的四处（同一个 alpha1，未换版本号）**

- 主题三选一原来只靠 `alpha` 0.72 / 1.0 区分选中项，三个按钮并排时看不出来。
  改成选中项 2dp 强调色描边 + 强调色文字，未选中 1dp 边框 + 正文色。
- 播放与显示的六个开关原来和标签同级平铺，开关挤在两组标签中间，读不出归属哪一项。
  改成两列单元格：标签 `weight=1`、开关贴单元格右缘。
- M2 开关默认只吃 `colorControlActivated` 的半透明轨道，暗底上是「灰药丸 + 一点圆」，
  开没开分不清。改为显式 `trackTint` / `thumbTint`：开 = 强调色轨道 + 正文色滑块，
  关 = 边框色轨道 + 次要文字色滑块；`themes.xml` 补 `colorSecondary` /
  `colorControlActivated` / `colorControlNormal` / `colorSwitchThumbNormal`，
  新增 `@color/switch_off`。三套主题各自成立，不用改布局。

### alpha2 — 2026-12-02

**戴镜后那一层：控制台 6 键、设置 8 卡、凝视调节条可落档**

- 音量改为与系统音量同步（`player/SystemVolume.kt` 监听 `STREAM_MUSIC`），10 档；
  亮度 10 档（10%–100%）。`±` 键与凝视落档共用 `setVolumeLevel` / `setBrightnessLevel`
  两个出口，避免两处各写一遍百分比换算。
- 凝视调节条：整条轨道注册为一个 `adjustTrack` 命中区，`VrAction.AdjustAt` 带准星 x 进
  `resolveAction`，换算成 `SetAdjust(key, fraction)`；`VrCoordinator.setAdjustGaze()` 吸到最近档。
  准星压条时数字切「预 7 / 10」并画落点竖线；瞳距这类连续值不注册目标。
- 眼镜内控制台改为 6 键（音量 / 亮度 / 字幕轨 / 格式 / 设置 / 退出），面板里不放调节条；
  调节条在按音量或亮度键时浮出，位置下移到视带 2，不进视线正前方。
- 设置页 8 卡 2×4：删掉音量 / 亮度（与控制台重复）、删掉「重定正前方」（属控制台动作）。
- 字幕拆分：控制台选字幕**轨**，设置调字幕**样式**，两处不再做同一件事。

**断言**：`check_ui_grid.py` 增拦裸 `RectF` 与阶梯外字号；`check_format_and_view.py` 160 项；
`preview_ui_pages.py` 由 11 格改 8 格 2×4，页脚四等宽。

### alpha3 — 2026-12-03

**更新通道补上「源从哪来」：内置默认源 + 多镜像回退**

> 事故：点「更新」先弹一个输入框要地址。这不是实现跑偏，是规范漏了「源从哪来」这一节——
> `UpdateSource.manifestUrl` 默认空串，空就弹框问用户。等于把分发的成本转嫁给用户。

- `update/UpdateSource.kt`：新增 `UpdateSources.DEFAULT_MANIFEST_URL`，指向
  `releases/latest/download/manifest.json`。用 latest 指针而不是版本号：版本号会变，链接不能变。
- 空源不再等于「没配置」：`overrideUrl.ifEmpty { DEFAULT_MANIFEST_URL }`，
  空 = 用内置源。手填降级成长按里的高级逃生口（临时指 NAS 或内测地址）。
- `onUpdateTap()` 删掉「空源就弹框」那一段；界面详情区分「内置源」与「正用自定义源」。
- 镜像：`UpdateSources.candidates()` 对 github 系地址按前缀拼出 `ghfast.top` / `gh-proxy.com`，
  顺序按 2026-12-03 国内实测延迟排（直连 2.4s / ghfast 1.9s / gh-proxy 1.3s；
  `ghproxy.net` 15s、`gh.llkk.cc` 超时，均不用）。清单地址与包地址共用同一组前缀。
- 清单新增可选 `mirrors`：只收 https、host 走 `MIRROR_HOSTS` 白名单、必须与主地址同一个文件名；
  **有一条非法就整份作废**，不做跳条宽容解析。主地址仍守「与清单同源」。
- 多源取「versionCode 最大的那份清单」，不是「第一个响应的」——镜像会慢半拍。
  `If-None-Match` 只发给权威地址：镜像回的 ETag 跟原站不是一回事。
- 下载按「主地址 → 镜像」逐个试，每个源各自从头算摘要；全部失败才报错，原因码取最后一次。
- `tools/make_update_manifest.py` 加 `--repo` / `--tag` 自动生成镜像地址；新增
  `tools/verify_mirrors.py`：对每个地址**完整下载**并比 sha256/sizeBytes，不看状态码
  （镜像最常见的坏法是 200 的错误页）。不叫 `check_*.py` 是因为发版脚本会在构建前跑一遍
  所有 `check_*`，而它必然要求包已上传，混在一起每次都会在上一版镜像上翻车。
- 分发侧第一次真正立案：仓库此前从未 push 过、0 个 release；本轮 push 到
  `yunyu697/GazeReel` 并把 apk + manifest 挂上 GitHub Releases。

**断言**：`check_update_channel.py` 131 → 151 条，新增内置源、前缀拼接、清单取最大、
下载回退、镜像白名单与文件名一致、生成器与客户端前缀一致等 20 条。

### alpha4 — 2026-12-03

同一天重出一次，原因是**镜像缓存抓到了「同一 tag 两套字节」**：

- alpha3 发出去后回看解析路径，发现清单若从镜像拿到，相对包名会按镜像 base 解析，
  拼出 `ghfast.top/GazeReel-x.apk` 这种不存在的地址——能靠回退不炸，但每次下载要先白撞一次 404。
- 修完重出 alpha3，`verify_mirrors.py` 立刻抓到：`ghfast.top` 还在吐**上一份**的字节
  （16,636,807 B vs 16,671,951 B）。同一路径两套内容，这违反「一个 tag 只能有一套字节」。
- 处置：删掉 alpha3 的 release 与 tag，内容原样打成 **alpha4**（versionCode 205000004）。
  六条地址（3 清单 + 3 包体）全部字节数与摘要一致。
- 规则写进 §1.1：**不得对同一 tag 重发不同字节**。镜像滞后由客户端 sha256 校验 + 回退兜住，
  不能靠「改个版本号」把缓存问题盖过去。

**上机实测（模拟器 API 35，清空数据后首启）**：点「更新」不再弹输入框，
直接「正在读更新源…」→「已是最新 · 上次检查 12-02 16:58」，全程零配置。

### alpha11 — 2026-12-05

**改：触发键三手势重新分层 —— 单击 / 双击 / 长按互不误触，且可自定义绑定**

用户原话：「单击、双击、长按应该保留，因为纸盒只有一个实体按键，这三个操作能够
最大化的利用这个按键；现在的问题是怎么在实际操作中让这三个操作区分开，不误触发，
另外是在设置中能让用户自定义这三个操作绑定的功能。」

- **根因：双击从来没有被单独识别过。** 旧 `TriggerDispatcher` 只认 `CLICK` 与
  `LONG_PRESS`，第一下 `CLICK` 一到就立刻执行完整单击流程（叫控制台 / 暂停 / 点目标），
  第二下才被认出是双击。所以每一次双击都必然先附带一次单击——用户说的
  「双击重定中心很实用，但会误触发单击」在代码里就是这么落地的。
- **分层：手势识别全部上收到 `VrActivity`，`TriggerDispatcher` 退化为「手势 → 动作」的纯映射。**
  `VrActivity` 掌握 DOWN/UP 真实时序，也只有它能取消挂起的单击。
  - 第一下 `UP` 不执行，挂起 `DOUBLE_TAP_MS = 300ms`（对齐系统
    `ViewConfiguration.getDoubleTapTimeout()`）；窗口内第二下 → 取消挂起、只发 `DOUBLE_CLICK`；
    窗口到期 → 才发 `CLICK`。代价是单击晚 300ms 生效，这是消歧的必要成本。
  - 长按新增显式 `longPressFired` 标志，长按成立后 `UP` 不再产生 `CLICK`（旧代码用
    「按压 < 600ms」间接判断），同时 `cancelPendingTap()` 丢掉上一段还挂着的单击。
  - 实体键 ENTER / DPAD_CENTER 走同一个 `handleTap()`：否则「触屏双击能重定、
    实体键双击先后执行两次单击」。
  - `onPause` / `onDestroy` 取消挂起的单击，不在后台落地。
- **绑定模型：`core/TriggerBinding.kt`。** 6 个动作 `切换控制台 / 播放暂停 / 重定中心 /
  打开设置 / 返回 / 退出 VR`，后两个标 `destructive`；单击与双击的候选里不出现破坏性动作；
  读回时若发现破坏性动作落在单击/双击上，一律落回默认（坏配置不会把返回接到最易误触的手势）。
  存枚举名而不是序号，以后增删动作不会错位。
- **默认：单击 = 切换控制台、双击 = 重定中心、长按 = 返回。** 单击不再混绑暂停 / 播放。
- **新增 `VrAction.ToggleConsole(wasVisible)`。** 原来只有 `ShowConsole`，收起只能等 8 秒超时，
  把单击绑成「切换」时第二下没有可收的东西。`wasVisible` 必须由派发方带过来：
  `TriggerDispatcher.onTrigger()` 会先调 `onActivity()`，而它会把控制台点亮，
  等动作落到 `handle()` 时再读「当前可见吗」永远是「可见」，取反永远得到「收起」——
  实测按两次都收不起来。浮层开着时先收浮层，片库页退而收柜子 / 叠。
- **设置页新增第 3 页「触发键手势」**：三行选择器（单击 / 双击 / 长按，点一行换下一个功能）、
  居中「恢复默认」、四条说明（准星压在按钮上时单击总是点按钮；返回 / 退出只许长按；
  单击晚 0.3 秒生效；默认值）。第 2 页空位 `(2,2,247)` 放入口卡片。
- **片尾文案跟着绑定走**：`播完了 · 按一下重看` 在新默认下是谎话（按一下只开控制台），
  改成按 `clickBinding` 分支：绑播放暂停 → 「按一下重看」，绑控制台 → 「按一下开控制台」，
  其余 → 「控制台里重看」。
- **顺手修的两个既存缺陷**：① 设置第 2 页两条说明 y 值 342 / 346 只差 4px，文字完全叠在一起，
  改成 342 / 366 / 390；② 设置浮层打开时播放页仍画「控制台唤醒区」的提示，白圆浮在面板旁边
  像个可点的目标（`drawConsoleWakeHint` 加 `overlay != NONE` 直接返回）。
- **文案缩短**：`切换控制台` 取代 `显示 / 隐藏控制台` —— 后者 9 个字在 184px 卡片里
  必然溢出到右边那张卡上，读起来像双击的值。

**实测（模拟器 API 35，`emulator-5554`，实体键 ENTER 走同一 `handleTap()`）**

- 单按：`单击 · 300ms 内无第二下` → `手势 单击 → 切换控制台` → `控制台 收起`（起播时可见）；
  一秒后再按 → `控制台 展开`。开合两条都落地。
- 连按两下（间隔 51ms / 245ms 各测一次）：`双击 · 两下间隔 Nms` → `手势 双击 → 重定中心`，
  **全程没有任何「单击」日志** —— 用户抱怨的「双击误触发单击」在日志层已被消除。
- 片尾：控制台 8 秒自动收起后，pill 显示「播完了 · 按一下开控制台」。
- 设置第 3 页实拍（`a11-set3c-rot.png`）：三行选择器 + 居中恢复默认 + 四条 META 字号说明，
  值不溢出、长按独占整行、说明与按钮分层。
- 断言：`check_ui_grid.py` 全部通过、`check_theme.py` 202/202、`check_structure.py` 静态校验通过。
- **未覆盖**：触摸路径（接触面积 / 24dp 位移 / 长按冷却）在这台模拟器上仍然零覆盖——
  `InputDispatcher` 报 `NO_INPUT_CHANNEL`，`onTouchEvent` 收不到任何事件，只能用 ENTER 键验。

### alpha10 — 2026-12-05

**修：左右摇头会触发返回，退出播放甚至退出 VR**

用户原话：「左右摇头收拾会触发返回操作，导致播放时意外退出播放，甚至退出 VR 模式。」
这不是手感问题，是三条通路叠在一起，而且每一条都指向同一个动作——`返回`。

- **通路一：脸一直压着屏幕。** `VrActivity.onTouchEvent` 里 `ACTION_DOWN` 之后
  600ms 无条件发一次 `LONG_PRESS`，而 `TriggerDispatcher` 把长按映射成 `VrAction.Back`。
  纸盒里屏幕被鼻梁/脸颊压着是常态，摇头时接触面来回擦、`DOWN` 频繁而 `UP` 很少，
  一次摇头就能攒满 600ms。现在加三道闸：接触面积 `event.size > 0.30`（贴脸/手掌）
  整段丢弃、`ACTION_MOVE` 位移超 24dp 取消长按（原来完全不看 MOVE）、
  触发后 1.5 秒冷却。
- **通路二：系统手势导航的边缘返回。** 这条 App 根本看不到——事件由系统消费，
  不会进 `onTouchEvent`，所以面积/位移过滤对它无效。横屏时视觉左右正好是物理屏幕的
  上下两端，也正是鼻梁、眉骨压住的地方。现在用 `systemGestureExclusionRects`
  把左右各 200dp 排除（系统上限），日志 `系统手势排除 · 左右各 525px（屏幕 2400x1080）`。
- **通路三：这两条都只是「怎么误触」，真正致命的是误触之后干什么。**
  原来是逐层退：PLAYER → 片库，片库首页 → **直接 `finish()` 退出 VR**。
  现在片库首页的返回要 1.5 秒内按两次（第一下只上膛并给提示「再按一次返回键退出 VR」），
  退出仍然随时可走右上「退出」按钮。
- **外加一道对症的闸：正在快速转头时的返回一律忽略。** 每帧量偏航角速度，
  >180°/s（回头看两侧、找片时常到 200–400°/s）就记一次「甩头」，
  之后 400ms 内的 `back()` 直接丢弃并写日志 `返回被忽略 · Nms 前在快速转头`。
  这一条同时管住前两条通路，因为不管返回从哪来，最后都落到同一个 `back()`。

**实测（模拟器 API 35）**：起播后按返回 → 回片库（不影响正常操作）；
片库首页按一次 → 只上膛、不走；400ms 内再按 → `片库首页再按返回 · 退出 VR` 并回到桌面；
用临时钩子冒充甩头 → `返回被忽略 · 33ms 前在快速转头`，画面继续播。
取证钩子已撤净（`TEMP-VERIFY|force_turn` 残留 0），干净包重建后冒烟正常。

**已知项**：模拟器上触摸事件进不了 `onTouchEvent`（`InputDispatcher` 报
`ActivityRecordInputSink ... NO_INPUT_CHANNEL`），所以「接触面积过滤」这一条
只在代码层与 Android 语义上成立，真机行为待在纸盒里验；系统手势排除与两次确认
这两条已在模拟器实测。

### alpha9 — 2026-12-04

**字幕的第二条路：从文件里挑一条**

alpha8 的「所有文件访问 + 同名查找」解决的是「字幕就叫 `IMG_2031.srt`」这一种情况。
真实场景里更常见的是：片子别人给的，字幕自己找的，两个名字对不上；或者用户根本不想
为了看个字幕去开「所有文件访问」这种听着就吓人的权限。所以补一条新路。

- 字幕浮层多一条「从文件选字幕…」，拉起系统文件选择器（`OpenDocument`）。
  选完立刻生效，不需要同名，也不需要任何权限——这是唯一两条都不要求的路径。
- MIME 放开成全通配是刻意的：各 ROM 给 `.srt` 标的类型五花八门
  （`text/plain` / `application/x-subrip` / `application/octet-stream`），
  按类型过滤会让字幕文件在选择器里变灰、根本点不到。
- 读取走 `resolver.openInputStream`。`RandomAccessSourceFactory` 是按路径和 URL 工作的，
  不认 SAF 的树文档 URI，复用它会在这一步抛 `IOException`。读上限沿用 512KB。
- `pickedSubtitleName` 不是设置项：换片、从别处再打开一部、用户手动改选轨，三处都清掉；
  手选在用期间 `loadSubtitles` 直接跳过，不拿同名文件把它盖掉。
- 浮层第 5 行动作行：没开所有文件访问时左右半栏（「从文件选字幕…」+「开『所有文件访问』」），
  开了则整行「从文件选字幕…（不同名也能用）」。动作行位置钉死在 369–425，
  不随轨道条数上下漂——按钮位置会跳的界面，凝视很难打准。
- 实测：把 `test-180-sbs.srt` 复制成 `Download/中英对照字幕.srt`（故意不同名、GBK 编码），
  选中后回 VR，日志 `手选字幕 · 中英对照字幕.srt · 3 条 · 首条「第一句：中文应当正常显示」`，
  双眼里各出一条字幕。GBK 兜底在 SAF 链路上同样生效。

**修：「字幕样式」第五行「时间」溢出色带**

alpha8 加这一行时没能在设备上看过——无头模拟器转不了视线，浮层里的按钮点不到。
这轮为了验证 SAF 入口给浮层做了取证通道，顺手看见：最右一格「归零」只剩半个「归」字，
压在面板右缘外。

- 根因是 `UiGrid.row(col, cols, …)` 的 `cols` 是「占几栏宽」而不是「结束于第几栏」。
  这一行写的是 `row(1, 4, …, 4, 1)`：从第 1 栏（x=320）起铺 4×184+3×16=784，
  终点 1104，越过面板右缘 924 整整 180。上面四行因为只有 3 个按钮（`count=3`）
  恰好收在 904，所以从没暴露。
- 改成 3 格（早 0.5s / 晚 0.5s / 归零），正好落在 320..904；当前值挪进左侧标签
  「时间 · +1.5s」，比原来那个不可点的中间格子更容易读到。
- 实测两态：`0` 与推进三档后的 `+1.5s`，日志 `+0.5 → +1.0 → +1.5`，右缘与上面四行齐平。

**已知项（未变）**：无 BOM 的 UTF-16 字幕仍解不出；ass/ssa 暂不支持，等真实样本再评估。

### alpha8 — 2026-12-04

**字幕能读了：编码、位置、以及「手机里的字幕根本读不到」这个缺口**

三条都是「给别人用」之后必然撞上的：片子是别人的，字幕也是别人的。

**编码：GBK 不再乱码**

- 旧实现一律按 UTF-8 解，而中文片子的 srt 九成是 GBK/GB2312，结果是整条乱码
  或者干脆 0 条——用户看到的是「字幕文件明明在，播放器说没有」。
- 解码顺序改为：BOM 三态（UTF-8 / UTF-16LE / UTF-16BE）→ **严格 UTF-8**
  （`CodingErrorAction.REPORT`）→ GB18030 → UTF-8 兜底。
- 判据用「严格解码是否抛异常」，不用乱码率阈值：UTF-8 的字节结构约束很强，
  几乎不会把合法 UTF-8 误判成别的编码；而「乱码字符占比」在十几个字的短句上
  判不准，容易把一条正常字幕扔掉。
- 验证不走设备：写了个直接加载 `kotlin-classes` 的小程序调 `SubtitleParser.parse`，
  7 组编码（GBK / GB18030 含镕铄龘 / UTF-8 / UTF-8+BOM / UTF-16LE+BOM /
  UTF-16BE+BOM / ASCII）各解出 1 条。
- **已知边界**：无 BOM 的 UTF-16 仍解不出（会被当成 GB18030 读出乱码后丢弃）。
  这种文件在现实里几乎没有，暂不处理。

**「手机里的字幕」：改申请所有文件访问**

- 根因不是权限没给够，而是分区存储：从相册/文件管理器打开的片子是 `content://`，
  同目录的 `.srt` 不属于媒体文件，普通权限 App 查 `MediaStore.Files` 也是空的。
  实测 `adb shell content query` 能看到 `.srt`（`_id=1000000213`），App 侧同样查询返回空行。
- 两条路摆在面前：**A** 申请 `MANAGE_EXTERNAL_STORAGE`（所有文件访问），
  **B** 用 SAF 让用户选一个目录。用户当场裁定 **A**——理由是「给别人用的本地播放器」
  不该让用户先学会选目录。
- 实现：manifest 加权限（`tools:ignore="ScopedStorage"`）+ 新增 `MediaAccess`；
  `sidecar()` 对 `content://` 先查视频 `_data` 算出同名字幕的绝对路径，
  有权限就直读文件，没权限退回 `MediaStore.Files` 的**等值**查询（`_data = ?`，
  不用 LIKE——路径里的下划线是通配符）。
- 未授权时字幕轨道页多一行「开启「所有文件访问」· 读手机里的字幕」，
  底部提示改成「只是被系统挡住，不是文件不存在」——把「为什么没有」说清楚，
  而不是只给一个按钮。
- 授权返回后自动重试：`onReturnForeground` 比对 `allFilesAccess` 由无变有，
  重新加载当前片子的字幕，不用用户退出重开。
- 实测链路：未授权 `字幕 0 条 · 轨=[] · 文件访问=关` → `appops set … allow` 后回前台
  → `所有文件访问 → 已开启` → `sidecar 直读 /storage/emulated/0/Movies/test-180-sbs.srt`
  → `字幕 3 条 · 轨=[srt] · 首条「第一句：中文应当正常显示」`。

**延迟：字幕和声音差半拍时能自己调**

- 字幕样式页第五行「时间」：`早 0.5s` / 当前值 / `晚 0.5s` / `归零`，上下限 ±5s。
  到头的那一侧不画按钮，改写「±5s 到底」——画一个按了没反应的按钮等于骗人。
- 渲染处从 `cueAt(subtitles, positionMs)` 改成 `cueAt(…, positionMs - subtitleDelayMs)`；
  值存 `subtitle_delay_ms`，步长 500ms。
- 实测：把值写成 3000，`t=0.65s` 画面无字幕（这时查的是 −2.35s），
  `t=7.955s` 显示的是覆盖 3.5–5.5s 的**第二句**——偏移方向与幅度都对。

**片尾说法只留一处**

- 控制台顶行的「· 已播完」删掉。片尾现在只有画面里那颗 pill 说话，
  用户的原话是「删掉只留 pill」。

**ass/ssa 评估（结论：不做完整支持）**

- 完整 ass 要内嵌字体、样式表、定位与特效，等于在 GL 层重写一个字幕渲染器，
  与「本地播放器」的定位不成比例。
- 取最小子集是可行的：只解 `[Events]` 段的 `Dialogue:` 行，取 `Start` / `End` / `Text`，
  丢掉样式与特效，把 `\N` 换成换行、剥掉 `{}` 内的覆盖标签。成本大约是一个下午，
  收益是「下到 ass 字幕不再完全没反应」。
- 本版没做，登记为下一批可选项——等有多条 ass 字幕的真实片源再决定，
  避免为了一个没有样本的格式先写一堆解析。

### alpha7 — 2026-12-04

**片尾有了「播完了」，以及一个会把 App 踢回桌面的硬崩溃**

上一版修完「播完按了没反应」（G3）之后，留下一个产品空白：片子停了，屏幕上没有任何
一个字说明它停了；而控制台收起时单击只负责把控制台叫出来——「按一下重看」这条路径
在界面上根本不可发现。这一版补上提示，同时修掉装机验证时撞出来的前台服务超时崩溃。

**片尾提示：一个判据，三个消费者**

- `VrUiState.atTail`：`durationMs > 0 && !playing && !buffering && positionMs >= durationMs - TAIL_MS`
  （`TAIL_MS = 300`）。判据只写这一次——顶行文案、片尾 pill、触发键短路三处共用。
  各写一遍就是台账里反复出现的漂移源（G3 那次三处不同步已经吃过一次）。
- `TriggerDispatcher`：`consoleWasHidden && !tuning` 加了 `&& !before.atTail`，片尾成为
  `ShowConsole` 的**唯一例外**。用户按下去想的是「再看一遍」，不是「调出控制台再找播放键」；
  放行到 `TogglePlay`，由 ENDED 分支 `seekTo(0)` 从头播。
- `VrUiLayer.drawTailHint`：控制台收起时，在画面下方居中画一条 pill「播完了 · 按一下重看」，
  暗底 `0xE6161A20` + 中性灰描边。**故意不跟主题走** —— 它是提示不是控件，抢主题色会
  让人以为那是可凝视的按钮。控制台显示时改在顶行追加「· 已播完」，两处形态不同、判据同一个。

**修：`ForegroundServiceDidNotStartInTimeException` 把进程带走（P0）**

装机时外部打开视频，十几秒后画面回到桌面。最初被当成「截图拍早了」，直到 crash buffer
里出现 `Context.startForegroundService() did not then call Service.startForeground()`。

- 根因不是没调 `startForeground`（`PlaybackService.onCreate` 里一直有），而是**调得太晚**：
  `startForegroundService` 原来排在 `boot()` 末尾，服务与 Activity 同进程，`Service.onCreate`
  要排主线程队列，前面压着 GL / Cardboard / ExoPlayer 的初始化，模拟器上 5 秒窗口被吃光。
- 两处一起改：
  1. `VrActivity.startPlaybackService()` 提到 `boot()` **之前**，服务抢在最重的初始化前上队；
  2. `PlaybackService.onCreate` 里通知渠道 + `startForeground` 整段 `runCatching`，失败写
     `[svc] startForeground 失败 …` 并 `stopSelf()` —— 起不了前台服务就自己收掉，
     总好过留一条「已 startForegroundService 但永不 startForeground」的记录等系统超时。
- 这个崩溃在 alpha6 已发出版本里同样存在，与片尾提示无关，是这一轮装机才暴露的。

**实测（模拟器冷启，`output/audit/20261204/`）**

- `32-tail-upright.png`：片尾双眼各一条 pill，画面正立，`t = 7.95s f = 159`，不再有黑屏或空画面。
- `30-replay-playing.png`：片尾单击后 `t = 1.75s`、进度条回 `00:01`，从头重播。
  日志 `state=ENDED → TogglePlay via TRIGGER → BUFFERING → READY`。
- 冷启验证：`adb reboot` 后外部打开跑满 8 秒到 ENDED，进程存活 40 秒以上，crash buffer 为空。
- 姿态仍会整体转 90°（`[posture] 打开前偏航 -90°`）—— 这是 AVD 虚拟传感器的姿态基准，
  不是渲染问题（DT-167），截图 `28` / `31` 都带这个旋转，`32` 是偏航 0° 那次。

### alpha6 — 2026-12-04

**从「只能自己用」到「能给别人用」：系统里终于有它**

- `AndroidManifest.xml`：`VrActivity` 由 `exported="false"` 改为 `true`，并加 `ACTION_VIEW`
  filter —— `content` 与 `file` 两种 scheme，各自带 `video/*`。文件管理器、相册、下载器里
  点开视频，「打开方式」里出现「凝影」。两个 `<data>` 必须各带 `mimeType`，否则 content
  scheme 会退化成「任意类型都匹配」。
- `VrActivity`：`onCreate` 解析 `ACTION_VIEW` 的 data，只认 `content` / `file`；`boot()`
  完成后立刻 `openExternal()`，不等片库首次回调 —— 外部打开不经过片库。
- `VrCoordinator.openExternal(uri)`：先 `openFileDescriptor(uri,"r")` 试读，读不到（文件
  被移动 / 没授权）就提示「这个视频打不开——文件可能已被移动，或没有读取权限」并返回；
  读得到就取 `OpenableColumns.DISPLAY_NAME` 当标题（回落 URI 末段），构造临时
  `MediaItemEntity`（`sourceId = 0`）走 `resolveFormatFor` 判格式。
  - **不查片库、不写片库**：外部片不进书架，下次还从系统那边进。
  - 但**格式记忆与断点照写**（`mediaKey = "0:<uri>"`），同一部再看仍然认得格式。
- 播放路径零改动：`LocalRandomAccessSource` 早就支持 `content://`，缺的只是入口。
- `VrUiState`：加 `externalItem` 与唯一的取法 `currentItem()`（内部 `items` 命中优先）。
  外部片不在 `items` 里，所有「按 currentMediaId 查当前片」的地方会查空 —— 统一走
  `currentItem()`，否则标题空、进度条满格。

**修：退出播放后定格画面还糊在片库上**

- `VrRenderer` 视频层原来只判断「帧纹理已分配」，而纹理只在 `onSurfaceCreated` 才
  `forget()`。于是从播放退回片库，最后一帧继续画在半透明面板背后 —— 空片库页后面杵着
  一张定格的测试网格。
- 改成 `state.screen == VrScreen.PLAYER` 才画。实测：修复前背后是网格，修复后纯黑底。

**实测（模拟器 1080×2400 @420dpi，VR 内横屏 2400×1080）**

- `am start -a VIEW -d content://media/external/video/media/<id> -t video/mp4
  --grant-read-uri-permission`（不带 `-n`，让系统自己解析）→ 系统「打开方式」列出「凝影」
  → 点选 → 进 VR。
- 180° SBS：`items=0`（片库空）也能起播，日志 `external open test-180-sbs.mp4` →
  `state=READY` → `开始出帧`；双眼各取半幅，「前 FRONT」落在正前方。
- 2D 网格：判成 `2D 银幕 · Mono`，影院（红墙 / 木地板 / 银幕）与 12 格格式确认面板都渲染
  出来，建议项高亮在 `2D · Mono`。
- 触发键 = 屏幕点击：`VrActivity.onTouchEvent` 收 `ACTION_UP` 后注入 `CLICK`，第一次
  「戴稳 · 定正前方」，第二次 `TogglePlay`。
- 不带 `--grant-read-uri-permission` 时日志 `[play] external 读不到 content://…` 并提示，未崩。

**已知未修（台账 G1 / G3）**

- 外部打开进来先看到「戴稳了？按触发键开始」整屏浮层，片已在后台播但被遮住。
- 短片播完（ENDED）后控制台按钮仍显示「暂停」，要点一次才变「播放」。

**装机二测后的追加修复（同一版，进正式发版）**

四条问题都是实测暴露的，不是预判；每条都附了对照证据（`output/audit/20261204/`）。

- **G1 外部打开还要求「按一下开始」** → `openExternal` 里置 `gazeArmed = true`。
  ArmGaze 防的是「塞手机、调头带时蹭到触控片」；而 ACTION_VIEW 是用户在别的 App 里
  **明确点选**了一部片，不是误触，再拦一次等于让他「先按一下才开始」。
  不在这里 recenter（此刻姿态还没稳），正前方仍交给 Provider 的「稳定后兜底」。
  `14-open-now.png` / `22-after-reboot.png`：直达播放，无浮层。
- **G3 播完不复位、按了也不重播** → 三处一起改：
  ① `autoPlayNext` 遇到「没有下一部」时把 `playing` / `wantPlay` 一起收掉；
  ② `PlayerController` 在 `STATE_ENDED` 把 `playWhenReady` 也放下 —— 控制台的键形跟
  **意图**（`wantPlay`）走而不是跟 `isPlaying` 走（缓冲时 `isPlaying` 是 false，照旧会翻回
  三角形），所以意图不清，按钮就一直是「暂停」；
  ③ `togglePlay` 在 ENDED 时先 `seekTo(0)` 再播 —— 只翻 `playWhenReady` 不会让已经
  ENDED 的 ExoPlayer 重播，位置还在末尾，看起来就是「按了没反应」。
  `23-ended-ok.png`：`00:08 / 00:08` + ▶；重播日志 `state=ENDED → TogglePlay → BUFFERING → READY`。
- **G4 已经在 VR 里时再「打开视频」，什么都不会发生** → 系统把新 intent 投给现有实例
  （日志 `Activity not started, intent has been delivered to currently running top-most
  instance`），而 `VrActivity` 没有 `onNewIntent`。补上后只认 content/file、与 `onCreate`
  同一套判据，读完交给同一个 `openExternal`。
  同时给 `VrActivity` 加 `launchMode="singleTop"`：standard 下换一个 URI 会被判成
  intent 不匹配，在栈上**再叠一个** VrActivity —— 整套 `stage=` 重跑、GL 与片库重建，
  连点几次就要多按几次返回才出得来。`21-hot-singletop.png` 与日志：`external 热打开
  1000000252` → 判成 `2D 银幕 · Mono`，`stage=ready` 只出现一次。
- **断点存在片尾** → `saveProgress` 原来原样存 position，8 秒的片存成 8048ms，再打开就是
  `from=8048ms` 直接进 ENDED 黑屏。改为「落在最后 3%（且至少 15 秒）」就归零 —— 片尾
  断点对用户没有意义，只会让重看变成看黑屏。

### alpha5 — 2026-12-03

界面自查（`ui-feature-audit` + PACES）的修复轮。**只修手机端，VR 内界面一条没动**——
`VrActivity` 未导出，模拟器 `am start` 直接被 SecurityException 拒绝，VR 那 6 条本轮仍是 Blocked。

七条从 open 转 fixed，逐条都有装机实拍（三套主题各复测一遍）：

- **B1 两入口一框**：`＋ 加片库` 和 `找不到设备？手动填地址` 原来绑同一个 SMB 对话框，
  文本逐字相同、截图字节数都一样。现在分工：前者只带路（滚回两张入口卡并脉冲），
  后者才是真的填地址。
- **E3 点主题关整页**：文案写着「切换后这一页会立即重绘」，实际整页消失回首页。
  加了 `reopenSettingsAfterRecreate`：`recreate()` 之后把设置页原样开回来。
  现在闪一下、还在原地、颜色已新。
- **E5 触摸目标**：`dialog_settings.xml` 里 30–47dp 的高度全部提到 48dp，± 键宽 44→48。
  Material 的下限是 48，戴完纸盒回来手抖更明显。
- **E6 空态主按钮是空操作**：点了只往页里插一张同名卡，页面没动。
  改成 `guideToEntries()`——滚回入口区、两张卡各脉冲一次、状态条写「先选一个入口 · 待选择」。
  这里踩了个小坑：先用了 `Status.IDLE`，而 `applyStatus` 对 IDLE 直接把状态条设成 `GONE`，
  那句提示根本不会出现，等于没改；换成 OK 才可见。
- **F1 页脚承诺过头**：文案写「两端改都立即生效」，但 VR 设置里已经没有亮度 / 音量
  （alpha2 按用户要求删的），用户会找不到「VR 内」那一端。改成分开说：
  字幕与显示开关共用存储，亮度 / 音量在这一页调、进 VR 按这里的值走。
  **顺带纠正自查报告的一处定性**：这两项确实共用同一份存储（亮度压视频层、音量同步系统刻度），
  原写「文案不成立」说过头了，问题是承诺了两个端上都能改。
- **F3 首屏副标题不跟状态走**：有 1 个片库 8 个视频时，上面还写着「先加一个片库，再放进纸盒」。
  副标题改成三分：无库 / 空库 / 已就绪。
- **F4 日志页顶栏**：复制 / 清空 / 返回 53×35、界面快照 79×35，统一到 48×48。

一条转 deferred：**F5 同页三种步进控件**——高度已统一 48dp，宽度仍分「撑满 165」和「方钮 48」两类，
对应密集列表与单行调节两种密度，刻意保留。

断言：`check_ui_grid`、`check_theme`（200/200）、`check_structure` 全绿。

---

## 2.4.0 · 应用内更新通道（进行中）

> 主题：让 GazeReel 自己把新版本装到自己身上——**检查 / 下载 / 安装 / 重启**，四段与 Portio 同一套口令。
> 不引第三方更新库、不引 `DownloadManager`：OkHttp + `PackageInstaller` + 两个 Manifest 接收器，
> 每一步都能说清楚失败在哪一段。

### alpha1 — 2026-12-01

**补上一整段不存在的东西：此前只有「手动传包 + 覆盖安装」**

- `update/UpdateGate.kt`：纯规则表（不碰网络、不碰 Android）。**通道 → 最低系统 → 降级 → 同版 → 放行**，顺序固定；
  只比 `versionCode` 不比 `versionName`（字符串比较会把 `2.10.0` 判成小于 `2.9.0`）。
  下载后再核 `sizeBytes` 与 `sha256`——只核版本号挡不住截断包。
- `update/UpdateManifest.kt`：清单严格解析。七个字段全必填，缺一个整份作废
  （`sizeBytes` 给个默认 0，后面每步"校验"都拿 0 去比，看起来全绿）。
  包地址必须与清单**同源**；允许 http（局域网 NAS 场景），不允许跨 host。
- `update/UpdateClient.kt`：带 `If-None-Match` 的检查（304 即最新，不传正文）；
  下载写 `.part`、边下边算摘要、声明长度不符提前拒（网盘的登录页是 200 的 HTML）、
  校验不过删文件、cache 里只留一份。
- `update/UpdateInstaller.kt`：装前三核 —— 包内 `versionCode`、`versionName`、
  **签名集合与已安装包一致**；再走 `PackageInstaller` 全量会话。
  签名不对时系统只会回一句「应用未安装」，在这里先拦，日志能看出是哪一条。
- `update/UpdateStatusReceiver.kt` / `update/UpdateRestartReceiver.kt`：
  都声明在 Manifest 里（提交安装后进程随时被杀，动态注册收不到回调）；
  `STATUS_PENDING_USER_ACTION` 原样拉起系统确认页，用户取消不报成故障；
  升级完成以 `MY_PACKAGE_REPLACED` 为锚点，发一张点开就回来的通知。
- 设置页底部一行「更新」：点一下走完检查 → 下载（5% 一档刷新）→ 交给系统安装，长按改更新源。
  **VR 里不放入口**——戴着头显点不了系统授权弹窗。
- `tools/make_update_manifest.py`：从 APK 现场算 `sha256` / `sizeBytes` / 版本号生成清单；
  `release.sh` 新增第 6 步，自动产出 `output/manifest.json`。
- `tools/check_update_channel.py` **102 条**：规则表顺序、同源解析、`.part` 落盘、签名核对、
  系统回调分支、两套布局、无旁路开关，另加 13 条夹具跑同一张表
  （含「版本名更大但 versionCode 更低仍算降级」）与真实包回环。

**做不到的部分，说清楚**（是系统边界，不是实现缺失）：不能静默安装——没有系统签名或
device owner，Android 必定弹一次确认框，还要先给「安装未知应用」授权；不能保证装完自动
回到应用——后台启动界面受限，所以「重启」落地成 `MY_PACKAGE_REPLACED` + 通知。
另外 `release` 变体还没配 `signingConfig`，现在发的都是 debug 包：**换签名那天老用户只能
卸载重装**（片源配置、观看断点全丢），正式发版前要先把 alpha keystore 升格为 release key。

### alpha2 — 2026-12-01

**安装包改放公共「下载」目录：装上之后还能自己再装一次**

alpha1 把包下到 `cacheDir/update`，逻辑对，但**人找不到它**——Android 11 起连
`Android/data` 都进不去。系统既然不许静默安装，那「自己去下载里点一下」就必须真的能点。

- `update/UpdateStore.kt`：校验通过后再往公共 `Download/GazeReel/` 放一份。
  29+ 走 `MediaStore.Downloads` + `IS_PENDING` 占位（写到一半被杀不会留半个包）；
  26–28 走老 File API，配 `WRITE_EXTERNAL_STORAGE`（`maxSdkVersion=28`，只问一次，
  拒了也不挡安装）。
- 装的时候仍用 cache 那份：`getPackageArchiveInfo` 只吃真实路径，`content://` 打不开，
  三核校验绕不过去。公共那份是给人的副本，不是给系统的输入。
- 清旧包只删本目录里 `gazereel-` 前缀的文件；用户在别处放的同名文件一概不碰。
- 同一版本已经下好，再点这一行不再重下一次 16 MB——用户最常按的其实是系统确认框上的
  「取消」。
- 公共目录写不进去不是错误：包仍在 cache，安装照走，细节行照实说存到了哪里。
- 断言 102 → **117**（新增 15 条钉住上面这些：MediaStore 分支、`IS_PENDING`、
  子目录、MIME、权限只到 28、失败不抛、只清自己的包、复用已下载）。

### alpha3 — 2026-12-01

**「装不上就找不回来了」——待安装是一个状态，不是一次弹窗**

alpha1/2 的更新只在下载完成那一刻弹一次系统确认框。用户点了「取消」、接了个电话、
或者进程被系统回收，之后就没有任何地方能再回到那个包上：状态停在 `INSTALLING`，
再点那一行是空分支，界面看起来像卡住了。

- 新增 `READY`（已下载待安装）态。下载 + 三核通过 → 落成 READY，随后**自动**提交一次安装，
  用户仍然只点一下；收到 `STATUS_FAILURE_ABORTED` / 失败 / 干脆没有回调，就退回 READY，
  文案变成「已下载 2.4.0-alpha3 · 点这里安装」。点它只重开会话，不重新下载 16 MB。
- 待安装记录**写进 prefs**（版本名 / versionCode / 文件路径 / sha256 / 公共 uri）。
  `onCreate` 与 `onResume` 各对一次账：进程被杀、手机重启、点过取消，入口都还在；
  已装上（当前 `versionCode` ≥ 记录）或文件被清理，记录自动作废，界面照实回到「点一下检查」。
- 下载目录 `cacheDir/update` → **`filesDir/update`**：cache 是系统随时可以清的地方，
  清完「待安装」就指向一个空文件，比没有还糟。
- 下载完成挂一条**常驻通知**「已下载 X，点这里安装」（id 2003，划不掉）；
  取消或失败时重新挂出，只有装成（`STATUS_SUCCESS` 或 `MY_PACKAGE_REPLACED`）才撤。
  点它回到设置页并立即重新提交安装——不能从通知直接拉起安装器（后台启动界面受限），
  但点通知属于用户主动操作，这一步合法。
- 断言 117 → **131**（READY 分支、prefs 记录、冷启动对账、作废条件、常驻通知、
  取消后重挂、装成后销账、`EXTRA_INSTALL_NOW` 全部逐条钉住）。

**为什么这一版比 alpha2 重要**：alpha2 解决的是「包在人找不到的地方」，
alpha3 解决的是「这件事本身没有第二次机会」。前者是体验，后者是流程。

---

## 2.3.0 · 视频链路只剩普通纹理（进行中）

> 主题：把「解码器缓冲 → 画面」的方向约定收成**一处**。外部纹理与 `uSTMatrix` 退出视频着色器，
> 视频层只认 `sampler2D`。不改投影、不改交互、不改观感——正确性依据是**逐点等价**，不是「看起来对」。

### alpha1 — 2026-12-01

**`uSTMatrix` 只活在拷贝通道里，视频着色器不再认识它**

ST 矩阵把「裁剪」和「缓冲行序」两件事混在同一个 4×4 里。只要还有第二处采样外部纹理，
方向就得各自猜一次：历史上「真机上下反」正是几何按 v 向上建、ST 又翻一次，两者对冲时看不出来，
换一种片源（裁剪不同）就翻过来。这一版把它收进一次拷贝：拷贝时写进去的朝向就是画面坐标（v=0 底边），
之后几何 UV 逐位直用。

- `render/VideoFrame.kt`：每帧一次 OES → RGBA 拷贝（FBO + 普通 2D 纹理）。
  分配受 `GL_MAX_TEXTURE_SIZE` 与 160 MB 预算双重夹住，超限等比缩并记一行日志；
  FBO 不完整立刻拆掉，不留「半张纹理」在链路里。
- `Shaders.VIDEO_VERTEX` 去掉 `uSTMatrix`；`VIDEO_FRAGMENT` 从 `samplerExternalOES` 换成 `sampler2D`。
  扩展变体列表移到 `BLIT_FRAGMENT_VARIANTS` —— 全工程只剩拷贝通道认识外部纹理。
- `VrRenderer`：视频绑定改成 `GL_TEXTURE_2D` 的帧纹理；帧纹理未就绪时不画视频（不拿空纹理出纯色）；
  GL 上下文重建时先 `forget()` 再按尺寸重建；`releaseGl()` 显式删 FBO 与纹理。
- `PlayerController.onVideoSize` + `lastVideoSize`：片源尺寸回报。一次播放只来一枪，
  丢掉就会整部片子按 1080p 纹理放到底——所以既回调也留底；`VrActivity` 用 `queueEvent` 落到 GL 线程。
- `tools/check_video_texture.py` **43 条**：静态（视频着色器无矩阵、`samplerExternalOES` 只出现两次、
  拷贝片元只做一次 ST、扩展声明紧跟 `#version`）+ **等价性模拟**（单位 / 上下翻 / 左右翻 / 双翻 /
  半幅裁剪 / 大缓冲裁剪 / 旋转 90°，新旧两路逐点比对，偏差 < 半个纹素）+ 方向单调 + 分配上限
  （8K 不缩、16K 等比缩、正方形超预算缩）。

> 代价如实记：多一张 RGBA 帧纹理 + 每帧一次全屏绘制。8K SBS 是 118 MB，4K SBS 是 29.5 MB。
> **真机未验**：拷贝后与旧版是否逐像素一致、8K 片源的显存与掉帧，都只能在设备上确认。

---

## 2.2.1 · 离线验收入口（进行中）

> 补丁版本：主题是**把验收变成可执行的事**。alpha1 造尺子（带方位标注的测试片源），
> alpha2 造手（一条命令点名起播 + 自动取证）。两者都不改投影、播放与渲染行为。

### alpha2 — 2026-11-25

**让「放指定的那一部片」变成一条命令：九项验收第一次可以被脚本驱动**

alpha1 把片子做出来了，但片子躺在 `/sdcard/Movies` 里，人还要在纸盒里翻页、拿准星去点 3×3 的格子，
点完也没法确认点中的就是那一部。这一版把这一步消掉：`adb shell am start -e gazereel.clip <片名>`
点名起播，走的是和凝视点格子**完全同一条路**（选中 → `openSelected`），格式识别、拒绝卡、
预设记忆一个都不绕过——验收看到的仍是用户看到的东西。

- `core/ClipRequest.kt`：片名归一（去路径、去扩展名、大小写与分隔符无关）、
  「全等 > 前缀 > 包含」三档挑选、项号校验。纯字符串、不碰 Android，所以能逐条钉死。
- `VrCoordinator.playByTitle()`：先回到「全部片库」再重算可见列表，然后选中起播。
  片源被隐藏、片库没索引到，都返回 null ——**没有「大概就是这一部」**，验错片比没验更糟。
- `VerifyLaunchActivity`：只做转发的导出壳。`VrActivity` 的 `exported=false` 不动——
  `am start` 的身份是 shell，只能进导出组件；而把整块 GL 场景开给外部是没有必要的让步。
  没有 intent-filter，也就不会被任何「打开视频」的隐式请求撞上。
- `tools/verify_device.sh`：装包 → 推片源 → 逐项起播 → 截图 + 运行日志切片 → 汇总记录表。
  每项起播前 `am force-stop`，不让上一部的画面混进这一项的截图；
  回执只认本项新增的那几行日志（按行号切片），未命中立刻红并给下一步。
- `tools/check_verify_device.py` **45 条**：用一个假 adb 在临时目录里真跑一遍脚本，
  验的是**脚本的决策**（装包失败就停、先 force-stop、点名的是那部片、切片不带历史、
  未命中判红、设备离线不装包、V8 手动项不起播），不是「脚本能连上真机」——那只能等设备。

> 自检当场抓到四个真问题：`pick` 的「全等」档因为只归一查询、不归一标题，带扩展名的标题永远
> 命中不了（同名前缀的两部片只能靠文件名排序决出）；回执正则写成 `verify (命中|未命中)`，
> 而真实日志是 `[verify] …`，一个也匹配不上；汇总表只填结论不登记行，命中项会在表里凭空消失；
> 以及「未命中」里含「命中」两字，判定顺序反了会把失败读成成功。

**合计 494 条断言**（160 格式与视图 + 68 识别器 + 87 姿态 + 15 SMB + 29 发版脚本
+ 64 测试片源 + 26 验收入口 + 45 验收脚本），失败 0。

### alpha1 — 2026-11-25

**生成带方位标注的测试片源：把「看朝向对不对」变成能一眼判的事**

手里没有真实片库，九项真机验收里七项要放片才能判，于是先把「片」这件事做掉。
`tools/make_testclips.py` 生成六段片子，颜色与世界方向一一对应（前=红、右90=绿、
左90=蓝、后=黄、上62°=品红、下62°=青），三种投影画的是**同一套角度图案**：

| 片源 | 证明什么 |
|---|---|
| `test-360-equirect-mono.mp4` | V1 整球朝向、正后接缝、上下 |
| `test-180-sbs.mp4` | V2 左右边界切在 ±90°、两只眼没取反（底部写着 LEFT/RIGHT EYE） |
| `test-2d-grid-720p.mp4` | V3 银幕档位、不上下翻、不左右镜像 |
| `test-fisheye-circle-mono.mp4` | V4 圆是否正、边缘有无月牙黑弧 |
| `test-fisheye-fullframe-mono.mp4` | V5 四角是否有真实像素、边缘有无放射条纹 |
| `test-dual-fisheye-unstitched.mp4` | V7 说明卡是否出现、两出口是否点得动 |

- 几何全部按 `ProjectionMesh` 的公式反推：`u = 0.5 − theta/span`、`v = phi/180 + 0.5`、
  鱼眼 `alpha = r·FOV/2`（全画幅按半对角线归一）。片源因此是**播放器同一套约定的样板**，
  不是「随便一张图」。
- 每段带秒表与一个沿地平线绕圈的游标：**不动就是播放卡了**，不会和「方向错了」混为一谈。
- 段内不写死角度：`u=0.5` 是正前、`u=0.75` 是右 90、`u=0` 是正后接缝，
  接缝两侧同色 —— 接缝错位会直接看到台阶。
- `--preview` 出单帧 PNG、`--only` 重打某段、`--list` 列清单；产物进 `/output/`（不入库，
  可复现）。
- 说明与判读口诀写在 `docs/TESTCLIPS.md`。

**自检 64 条**（`tools/check_testclips.py`），三层互相独立：

1. **独立重算投影公式** —— 脚本里另写一遍 `theta/phi → 像素`，与生成器的锚点对比。
   符号写反必然对不上，这是唯一能抓「公式自洽但方向反了」的办法。
2. **进程内低分辨率渲染取色** —— 不依赖 ffmpeg，直接在锚点取色；另加跨投影一致性
   （鱼眼 0.5 半径处的颜色必须等于 360 片同一方向的颜色）与接缝同色、圆外纯黑、
   全画幅四角有料、帧间有变化。
3. **解码后的视频帧取色** —— ffprobe 核宽高/时长/像素格式/无音轨，再解码一帧取色，
   抓编码器把颜色压歪或把画面翻过去。

> 这 64 条第一次跑就抓出五个真问题：标签压在色标上导致取色混色、全画幅在自检里
> 用错了半径公式、SBS 的锚点跨到了两眼分界线、双鱼眼两圆半径取 0.5·h 时正好相切
> （「两圆之间是黑的」无从判起）、2D 片没给锚点。全在本版修掉。

**识别器自检 +7 条（61 → 68）**：六个片源文件名 + 真实宽高必须落到它们宣称的格式，
其中未缝双鱼眼必须落到「明确拒绝 + 降级 2D」。片源生成对了、识别却判成别的格式，
验收人会以为播放器坏了 —— 两边钉在同一张表上。

**合计 423 条断言**（160 格式与视图 + 68 识别器 + 87 姿态 + 15 SMB + 29 发版脚本
+ 64 测试片源），失败 0。

---

## 2.2.0 · 鱼眼世代（冻结于 alpha11）

### alpha11 — 2026-11-25

**发版脚本改为「升版本即落盘」，中断不再留脏版本号**

alpha9 发版时连续两次在 bump 之后、构建完成之前被打断（构建耗时较长），
留下「版本号已升但没提交」的 `version.properties`：下次发版被脏检查拦住，
只能人工判断该还原还是该提交，那个版本号也白涨一格。原因是结构问题 ——
bump 在最前、提交在最后，中间夹着全量断言和一次构建，中断窗口最大。

- `--commit` 模式下 **bump 之后立刻提交版本号**，再跑断言与构建。中断后工作树
  保持干净，重跑 `tools/release.sh --no-bump --commit` 即可续发同一个版本。
- 脏版本号的报错提示从「只能还原重来」改成**两条明确出路**：丢掉这个版本号重发，
  或者保留它并用 `--no-bump` 续发。
- 步骤 6 的 add/commit 降级为兜底（`--no-bump` 续发或上次残留时用），
  tag 仍在最后打，指向的代码包含本版 CHANGELOG。
- `check_release_script.py` 增加 3 条判据（共 29 条）：版本号提交必须早于断言/构建、
  脏提示必须含 `--no-bump` 续发路径。这两条同样做了变异验证（拆掉后均 FAIL）。
- 改造过程中自己踩到一个坑，顺势补了第 3 条判据：把「立刻提交」的块插在 `VERSION=$(...)`
  之前，脚本跑两步就 `VERSION: unbound variable`（`set -u` 下直接崩），而 `bash -n`
  只查语法、查不出未定义变量。现在有判据盯着「`$VERSION` 的所有引用都在赋值之后」。

> **版本号说明**：`alpha10` 这个号被消耗掉了 —— 本次发版命令被执行了两次，
> 第一次 bump 到 alpha10 后只留下提交 `3222ef4`，没有产物也没有 tag；第二次
> bump 到 alpha11 并完整走完断言、构建、核对、打 tag。实际交付的是
> `alpha11`，内容与本条描述一致。按「不改写历史」的纪律，`3222ef4` 保留在历史里。

### alpha9 — 2026-11-25

**发版脚本自身加固：产物符号清单外置、提交范围收窄、去掉写死的统计数字**

发版脚本是全项目唯一「没有人在 review」的代码：它出错不是报错，而是把错的包
当好包发出去、或者打出一个指向错代码的 tag。这批只修它，不动业务代码。

- **产物符号清单外置**：原先 dex 核对只硬编码 `fisheye` / `FisheyePreset` 两项，
  alpha8 换 SMB 主链路时，jcifs 的类到底有没有进包只能另跑一遍 python 手工确认。
  现在清单在 `tools/release-symbols.txt`（6 项，覆盖渲染 / 投影 / 鱼眼 / SMB 主链路，
  并含 jcifs 的 `DcerpcHandle` 作为「第三方库真进包」的证据）。加功能只改清单文件。
- **空清单判失败**：清单被误清空时核对会形同虚设，现在 `COUNT > 0` 才放行。
- **提交范围收窄**：`git add -A` 改成只 `git add version.properties`。工作树在发版前
  已检查必须干净，唯一该变的就是版本号；`-A` 会把构建过程中任何意外产物一起吞进 tag。
- **提交信息去掉写死条数**：原模板写着「283 条断言全过」，断言长到 300+ 之后这句话
  就是假话，而且改脚本还得同步改这句（自我指涉）。改为不带数字的陈述，明细以脚本输出为准。
- **tag 推送提示**：打完 tag 明示「只在本地，推送需另跑 `git push origin v$VERSION`」。
  `--no-bump` 且版本号未变时不再空提交。
- 新增 `tools/check_release_script.py`（26 条判据），把上述每一条钉住：
  工作树检查必须在 bump 之前、断言必须在构建之前且失败即中止、版本名必须走 aapt2
  （不许回到 grep dex 那个已知误报做法）、tag 必须是 annotated 且命名 `v$VERSION`。
- **断言有效性做过变异验证**：故意塞回「283 条断言」、改回 `git add -A`、从清单删掉
  `SmbShareLister`，三处都被检出 FAIL，还原后恢复全绿 —— 确认不是恒真断言。

### alpha8 — 2026-11-25

**SMB 共享枚举换成 jcifs-ng，手写的 DCE/RPC 整段删除**

- 旧实现（`SmbShareEnum.kt`，404 行）自己拼 DCE/RPC 与 NDR32：bind 报文、两种入参
  排布、分帧拼接、按偏移扫应答。每个字节都是猜的 —— 上一版因为「变长内容没按 NDR
  规则延后」被设备判成畸形请求，表现成「设备没有返回共享列表」，本机无从复现。
- 现在用 jcifs-ng 自带的 `MsrpcShareEnum`（srvsvc NetrShareEnum，层级 1，直接给
  `FileEntry[]`）与 `srvsvc.ServerGetInfo`（层级 100，`sv100_name` 就是设备名）。
- 设备名仍是「先用已保存的凭据问、失败再 guest 匿名兜底」，但不再为问一句话自建
  smbj 会话；共享枚举同理，正常路径少占一条到设备的连接。
- 双跑对照层（`JcifsCrossCheck.kt`）一并删除。这次是整段替换，不是加旁路 ——
  留两套分支等于新路径永远没有真机验证，历史问题必然从旧路径复发。
- 库失败时仍回退到「并发试连常见共享名」，并把失败原因写进 `ShareListing.reason`；
  缓存策略不变（只有设备权威回答或试连有命中才写，避免把一次抖动固化 60 秒）。
- 新增 `tools/check_smb_enum.py`（15 条判据），盯着「旧实现不许回来」。

### alpha7 — 2026-11-19

**唤醒带中心 ±78° → ±68°（带宽不变）**

- alpha6 的轴修正真机验证通过：上下带都能唤出控制台，也能刻意误触，映射口径对了。
  但 ±78°「确实有点难操作」——每次都要把头低/抬到接近极限才进得去。
- 现在把内缘/外缘从 `75/81` 收到 `65/71`，中心 **±68°**，带宽仍是 6°、半高 3°、
  横向 25.2° 都不变。中心与半高仍由两条边推导，只有一个数据源。
- `check_wake_zone.py` 的需求口径断言同步到 65/71；唤醒剖面预览重画，带子读数为
  上 +72~+78° / 下 −64~−58°（影院轴 +7.1° 之上，换算成从银幕中心起量仍是 ±68°）。

### alpha6 — 2026-11-16

**唤醒带对称轴改为「当前内容正前方」**

- 真机反馈：低头约 90° 才碰到下区、抬头 78° 反而找不到上区。根因不是坐标或符号，
  而是轴钉在参考系水平线（0°）：影院银幕中心比水平线高 7.1°，用户是**从银幕中心**
  量低头/抬头的，于是下区在他看来约 −85°、上区约 +71°。
- 现在 `VrUiLayer.wakeAxisDeg()` 按投影现算：影院取银幕中心
  `atan(screenCenterY(screenWidthPercent) / SCREEN_DISTANCE)`，球面 / 180° / 鱼眼仍取 0°。
  命中区注册与细线 quad 都走 `wakeUpDeg()` / `wakeDownDeg()`，不再各算一份。
- `check_wake_zone.py` 增加「从当前正前方抬头/低头 78° 命中」断言；唤醒剖面预览同步改轴。

### alpha5 — 2026-11-16

**修掉两处会把正常片源判错的规则**

- **Insta360 已缝合导出不再被误拒**。此前 `insta360` 一律算「未缝合」，但 Insta360 Studio
  导出 360 之后文件名照样常带 `INSTA360` —— 等于把用户导出好的成品挡在门外。
  现在把「硬证据」（`.insv` / `dfisheye` / `双鱼眼`）与「品牌线索」（`insta360` / `gear360` /
  `onex*`）分开：品牌线索只在名字里没有任何已缝合标记、且容器也没声明球面时才拒。
- **`rf52` 改为「给鱼眼 + 问一次」**。它是 Canon 双鱼眼**镜头型号**，机身原片是两个圆并排，
  而 EOS VR Utility 导出的单眼圆图也可能沿用这个命名，名字分不出来。猜错的代价是整幅变形，
  所以不静默播。
- 中文「全景」认作 360（真实命名里最常见的一种）。

**识别自检从 42 项扩到 61 项**：新增第 10 组真实相机命名语料 —— Insta360（原片 / 已缝合导出 /
同品牌无标记 / 容器声明球面四种情形）、GoPro `.360`、MKX、VRCA、Canon `rf52`、中文「全景」、
VR180，以及两个陷阱（`1800p` 不能被当成 180°、QooCam 无提示不许猜鱼眼）。

断言总数 154 → 160；全量脚本合计 319 项。

**已知限制（写进 README）**：Canon 机身原片 `CRM_xxxx.mp4` 名字里没有 `rf52`，无法从命名识别，
会按 2:1 几何当成 180；看到两团圆就是它，改名或手选鱼眼即可。

### alpha4 — 2026-11-16

**明确拒绝未缝合的双鱼眼 360**

- `.insv` / `dfisheye` / `双鱼眼` 等标记不再被当成单镜头鱼眼播放（那会让每只眼只看得到一个圆）。
- 结论降级为 `2D 银幕 · Mono` 原样显示，并弹独占说明卡：「这个片子看不了」+ 为什么 + 怎么缝。
- 拒绝结论**不写进格式记忆** —— 将来支持了，不该被旧记忆永久钉在 2D。
- 手动在格式页选任意格式即撤卡：卡是说明，不是把关。

**鱼眼全画幅模式**

- 圆被画幅切掉四角（单反/微单装鱼眼、机内裁切）的片源，改用矩形网格 + 半对角线归一，
  四角有真实像素、边缘不成条纹。
- 与「画面圆」互斥：全画幅时该项显示「不计」，拨它任意一下自动退回圆形。

**修复**

- `Markers.of` 自己转小写（单独调用时曾切出 `ear360`，标记全部不命中）。
- `tools/PoseMathCheck.kt` 调用 `mesh.build()` 缺张角参数，姿态自检此前实际编译不过。

### alpha3 — 2026-11-16

**鱼眼圆度补偿**

- 单眼画幅不是正方形时（典型：单镜头鱼眼存成 2:1），按短边补偿 UV，
  圆不再被横向拉成椭圆；正方形画幅下与旧版逐位相同。
- 设置第 2 页显示当前眼画幅与是否已补偿。
- 手机端「画面与鱼眼」区块前移到瞳距之后，不必翻到底部。

### alpha2 — 2026-11-16

**修 alpha1 两处真缺陷**

- `uiSignature` 漏鱼眼字段，导致第 2 页按 ± 或选预设时界面不刷新。
- `uContentZoom` 对鱼眼误缩放，会把采样推出画面圆、边缘出月牙形黑洞。

### alpha1 — 2026-11-16

**单镜头鱼眼支持**

- 新增 `FISHEYE` 投影与等距投影反算：网格是极坐标圆盘，UV 由镜头投影推回。
- 四个镜头预设（180 通用 / 190 RF / 200 MKX / 220 VRCA），可单独调张角与画面圆。
- 鱼眼张角属**镜头属性**（全局设置），不按片记忆；按片只记「是不是鱼眼」。

**UI 建立统一规范**

- 新增 `UiGrid` 布局令牌与 `UI_GRID.md`：4 栏栅格（784 = 4×184 + 3×16）、浮层统一 824×488、
  字号收敛到 6 档阶梯；全部浮层重排，包括设置第 2 页。
- 新增 `check_ui_grid.py` 三条硬判据（栅格自洽 / 禁止裸坐标 / 字号必须在阶梯上）。

---

## 2.1.0 · 张角与画面参数（2026-11-15）

`alpha3` 起为可交付批次；此前为内部试作，未产出交付包。

- **alpha5**：新增 220°/270° 张角档（`FieldOfView` 带 `degrees`，格式页 4×3）；
  2D 银幕宽度 80–110%；球面内容缩放 95–120%；设置浮层拆成两页。
- **alpha4**：头控唤醒带从 38–44° 移到 **75–81°**（原位置正压在画面中部），
  并加横向 ±12.6° 窗口；片库新增「本机解不了」角标。
- **alpha3**：版本号规则整理（R13），4 个带后缀的旧包移入 `output/archive/`。

---

## 2.0.0 · 新起点（2026-11-14 起）

用户裁决：底座稳定 + 交互增强算一个新起点，`1.1.0-alpha43` → `2.0.0-alpha1`。

- **alpha2**：左栏删掉与底栏重复的翻页两行；副标题「摇头翻页」→「底栏翻页」
  （工程里 `PageFlip` 只有按钮一个触发源，没有摇头手势）。
- **alpha1**：UI 整体缩放可设置（默认 115%，90–140%）；前进/后退改对称双三角 + 步长可设；
  控制台淡出后加头控唤醒区；片库改 3×3（每页 9）；修 `centerText` 写死 x
  与初始状态不同步手机端设置两个既有 bug。

**底座冻结（alpha42，2026-11-14 真机通过）**：抬头/低头、左右转头方向全部正确，
画面稳定，「戴稳了？」不再闪。官方 Cardboard SDK 成为唯一底座，后续不再更换。
