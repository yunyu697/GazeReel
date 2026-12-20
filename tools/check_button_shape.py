#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""按钮形状判据：文字按钮只有一种形状——胶囊（稿 rc9）。

为什么单独一支（2026-12-21）：
稿 `phone_layout` 的 rc9 写得很清楚——「文字按钮只有一种形状：胶囊；圆角矩形只留给
输入框 / 卡片 / 导航行」。但代码里攒了三种写法：XML 里 `app:cornerRadius="13dp"` 的
进入按钮、代码里 `cornerRadius = px(11)` 的鱼眼分段、以及根本没有形状的「检查 ›」。
二十几条静态判据一条都没拦住，因为没人把「形状」当判据写下来，只当审美。

四条判据：
  B1 XML 里每个 MaterialButton 的 `app:cornerRadius` 必须等于 `layout_height / 2`。
  B2 Kotlin 里对 MaterialButton 的 `v.cornerRadius = px(N)` 必须写成 `px(H) / 2`。
  B3 胶囊工具函数（`fun chip(` / `fun pill(`）的半径必须由自身高度推出。
  B4 更新页「检查更新」那一行的动作必须是 chip，不是行尾文字 + ›。

用法：
  python tools/check_button_shape.py
  python tools/check_button_shape.py --kt <旧 SetupActivity.kt> --layout-dir <旧 layout 目录>   # 反证
退出码 0 = 全绿；1 = 有红项。
"""
import argparse
import glob
import os
import re
import sys

ROOT = os.path.dirname(os.path.abspath(__file__))
KT = os.path.join(ROOT, "..", "app", "src", "main", "java", "com", "gazereel", "vr",
                  "ui", "SetupActivity.kt")
LAYOUTS = os.path.join(ROOT, "..", "app", "src", "main", "res", "layout")

fails = []
oks = []


def ck(name, ok, where=""):
    if ok:
        oks.append(name)
        print("   %-56s OK" % name)
    else:
        fails.append((name, where))
        print("   %-56s FAIL  %s" % (name, where))


def read(path):
    with open(path, "rb") as f:
        return f.read().decode("utf-8", errors="replace").replace("\r\n", "\n")


def dp(text):
    m = re.match(r"\s*([\d.]+)dp\s*$", text)
    return float(m.group(1)) if m else None


def b1(layout_dir):
    """XML：MaterialButton 的圆角必须等于高度的一半。"""
    bad = []
    files = sorted(glob.glob(os.path.join(layout_dir, "*.xml")))
    for path in files:
        s = read(path)
        for m in re.finditer(
            r'<com\.google\.android\.material\.button\.MaterialButton(.*?)>', s, re.S
        ):
            blk = m.group(1)
            radius = re.search(r'app:cornerRadius="([^"]+)"', blk)
            if not radius:
                continue
            h = re.search(r'android:layout_height="([^"]+)"', blk)
            height = dp(h.group(1)) if h else None
            r = dp(radius.group(1))
            if height is None or r is None:
                continue
            if abs(r * 2 - height) > 1.0:
                gid = re.search(r'android:id="@\+id/(\w+)"', blk)
                bad.append("%s/%s 高 %gdp 圆角 %gdp" % (
                    os.path.basename(path), gid.group(1) if gid else "?", height, r))
    ck("B1 XML 按钮圆角 = 高度/2", not bad, "; ".join(bad[:3]))


def b2(text):
    """Kotlin：MaterialButton 的 v.cornerRadius 必须由高度推出。"""
    bad = []
    for m in re.finditer(r"v\.cornerRadius\s*=\s*([^\n]+)", text):
        expr = m.group(1).strip()
        if "/ 2" not in expr:
            bad.append("第 %d 行 → %s" % (text[:m.start()].count("\n") + 1, expr[:40]))
    ck("B2 代码里按钮圆角 = px(高)/2", not bad, "; ".join(bad[:3]))


def b3(text):
    """胶囊工具函数的半径必须由自身高度推出。"""
    bad = []
    found = 0
    for m in re.finditer(r"fun (?:pill|chip)\(", text):
        found += 1
        depth, i = 1, m.end()
        while i < len(text) and depth:
            if text[i] == "{":
                depth += 1
            elif text[i] == "}":
                depth -= 1
            i += 1
        body = text[m.end():i]
        if not re.search(r"cornerRadius\s*=\s*px\(\d+\)\s*/\s*2f?", body):
            bad.append("第 %d 行" % (text[:m.start()].count("\n") + 1))
    ck("B3 胶囊半径由高度推出", found > 0 and not bad, "; ".join(bad[:3]))


def b4(text):
    """更新页「检查更新」那一行的动作必须是 chip。"""
    stale = "row(getString(R.string.setup_update_check_row), updateChipText)" in text
    has_chip = re.search(r"val checkChip = chip\(", text) is not None
    ok = has_chip and not stale
    detail = "缺 val checkChip = chip(" if not has_chip else "仍是行尾文字 + ›"
    ck("B4 检查更新是 chip 不是行尾文字", ok, detail)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--kt", default=KT)
    ap.add_argument("--layout-dir", default=LAYOUTS)
    args = ap.parse_args()
    print("源：%s" % os.path.relpath(args.kt, ROOT))
    text = read(args.kt)
    b1(args.layout_dir)
    b2(text)
    b3(text)
    b4(text)
    print("\n结果：%d 项 / %d 红" % (len(oks) + len(fails), len(fails)))
    return 0 if not fails else 1


if __name__ == "__main__":
    sys.exit(main())
