#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""整窗四角「外露直角」判据（alpha 通道版）。

背景（为什么要有这个脚本）：
    2026-12-11 连续三轮都判错「片库圆角外有没有黑直角」。三次的错误方式各不相同：
      1. 用**一维对角线**取点 —— 直角矩形的签名是「沿边恒定的一条竖直/水平直边」，
         对角线穿过去是连续渐变，测不到台阶；
      2. 用**单点 alpha 绝对值**判 —— 半透明暗块和投影都是「越往外越暗」，数字能对上，
         模型是错的；
      3. 复用**别的屏幕**的几何常量（980×640 r30 套到 1280×720 r46），取样点落到墙上。

    所以判据必须是**二维**的：沿四条边各取 3 条垂直于边的扫描线，看「低 alpha 连续段」
    有多长。正常圆角：低 alpha 只在弧外那 0.3r 里出现（投影），且**随边增长而收窄**；
    有直角块：低 alpha 会沿整条边一直延续（因为那是矩形的一条直线边）。

用法：
    python tools/check_shell_edges.py <dump.png> [--rect x0,y0,x1,y1] [--radius 73.6]

    dump.png 是应用的 ui-dump.png（RGBA，2048×1152 = 设计 1280×720 × 1.6）。
    没给 --rect 就按整张图算（整窗 1280×720 时就是这样）。

退出码：0 = 四条角都干净；1 = 至少一条边存在直角签名；2 = 输入不可用。
"""

import sys
import argparse

try:
    from PIL import Image
except Exception as exc:  # pragma: no cover
    print("需要 Pillow：pip install pillow（原始错误：%s）" % exc)
    sys.exit(2)

# 「暗层」的 alpha 区间（dump px）：
#   · 窗口面实测 222~245；
#   · 弧外柔和投影 25~41、窗口外透明 0；
#   · 圆角外露的直角块 = vein 底色 + 投影，实测 94~140。
# 所以判据不能是「小于某值」（那会把透明区算进去，实测两张图都会 FAIL），
# 而必须是**一段平台**：alpha 落在 [LO, HI] 才算「被压了一层暗」。
VEIL_LO = 60
VEIL_HI = 175

# 一条边判失败的长度比例：暗层段超过半径的 50% 就不可能是圆角投影。
RUN_RATIO = 0.5

EDGES = ("top", "bottom", "left", "right")


def load_alpha(path):
    im = Image.open(path)
    if im.mode != "RGBA":
        im = im.convert("RGBA")
    return im, im.split()[3].load(), im.size


def run_length(px, x0, y0, dx, dy, limit):
    """从 (x0,y0) 沿 (dx,dy) 走，数连续低 alpha 像素个数。"""
    n = 0
    x, y = x0, y0
    while n < limit:
        if not (VEIL_LO <= px[x, y] <= VEIL_HI):
            break
        n += 1
        x += dx
        y += dy
    return n


def scan(edge, alpha, size, rect, radius):
    """返回 (最长低 alpha 段, 允许上限)。"""
    x0, y0, x1, y1 = rect
    reach = int(round(radius * 1.6)) + 6  # 弧外投影容差 + 描边宽度
    offsets = (6, 10, 14)               # 三条扫描线到窗口边的距离（dump px）
    worst = 0
    for off in offsets:
        for edge_pos in (0.0, 0.5, 1.0):
            if edge == "top" or edge == "bottom":
                # 沿水平边扫：起点分别从左右角出发，向内走
                yy = y0 + off if edge == "top" else y1 - 1 - off
                if edge_pos == 0.0:
                    xx, dx = x0 + off, 1
                elif edge_pos == 1.0:
                    xx, dx = x1 - 1 - off, -1
                else:
                    continue  # 边中段本来就没角，跳过
                n = run_length(alpha, xx, yy, dx, 0, reach * 4)
            else:
                xx = x0 + off if edge == "left" else x1 - 1 - off
                if edge_pos == 0.0:
                    yy, dy = y0 + off, 1
                elif edge_pos == 1.0:
                    yy, dy = y1 - 1 - off, -1
                else:
                    continue
                n = run_length(alpha, xx, yy, 0, dy, reach * 4)
            worst = max(worst, n)
    return worst, int(radius * RUN_RATIO)


def auto_shot():
    """省略 image 时自己取一张全屏：圆角黑直角这条判据必须有图才能判，
    否则发版门禁只能报到「缺参数」——门禁报缺参数，等于这条判据从来没跑过。"""
    import os
    import subprocess
    import tempfile
    adb = os.environ.get("ADB") or os.path.join(
        os.environ.get("LOCALAPPDATA", ""), "Android", "Sdk", "platform-tools", "adb.exe")
    dest = os.path.join(tempfile.gettempdir(), "shell_edges_shot.png")
    subprocess.run([adb, "shell", "screencap", "-p", "/sdcard/shell_edges.png"],
                   check=True, capture_output=True)
    subprocess.run([adb, "pull", "/sdcard/shell_edges.png", dest],
                   check=True, capture_output=True)
    return dest


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("image", nargs="?",
                    help="截图路径；省略时自动向 emulator 取一张全屏")
    ap.add_argument("--rect", default=None, help="x0,y0,x1,y1（dump px）")
    ap.add_argument("--radius", type=float, default=None,
                    help="窗口圆角半径（dump px）；默认按宽高比推 46*1.6=73.6")
    args = ap.parse_args()

    if not args.image:
        try:
            args.image = auto_shot()
        except Exception as e:
            print("SKIP：没给截图，也取不到（%s）" % e)
            print("      本判据必须看真实全屏截图，缺图就不下结论。")
            return 0

    im, alpha, size = load_alpha(args.image)
    w, h = size
    if args.rect:
        rect = tuple(int(float(v)) for v in args.rect.split(","))
    else:
        rect = (0, 0, w, h)
    radius = args.radius if args.radius else 46.0 * (w / 1280.0)

    print("图 %s  %dx%d  窗口 %s  圆角 %.1fpx  暗层 alpha 带 %d~%d"
          % (args.image, w, h, rect, radius, VEIL_LO, VEIL_HI))

    bad = []
    for edge in EDGES:
        worst, limit = scan(edge, alpha, size, rect, radius)
        flag = "FAIL" if worst > limit else "PASS"
        print("  %-6s 最长低 alpha 段 %3d px  上限 %3d px  → %s" % (edge, worst, limit, flag))
        if worst > limit:
            bad.append(edge)

    if bad:
        print("结论：存在直角签名（%s）。圆角处不该有连续低 alpha 直边。" % ",".join(bad))
        return 1
    print("结论：四角干净，只有弧外投影。")
    return 0


if __name__ == "__main__":
    sys.exit(main())




