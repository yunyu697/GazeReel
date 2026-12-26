# -*- coding: utf-8 -*-
"""横屏四块的稿机对账（TODO-11）。

为什么不比逐像素：稿 `.scr.land` 是 900×412（比例 2.184），设备横屏 2400×1080
（比例 2.222）——稿里没有状态栏、没有系统字体基线，两张图任何逐像素差都先被
这 1.7% 的比例差撑爆，红永远是红的，改到死也不绿。真正能落成判据的是三件事：

  1. 稿侧四块渲染齐全，尺寸就是 CSS 里读到的 `.scr.land` 尺寸 ×2（不写死数字）；
  2. 机侧四页截图齐全，且与稿四块一一对应（主态 / 扫描中 / 空库 / 设置）；
  3. 稿的宽高比与设备可视区比例差 ≤3%——超过就不是同一个横屏形状，要改稿或改实现。

机侧内容留白另由 check_landscape_fit.py 管（八页、左右 20–24dp 读数）。
"""
import glob
import io
import os
import re
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import check_landscape_fit as fit          # 复用同一份可视区解析，避免两套读法

REPO = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
SRC = os.path.join(REPO, "docs", "design", "phone-ui.html")
SHOTS = os.path.join(REPO, "output", "shots")
LAND = os.path.join(SHOTS, "land")

# 稿块 → 机侧页（名字就是 capture_landscape.py 的 PAGES 名）
PAIRS = [
    ("draft_land_home.png", "home", "首屏·主态"),
    ("draft_land_scan.png", "home_scan", "首屏·重新扫描"),
    ("draft_land_empty.png", "home_empty", "首屏·空库"),
    ("draft_land_settings.png", "settings", "设置·外观"),
]

RATIO_TOL = 0.03


def css_box(sel):
    """从稿的 CSS 规则里读 `width/height`（px）。读不到就返回 None，绝不猜。"""
    html = io.open(SRC, encoding="utf-8").read()
    m = re.search(re.escape(sel) + r"\s*\{([^}]*)\}", html)
    if not m:
        return None
    body = m.group(1)
    w = re.search(r"width:\s*(\d+)px", body)
    h = re.search(r"height:\s*(\d+)px", body)
    if not w or not h:
        return None
    return int(w.group(1)), int(h.group(1))


def png_size(path):
    from PIL import Image
    return Image.open(path).size


def main():
    reds = 0

    land = css_box(".scr.land")
    if not land:
        print("红：稿里读不到 .scr.land 的 width/height")
        return 1
    print("稿读数 .scr.land = %d×%d（比例 %.3f）" % (land[0], land[1], land[0] / float(land[1])))

    bar = css_box(".landbar")
    if bar:
        print("稿读数 .landbar 高度 = %dpx（= %ddp，稿 1px 对设备 1dp）" % (bar[1], bar[1]))

    # 机侧可视区比例：拿一页真实截图解析，读不到就当红（不拿设计值顶替）
    sample = os.path.join(LAND, "home.xml")
    if not os.path.exists(sample):
        print("红：没有横屏料 output/shots/land/home.xml，先跑 capture_landscape.py")
        return 1
    box = fit.viewport(fit.load(sample))
    if not box:
        print("红：横屏料里找不到可视区")
        return 1
    dev_ratio = (box[2] - box[0]) / float(box[3] - box[1])
    print("机读数 可视区 %d×%d（比例 %.3f）" % (box[2] - box[0], box[3] - box[1], dev_ratio))

    drift = abs(land[0] / float(land[1]) - dev_ratio) / dev_ratio
    if drift > RATIO_TOL:
        print("红：稿与设备的横屏比例差 %.1f%% > %.0f%%——先修稿的形状，再谈对稿"
              % (drift * 100, RATIO_TOL * 100))
        reds += 1
    else:
        print("OK  稿与设备横屏比例差 %.1f%%（≤%.0f%%）" % (drift * 100, RATIO_TOL * 100))

    for draft, page, label in PAIRS:
        dp = os.path.join(SHOTS, draft)
        mp = os.path.join(LAND, page + ".png")
        mx = os.path.join(LAND, page + ".xml")
        if not os.path.exists(dp):
            print("红：%s 缺稿侧渲染 %s（render_phone_cell.py 900 412）" % (label, draft))
            reds += 1
            continue
        if not os.path.exists(mp) or not os.path.exists(mx):
            print("红：%s 缺机侧截图 %s.png / .xml" % (label, page))
            reds += 1
            continue
        size = png_size(dp)
        want = (land[0] * 2, land[1] * 2)          # 渲染按 2 倍像素密度出图
        if size != want:
            print("红：%s 稿图 %s 是 %d×%d，按 .scr.land 应为 %d×%d"
                  % (label, draft, size[0], size[1], want[0], want[1]))
            reds += 1
            continue
        print("OK  %-10s 稿 %d×%d ↔ 机 %s（%d B）"
              % (label, size[0], size[1], page, os.path.getsize(mp)))

    print("\n结果：%d 块 / %d 红" % (len(PAIRS), reds))
    return 1 if reds else 0


if __name__ == "__main__":
    sys.exit(main())
