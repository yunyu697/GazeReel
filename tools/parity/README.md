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

## 已知缺口（下一步）

- 目前只有 R 一屏写成了 16 项对账；其余八屏还只有骨架量测（`measure_phone_skeleton.py`），没写逐项 spec。
- 三个回归机制尚未接进门禁：`screen-blocks.json` + 分块指纹、`copy-locks.txt` + 文案锁、交付前自动重出九屏对照。
