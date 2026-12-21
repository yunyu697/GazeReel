# -*- coding: utf-8 -*-
"""九屏「卡片」级对账：稿侧渲染 vs 机侧截图，同一个探测器，按卡片比高度与间距。

上一版把 `.r` 之间的 1px 分隔线当成「带与带的间隙」，结果一张卡被切成 5 条，
数出来的「卡数」其实是行数（ap 4 vs 7 那种假红就是这么来的）。
这里把间隔 ≤ 2dp 的相邻带合并成一张卡，再比：卡数、每卡高度、每卡上沿（相对首卡）。

用法
----
    python tools/parity/phone_cards.py [屏名 ...]
退出码 1 = 有超差。
"""
import io
import os
import re
import subprocess
import sys

from PIL import Image

DRAFT = "output/shots"
SRC = "docs/design/phone-ui.html"
SURFACE = (0x12, 0x20, 0x36)
TOL = 1.5
MERGE_GAP = 2.0

SCREENS = [
    ("dir", "<!-- K -->", "<!-- L -->"),
    ("ap", "<!-- L -->", "<!-- M -->"),
    ("env", "<!-- M -->", "<!-- N -->"),
    ("head", "<!-- N -->", "<!-- O -->"),
    ("show", "<!-- O -->", "<!-- P -->"),
    ("uiop", "<!-- P -->", "<!-- Q -->"),
    ("upd", "<!-- Q -->", "<!-- Q2 -->"),
    ("about", "<!-- Q2 -->", "<!-- R -->"),
    ("log", "<!-- R -->", "<!-- S -->"),
]


def near(c, t, tol=8):
    return abs(c[0] - t[0]) <= tol and abs(c[1] - t[1]) <= tol and abs(c[2] - t[2]) <= tol


def cards(png, dpr):
    im = Image.open(png).convert("RGB")
    W, H = im.size
    px = im.load()
    best = 0
    for y in range(0, H, 3):
        run = cur = 0
        for x in range(0, W):
            cur = cur + 1 if near(px[x, y], SURFACE) else 0
            run = max(run, cur)
        best = max(best, run)
    need = max(60, int(best * 0.55))
    bands = []
    y = 0
    while y < H:
        cnt = cur = 0
        for x in range(0, W):
            cur = cur + 1 if near(px[x, y], SURFACE) else 0
            cnt = max(cnt, cur)
        if cnt >= need:
            y0 = y
            while y < H:
                cnt = cur = 0
                for x in range(0, W):
                    cur = cur + 1 if near(px[x, y], SURFACE) else 0
                    cnt = max(cnt, cur)
                if cnt < need:
                    break
                y += 1
            bands.append((y0 / dpr, (y - y0) / dpr))
        y += 1
    out = []
    for top, h in bands:
        if h < 3:
            continue
        if out and top - (out[-1][0] + out[-1][1]) <= MERGE_GAP:
            t0, h0 = out[-1]
            out[-1] = (t0, top + h - t0)
        else:
            out.append((top, h))
    return out


def render(a, b, tag):
    html = io.open(SRC, encoding="utf-8").read()
    style = re.search(r"<style>(.*?)</style>", html, re.S).group(1)
    i = html.index(a)
    j = html.index(b, i)
    chunk = html[i:j]
    s = chunk[chunk.index('<div class="scr'):chunk.index('<div class="cap"')].rstrip()
    page = ('<!doctype html><html><head><meta charset="utf-8"><style>' + style + "</style>"
            '<style>html,body{margin:0;background:#0B1420}#w{padding:24px;display:inline-block}</style>'
            '</head><body><div id="w">' + s + "</div></body></html>")
    p = os.path.join(DRAFT, "_c_%s.html" % tag)
    io.open(p, "w", encoding="utf-8").write(page)
    png = os.path.abspath(os.path.join(DRAFT, "draft_%s.png" % tag))
    subprocess.run([r"C:\Program Files\Google\Chrome\Application\chrome.exe", "--headless=new",
                    "--disable-gpu", "--hide-scrollbars", "--force-device-scale-factor=2",
                    "--window-size=974,2400", "--screenshot=" + png,
                    "file:///" + os.path.abspath(p).replace("\\", "/")], capture_output=True)
    return png


def main():
    only = [a for a in sys.argv[1:] if not a.startswith("-")]
    red = 0
    print(f"{'屏':6s} {'卡数':>8s}  逐卡：稿高/机高/Δ高/Δ上沿")
    for tag, a, b in SCREENS:
        if only and tag not in only:
            continue
        d = render(a, b, tag)
        m = os.path.join(DRAFT, f"s_{tag}.png")
        dc, mc = cards(d, 2.0), cards(m, 2.625)
        if len(dc) != len(mc):
            print(f"{tag:6s} {len(dc):3d}/{len(mc):<3d}  ← 卡数不一致")
            red += 1
            continue
        parts, bad = [], 0
        for (dt, dh), (mt, mh) in zip(dc, mc):
            dd, dtp = mh - dh, (mt - mc[0][0]) - (dt - dc[0][0])
            mark = "" if abs(dd) <= TOL and abs(dtp) <= TOL else "!"
            bad += 1 if mark else 0
            parts.append(f"{dh:5.1f}/{mh:5.1f}/{dd:+4.1f}/{dtp:+4.1f}{mark}")
        red += 1 if bad else 0
        print(f"{tag:6s} {len(dc):3d}/{len(mc):<3d}  " + "  ".join(parts))
    print(f"\n结果：{len(only) or len(SCREENS)} 屏 / {red} 红（阈值 {TOL}dp）")
    return 1 if red else 0


if __name__ == "__main__":
    sys.exit(main())
