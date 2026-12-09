# -*- coding: utf-8 -*-
"""量五个浮层的稿面几何：dump 是 2048×1152（画布 1024×576 的 2 倍），
稿面 = dump / 1.6。用「选中 platter 的亮块」当基准：稿里每一格的实心块都是
白/亮面，它的 bbox 就是格子在稿上的位置，比对着看偏差。

用法：python measure_ovl.py
"""
from PIL import Image
import numpy as np
from collections import deque
from pathlib import Path

REPO = Path(__file__).resolve().parents[2]
D = str(REPO / "output" / "parity")
S = 1.6  # dump(2048) → 稿面(1280)

def bright_regions(path, thr=200, min_area=400):
    im = Image.open(path).convert("L")
    a = np.array(im)
    m = a >= thr
    h, w = m.shape
    seen = np.zeros_like(m)
    out = []
    for y in range(h):
        row = np.where(m[y] & ~seen[y])[0]
        for x in row:
            if seen[y, x]:
                continue
            q = deque([(y, x)])
            seen[y, x] = True
            x0 = x1 = x
            y0 = y1 = y
            n = 0
            while q:
                cy, cx = q.popleft()
                n += 1
                x0 = min(x0, cx); x1 = max(x1, cx)
                y0 = min(y0, cy); y1 = max(y1, cy)
                for dy, dx in ((1, 0), (-1, 0), (0, 1), (0, -1)):
                    ny, nx = cy + dy, cx + dx
                    if 0 <= ny < h and 0 <= nx < w and m[ny, nx] and not seen[ny, nx]:
                        seen[ny, nx] = True
                        q.append((ny, nx))
            if n >= min_area:
                out.append((x0, y0, x1, y1, n))
    out.sort(key=lambda r: (r[1] // 40, r[0]))
    return out

def ov(px):
    return px / S

def report(name, path, expect, thr=200, min_area=400):
    print(f"\n=== {name} ===")
    regs = bright_regions(path, thr, min_area)
    print(f"亮块 {len(regs)} 个（按行/列排）")
    for i, (x0, y0, x1, y1, n) in enumerate(regs[:8]):
        print(f"  #{i}: L {ov(x0):.1f} T {ov(y0):.1f} R {ov(x1):.1f} B {ov(y1):.1f}"
              f"  W {ov(x1 - x0):.1f} H {ov(y1 - y0):.1f}")
    for k, v in expect.items():
        print(f"  期待 {k} = {v}")

D_all = D
report("筛选 .flt（三段选中 platter）", D_all + r"\alpha8-dump-filter.png",
       {"seg1 L/T/W/H": "39.5 / 121 / 219.6 / 55"})
report("格式 .fmt（选中格 217×120 @32,175）", D_all + r"\alpha8-dump-fmt.png",
       {"cell L/T/W/H": "32 / 175 / 217 / 120"})
report("字幕轨 .subt（选中行 916×70 @32,105）", D_all + r"\alpha8-dump-sub.png",
       {"row L/T/W/H": "32 / 105 / 916 / 70"})
report("字幕样式 .styl（选中格 211×70，首格 @262,105）", D_all + r"\alpha8-dump-styl.png",
       {"cell": "262 / 105 / 211 / 70"})
report("换片库 .cab（空态，无亮块）", D_all + r"\alpha8-dump-cab.png", {})
