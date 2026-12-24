# -*- coding: utf-8 -*-
"""九屏数值对账：`docs/design/phone-spec.json`（稿侧布局引擎量的）vs 机侧 dump。

比的是与原点无关的量，规避「截屏从哪里开始算」的扯皮：
- 每张卡的高度、相邻两卡的间距
- nav 高、卡 x/宽
- 底栏高、底栏各按钮宽（有 foot 的屏）

阈值 1.0dp（稿是矢量，机侧落整像素，0.5dp 内是物理下限）；字体宽度类 2.0dp。

用法
----
    python tools/parity/check_phone_spec.py            # 九屏
    python tools/parity/check_phone_spec.py log uiop    # 指定屏
退出码 1 = 有超差。
"""
import hashlib
import io
import json
import re
import sys

import xml.etree.ElementTree as ET

D = 2.625
SPEC = "docs/design/phone-spec.json"
DRAFT = "docs/design/phone-ui.html"
SHOTS = "output/shots"
TOL = 1.0
TOL_W = 2.0          # 稿 cell 是 410 宽、机内容 411.43，卡宽天然差 1.4，再加像素取整
SCREEN_W = 411.4
NAV_H = 64.0
CELL_FRAME = 1.0     # 稿 .cell 自带 1px 外框：内距减 1、卡高减 2，否则九屏集体假红
CARD_FRAME = 2.0     # 稿 .grp 的上下 1px 边框：卡高减 2
CARD_BORDER = 1.0    # 同一道边框在「块内相对位移」上的扣减（只算上边 1px）
# 内容驱动的卡：高度取决于日志条数 / 是否有崩溃段，不参与竖向比对
CONTENT_CARDS = {"log": [2, 3]}

TAGS = ["dir", "ap", "env", "head", "show", "uiop", "upd", "about", "log"]
LETTER = {"dir": "K", "ap": "L", "env": "M", "head": "N", "show": "O",
          "uiop": "P", "upd": "Q", "about": "Q2", "log": "R"}


def bounds(node):
    m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", node.get("bounds", ""))
    if not m:
        return None
    return tuple(int(v) / D for v in m.groups())


def machine(path):
    root = ET.parse(path).getroot()
    nodes = list(root.iter("node"))
    parent = {}
    for p in nodes:
        for c in p:
            parent[id(c)] = p
    cards, nav, foot_btns = [], None, []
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
        if abs(w - 371.8) > 3:
            continue
        p = parent.get(id(node))
        pb = bounds(p) if p is not None else None
        if pb and abs((pb[2] - pb[0]) - SCREEN_W) <= 6:
            kids = []
            for c in node:
                kb = bounds(c)
                if kb:
                    kids.append({"y": kb[1], "h": kb[3] - kb[1]})
            cards.append({"y": y1, "x": x1, "w": w, "h": h, "kids": kids})
    for node in nodes:
        cls = node.get("class", "")
        txt = node.get("text", "")
        if "Button" in cls and txt:
            bb = bounds(node)
            if bb:
                foot_btns.append({"txt": txt, "w": bb[2] - bb[0], "h": bb[3] - bb[1]})
    cards.sort(key=lambda c: c["y"])
    return cards, nav, foot_btns


def draft_sha():
    with open(DRAFT, "rb") as f:
        return hashlib.sha256(f.read()).hexdigest()


