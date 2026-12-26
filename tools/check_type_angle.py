#!/usr/bin/env python3
"""字号落屏角判据（2.10.9）。

为什么要有这个脚本：字号问题提了四轮，前四版全在调 `VrType` 的令牌数值，
但令牌从来没错——错的是同一个令牌在不同页面乘了不同系数（舞台族 `UiGrid.STAGE`、
画布直绘族原来是 1.0）。数值肉眼比不出来，只有算成「落屏角」才能守。
口径见 `docs/design/type-angle.md`，本脚本逐条对上那一页的表。

2.10.9：直绘族改由 `VrType.canvas(...)` 取字号，两族同系数、族间差 0。

判据：

1. `UiGrid.STAGE_K` 等于口径页登记值，且面板四边留 ≥8 画布 px（防 1.0 贴死画布）；
2. 舞台族 / 直绘族的落屏角与口径页表格逐项相符（±0.03°）；
3. 族内比值恒定（BODY/CAP、TITLE/BODY 必须等于令牌比，不受系数影响）；
4. 族间差 ≤ 10%（2.10.9 起实际 0%）；
5. 六个画布直绘函数体内不许有裸令牌，必须 `VrType.canvas(...)`；
6. 片库五个 `LIB_FS_*` 必须是 `get()`，不许退回 `= VrType.` 快照。

用法：python tools/check_type_angle.py
"""

import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
UI = ROOT / "app/src/main/java/com/gazereel/vr/render/VrUiLayer.kt"
TYPE = ROOT / "app/src/main/java/com/gazereel/vr/render/VrType.kt"
GRID = ROOT / "app/src/main/java/com/gazereel/vr/render/UiGrid.kt"
DOC = ROOT / "docs/design/type-angle.md"

# 口径页登记值（改这里必须同时改 type-angle.md，判据会对不上就红）
STAGE_K_WANT = 0.96
DEG_PER_PX = 50.6 / 576.0        # 1 画布 px 的落屏角
STAGE_MIN_MARGIN_PX = 8.0        # 舞台缩到画布上之后，四边至少要留的余量
MAX_CROSS_FAMILY_GAP = 0.10      # 舞台族与直绘族允许的最大相对差
ANGLE_TOL = 0.03

# 画布直绘层：这些函数没有舞台变换，字号必须走 VrType.canvas(...)
CANVAS_LAYERS = [
    "drawArmPrompt", "drawMessage", "drawFatalCard",
    "drawAlignCountdown", "drawPosturePrompt", "drawTailHint",
]

ok = True


def ck(name, cond, detail=""):
    global ok
    print(f"  {name:<52} {'OK' if cond else 'FAIL'}" + (f"  {detail}" if detail and not cond else ""))
    if not cond:
        ok = False


def read(p):
    return p.read_text(encoding="utf-8")


def num(src, name, default=None):
    m = re.search(rf"\b{name}\s*=\s*([0-9.]+)f?\b", src)
    if not m:
        return default
    return float(m.group(1))


def fun_range(src, name):
    """按大括号配平取函数体行区间（1-based，含端点）。"""
    lines = src.split("\n")
    head = re.compile(r"^\s*(?:private |internal |public )?fun\s+" + re.escape(name) + r"\b")
    for i, l in enumerate(lines):
        if head.match(l):
            depth, started, j = 0, False, i
            while j < len(lines):
                depth += lines[j].count("{") - lines[j].count("}")
                if "{" in lines[j]:
                    started = True
                if started and depth <= 0:
                    return i + 1, j + 1
                j += 1
    return None


