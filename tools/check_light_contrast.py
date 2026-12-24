# -*- coding: utf-8 -*-
"""浅色可辨性静态判据。

为什么需要这一支：界面证据（九屏成对）一直只采深色 + 界面大小 140%，
默认主题却是浅色。浅色从没被逐屏看过，于是「深色下刚好、浅色下看不见」
的写法能一路绿灯——2.7.8 的日志框小标题（muted 往页底混 30%）就是这么留下来的。

判据只认能从源码反证的写法，不判风格：

C1  `blend(gr_muted, gr_bg, r)` 的 r 必须 < 0.2。
    浅色 muted #5A6B7E 往页底 #F4F6F9 混 30% 只剩 2.67:1（WCAG 正文下限 4.5）；
    混 12% 仍有 3.5:1，视觉重量是同一档。深色下两种都合格，所以只看比例。
C2  文本色不许硬编码十六进制。浅色是白底，任何 0xFFF… 字色都会白压白；
    必须走 ?attr/gr_text / gr_muted / gr_accent / gr_err 或 onAccent 这类显式反色。
C3  `chip(...)` 的左右外边距必须来自 gapStart 参数，不许自带字面量——
    行首那颗会被顶出一个 10dp 的错位（更新源「保存」比输入框多 26px 落在这）。

每条判据都配一次自我反证（self_probe）：故意造一个错样本，判据必须报红，
否则说明判据失效——绿的判据比红的更危险。
"""
import io
import os
import re
import sys

REPO = os.path.abspath(os.path.join(os.path.dirname(os.path.abspath(__file__)), ".."))
SRC = os.path.join(REPO, "app", "src", "main", "java", "com", "gazereel", "vr")

# 文本色允许出现的令牌：显式反色或主题令牌。
TEXT_TOKENS = (
    "gr_text", "gr_muted", "gr_accent", "gr_err", "gr_deep",
    "onAccentColor(", "OnAccent", "inkOn", "ink", "rstInk", "nameColor",
    "color", "textColor", "inks[", "grColor(",
)

BLEND_RE = re.compile(r"blend\(\s*grColor\(R\.attr\.gr_muted\)\s*,\s*grColor\(R\.attr\.gr_bg\)\s*,\s*([0-9.]+)f?\s*\)")
TEXTCOLOR_HEX_RE = re.compile(r"setTextColor\(\s*0x[0-9A-Fa-f]{8}")
CHIP_MARGIN_RE = re.compile(r"marginStart\s*=\s*px\(\s*1[0-9]\s*\)")


def kt_files():
    for root, _dirs, files in os.walk(SRC):
        for name in files:
            if name.endswith(".kt"):
                yield os.path.join(root, name)


def rel(path):
    return os.path.relpath(path, REPO)


def check_blend(rows):
    """C1：muted 往页底混色的比例不得超过 0.2。"""
    for path in kt_files():
        body = io.open(path, encoding="utf-8").read()
        for m in BLEND_RE.finditer(body):
            ratio = float(m.group(1))
            line = body[: m.start()].count("\n") + 1
            if ratio >= 0.2:
                rows.append("C1 %s:%d muted 往页底混 %.2f（浅色下对比不足 3:1，收到 0.12）"
                            % (rel(path), line, ratio))


def check_text_hex(rows, waived):
    """C2：文本色不许硬编码十六进制。

    定色底（VR 失败页那种不跟明暗走的深底）允许硬编码，但必须在上文两行内
    写 `theme-ignore:` 说明理由；豁免一律打进输出，好看出有没有人拿它开后门。
    """
    for path in kt_files():
        body = io.open(path, encoding="utf-8").read()
        lines = body.splitlines()
        for m in TEXTCOLOR_HEX_RE.finditer(body):
            line = body[: m.start()].count("\n")
            window = "\n".join(lines[max(0, line - 2): line + 1])
            snippet = body[m.start():m.start() + 40].split(")")[0] + ")"
            if "theme-ignore:" in window:
                waived.append("C2 %s:%d %s（%s）" % (
                    rel(path), line + 1, "豁免", window.split("theme-ignore:")[1].split("\n")[0].strip()))
                continue
            rows.append("C2 %s:%d 文本色硬编码 %s，改走令牌" % (rel(path), line + 1, snippet))


def check_chip_margin(rows):
    """C3：chip 的外边距不许写死，必须来自 gapStart。"""
    path = os.path.join(SRC, "ui", "SetupActivity.kt")
    if not os.path.exists(path):
        rows.append("C3 找不到 SetupActivity.kt，判据失效")
        return
    body = io.open(path, encoding="utf-8").read()
    start = body.find("fun chip(")
    if start < 0:
        rows.append("C3 找不到 chip() 定义，判据失效")
        return
    end = body.find("fun ", start + 10)
    block = body[start: end if end > 0 else len(body)]
    if "gapStart" not in block:
        rows.append("C3 chip() 不再接受 gapStart，行首胶囊会重新多出外边距")
        return
    for m in CHIP_MARGIN_RE.finditer(block):
        line = body[: start + m.start()].count("\n") + 1
        rows.append("C3 %s:%d chip() 内写死 marginStart，改由 gapStart 传入" % (rel(path), line))


def self_probe():
    """每条判据都要能报红，否则判据是摆设。"""
    bad = []
    cases = []

    def probe(name, fn, sample):
        rows = []
        fn_src = sample
        # 就地跑判据的最小复现：直接对样本串跑同一条正则，确认会命中。
        if fn == "C1":
            hit = bool(BLEND_RE.search(fn_src))
        elif fn == "C2":
            hit = bool(TEXTCOLOR_HEX_RE.search(fn_src))
        else:
            hit = bool(CHIP_MARGIN_RE.search(fn_src))
        cases.append((name, hit))
        if not hit:
            bad.append("自检失败：%s 对错样本没报红" % name)

    probe("C1 混 30%", "C1", "blend(grColor(R.attr.gr_muted), grColor(R.attr.gr_bg), 0.30f)")
    probe("C2 白字", "C2", "setTextColor(0xFFFFFFFF.toInt())")
    probe("C3 写死外边距", "C3", "marginStart = px(10)")
    return bad, cases


def main():
    rows = []
    waived = []
    check_blend(rows)
    check_text_hex(rows, waived)
    check_chip_margin(rows)

    for line in waived:
        print("OK " + line)

    bad, cases = self_probe()
    for name, hit in cases:
        print("%s 自检 %s" % ("OK " if hit else "红 ", name))
    for line in bad:
        print("红 " + line)

    if rows:
        for line in rows:
            print("红 " + line)
        print("结论：浅色可辨性判据未过（%d 处）" % (len(rows) + len(bad)))
        return 1
    if bad:
        print("结论：判据自检失效（%d 条）" % len(bad))
        return 1
    print("结论：浅色可辨性判据通过")
    return 0


if __name__ == "__main__":
    sys.exit(main())