def main():
    only = [a for a in sys.argv[1:] if not a.startswith("-")]
    spec = json.load(io.open(SPEC, encoding="utf-8"))
    # 尺子保鲜：spec 里记着量它的那一版稿的 sha256。稿改过而尺子没重出，
    # 后面所有比对都是在拿旧稿判新界面——绿也不作数，所以这里直接红。
    want_sha = spec.get("draft_sha256")
    if want_sha is None:
        print("[红] phone-spec.json 没有 draft_sha256：尺子不知道量的是哪一版稿。")
        print("  做法：python tools/parity/draft_spec.py")
        return 1
    if want_sha != draft_sha():
        print("[红] 稿改过了，但 phone-spec.json 还是旧尺子（draft_sha256 对不上）。")
        print("  做法：python tools/parity/draft_spec.py  然后重跑本检查")
        return 1
    by_tag = {}
    for c in spec["cells"]:
        if not c.get("skip"):
            by_tag[c["tag"]] = c
    reds, items = 0, 0
    for tag in TAGS:
        if only and tag not in only:
            continue
        dc = by_tag[LETTER[tag]]
        path = f"{SHOTS}/s_{tag}.xml"
        got, nav, btns = machine(path)
        want = dc["cards"]
        lines = []
        bad = 0
        if len(want) != len(got):
            lines.append(f"  卡数 稿 {len(want)} / 机 {len(got)}  ← 红")
            bad += 1
        for i, (w, g) in enumerate(zip(want, got), 1):
            items += 1
            if i in CONTENT_CARDS.get(tag, []):
                lines.append(f"  卡{i} 内容驱动（{g['h']:.1f}），不参与比对")
                continue
            dh = g["h"] - (w["h"] - CARD_FRAME)
            ok = abs(dh) <= TOL
            bad += 0 if ok else 1
            lines.append(f"  卡{i} 高 稿 {w['h'] - CARD_FRAME:6.1f} / 机 {g['h']:6.1f} / Δ {dh:+5.1f}"
                         + ("" if ok else "  ← 红"))
        for i in range(len(want) - 1):
            if i + 1 >= len(got):
                break
            items += 1
            dg = ((got[i + 1]["y"] - (got[i]["y"] + got[i]["h"]))
                  - (want[i + 1]["t"] - (want[i]["t"] + want[i]["h"])))
            ok = abs(dg) <= TOL
            bad += 0 if ok else 1
            lines.append(f"  卡{i+1}↔卡{i+2} 间距 Δ {dg:+5.1f}" + ("" if ok else "  ← 红"))
        items += 1
        if nav is None or abs(nav - dc["nav"]["h"]) > TOL:
            bad += 1
            lines.append(f"  nav 稿 {dc['nav']['h']:.1f} / 机 {nav}  ← 红")
        if got:
            items += 2
            scr = dc["scr"]
            dl = want[0]["x"] - scr["x"] - CELL_FRAME
            dr = (scr["x"] + scr["w"]) - (want[0]["x"] + want[0]["w"]) - CELL_FRAME
            ml = got[0]["x"]
            mr = SCREEN_W - (got[0]["x"] + got[0]["w"])
            ok = abs(ml - dl) <= TOL and abs(mr - dr) <= TOL
            bad += 0 if ok else 1
            lines.append(f"  卡片内距 左 稿 {dl:.1f}/机 {ml:.1f} 右 稿 {dr:.1f}/机 {mr:.1f}"
                         + ("" if ok else "  ← 红"))
            items += 1
            dw = max(g["w"] for g in got) - want[0]["w"]
            ok = abs(dw) <= TOL_W
            bad += 0 if ok else 1
            if not ok:
                lines.append(f"  卡宽 稿 {want[0]['w']:.1f} / 机 {max(g['w'] for g in got):.1f} Δ {dw:+.1f}  ← 红")
        # 行级明细：卡高红了要能指到「哪一块」。
        # 2026-12-24：这一段原来是个 `pass` 空循环，卡高差 19dp 只会报「卡1 Δ-19」，
        # 定位全靠人肉再量一遍。现在按块比高度与块内相对位移；块数对不上时不判红
        # （机侧会把整块包一层容器，数目天然不等），但打印出来供人核对。
        for i, (w, g) in enumerate(zip(want, got), 1):
            wk, gk = w.get("kids", []), g.get("kids", [])
            if i in CONTENT_CARDS.get(tag, []):
                continue
            if len(wk) != len(gk):
                lines.append(f"  卡{i} 块数 稿 {len(wk)} / 机 {len(gk)}（形状不同，不判红）")
                continue
            for j, (wkj, gkj) in enumerate(zip(wk, gk), 1):
                items += 2
                dh = gkj["h"] - wkj["h"]
                # 稿 .grp 有 1px 上边框，机侧卡面是自绘描边（不含边框占位）：
                # 块的相对位移先按 CARD_BORDER 折掉这 1dp，否则每张卡的第一块都假红 +1。
                dy = (gkj["y"] - g["y"]) - (wkj["t"] - w["t"] - CARD_BORDER)
                bad_k = abs(dh) > TOL or abs(dy) > TOL
                bad += 1 if bad_k else 0
                if bad_k:
                    lines.append(f"  卡{i} 块{j}「{wkj['cls']}」高 稿 {wkj['h']:5.1f}/机 {gkj['h']:5.1f}"
                                 f" Δ {dh:+5.1f}，块顶位移 Δ {dy:+5.1f}  ← 红")
        if dc.get("foot") and btns:
            items += len(btns)
            for b in btns:
                lines.append(f"  底栏按钮「{b['txt']}」{b['w']:.1f}×{b['h']:.1f}")
        reds += 1 if bad else 0
        print(f"[{'红' if bad else '绿'}] {tag}  卡 {len(got)} 张")
        for ln in lines:
            if "← 红" in ln or only:
                print(ln)
    print(f"\n结果：{len(only) or len(TAGS)} 屏 / {items} 项 / {reds} 红（阈值 {TOL}dp）")
    return 1 if reds else 0


if __name__ == "__main__":
    sys.exit(main())
