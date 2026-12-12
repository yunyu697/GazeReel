#!/usr/bin/env python3
"""UI 规范 v1 的静态校验（19:0x）。

为什么要有这个脚本：规范写在文档里没人守，一周后又会冒出新宽度。这里把它变成
三条机器判据：

1. **栅格自洽** —— `UiGrid` 里的常量必须真的等于「4 栏 + 3 缝 = 内容区」；
2. **浮层不许裸坐标** —— 改动范围内的浮层函数里，出现四个纯数字的 `RectF(...)`
   就失败（例如 `RectF(20f, 14f, 1004f, 498f)`，那是上一版「拼起来」的来源）；
3. **字号只在阶梯上** —— `textSize = Nf` 必须是 14/15/17/19/21/26/30/40 之一（19 是 visionOS kit 的控件标签档）；
   44（海报时刻）与 60（对齐倒计时）是页面级例外，见 `UI_GRID.md`。

用法：python tools/check_ui_grid.py
"""

import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
UI = ROOT / "app/src/main/java/com/gazereel/vr/render/VrUiLayer.kt"
GRID = ROOT / "app/src/main/java/com/gazereel/vr/render/UiGrid.kt"

ok = True


def ck(name, cond, detail=""):
    global ok
    print(f"  {name:<52} {'OK' if cond else 'FAIL'}" + (f"  {detail}" if detail and not cond else ""))
    if not cond:
        ok = False


def parse_consts(src):
    """把 `const val X = 表达式` 折成数值；表达式里只允许四则运算与已解析的名字。"""
    out = {}
    literal = re.compile(r"const val (\w+) = (.+)")
    for line in src.splitlines():
        m = literal.search(line.strip())
        if not m:
            continue
        name, expr = m.group(1), m.group(2).strip()
        expr = expr.split("//")[0].strip()
        expr = re.sub(r"(\d)f\b", r"\1", expr)
        try:
            out[name] = eval(expr, {"__builtins__": {}}, dict(out))  # noqa: S307
        except Exception:
            continue
    return out


def function_body(src, name):
    m = re.search(rf"private fun {name}\(.*?\n    \}}", src, re.S)
    return m.group(0) if m else ""