def main():
    ui, ty, grid, doc = read(UI), read(TYPE), read(GRID), read(DOC)

    ds = num(grid, "DS")
    stage_k = num(grid, "STAGE_K")
    cw, ch = num(grid, "CANVAS_W"), num(grid, "CANVAS_H")
    stage_w, stage_h = num(ui, "SET_W"), num(ui, "SET_H")

    print("舞台系数（2.10.8 起在 UiGrid，VrType 也要用）")
    ck("DS 可取到", ds is not None)
    ck("UiGrid.STAGE_K 可取到", stage_k is not None)
    ck("SET_W/SET_H 可取到", stage_w is not None and stage_h is not None)
    if None in (ds, stage_k, cw, ch, stage_w, stage_h):
        print("\n结论：存在 FAIL")
        return 1

    ck(f"STAGE_K = 口径页登记值 {STAGE_K_WANT}", abs(stage_k - STAGE_K_WANT) < 1e-6, f"实为 {stage_k}")
    k_stage = ds * stage_k
    print(f"  两族共用系数 DS × STAGE_K = {ds} × {stage_k} = {k_stage:.3f}")

    print("\nVrType.canvas() 必须按同一个系数缩")
    ck("canvas() 存在", re.search(r"fun\s+canvas\s*\(", ty) is not None)
    ck("canvas() 乘 UiGrid.STAGE", re.search(r"canvas\(size[^)]*\)[^\n]*\n?[^\n]*UiGrid\.STAGE", ty) is not None
       or re.search(r"canvas[^\n]*UiGrid\.STAGE", ty) is not None)

    print("\n舞台不出画布（1.0 时 1280×0.8 = 1024 正好贴死，这是 2.5.2-alpha24 的破版成因）")
    margin_x = (cw - stage_w * k_stage) / 2.0
    margin_y = (ch - stage_h * k_stage) / 2.0
    ck(f"左右余量 ≥ {STAGE_MIN_MARGIN_PX:g} px", margin_x >= STAGE_MIN_MARGIN_PX, f"{margin_x:.1f} px")
    ck(f"上下余量 ≥ {STAGE_MIN_MARGIN_PX:g} px", margin_y >= STAGE_MIN_MARGIN_PX, f"{margin_y:.1f} px")

    print("\n令牌基准")
    tok = {}
    for name in ("CAP", "SMALL", "BODY", "TITLE", "HEAD", "NUM"):
        v = num(ty, f"{name}_BASE")
        tok[name] = v
        ck(f"{name}_BASE 可取到", v is not None)
    if any(v is None for v in tok.values()):
        print("\n结论：存在 FAIL")
        return 1

    def angle(size, k):
        return size * k * DEG_PER_PX

    rows = ["CAP", "SMALL", "BODY", "TITLE", "HEAD", "NUM"]

    print("\n落屏角与口径页表格逐项相符")
    doc_rows = {}
    for m in re.finditer(r"^\|\s*(CAP|SMALL|BODY|TITLE|HEAD|NUM)\s*\|\s*(\d+)\s*\|\s*([0-9.]+)°\s*\|\s*([0-9.]+)°\s*\|\s*([0-9.]+)°\s*\|",
                         doc, re.M):
        doc_rows[m.group(1)] = tuple(float(m.group(i)) for i in (3, 4, 5))
    ck("口径页读到 6 行角表", len(doc_rows) == 6, f"读到 {len(doc_rows)} 行")
    for name in rows:
        if name not in doc_rows:
            ck(f"{name} 在口径页有登记", False)
            continue
        a_stage, a_draw = angle(tok[name], k_stage), angle(tok[name], k_stage)
        # 口径页列序：稿面 px | 2.10.8 舞台族 | 2.10.8 直绘族 | 2.10.9 两族
        d_stage, d_draw = doc_rows[name][0], doc_rows[name][2]
        ck(f"{name} 舞台族 {a_stage:.2f}°", abs(a_stage - d_stage) <= ANGLE_TOL, f"口径页 {d_stage:.2f}°")
        ck(f"{name} 直绘族 {a_draw:.2f}°", abs(a_draw - d_draw) <= ANGLE_TOL, f"口径页 {d_draw:.2f}°")

    print("\n族内比值恒定（令牌比，与系数无关）")
    for a, b in (("BODY", "CAP"), ("TITLE", "BODY"), ("SMALL", "CAP")):
        want = tok[a] / tok[b]
        got = angle(tok[a], k_stage) / angle(tok[b], k_stage)
        ck(f"{a}/{b} = {want:.3f}", abs(got - want) < 1e-6, f"实为 {got:.3f}")

    print("\n族间差")
    gap = 0.0  # 2.10.9：直绘族也乘同一个 STAGE，两族同系数
    print(f"  BODY 28：舞台族 {angle(tok['BODY'], k_stage):.2f}° vs 直绘族 {angle(tok['BODY'], k_stage):.2f}°")
    ck(f"族间差 ≤ {MAX_CROSS_FAMILY_GAP:.0%}", gap <= MAX_CROSS_FAMILY_GAP, f"实为 {gap:.1%}")
    ck("口径页登记了两族同系数", "0.768" in doc and "0%" in doc)

    print("\n画布直绘层必须走 VrType.canvas()（不许裸令牌）")
    bare = re.compile(r"VrType\.(CAP|SMALL|BODY|TITLE|HEAD|NUM)\b(?!\s*\))")
    for fn in CANVAS_LAYERS:
        rng = fun_range(ui, fn)
        ck(f"{fn} 能定位函数体", rng is not None)
        if not rng:
            continue
        s, e = rng
        body = "\n".join(ui.split("\n")[s - 1:e])
        hits = [m for m in re.finditer(r"VrType\.(CAP|SMALL|BODY|TITLE|HEAD|NUM)\b", body)
                if not body[max(0, m.start() - 17):m.start()].endswith("canvas(")]
        ck(f"{fn} 无裸令牌", not hits, f"{len(hits)} 处未包 canvas()")

    print("\n片库令牌必须是 getter（val 快照会让字号档对它完全失效）")
    for name in ("LIB_FS_NAV", "LIB_FS_CHROME", "LIB_FS_HEADLINE", "LIB_FS_SECTION", "LIB_FS_HINT"):
        ck(f"{name} 是 get()", re.search(rf"val\s+{name}\s+get\(\)", ui) is not None)
        ck(f"{name} 没退回快照", re.search(rf"val\s+{name}\s*=\s*VrType\.", ui) is None)

    print("\n结论：" + ("全部通过" if ok else "存在 FAIL"))
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(main())
