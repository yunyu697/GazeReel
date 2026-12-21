# tools/parity —— 稿 ↔ 机 对账工具

两族稿面，两套脚本，别混着用：

| 族 | 稿面 | 脚本 |
|---|---|---|
| VR 面板 | `GazeReel-界面.html`，1280×720 `.win`，1px = 1 设计像素 | `render_design.py`、`measure_setp.py`、`measure_ovl.py`、`cmp_*.py`、`make_*_board.py` |
| 手机设置 | `docs/design/phone-ui.html`，412 宽 `.scr`，渲染 2× DPR | `render_phone_cell.py`、`capture_phone_screens.py`、`measure_phone_skeleton.py`、`check_phone_parity.py` |

## 手机族用法（cwd = 仓库根）

```powershell
# 1. 稿侧：截 R 这一格，渲染成 974×2400（cell 靠左，2× DPR）
python tools/parity/render_phone_cell.py "<!-- R -->" "<!-- S -->" output\shots\draft_R.png 974 2400

# 2. 机侧：装最新包 + 九屏截图与 dump（产物 output\shots\s_<tag>.{png,xml}）
python tools/parity/capture_phone_screens.py

# 3. 量骨架（nav 高 / 卡数 / 卡 x,w,h / 线厚）
python tools/parity/measure_phone_skeleton.py

# 4. 逐项对账（当前内置 R 的 16 项；红项退出码 1，可进门禁）
python tools/parity/check_phone_parity.py output\shots\s_log.xml
```

## 判据口径（不写在脚本里就会每次重推，重推就会出错）

1. **数值只从稿读**：`phone-ui.html` 的 CSS 常量，注释里带行号；不许自估，不许沿用旧稿。
2. **只认两张原图**：稿侧渲染 + 机侧截图。自拼对照板不作证据。
3. **阈值 0.5dp**：稿是矢量、机侧只能落整像素，`2.625` 密度下单处必然差 0.2~0.4dp，这是物理下限，不当残差报。字体宽度差另放宽到 2dp。
4. **容器 ≠ 文字盒**：量「框高 / 框间距」必须取容器节点（`LinearLayout`），拿标题文字节点的 bounds 会漏掉 padding——2026-12-21 就吃过这个假红（报了一个 +12dp、一个 +47dp 的假差异）。
5. **取整口径统一 `toInt()` 截断**，与 `SetupActivity.dp()` 一致；混用四舍五入会让同一张卡在页与页之间横向错 1px。

## 交付门禁（`gate_phone.py`，已进 pre-commit）

三把锁，任何一把松了就拒绝提交：

| 锁 | 文件 | 拦什么 |
|---|---|---|
| 文案锁 | `docs/design/phone-copy.lock`（241 条） | 改字/加字/删字；改 lock 才算一次有意识的决定 |
| 界面码指纹 | `docs/design/phone-pairs.json#code_fp` | 动了 `SetupActivity/LogActivity/VrType/strings.xml` 却没重出九屏 |
| 成对证据 | `phone-pairs.json#screens[*]`（九屏各两张 sha256） | 图被换过、或代码变了图没重出 |

```powershell
python tools/parity/gate_phone.py check     # 提交前（钩子已自动调）
python tools/parity/gate_phone.py refresh   # 重出九屏 + 重算三份锁（需模拟器）
```

钩子真身在 `.git/hooks/pre-commit`（不进版本库），源文件是 `tools/hooks/pre-commit`，
换机器后跑 `powershell -File tools/hooks/install.ps1` 装上。

## 九屏数值对账（`draft_spec.py` + `check_phone_spec.py`）

稿侧数值不再靠像素猜：`draft_spec.py` 用 CDP 连 headless Chrome，`getBoundingClientRect()`
量出每个 cell 的 nav / 卡 / 行 / 底栏，写进 `docs/design/phone-spec.json`（26 个 cell 全量）。
`check_phone_spec.py` 拿它与机侧 dump 比：每卡高度、卡间距、卡片内距、nav 高、底栏按钮宽。

三条口径（不加这三条就会有九屏集体假红）：
- 稿 `.cell` 自带 1px 外框：内距减 1、卡高减 2；
- 稿卡宽 370（cell 410 宽）、机内容 411.43，卡宽容差按 2dp；
- 内容驱动的卡不参与竖向比对（运行日志的「性能 / 全部日志」两框：条数不同高度就不同）。

## 九屏结构对账（`check_phone_structure.py`，已进 pre-commit）

比三条两侧模型同构的项：**卡数、卡 x/宽、nav 高**。行数与行高**不比**——稿的 `.r`
和机侧 `LinearLayout` 在异构卡上不同构，强行比只会造假红（2026-12-21 连栽三次）。
现状：九屏 0 红（卡 x 19.8 / 宽 371.8 / nav 64.0）。

## 已知缺口（下一步）

- 逐屏数值 spec 目前只有 R 一屏（`check_phone_parity.py` 里 16 项，0 红）。门禁保证「改了就重出图」，
  结构对账保证「卡数/卡几何/nav 不漂」，但**每卡的具体高度**只有 R 有判据，其余八屏缺。
- 现存残差（外观卡1 +0.4、关于 +1.5、画面与环境 +1.8、头部动作 +2.3）都是历史手调
  padding/margin 补出来的，要靠逐屏 spec 才能定标，不能靠改取整口径搬家（试过，六屏同时变差）。