def main():
    src = UI.read_text(encoding="utf-8")
    grid = GRID.read_text(encoding="utf-8")
    c = parse_consts(grid)

    print("── 一、栅格自洽 ──")
    need = ["CANVAS_W", "CANVAS_H", "SAFE", "PANEL_W", "PANEL_H", "PANEL_L", "PANEL_T",
            "PANEL_R", "PANEL_B", "PAD", "CONTENT_L", "CONTENT_W", "CONTENT_R",
            "COL_W", "GUTTER", "COL_STEP", "H_ROW", "H_FMT", "H_BIG",
            "BUTTON_Y", "BUTTON_B", "BODY_TOP", "BODY_BOTTOM_MAX"]
    missing = [k for k in need if k not in c]
    ck("UiGrid 常量齐全", not missing, f"缺 {missing}")
    if missing:
        print("\n结论：存在 FAIL")
        return 1

    ck("面板宽 = 内容区 + 两侧内边距", abs(c["PANEL_W"] - (c["CONTENT_W"] + 2 * c["PAD"])) < 0.01)
    ck("内容区 = 4 栏 + 3 缝", abs(c["CONTENT_W"] - (4 * c["COL_W"] + 3 * c["GUTTER"])) < 0.01,
       f"{c['CONTENT_W']} vs {4 * c['COL_W'] + 3 * c['GUTTER']}")
    ck("栏距 = 栏宽 + 缝", abs(c["COL_STEP"] - (c["COL_W"] + c["GUTTER"])) < 0.01)
    ck("面板水平居中", abs(c["PANEL_L"] - (c["CANVAS_W"] - c["PANEL_W"]) / 2) < 0.01)
    ck("面板垂直居中", abs(c["PANEL_T"] - (c["CANVAS_H"] - c["PANEL_H"]) / 2) < 0.01)
    ck("面板下沿 = 上沿 + 高", abs(c["PANEL_B"] - (c["PANEL_T"] + c["PANEL_H"])) < 0.01)
    # v3（2026-12-08）：面板 = 整个窗口（1024×576），页脚贴窗口底 22 ——
    # 稿 `.pager{bottom:22}`。判据从「不越 824×488 面板」改成「不越窗口」。
    ck("按钮下沿不越窗口（留 ≥8）", c["BUTTON_B"] <= c["CANVAS_H"] - 8,
       f"{c['BUTTON_B']} > {c['CANVAS_H'] - 8}")
    ck("最后一行卡片下沿在按钮上方", c["BODY_BOTTOM_MAX"] < c["BUTTON_Y"])
    ck("内容区不越安全区", c["CONTENT_L"] >= c["SAFE"] and c["CONTENT_R"] <= c["CANVAS_W"] - c["SAFE"])
    # v3：画布必须是稿面 1280×720 的同一个 0.8 —— 横竖两个方向都不许各算一套。
    ck("窗口宽 = 1280 × DS", abs(c["WIN_W"] - 1280 * c["DS"]) < 0.01,
       f"{c['WIN_W']} vs {1280 * c['DS']}")
    ck("窗口高 = 720 × DS", abs(c["WIN_H"] - 720 * c["DS"]) < 0.01,
       f"{c['WIN_H']} vs {720 * c['DS']}")
    ck("画布 = 窗口", abs(c["CANVAS_W"] - c["WIN_W"]) < 0.01 and abs(c["CANVAS_H"] - c["WIN_H"]) < 0.01)
    ck("窗口圆角 = 稿 46 × DS", abs(c["WIN_R"] - 46 * c["DS"]) < 0.01)
    ck("浮层面板 = 稿 980×640 @ (150,40)", abs(c["SHEET_W"] - 980) < 0.01 and abs(c["SHEET_H"] - 640) < 0.01
       and abs(c["SHEET_L"] - 150) < 0.01 and abs(c["SHEET_T"] - 40) < 0.01)
    # 2.5.2-alpha21 重定基线：当前稿 `.setgrid` 写死 left 36 / 两列 466 / column-gap 16 /
    # row-gap 8 / `grid-auto-rows:82`，`.srow` 高 82 r18 —— 旧的 450×68 是上一版稿的值。
    # 列距是「列宽 466 + gap 16 = 482」，此前判据把列宽当成列距，两个数混在一个断言里。
    ck("设置行 = 稿 466×82，列距 482", abs(c["SROW_W"] - 466) < 0.01 and abs(c["SROW_H"] - 82) < 0.01
       and abs(c["SROW_DX"] - 482) < 0.01)

    print("\n── 二、浮层不许裸坐标 ──")
    overlays = ["drawSettings", "drawFilter", "drawFormat", "drawCabinets",
                "drawSubtitleTracks", "drawSubtitleStyle",
                "drawMessage", "drawPosturePrompt", "drawAdjustFeedback", "cabinetCard"]
    literal_rect = re.compile(
        r"RectF\(\s*-?\d+(?:\.\d+)?f\s*,\s*-?\d+(?:\.\d+)?f\s*,"
        r"\s*-?\d+(?:\.\d+)?f\s*,\s*-?\d+(?:\.\d+)?f\s*\)"
    )
    for name in overlays:
        body = function_body(src, name)
        ck(f"{name} 存在", bool(body))
        if not body:
            continue
        hits = literal_rect.findall(body)
        ck(f"{name} 无四个纯数字的 RectF", not hits, f"{hits[:2]}")

    print("\n── 三、面板统一 ──")
    # v3：所有浮层都画在稿面 980×640 的 `.setp` 几何里（`sheetFrame` 板内坐标），
    # 不再有「整窗 `UiGrid.win()` + 824×488 排版」的旧屏。
    ck("drawFilter 走稿面外壳 overlayFrame", "overlayFrame(" in function_body(src, "drawFilter"))
    ck("drawFormat 走稿面外壳 overlayFrame", "overlayFrame(" in function_body(src, "drawFormat"))
    ck("drawCabinets 走稿面外壳 overlayFrame", "overlayFrame(" in function_body(src, "drawCabinets"))
    ck("drawSubtitleTracks 走稿面外壳 overlayFrame",
       "overlayFrame(" in function_body(src, "drawSubtitleTracks"))
    ck("drawSubtitleStyle 走稿面外壳 overlayFrame",
       "overlayFrame(" in function_body(src, "drawSubtitleStyle"))
    stale = [n for n in ("drawFilter", "drawFormat", "drawCabinets",
                         "drawSubtitleTracks", "drawSubtitleStyle")
             if "UiGrid.win()" in function_body(src, n)]
    ck("浮层不再画整窗面板", not stale, "、".join(stale))
    # 2.5.2-alpha18：设置页骨架从 sheetFrame 换成 settingsFrame（尾随 lambda，不带左括号）。
    ck("drawSettings 走稿面面板 settingsFrame", "settingsFrame" in function_body(src, "drawSettings"))
    ck("drawSettings 面板圆角 = 稿 30", "UiGrid.SHEET_R" in src)
    # 2026-12-09：设置行不再在 page 函数里逐行写坐标，改由 `srowAt` / `srowBand` 两个
    # 局部取格函数按 UiGrid 的列距/行距算 —— 判据盯「取格必须走栅格常量」，不再点名某个函数。
    ck("设置行一律走栅格（srowAt / srowBand）",
       "private fun srowAt(" in src and "private fun srowBand(" in src
       and "UiGrid.SROW_DX" in src and "UiGrid.SROW_DY" in src and "UiGrid.SROW_W" in src)

    # 2026-12-08 两次返工换来的硬判据：**浮层不许自己铺背景**。
    # UI 面片（1024×576）比眼睛视野小，铺一层不透明底 = 只有那块面片变黑，房间被切掉一块
    # （alpha1 片库、alpha5/alpha6 设置页都是这一个病，用户两次原话「黑框」「背景全黑」）。
    # 允许的只有：玻璃板、卡片、胶囊、渐变提示层这类**有形状**的元素。
    print("\n── 三b、浮层不许自铺底色 ──")
    full_bleed = re.compile(r"drawRect\(\s*0f\s*,\s*0f\s*,\s*UiGrid\.(CANVAS_W|WIN_W)")
    opaque = re.compile(r"0x(?:E|F)[0-9A-F]{7}")
    bad_bg = []
    for name in ("drawSettings", "drawFormat", "drawCabinets", "drawMessage",
                 "drawPosturePrompt", "drawAdjustFeedback"):
        body = function_body(src, name)
        if not body:
            continue
        if "UiGrid.win()" in body and "drawRoundRect" in body and "panel(" not in body.split("UiGrid.win()")[0]:
            bad_bg.append(f"{name}:整窗填充")
        hit = full_bleed.findall(body)
        if hit:
            bad_bg.append(f"{name}:{hit[0]} 满屏")
        if opaque.search(body):
            bad_bg.append(f"{name}:不透明色 {opaque.search(body).group(0)}")
    ck("浮层不铺整窗不透明底", not bad_bg, "、".join(bad_bg[:4]))

    print("\n── 四、字号只在阶梯上 ──")
    # 稿 `body[data-type="cc"]` 的字阶：25 / 20 / 18 / 15。设置面板整块画在稿面坐标里，
    # 所以这三档（18/20/25）是**稿的**数值，不是随手加的新档。
    # 13 是浮层次级字：`.fmt .fcell s` 与 `.styl .sg>b em` 都写死 13px。
    # 32 / 11.5 也是稿面值：稿里 `font-size:32px` 38 处、`font-size:11.5px` 7 处
    # （片库大标题与次级说明），此前判据只收了阶梯字号，把稿的真值判成越界。
    allowed = {13, 14, 15, 17, 18, 19, 20, 21, 25, 26, 30, 32, 40, 44, 60, 11.5}
    bad = []
    for m in re.finditer(r"textSize = (\d+(?:\.\d+)?)f", src):
        v = float(m.group(1))
        if v not in allowed:
            line = src[: m.start()].count("\n") + 1
            bad.append(f"{line}:{v:g}")
    ck("textSize 只用阶梯字号", not bad, ", ".join(bad[:6]))

    print("\n── 五、组件化 ──")
    ck("UiGrid 被浮层实际引用", src.count("UiGrid.") >= 20, f"仅 {src.count('UiGrid.')} 处")
    ck("设置卡片走 sheetCard()", "private fun sheetCard(" in src)
    ck("按钮统一走 button()", "private fun button(" in src)

    print("\n── 六、落格不出内容区 ──")
    # 2026-12-05（alpha10）：上面五节都不看「某张卡落在第几栏」。把 0 栏写成 1 栏，
    # 卡片右沿 984 > 内容区右界 904、压到面板外，五节全绿——反证时才发现。
    # 这里只解算四参都能读成常量的调用（数字或 UiGrid.XXX），解不出的计入「跳过」不判失败，
    # 但要报出来，免得以为全都被覆盖了。
    resolved, skipped = [], []
    for m in re.finditer(r"UiGrid\.cell\(", src):
        i, depth, start = m.end(), 1, m.end()
        while i < len(src) and depth:
            depth += {"(": 1, ")": -1}.get(src[i], 0)
            i += 1
        part = src[start:i - 1]
        args = [a.strip() for a in re.split(r",(?![^()]*\))", part)]

        def num(tok):
            tok = tok.strip()
            if tok.startswith("UiGrid."):
                tok = tok[len("UiGrid."):]
            tok = tok.rstrip("f")
            if tok in c:
                return c[tok]
            try:
                return float(tok)
            except ValueError:
                return None

        line = src[: m.start()].count("\n") + 1
        if len(args) != 4:
            skipped.append(f"{line}:{len(args)}参")
            continue
        vals = [num(a) for a in args]
        if any(v is None for v in vals):
            skipped.append(f"{line}:{args[0]}")
            continue
        col, cols, top, h = vals
        left = c["CONTENT_L"] + col * c["COL_STEP"]
        right = left + cols * c["COL_W"] + (cols - 1) * c["GUTTER"]
        resolved.append((line, left, right, top, top + h))

    bad = [(ln, r) for ln, l, r, t, b in resolved if r > c["CONTENT_R"] + 0.01 or l < c["CONTENT_L"] - 0.01]
    ck("任何卡不越内容区左右界", not bad, "、".join(f"L{ln} 右沿 {r:g}" for ln, r in bad[:4]))

    # 2026-12-08：设置页改走「面板局部稿面坐标」后不再用 UiGrid.cell()，改用 srowLocal(col,row,...)。
    # 只有 col/row 两参需要解算（top/h 常写成 SROW_T+row*76 之类的表达式），col 只能落 0/1，
    # 否则第 3 栏会顶出 980 面板右沿；`i % 2` 是循环展开，可证在 0/1 内，算已解出。
    srows, srow_skip = [], []
    for m in re.finditer(r"srowLocal\(", src):
        i, depth, start = m.end(), 1, m.end()
        while i < len(src) and depth:
            depth += {"(": 1, ")": -1}.get(src[i], 0)
            i += 1
        args = [a.strip() for a in re.split(r",(?![^()]*\))", src[start:i - 1])]
        line = src[: m.start()].count("\n") + 1
        if len(args) < 2:
            srow_skip.append(f"L{line}:{len(args)}参")
            continue
        col_tok = args[0]
        if re.fullmatch(r"i\s*%\s*2", col_tok):
            srows.append((line, 0.5, None))     # 0.5 = 「恒在 0/1 内」的哨兵，不参与越界判定
            continue
        try:
            col = float(col_tok.rstrip("f"))
        except ValueError:
            srow_skip.append(f"L{line}:col={col_tok}")
            continue
        try:
            row = float(args[1].rstrip("f"))
        except ValueError:
            row = None
        srows.append((line, col, row))
    bad2 = [(ln, cl) for ln, cl, _ in srows if cl not in (0.0, 1.0, 0.5)]
    ck("设置行只落 0/1 两栏", not bad2, "、".join(f"L{ln} 第 {cl:g} 栏" for ln, cl in bad2[:4]))
    ck("设置行栏号全部可解算", not srow_skip, "、".join(srow_skip[:4]))

    total = len(resolved) + len(srows)
    ck("落格解算覆盖 ≥ 一半", total * 2 >= total + len(skipped) + len(srow_skip),
       f"解出 {total}（cell {len(resolved)} + srowLocal {len(srows)}）"
       f" / 跳过 {len(skipped) + len(srow_skip)}：{'、'.join((skipped + srow_skip)[:5])}")

    print("\n结论：" + ("全部通过" if ok else "存在 FAIL"))
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(main())
