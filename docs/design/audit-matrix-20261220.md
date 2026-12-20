# GazeReel 手机端 · 全量矩阵自查（2026-12-20）

对象：`docs/design/phone-ui.html`（稿唯一事实源，未动代码）
范围：29 个 cell × {深色档, 浅色档} = 58 个变体
手段：稿内注入量测脚本 → 无头 Chrome 跑一遍 → 抓三类数据

1. **溢出**：每个元素 `scrollWidth/scrollHeight` vs `clientWidth/clientHeight`
2. **同类组件分叉**：`.btn .chip .tpill .navpill .addrow .seg .s .stp .k .r .r .k .field .itm .ir .k .hero .sub .brand` 的实际 `height / border-radius / font-size / font-weight / 内距` 签名分组
3. **对比度**：每个文字节点按最近不透明背景算 WCAG 比值（大字阈值 3.0，其余 4.5）

脚本：`output/shots/audit_matrix.py`、`audit_summarize.py`、`audit_contrast.py`；原始数据 `audit_matrix.json`。

---

## 一、得数

| 项 | 修前 | 修后 |
|---|---|---|
| 对比度不达标 | **28 处 / 6 类** | 0 |
| `.btn` 写法 | 9 种（高度 48/56/34，字号 14/16，字重 600/700，内距 0/20/34） | 7 种（页面内只剩 48 与 56 两档高度、16 一档字号、700/600 两个字重；弹层 flex 内距 0 属布局差异） |
| `.stp .k`（± 圆钮） | 2 种（15/600 与 16/700 并存） | 1 种 |
| `.field` | 2 种（46 与 50 高） | 1 种（50） |
| 文字横向溢出 | 0 | 0 |

溢出命中共 133 条，逐条看过，**全是噪声**：状态栏 `.sb` 行高留白（纵溢 11）、滑轨 `.sl/.slw` 的滑块按设计探出轨道（纵溢 6–7）。没有任何一处文字被横向裁掉——用户报的「220° 标签被裁」是代码侧 42dp MaterialButton 的固定高度造成，稿里量不出来，这类必须实机取证。

## 二、自查抓出的 9 条（用户没提的）

| # | 问题 | 证据 | 处置 |
|---|---|---|---|
| 1 | 弹层主行动 14sp，页内主行动 16sp——同一颗「连接/确认」两种字号 | `.sheet .acts .btn` vs `.btn` | 收到 16（只留字重差） |
| 2 | 次行动（重新扫描）14/600，比主行动小两号 | `.btn.ghost` | 收到 16/600 |
| 3 | ± 圆钮被 `.ir .k` 的 16/700 盖住，P 页的 ± 比 Z 页大一号 | `.stp .k` 两套签名 | `.ir .k` 收窄为 `.ir > .k` |
| 4 | 手动输入地址页输入框 46 高，别的弹层 50 | `.r.fr .field{height:46px}` | 收 50 |
| 5 | 浅色档「删除片库」红字 1.98:1，几乎看不见 | 对比度 #I-light | 补 `.scr.light .r.danger .k{color:#B4261B}` |
| 6 | 浅色档色标勾是白字压在浅青上 1.45:1 | 对比度 #X-light | 勾改 `currentColor`/`--deep`，浅色档给 #0B1422 |
| 7 | 输入框 placeholder：深色 3.54 / 浅色 3.03 | #G-dark/#G-light | 两边都走 `--muted`（深 6.5 / 浅 5.5） |
| 8 | 浅色档分区小标题 3.23、运行日志小标题 3.64 | #AA/#L/#R-light | 补浅色档 `#5A6B7E` |
| 9 | 浅色档 ± 图标还是深色档的浅灰描边（`stroke:#CFDDEC` 硬编码） | 浅色档渲染图 | 改 `stroke:currentColor`，跟主题走 |

另外把「界面快照」那颗按钮的行内 `font-size:14px` 去掉，回归 16/700。

## 三、两类例外（判定为允许，未改）

- `.r` 有 10 种高度：56 是基准，64/66/70/74/104/114 全是**多行内容**（两行行、带说明的行、表单行）撑出来的，不是规格分叉。
- 48 高胶囊内距 20 与 34：20 是头部胶囊（＋ 添加片库），34 是底部动作；高度与字号已统一，内距按位次留白。

## 四、仍未覆盖

- **按下态**：稿是 CSS，`:active` 由浏览器给，量不出真实 ripple；用户报的「直角高亮溢出圆角」根因在代码（`android:foreground="?attr/selectableItemBackground"` 矩形图 + 容器无 `clipToOutline`），只能改代码后实机截图取证。
- **主题切换后取旧 drawable**：`?attr/gr_*` 形状 drawable 在 Resources 里只解析一次，属运行时问题，稿里不体现。
- **长文本**：稿里文案是定值；220° 这类「数值 + 镜头名」的组合需要按最坏值（最长预设名）造一条再量，建议在代码侧用 `autoSize`/两行布局兜。

## 五、下一步建议

1. 稿定稿后按令牌落 `dimens.xml`（高度 48/56、行 56、圆角 999/16/12、字号 26/16/13/12），layout 只引用 dimen，加 `check_ui_tokens.py` 拦裸 dp。
2. 按下态统一：卡片 `clipToOutline` + 圆角 ripple mask，图标按钮圆形 mask。
3. 出图口径：每屏 × {深/浅} 各一张原图，跑 `audit_matrix.py` 为 0 才发版。
