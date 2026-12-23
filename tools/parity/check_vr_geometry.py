"""VR 画布几何体检（读 `output/cap_vr3.py` 落的 JSON：画布 rect + 设计 rect）。

为什么不在截图上量：画布只有 1024×576、浮层再乘 STAGE_K、落盘位图又是 ×2，
肉眼在缩放图上量出来的「差 8px」有过四次误报（海报墙间距、设置两列宽、
chips 换行对齐、播放页时间读数）。设计 rect 来自 `addHit` 的入参，是代码真值。

三类判据（每条都能落到一行可修的数）：
  EDGE  命中框出画布 / 贴边（安全框 10 设计单位）
  OVLP  两个命中框互相压（既非包含、也不在已知的模态叠放里）
  ROW   同一列带里的 chips 行（高 40±1）右缘必须一致（±4）：这条抓的是
        「同一容器里有的行收在 584、有的收在 592」那类错位

用法：python tools/parity/check_vr_geometry.py
"""
import glob
import json
import os
import sys
from itertools import combinations

CANVAS = (1024.0, 576.0)
EDGE_DU = 10.0
TOL = 4.0

# 命中框互相叠是设计意图的对：模态浮层压在下层之上、轨道与双翼、卡片与角标
NEST = (
    ("libmenu", "stack"), ("libmenu", "lib"),
    ("ovl", "lib"), ("ovl", "set"), ("ovl", "stack"), ("ovl", "rail"),
    ("cabinet", "cab"), ("cabinet", "close"), ("cabinet", "rescan"),
    ("filter", "clear"), ("filter", "close"),
    ("fmt", "clear"), ("fmt", "close"),
)


def rects(d, key):
    return [(t["id"], t["rect"]) for t in d.get(key, [])]


def area(r):
    return max(0, r[2] - r[0]) * max(0, r[3] - r[1])


def inter(a, b):
    return [max(a[0], b[0]), max(a[1], b[1]), min(a[2], b[2]), min(a[3], b[3])]


def nested(a, b):
    return (a[0] <= b[0] and a[1] <= b[1] and a[2] >= b[2] and a[3] >= b[3]) or \
           (b[0] <= a[0] and b[1] <= a[1] and b[2] >= a[2] and b[3] >= a[3])


def known(i, j):
    # id 里有 libMenu: 也有小写 libmenu 前缀表项，比较前统一小写，别让大小写吃掉豁免
    i, j = i.lower(), j.lower()
    return any((i.startswith(p) and j.startswith(q)) or (j.startswith(p) and i.startswith(q))
               for p, q in NEST)


def check(path):
    d = json.load(open(path, encoding="utf-8"))
    W, H = CANVAS
    out = []

    # 画布坐标交给 EDGE：设计坐标各自有自己的页面框，没有统一边界可比
    for i, r in rects(d, "targets"):
        cx = [r[0], r[1], r[2], r[3]]            # TGT 的 rect 已经是画布 px，不要再 ÷2
        if cx[0] < 0 or cx[1] < 0 or cx[2] > W or cx[3] > H:
            out.append(f"EDGE {i:26s} 出画布 {[round(v) for v in cx]}")
            continue
        m = min(cx[0], cx[1], W - cx[2], H - cx[3]) / 0.8          # 画布 → 设计单位
        if m < EDGE_DU:
            out.append(f"EDGE {i:26s} 内距 {m:.1f}du")

    dr = rects(d, "design")
    for (i, a), (j, b) in combinations(dr, 2):
        if known(i, j) or nested(a, b):
            continue
        n = inter(a, b)
        ia = area(n)
        if ia > 0 and ia > 0.2 * min(area(a), area(b)):
            out.append(f"OVLP {i} × {j}  {ia:.0f}du² 重叠")

    # 列带聚类：x 区间有交、高 40±1 的 chips 行，右缘必须一致
    chips = [(i, r) for i, r in dr if abs((r[3] - r[1]) - 40) <= 1]
    seen = set()
    for i, a in chips:
        band = [(j, b) for j, b in chips
                if min(a[2], b[2]) - max(a[0], b[0]) > 0 and abs(b[1] - a[1]) > 2]
        if len(band) < 2:
            continue
        rights = sorted({round(b[2], 1) for _, b in band} | {round(a[2], 1)})
        key = (round(a[0], 1), round(a[1], 1))
        if key in seen:
            continue
        seen.add(key)
        if rights[-1] - rights[0] > TOL:
            out.append("ROW  y=%-6.1f 列带右缘不一 %s  [%s]" % (
                a[1], rights, ", ".join(j.split(":")[0] for j, _ in band[:6])))
    # 弹层必须排在目标表最前面：命中取「第一个包含落点的」，表序就是命中优先级。
    # 片库的排序/场景弹层画在卡片之后，若它排在卡片后面，压在弹层底下的那张卡
    # 会先匹配 —— 弹层右半截表现为「点了没反应 / 点出一张卡」（alpha22 修）。
    ids = [i for i, _ in rects(d, "targets")]
    menu = [n for n, i in enumerate(ids) if i.startswith("libMenu:")]
    rest = [n for n, i in enumerate(ids) if i.startswith("stack:")]
    if menu and rest and max(menu) > min(rest):
        out.append(f"ORDER 弹层排在卡片之后 menu={menu} stack={rest[:3]}")

    return d["page"], out


def main():
    root = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "..", "output", "shots", "vr")
    files = sorted(glob.glob(os.path.join(root, "*.json")))
    if not files:
        print("没有命中 JSON，先跑 output/cap_vr3.py")
        return 2
    total = 0
    for f in files:
        page, res = check(f)
        print(f"{page:16s} {'OK' if not res else str(len(res)) + ' 项'}")
        for line in res:
            print("   " + line)
        total += len(res)
    print(f"\n合计 {total} 项 / {len(files)} 页")
    return 0


if __name__ == "__main__":
    sys.exit(main())
