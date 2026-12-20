#!/usr/bin/env python3
"""设置页版面节奏门禁 —— GazeReel。

为什么有这个脚本
----------------
设置页反复出同一类毛病，而且都不是"某个数值错了"：
  · 「重新测速」做成右对齐胶囊，胶囊顶边贴在分隔线上（上留白 0、下留白 12）；
  · 同一张卡里一行是「标题 — 值 — ›」，下一行突然变成「小字 + 半颗按钮」，语法断裂；
  · 胶囊宽度跟着文案走（"重新测速" ↔ "正在测速…"），点一下按钮自己就跳宽。
人工截图复查三次都漏过去了，因为这些是「版面语法」问题，不是数值问题。
所以把版面语法写成判据——它查的不是像素，是**装配方式**：

  R1 分隔线后面只能是行或说明段落
     `addView(dividerLine())` 的下一条 `addView(X)`：X 必须是 `row(...)`、`*Row` 行变量，
     或一段说明文字（TextView / mutedNote）；自造 LinearLayout 容器一律红。
     反证：把「重新测速」那条自造带放回去，R1 立刻红。
  R2 含胶囊的容器上下留白必须相等
     任何 `setPadding(px(a), px(b), px(c), px(d))` 所在的块里出现 `pill(`，要求 b == d。
     反证：`setPadding(px(16), px(0), px(16), px(12))` → 红。
  R3 胶囊不得贴分隔线
     含 `pill(` 的块，其前 12 行内出现 `dividerLine()` → 红。
  R4 胶囊宽度不得由文案决定
     `fun pill(...)` 的定义里必须有 `minWidth`，否则「重新测速 / 测速中…」会跳宽。
  R5 胶囊必须挂在一张有标题的卡里
     每个 `pill(` 消费点向上 60 行内必须出现 `sectionLabel(`——满页都是「小标题 + 卡」，
     没有标题的动作带等于凭空多出一种层级。

用法
  python tools/check_settings_rhythm.py
  python tools/check_settings_rhythm.py --src <另一份 SetupActivity.kt>   # 反证用
退出码 0 = 全绿；1 = 有红项（打印判据名与行号）。
"""
import os
import re
import sys

ROOT = os.path.dirname(os.path.abspath(__file__))
DEFAULT_SRC = os.path.join(
    ROOT, "..", "app", "src", "main", "java", "com", "gazereel", "vr", "ui", "SetupActivity.kt"
)

fails = []
oks = []

# 2.7.1-alpha9：按钮只剩胶囊一族（坑：`pill` 之外的 `chip` 也算胶囊，判据不能只认一个名字）。
CAP = re.compile(r"(?:pill|chip)\(")


def ck(name, ok, where=""):
    if ok:
        oks.append(name)
        print("   %-58s OK" % name)
    else:
        fails.append((name, where))
        print("   %-58s FAIL  %s" % (name, where))


def read(path):
    with open(path, "rb") as f:
        return f.read().decode("utf-8").replace("\r\n", "\n")


def arg_after(text, idx, call="addView("):
    """从 idx 处的 `addView(` 取出整段实参（括号配平）。"""
    i = text.index(call, idx) + len(call)
    depth = 1
    j = i
    while j < len(text) and depth:
        if text[j] == "(":
            depth += 1
        elif text[j] == ")":
            depth -= 1
        j += 1
    return text[i:j - 1].strip(), j


def line_of(text, idx):
    return text[:idx].count("\n") + 1


def main():
    src = DEFAULT_SRC
    if "--src" in sys.argv:
        src = sys.argv[sys.argv.index("--src") + 1]
    text = read(src)

    # ── R1 分隔线只夹在两行之间 ────────────────────────────────────────
    bad = []
    for m in re.finditer(r"addView\(dividerLine\(\)\)", text):
        arg, _ = arg_after(text, m.end())
        ok = (
            arg.startswith("row(")
            or re.match(r"^[A-Za-z_]\w*Row$", arg) is not None
            or arg.startswith("TextView(")          # 说明段落：连着两行标题的一段文字
            or arg.startswith("mutedNote(")
        ) and "LinearLayout(" not in arg
        if not ok:
            bad.append("第 %d 行 → addView(%s)" % (line_of(text, m.end()), arg.split("\n")[0][:40]))
    ck("R1 分隔线两侧都是行（不接自造容器）", not bad, "; ".join(bad[:3]))

    # ── R2 含胶囊的容器上下留白相等 ───────────────────────────────────
    bad = []
    for m in re.finditer(r"setPadding\(px\((\d+)\),\s*px\((\d+)\),\s*px\((\d+)\),\s*px\((\d+)\)\)", text):
        top, bottom = int(m.group(2)), int(m.group(4))
        window = text[m.start(): m.start() + 1200]
        prev = text[max(0, m.start() - 600): m.start()]
        if CAP.search(window) or CAP.search(prev):
            if top != bottom:
                bad.append("第 %d 行 → 上 %d / 下 %d" % (line_of(text, m.start()), top, bottom))
    ck("R2 含胶囊的容器上下留白相等", not bad, "; ".join(bad[:3]))

    # ── R3 胶囊不得贴分隔线 ──────────────────────────────────────────
    bad = []
    for m in CAP.finditer(text):
        ln = line_of(text, m.start())
        head = text[:m.start()].split("\n")[-14:]
        if any("dividerLine()" in x for x in head):
            bad.append("第 %d 行" % ln)
    ck("R3 胶囊与分隔线不同处一带", not bad, "; ".join(bad[:3]))

    # ── R4 胶囊宽度不由文案决定 ──────────────────────────────────────
    # 2.7.1-alpha9：按钮形状只剩胶囊一族，`pill` 与 `chip` 都算；每个定义都要有 minWidth。
    bad = []
    found = 0
    for m in re.finditer(r"fun (?:pill|chip)\(", text):
        found += 1
        depth = 1
        i = m.end()
        while i < len(text) and depth:
            if text[i] == "{":
                depth += 1
            elif text[i] == "}":
                depth -= 1
            i += 1
        if "minWidth" not in text[m.end():i]:
            bad.append("第 %d 行" % line_of(text, m.start()))
    ck("R4 胶囊定义里有 minWidth（不随文案跳宽）", found > 0 and not bad, "; ".join(bad[:3]))

    # ── R5 胶囊挂在一张有标题的卡里 ──────────────────────────────────
    bad = []
    for m in CAP.finditer(text):
        if "fun pill(" in text[max(0, m.start() - 12): m.start() + 9] or \
                "fun chip(" in text[max(0, m.start() - 12): m.start() + 9]:
            continue                                 # 定义本身不算消费点
        head = text[max(0, m.start() - 6000): m.start()]
        head = "\n".join(head.split("\n")[-60:])
        if "sectionLabel(" not in head:
            bad.append("第 %d 行" % line_of(text, m.start()))
    ck("R5 胶囊所在卡有 sectionLabel 标题", not bad, "; ".join(bad[:3]))

    print("\n结果：%d 项 / %d 红" % (len(oks) + len(fails), len(fails)))
    return 0 if not fails else 1


if __name__ == "__main__":
    sys.exit(main())
