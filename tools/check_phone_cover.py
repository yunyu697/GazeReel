# -*- coding: utf-8 -*-
"""手机 31 屏的覆盖门禁：稿里有几屏，`parity-phone-27.md` 就得有几行，且每行有归属。

为什么要有它
------------
`gate_phone.py` 之前只守 9 屏，剩下 22 屏不在任何判据里——改坏了不会红，采不到也没有声音。
把 22 屏一次性拍齐不现实，但「漏了哪几屏、为什么漏」这件事必须自己会报警：
一行都不许缺，缺的那屏要么已经成对入库（assert）、要么写明卡在哪（stage）、
要么写明代码里没有这形态（gap + TODO 编号）。

判据
----
1. 稿里的 cap 数 == 表里的行数，顺序逐行一致；
2. 归属只能是 assert / stage / gap；
3. assert 行给的反引号标签必须真的在 `gate_phone.py` 的 TAGS 里（不能表里写 assert、门禁里没有）；
4. gap 行必须带 `TODO-` 编号；
5. stage 行必须写明卡点（正文不许只写「待补」）。

用法
----
    python tools/check_phone_cover.py
"""
import io
import os
import re
import sys

REPO = os.path.abspath(os.path.join(os.path.dirname(os.path.abspath(__file__)), ".."))
HTML = os.path.join(REPO, "docs", "design", "phone-ui.html")
MD = os.path.join(REPO, "docs", "design", "parity-phone-27.md")
GATE = os.path.join(REPO, "tools", "parity", "gate_phone.py")

items = 0
reds = 0


def ck(label, cond, detail=""):
    global items, reds
    items += 1
    if cond:
        print("  ok   " + label)
    else:
        reds += 1
        print("  FAIL " + label + ("  · " + detail if detail else ""))


def anchors():
    """稿里的锚点序列。字母重复时第二次起写成 `X#2`，与 render_phone_cell 的写法一致。"""
    h = io.open(HTML, encoding="utf-8").read()
    seen = {}
    out = []
    for m in re.finditer(r"<!--\s*([A-Z]{1,2}\d?)\s*-->", h):
        a = m.group(1)
        seen[a] = seen.get(a, 0) + 1
        out.append(a if seen[a] == 1 else "%s#%d" % (a, seen[a]))
    return out


def rows():
    md = io.open(MD, encoding="utf-8").read()
    out = []
    for line in md.splitlines():
        m = re.match(r"^\|\s*(\d+)\s*\|\s*`([^`]+)`\s*\|(.*)\|\s*(assert|stage|gap)\s*\|(.*)\|\s*$", line)
        if m:
            out.append({"no": int(m.group(1)), "anchor": m.group(2).strip(),
                        "rest": m.group(3), "kind": m.group(4), "tail": m.group(5)})
    return out


def tags():
    src = io.open(GATE, encoding="utf-8").read()
    m = re.search(r"^TAGS\s*=\s*\[(.*?)\]", src, re.S | re.M)
    if not m:
        return []
    return re.findall(r'"([^"]+)"', m.group(1))


def main():
    a = anchors()
    r = rows()
    t = tags()
    print("稿锚点 %d 个 · 表 %d 行 · TAGS %d 个" % (len(a), len(r), len(t)))

    ck("表行数与稿锚点数一致", len(r) == len(a), "稿 %d / 表 %d" % (len(a), len(r)))
    ck("编号从 1 连续", [x["no"] for x in r] == list(range(1, len(r) + 1)),
       str([x["no"] for x in r][:5]))
    bad = [(i + 1, r[i]["anchor"], a[i]) for i in range(min(len(a), len(r))) if r[i]["anchor"] != a[i]]
    ck("锚点逐行对齐（含重名锚点的 #2）", not bad, str(bad[:3]))

    kinds = [x["kind"] for x in r]
    ck("归属只有 assert / stage / gap", set(kinds) <= {"assert", "stage", "gap"}, str(set(kinds)))
    ck("assert 屏数 > 0 且不超过 TAGS", 0 < kinds.count("assert") <= len(t),
       "assert %d / TAGS %d" % (kinds.count("assert"), len(t)))

    miss_tag = []
    for x in r:
        if x["kind"] != "assert":
            continue
        got = re.findall(r"`([^`]+)`", x["tail"])
        if not got or got[0] not in t:
            miss_tag.append((x["anchor"], got[:1]))
    ck("每个 assert 行给的标签都在 gate_phone TAGS 里", not miss_tag, str(miss_tag[:3]))

    gap_bad = [x["anchor"] for x in r if x["kind"] == "gap" and "TODO-" not in x["tail"]]
    ck("gap 行都写了承接的 TODO 编号", not gap_bad, str(gap_bad))

    stage_bad = [x["anchor"] for x in r if x["kind"] == "stage" and len(x["tail"].strip()) < 12]
    ck("stage 行都写明了卡点", not stage_bad, str(stage_bad))

    # assert 集合与 TAGS 双向对齐：TAGS 里有的屏必须在表里是 assert，反之亦然。
    ass = set()
    for x in r:
        if x["kind"] == "assert":
            g = re.findall(r"`([^`]+)`", x["tail"])
            if g:
                ass.add(g[0])
    ck("TAGS 里的屏都在表中登记为 assert", set(t) <= ass, str(sorted(set(t) - ass)))
    ck("表中 assert 的屏都在 TAGS 里", ass <= set(t), str(sorted(ass - set(t))))

    print("\n结果：%d 屏 · %d 项 · %d 红（assert %d / stage %d / gap %d）"
          % (len(a), items, reds, kinds.count("assert"), kinds.count("stage"), kinds.count("gap")))
    return 1 if reds else 0


if __name__ == "__main__":
    sys.exit(main())
