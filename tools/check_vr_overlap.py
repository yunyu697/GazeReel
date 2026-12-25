# -*- coding: utf-8 -*-
"""命中区自我重叠检查：读 ui-dump.json（debug 包 dumpui 产物），任两个命中矩形不许相交。

为什么需要它：2.9.6 外观页「明暗」那组段选被算到「主题」上（用户截图就是重叠），
而当时所有静态门禁都是绿的 —— 静态门禁只能判「宽怎么算的」，判不出「算出来的结果是
不是压在别人身上」。dump 里有每枚控件的真实矩形，重叠是可直接判定的。

用法：
    python tools/check_vr_overlap.py <a.json> [b.json ...]
    python tools/check_vr_overlap.py --tolerance 0.5 <a.json>

退出码 0 = 无重叠；1 = 有重叠（逐对打印）。
"""
import json
import sys


def load(path):
    with open(path, "r", encoding="utf-8") as f:
        rows = json.load(f)
    return [(r["id"], float(r["l"]), float(r["t"]), float(r["r"]), float(r["b"])) for r in rows]


def overlaps(a, b, tol):
    ax1, ay1, ax2, ay2 = a[1], a[2], a[3], a[4]
    bx1, by1, bx2, by2 = b[1], b[2], b[3], b[4]
    ix = min(ax2, bx2) - max(ax1, bx1)
    iy = min(ay2, by2) - max(ay1, by1)
    return ix > tol and iy > tol, ix, iy


def main(argv):
    tol = 0.5
    if "--tolerance" in argv:
        i = argv.index("--tolerance")
        tol = float(argv[i + 1])
        argv = argv[:i] + argv[i + 2:]
    paths = [a for a in argv[1:] if not a.startswith("-")]
    if not paths:
        # 无 dump 时**不算失败**：这个判据的数据源是设备产物，发版机上不一定有。
        # 给的是「有产物就必须过」——取证时手动跑，release 批量扫 check_*.py 时安静跳过。
        print("SKIP  check_vr_overlap（未给 ui-dump.json；取证时手动指定）")
        return 0
    bad = 0
    for p in paths:
        rows = load(p)
        hits = 0
        for i in range(len(rows)):
            for j in range(i + 1, len(rows)):
                hit, ix, iy = overlaps(rows[i], rows[j], tol)
                if hit:
                    hits += 1
                    bad += 1
                    print("  重叠 {0} × {1}  交叠 {2:.1f}×{3:.1f}".format(
                        rows[i][0], rows[j][0], ix, iy))
        print("{0}  {1} 项命中区，重叠 {2} 对".format(
            "OK  " if hits == 0 else "FAIL", len(rows), hits))
    return 0 if bad == 0 else 1


if __name__ == "__main__":
    sys.exit(main(sys.argv))
