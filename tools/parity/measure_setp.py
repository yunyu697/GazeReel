"""设置页结构性量测（修订版）：只量「板 / 页签轨 / 行 / 列」的几何边沿，全部折算回稿面 1280×720。

扫描线选择（避开圆角弧与文字）：
  板顶/板底   x=640（水平正中，远离 30 半径圆角）
  板左/板右   y=100（标题与页签轨之间那条空带）
  行          x=660（右列卡内左侧 11px 的空带，文字从 673 起）
  列          y=首行顶 + 4（行内顶端，无文字）

用法：python tools/parity/measure_setp.py 0 1 2 3
"""
import sys
from pathlib import Path

import numpy as np
from PIL import Image

ROOT = Path(__file__).resolve().parents[2]
PAR = ROOT / "output" / "parity"
DSG = ROOT.parent / "output" / "parity"
TEX_W, TEX_H = 2048, 1152
K = TEX_W / 1280.0            # 纹理 px = 稿面 px × 1.6


def load_dump(p):
    im = Image.open(p).convert("RGBA")
    bg = Image.new("RGB", im.size, (8, 10, 13))
    bg.paste(im, (0, 0), im)
    return np.asarray(bg, dtype=float)


def load_ref(p):
    im = Image.open(p).convert("RGB")
    if im.size != (1280, 720):
        im = im.resize((1280, 720), Image.LANCZOS)
    return np.asarray(im, dtype=float)


def edges(a, kind, design_pos, thr=6.0):
    idx = int(round(design_pos * K))
    line = a[:, idx, :] if kind == "v" else a[idx, :, :]
    d = np.abs(np.diff(line, axis=0)).sum(axis=1)
    out = []
    for i in np.where(d > thr)[0]:
        v = (i + 1) / K
        if out and v - out[-1] <= 1.2:
            out[-1] = v
        else:
            out.append(v)
    return out


def fmt(xs, n=None):
    xs = [round(x, 1) for x in (xs[:n] if n else xs)]
    return " ".join(f"{x:g}" for x in xs)


def run(page):
    d = load_dump(PAR / f"alpha5-dump-set{page}.png")
    r = load_ref(DSG / f"design-set-p{page}.png")
    print(f"\n===== p{page} =====")
    for tag, a in (("app", d), ("稿 ", r)):
        v640 = edges(a, "v", 640, 10)
        # 板顶 = 第一条（40 附近），板底 = 最后一条；中间是页签轨/行
        h100 = edges(a, "h", 100, 10)
        print(f"  {tag} 板  L{h100[0]:.1f} R{h100[-1]:.1f} T{v640[0]:.1f} B{v640[-1]:.1f}"
              f"  (W{h100[-1]-h100[0]:.1f} H{v640[-1]-v640[0]:.1f})")
        print(f"  {tag} 竖沿 x=640: {fmt(v640, 8)} … {fmt(v640[-3:])}")
        rows = edges(a, "v", 660, 8)
        print(f"  {tag} 行 x=660 : {fmt(rows, 12)}")
        if rows:
            cols = edges(a, "h", rows[0] + 4, 8)
            print(f"  {tag} 列 y={rows[0]+4:.0f}: {fmt(cols, 8)}")


if __name__ == "__main__":
    for p in [int(x) for x in sys.argv[1:]] or [0, 1, 2, 3]:
        run(p)
