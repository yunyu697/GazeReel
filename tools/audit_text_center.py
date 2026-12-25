# -*- coding: utf-8 -*-
"""量「文字在控件里居中不居中」：命中区 JSON（画布坐标）+ 同一帧的 PNG。

用法：
    python tools/audit_text_center.py output/shots/293-p0.png [--list]

做法：对每个命中区，在它的矩形里取**主导色**当底，找与底差异明显的墨迹行，
比较墨迹上留白与下留白。判据：单行控件文字落在控件中线上，上下留白差 ≤ 2px
（画布 2× 超采样下 2px 已经很紧）。

两个坑（都踩过）：
  · 白胶囊当底时，窗口四角取到的是卡片色 —— 整颗胶囊都会被当成墨迹；
  · 转储里带准星（瞄准点），宽行正中那一圈会被当成「墨迹在偏上」。
    所以宽行只量左侧标签带（内距 + 300px），准星落在正中，不进窗口。
"""
from __future__ import annotations

import json
import sys
from collections import Counter
from pathlib import Path

from PIL import Image

TOL = 2


def dominant(px, box, step=2):
    c = Counter()
    l, t, r, b = box
    for y in range(t, b, step):
        for x in range(l, r, step):
            c[px[x, y]] += 1
    return c.most_common(1)[0][0]


def ink_rows(px, box, bg, thresh=40):
    l, t, r, b = box
    rows = []
    for y in range(t, b):
        hit = 0
        for x in range(l, r, 2):
            p = px[x, y]
            if abs(p[0] - bg[0]) + abs(p[1] - bg[1]) + abs(p[2] - bg[2]) > thresh:
                hit += 1
        if hit >= 2:
            rows.append(y)
    return rows


def main() -> None:
    png = Path(sys.argv[1])
    only_list = "--list" in sys.argv
    # UI 层画布 1024×576、转储位图 2048×1152（2× 超采样）：命中区是画布坐标，要 ×2 落到图上。
    scale = 2.0
    if "--scale" in sys.argv:
        scale = float(sys.argv[sys.argv.index("--scale") + 1])
    js = png.with_suffix(".json")
    if not js.exists():
        raise SystemExit(f"缺命中区 JSON：{js}")
    rects = json.loads(js.read_text(encoding="utf-8"))
    rects = [{**r, **{k: r[k] * scale for k in ("l", "t", "r", "b")}} for r in rects]
    im = Image.open(png).convert("RGB")
    px = im.load()

    if only_list:
        for r in rects:
            print(f"{r['id']:<16} {r['l']:7.1f} {r['t']:7.1f} {r['r']:7.1f} {r['b']:7.1f}")
        return

    bad = []
    print(f"{'id':<16}{'控件高':>7}{'墨迹高':>7}{'上留白':>7}{'下留白':>7}{'偏差':>7} 判定")
    for r in rects:
        box = (int(r["l"]), int(r["t"]), int(r["r"]), int(r["b"]))
        w, h = box[2] - box[0], box[3] - box[1]
        if w < 24 or h < 20:
            continue
        # 胶囊（矮而窄）：只量中间那块 —— 四角与描边会把整颗算成墨迹；
        # 宽行：只量左侧标签带（准星在正中，不进窗口）。
        if h <= 70 and w <= 340:
            probe = (
                int(box[0] + w * 0.18), int(box[1] + h * 0.18),
                int(box[2] - w * 0.18), int(box[3] - h * 0.18),
            )
        else:
            probe = (box[0] + 6, box[1] + 2, min(box[2] - 6, box[0] + 320), box[3] - 2)
        bg = dominant(px, probe)
        rows = ink_rows(px, probe, bg)
        if not rows:
            print(f"{r['id']:<16}{h:>7}{'-':>7}{'-':>7}{'-':>7}{'-':>7} 空（无墨迹）")
            continue
        segs, cur = [], [rows[0]]
        for y in rows[1:]:
            if y - cur[-1] <= 2:
                cur.append(y)
            else:
                segs.append((cur[0], cur[-1]))
                cur = [y]
        segs.append((cur[0], cur[-1]))
        if len(segs) != 1:
            print(f"{r['id']:<16}{h:>7}{'-':>7}{'-':>7}{'-':>7}{'-':>7} {len(segs)} 段（多行块，不判）")
            continue
        top, bot = segs[0]
        pad_t, pad_b = top - (box[1] + 2), (box[3] - 2) - bot
        diff = pad_t - pad_b
        ok = abs(diff) <= TOL
        print(
            f"{r['id']:<16}{h:>7}{bot - top + 1:>7}{pad_t:>7}{pad_b:>7}{diff:>+7} "
            f"{'居中 ✓' if ok else ('偏下 ✗' if diff > 0 else '偏上 ✗')}"
        )
        if not ok:
            bad.append((r["id"], diff))

    print()
    if bad:
        print(f"[audit] {len(bad)} 处不居中：" + "、".join(f"{i}({d:+d}px)" for i, d in bad))
        raise SystemExit(1)
    print("[audit] 单行控件文字全部居中（±2px）")


if __name__ == "__main__":
    main()
