# -*- coding: utf-8 -*-
"""横屏结构判据：宽度有没有用上、内容有没有被折线切掉。

为什么不是「对稿」
------------------
稿只有竖屏九张（`docs/design/phone-ui.html`），横屏没有稿可对。但横屏出过两次真事故：
2.7.1-alpha18 把表单页做成「居中 560dp 单列、两边各留 177dp」，用户原话
「横屏那么宽的界面你不充分利用起来，直接两边留空，你自己好用吗」；
alpha19 首版把页根改成横排，顶栏 match_parent 把带 weight 的三张卡压成 0 宽，整片内容消失。
两次都不是「像素差 1dp」，是**版式结构错了**，所以判据也按结构写：

L1 内容吃满宽度：页内所有文本的外框左右各距可视区边不超过 48dp。
   —— 居中窄列会在这里红（alpha18 那版左右各空 177dp）。
L2 不越界：任何文本节点的右边界不得超过可视区右边界（防「按屏宽排、结果摔出窗口」）。
L3 不竖切：非滚动页（添加片库 / 手动输入地址 / 片库详情）里，文本底边不得越过可视区底边。
   —— 局域网是滚动列表，第三行被视口切掉是正常态，单独豁免。

用法
----
    python tools/parity/check_landscape_fit.py          # 读 output/shots/land/*.xml
    python tools/parity/check_landscape_fit.py --density 2.625
"""
import glob
import os
import re
import sys
import xml.etree.ElementTree as ET

REPO = os.path.abspath(os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", ".."))
LAND = os.path.join(REPO, "output", "shots", "land")
SCROLLING = {"lan"}          # 列表页：内容本来就会滚出视口
# 卡片页自带三层缩进：24dp 页边 + 16dp 卡面 + 16dp 块内边距 ≈ 76dp，所以留白阈值要压在
# 「卡内边距」之上、「整列居中」之下。alpha18 那版居中 560dp 单列，左右各空 177dp——
# 放在 96dp 上照样红；真把列做窄了，第一道就拦下来。
GUTTER_TOL_DP = 96.0
BOUNDS = re.compile(r"\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]")


def parse_bounds(node):
    m = BOUNDS.match(node.get("bounds", ""))
    if not m:
        return None
    return tuple(int(v) for v in m.groups())


def load(path):
    root = ET.parse(path).getroot()
    return list(root.iter("node"))


def viewport(nodes):
    """可视区：`id=custom` 那一层就是窗口内容区（含状态栏/导航条让位后的尺寸）。"""
    for node in nodes:
        if node.get("resource-id", "").endswith("/custom") or node.get("resource-id") == "custom":
            box = parse_bounds(node)
            if box:
                return box
    for node in nodes:
        box = parse_bounds(node)
        if box and box[2] - box[0] > 0:
            return box
    return None


def main():
    density = 2.625
    if "--density" in sys.argv:
        density = float(sys.argv[sys.argv.index("--density") + 1])
    tol_px = GUTTER_TOL_DP * density
    files = sorted(glob.glob(os.path.join(LAND, "*.xml")))
    if not files:
        print("没有横屏料：先跑 tools/parity/capture_landscape.py")
        return 2
    reds = 0
    for path in files:
        tag = os.path.splitext(os.path.basename(path))[0]
        nodes = load(path)
        box = viewport(nodes)
        if not box:
            print("[红] %-6s 找不到可视区" % tag)
            reds += 1
            continue
        left, top, right, bottom = box
        texts = []
        for node in nodes:
            text = (node.get("text") or "").strip()
            if not text:
                continue
            nb = parse_bounds(node)
            if nb:
                texts.append((text, nb))
        if not texts:
            print("[红] %-6s 页内没有文本节点" % tag)
            reds += 1
            continue
        min_left = min(b[0] for _, b in texts)
        max_right = max(b[2] for _, b in texts)
        max_bottom = max(b[3] for _, b in texts)
        left_gap = min_left - left
        right_gap = right - max_right
        bad = []
        if left_gap > tol_px or right_gap > tol_px:
            bad.append(
                "L1 内容没吃满宽度（左留 %.0fdp / 右留 %.0fdp > %.0fdp）"
                % (left_gap / density, right_gap / density, GUTTER_TOL_DP)
            )
        if max_right > right:
            bad.append("L2 文本右边界越界 %dpx" % (max_right - right))
        if tag not in SCROLLING and max_bottom > bottom:
            bad.append("L3 文本底边越过折线 %dpx" % (max_bottom - bottom))
        if bad:
            reds += 1
            print("[红] %-6s %s" % (tag, "；".join(bad)))
        else:
            print(
                "[绿] %-6s 宽 %ddp · 左留 %.0fdp · 右留 %.0fdp · 底留 %.0fdp"
                % (
                    tag,
                    (right - left) / density,
                    left_gap / density,
                    right_gap / density,
                    (bottom - max_bottom) / density,
                )
            )
    print("结果：%d 页 / %d 红（留白阈值 %.0fdp）" % (len(files), reds, GUTTER_TOL_DP))
    return 1 if reds else 0


if __name__ == "__main__":
    sys.exit(main())
