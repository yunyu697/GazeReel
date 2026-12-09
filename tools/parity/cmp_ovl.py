# -*- coding: utf-8 -*-
"""稿 vs app 逐浮层 1:1 几何对账。

稿面 = 1280×720 设计像素；应用 dump = 画布 1024×576 的 2 倍（2048×1152）。
两个方向都先归到稿面：design ×1.6、app ÷1.6。

两边都用「亮面块」当锚点（选中 platter / 选中格 / 选中行都是实心亮面），
按 (行, 列) 顺序配对，直接给 L/T/W/H 与偏差。
"""
from PIL import Image
import numpy as np
from collections import deque
from pathlib import Path

# 仓库根 = tools/parity/ 往上两级；对照图在仓库 output/parity，稿面在仓库上一级 output/parity。
REPO = Path(__file__).resolve().parents[2]
BASE = REPO.parent
D = str(BASE / "output" / "parity")
OD = str(REPO / "output" / "parity")


def regions(a, thr=200, min_area=400):
    m = a >= thr
    h, w = m.shape
    seen = np.zeros_like(m)
    out = []
    for y in range(h):
        for x in np.where(m[y])[0]:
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
            if n >= min_area and (x1 - x0) > 8 and (y1 - y0) > 8:
                out.append((x0, y0, x1, y1))
    out.sort(key=lambda r: (round(r[1] / 20), r[0]))
    return out


def shape(path, scale):
    im = Image.open(path).convert("L")
    w, h = im.size
    nw, nh = round(w * scale), round(h * scale)
    im = im.resize((nw, nh), Image.LANCZOS if scale > 1 else Image.BOX)
    return np.array(im)


SCREENS = ["filter", "fmt", "sub", "styl", "cab"]


def run():
    for s in SCREENS:
        d = shape(f"{D}/design-{s if s != 'cab' else 'cab0'}.png", 1.0)
        a = shape(f"{OD}/alpha8-dump-{s}.png", 1 / 1.6)
        rd = regions(d)
        ra = regions(a)
        print(f"\n### {s}  稿锚点 {len(rd)} / app 锚点 {len(ra)}")
        print(f"{'#':<3}{'稿 L/T/W/H':<28}{'app L/T/W/H':<28}{'Δ'}")
        for i in range(max(len(rd), len(ra))):
            if i < len(rd) and i < len(ra):
                dl, dt, dr, db = rd[i]
                al, at, ar, ab = ra[i]
                dw, dh = dr - dl, db - dt
                aw, ah = ar - al, ab - at
                dd = (al - dl, at - dt, aw - dw, ah - dh)
                print(f"{i:<3}{f'{dl},{dt} {dw}x{dh}':<28}{f'{al},{at} {aw}x{ah}':<28}"
                      f"L{dd[0]:+.0f} T{dd[1]:+.0f} W{dd[2]:+.0f} H{dd[3]:+.0f}")
            elif i < len(rd):
                dl, dt, dr, db = rd[i]
                print(f"{i:<3}{f'{dl},{dt} {dr - dl}x{db - dt}':<28}{'—':<28}仅稿有")
            else:
                al, at, ar, ab = ra[i]
                print(f"{i:<3}{'—':<28}{f'{al},{at} {ar - al}x{ab - at}':<28}仅 app 有")


run()
