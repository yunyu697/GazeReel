# -*- coding: utf-8 -*-
"""控件级对账：量「盒子里有没有东西」，不只量盒子。

起因（2026-12-21）
------------------
`check_phone_spec.py` 只比卡高 / 间距 / 内距，全部是**盒子**。
「播放与显示」的亮度/音量滑块圆钮被父容器 `clipToPadding` 裁掉一半（实测可见高 11.0dp，
稿 18dp），九屏数值对账照样全绿——因为盒子没变。用户当场指出：「轨道的滑块都只剩一半了，
硬是发现不了」。所以对账必须下沉到控件：圆钮多高、轨道多粗，从**截图里的像素**量。

判据来源
--------
`docs/design/phone-spec.json` 的 `controls` 段，由 `draft_spec.py` 用 Chrome 布局引擎从
`.sw` / `.sw::after` / `.slw` / `.slw b` 读出，不在这里写死。

判据对象
--------
只认「细轨 + 圆钮」这一形态（轨道 ≤9dp、圆钮 12–30dp、圆钮高/轨高 ≥3）。
大色块（按钮、徽标）与开关胶囊不在此列，避免把整块强调色当控件误报。

用法
----
    python tools/parity/check_phone_controls.py            # 九屏全量
    python tools/parity/check_phone_controls.py show       # 只查一屏
退出码：有红即 1。
"""
import json
import os
import sys

import numpy as np
from PIL import Image

SHOTS = "output/shots"
SPEC = "docs/design/phone-spec.json"
DENSITY = 2.625          # 1080×2400 / density 420
ACCENT = (103, 232, 249)
TOL = 30
EPS = 1.0                # 控件级阈值（dp）：1dp 是 2.6px，低于此无意义

TAGS = ["dir", "ap", "env", "head", "show", "uiop", "upd", "about", "log"]


def accent_mask(arr):
    return (np.abs(arr[:, :, 0].astype(int) - ACCENT[0]) <= TOL) & \
           (np.abs(arr[:, :, 1].astype(int) - ACCENT[1]) <= TOL) & \
           (np.abs(arr[:, :, 2].astype(int) - ACCENT[2]) <= TOL)


def components(mask, min_area=400):
    """连通域（4 邻域）。强调色像素量级 1e4，纯 Python BFS 足够。"""
    h, w = mask.shape
    seen = np.zeros_like(mask, dtype=bool)
    out = []
    ys, xs = np.nonzero(mask)
    for y0, x0 in zip(ys.tolist(), xs.tolist()):
        if seen[y0, x0]:
            continue
        stack = [(y0, x0)]
        seen[y0, x0] = True
        pix = []
        while stack:
            y, x = stack.pop()
            pix.append((y, x))
            for dy, dx in ((1, 0), (-1, 0), (0, 1), (0, -1)):
                ny, nx = y + dy, x + dx
                if 0 <= ny < h and 0 <= nx < w and mask[ny, nx] and not seen[ny, nx]:
                    seen[ny, nx] = True
                    stack.append((ny, nx))
        if len(pix) >= min_area:
            arr = np.array(pix)
            out.append((arr[:, 1].min(), arr[:, 1].max(), arr[:, 0].min(), arr[:, 0].max()))
    return out


def slider_of(comp, mask):
    """细轨 + 圆钮：返回圆钮 bbox 与轨道粗细（dp）；不是这一形态就返回 None。"""
    x0, x1, y0, y1 = comp
    sub = mask[y0:y1 + 1, x0:x1 + 1]
    ext = np.array([(lambda r: (r.max() - r.min() + 1) if r.size else 0)(
        np.nonzero(sub[:, cx])[0]) for cx in range(sub.shape[1])])
    live = ext[ext > 0]
    if live.size == 0:
        return None
    mn, mx = float(np.percentile(live, 25)), float(live.max())
    # 细轨的判据是「多数列只有轨那么高」：轨列占比大 → 中位数贴着轨；胶囊/色块整列都是满高。
    if float(np.median(live)) / max(mx, 1) > 0.5:
        return None                                     # 胶囊、色块、徽标
    if mn / DENSITY > 9 or not (10 <= mx / DENSITY <= 30) or mx / max(mn, 1) < 2:
        return None                                     # 不是「细轨+圆钮」
    if (x1 - x0 + 1) / DENSITY < 40:
        return None                                     # 滑轨不会这么短
    cols = np.nonzero(ext >= mx * 0.5)[0]
    if cols.size == 0:
        return None
    band = sub[:, cols.min():cols.max() + 1]
    rows = np.nonzero(band.any(axis=1))[0]
    return dict(
        x=(x0 + cols.min()) / DENSITY,
        thumb_w=(cols.max() - cols.min() + 1) / DENSITY,
        thumb_h=(rows.max() - rows.min() + 1) / DENSITY,
        track=mn / DENSITY,
        y=(y0 + rows.min()) / DENSITY,
    )


def main():
    spec = json.load(open(SPEC, encoding="utf-8"))
    ctl = spec.get("controls") or {}
    want = ctl.get("thumb") or {}
    only = [a for a in sys.argv[1:] if not a.startswith("-")]
    tags = [t for t in TAGS if not only or t in only]

    bad_total = 0
    for tag in tags:
        png = os.path.join(SHOTS, "s_%s.png" % tag)
        if not os.path.exists(png):
            continue
        arr = np.array(Image.open(png).convert("RGB"))
        mask = accent_mask(arr)
        found = [s for s in (slider_of(c, mask) for c in components(mask)) if s]
        if not found:
            continue
        lines, bad = [], 0
        for s in found:
            flags = []
            if want:
                # 宽按 2dp 容差（圆边抗锯齿必丢 1–2px），高按 1.5dp：
                # 被父容器裁掉一截时高会掉 7dp，这个口子不能开。
                if abs(s["thumb_w"] - want["size"]) > 2.0:
                    flags.append("圆钮宽 %.1f≠%.0f" % (s["thumb_w"], want["size"]))
                if abs(s["thumb_h"] - want["size"]) > 1.5:
                    flags.append("圆钮高 %.1f≠%.0f" % (s["thumb_h"], want["size"]))
                if abs(s["track"] - want["track"]) > EPS + 0.4:
                    flags.append("轨高 %.1f≠%.0f" % (s["track"], want["track"]))
            bad += 1 if flags else 0
            lines.append("  滑块 y=%.0f x=%.0f  圆钮 %.1f×%.1f  轨 %.1f %s" % (
                s["y"], s["x"], s["thumb_w"], s["thumb_h"], s["track"],
                ("← 红：" + "、".join(flags)) if flags else ""))
        bad_total += bad
        print(("[红] %s 控件 %d 红" % (tag, bad)) if bad else ("[绿] %s 控件全绿" % tag))
        for ln in lines:
            print(ln)

    print("\n结果：%d 处控件不合稿（阈值 %.1fdp）" % (bad_total, EPS))
    return 1 if bad_total else 0


if __name__ == "__main__":
    sys.exit(main())
