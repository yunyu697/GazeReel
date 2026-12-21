# -*- coding: utf-8 -*-
"""九屏结构对账：稿里的「组 / 行」结构 vs 机侧 dump 的真实视图树。

为什么这么做
------------
2026-12-21 之前八屏只有骨架数值（卡高序列），没有判据，于是同类问题反复复发。
手抄 60 多个期望值也不可靠（那天连吃两次假红）。这里两侧都从**结构源**取数：

- 稿侧：`phone-ui.html` 每个 cell 里 `class="grp"` 是「组」，组内 `class` 含 `r`
  标记（也含 `r segr` 这种复合类名）的是「行」。
- 机侧：dump 的视图树里，宽 ≈371.8 且父节点宽 ≈411.4 的 `LinearLayout` 是一张卡，
  卡内 `LinearLayout` 子节点是一行。

只比两侧**模型同构**的三项：卡数、卡 x/宽、nav 高。

为什么不比行数与行高：稿里一行是 `<div class="r">`，机侧一行是 `LinearLayout`，
但异构卡（含滑块、说明、分段控件、开关行）在两侧的嵌套层级并不对应——ap 稿 1 行对机 1 行、
env 稿 5 行对机 2 行、head 稿 3 行对机 0 行，全是口径差不是缺陷（2026-12-21 第三次栽在这里）。
把不可靠的项留在判据里只会制造假红，假红多了人会开始无视门禁。
行级与数值级由逐屏 spec（`check_phone_parity.py`）负责，那一份是逐屏核过的。

唯一的结构性例外：运行日志页稿里两个 `.logbox` 不算 `.grp`，机侧是「机型卡 + 两个框」三张卡，
故 `log` 的期望卡数写死 3（见 CARD_OVERRIDE）。

用法
----
    python tools/parity/check_phone_structure.py            # 九屏全跑
    python tools/parity/check_phone_structure.py log uiop    # 只跑指定屏
"""
import io
import re
import sys

import xml.etree.ElementTree as ET

D = 2.625
SRC = "docs/design/phone-ui.html"
SHOTS = "output/shots"
NAV_H = 64
ROW_H = 56
CARD_X = 20.0
CARD_W = 372.0
SCREEN_W = 411.4
TOL = 1.0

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

ROW_RE = re.compile(r'<div class="([^"]*\br\b[^"]*)"')
# 稿侧标记与机侧视图对不上的屏：写明为什么，别让它变成一条「看不出所以然」的允许项。
CARD_OVERRIDE = {"log": 3}


def draft_structure(html, a, b):
    i = html.index(a)
    j = html.index(b, i)
    inner = html[i:j]
    inner = inner[inner.index('<div class="scr'):inner.index('<div class="cap"')]
    groups = []
    for part in inner.split('<div class="grp"')[1:]:
        cut = part.find('class="grp"') if 'class="grp"' in part else len(part)
        body = part[:cut]
        groups.append(len(ROW_RE.findall(body)))
    return groups


def bounds(node):
    m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", node.get("bounds", ""))
    return tuple(int(v) / D for v in m.groups()) if m else None


def machine_structure(path):
    root = ET.parse(path).getroot()
    nodes = list(root.iter("node"))
    parent = {}
    for p in nodes:
        for c in p:
            parent[id(c)] = p
    cards, nav = [], None
    for node in nodes:
        if not node.get("class", "").endswith("LinearLayout"):
            continue
        bb = bounds(node)
        if not bb:
            continue
        x1, y1, x2, y2 = bb
        w, h = x2 - x1, y2 - y1
        if nav is None and abs(h - NAV_H) < 2 and w > 400:
            nav = h
        if abs(w - CARD_W) > 3:
            continue
        p = parent.get(id(node))
        pb = bounds(p) if p is not None else None
        if not pb or abs((pb[2] - pb[0]) - SCREEN_W) > 6:
            continue
        rows = [c for c in node if c.get("class", "").endswith("LinearLayout")]
        cards.append({"x": x1, "w": w, "h": h, "rows": len(rows),
                      "row_h": [bounds(c)[3] - bounds(c)[1] for c in rows if bounds(c)]})
    return cards, nav


def main():
    only = [a for a in sys.argv[1:] if not a.startswith("-")]
    html = io.open(SRC, encoding="utf-8").read()
    reds = 0
    print(f"{'屏':6s} {'稿组':>4s} {'机组':>4s}  {'稿每组行数（参考）':16s} {'卡x/w':>13s} {'nav':>5s}")
    for tag, a, b in SCREENS:
        if only and tag not in only:
            continue
        want = draft_structure(html, a, b)
        try:
            cards, nav = machine_structure(f"{SHOTS}/s_{tag}.xml")
        except Exception as e:
            print(f"{tag:6s} 读不到 dump：{e}")
            reds += 1
            continue
        got = len(cards)
        expect = CARD_OVERRIDE.get(tag, len(want))
        bad = []
        if expect != got:
            bad.append("卡数")
        if cards:
            if abs(min(c["x"] for c in cards) - CARD_X) > TOL:
                bad.append("卡x")
            if abs(max(c["w"] for c in cards) - CARD_W) > TOL:
                bad.append("卡宽")
        if nav is None or abs(nav - NAV_H) > TOL:
            bad.append("nav")
        reds += 1 if bad else 0
        x_txt = (f"{min(c['x'] for c in cards):.1f}/{max(c['w'] for c in cards):.1f}"
                 if cards else "-")
        flag = "" if not bad else "  ← " + ",".join(bad)
        print(f"{tag:6s} {len(want):4d} {got:<4d}  {str(want):16s} {x_txt:>13s} "
              f"{(f'{nav:.1f}' if nav else '-'):>5s}{flag}")
    print(f"\n结果：{len(only) or len(SCREENS)} 屏 / {reds} 红（阈值 {TOL}dp）")
    return 1 if reds else 0


if __name__ == "__main__":
    sys.exit(main())
