"""设置页 dump vs 稿面 1:1 边沿比对（1280×720 同一坐标系）。

用法：python tools/parity/cmp_edges.py 0 1 2 3
输出每页：面板边界、竖向扫描（x=250/850 求行沿）、横向扫描（若干 y 求列沿），
并把 app 边沿与稿边沿按最近邻配对，打印 Δ。
"""
import sys
from pathlib import Path

import numpy as np
from PIL import Image

ROOT = Path(__file__).resolve().parents[2]
PAR = ROOT / "output" / "parity"
DSG = ROOT.parent / "output" / "parity"

BG = (8, 10, 13)
W, H = 1280, 720


def load_dump(p):
    im = Image.open(p).convert("RGBA").resize((W, H), Image.LANCZOS)
    bg = Image.new("RGB", (W, H), BG)
    bg.paste(im, (0, 0), im)
    return np.asarray(bg, dtype=float)


def load_design(p):
    im = Image.open(p).convert("RGB")
    if im.size != (W, H):
        im = im.resize((W, H), Image.LANCZOS)
    return np.asarray(im, dtype=float)


def edges_vertical(a, x, thr=6.0):
    col = a[:, x, :]
    d = np.abs(np.diff(col, axis=0)).sum(axis=1)
    idx = np.where(d > thr)[0]
    return [int(i + 1) for i in idx]


def edges_horizontal(a, y, thr=6.0):
    row = a[y, :, :]
    d = np.abs(np.diff(row, axis=0)).sum(axis=1)
    idx = np.where(d > thr)[0]
    return [int(i + 1) for i in idx]


def group(lst, gap=2):
    out = []
    for v in lst:
        if out and v - out[-1][-1] <= gap:
            out[-1].append(v)
        else:
            out.append([v])
    return [g[0] for g in out]


def pair(app, ref):
    res = []
    for r in ref:
        if not app:
            res.append((r, None, None))
            continue
        a = min(app, key=lambda v: abs(v - r))
        res.append((r, a, a - r))
    return res


def report(page):
    app = load_dump(PAR / f"alpha5-dump-set{page}.png")
    ref = load_design(DSG / f"design-set-p{page}.png")
    print(f"\n===== p{page} =====")

    # 面板边界：横向扫描 y=120（标题行），竖向扫描 x=1180（面板右侧空白，无行）
    def panel_box(a):
        hr = group(edges_horizontal(a, 120))
        vr = group(edges_vertical(a, 1150))
        left = hr[0] if hr else None
        right = hr[-1] if hr else None
        top = vr[0] if vr else None
        bottom = vr[-1] if vr else None
        return left, right, top, bottom

    box_a, box_r = panel_box(app), panel_box(ref)
    print("面板 L/R/T/B  app %s  稿 %s" % (box_a, box_r))

    for x in (250, 850):
        ea, er = group(edges_vertical(app, x)), group(edges_vertical(ref, x))
        print(f"  竖扫 x={x}  行沿 app {ea[:14]}")
        print(f"              稿   {er[:14]}")
        print("    Δ " + " ".join(f"{r}->{a}({d:+d})" for r, a, d in pair(ea, er)[:14]))

    for y in (140, 205, 281, 357, 433, 509):
        ea, er = group(edges_horizontal(app, y)), group(edges_horizontal(ref, y))
        if len(er) < 2 and len(ea) < 2:
            continue
        print(f"  横扫 y={y}  列沿 app {ea[:8]}")
        print(f"              稿   {er[:8]}")
        print("    Δ " + " ".join(f"{r}->{a}({d:+d})" for r, a, d in pair(ea, er)[:8]))


if __name__ == "__main__":
    pages = [int(a) for a in sys.argv[1:]] or [0, 1, 2, 3]
    for p in pages:
        report(p)
