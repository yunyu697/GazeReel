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

2026-12-21 修两处误判（发版门禁在 alpha12 被这两类挡住，红的是判据不是包）
--------------------------------------------------------------------------
  ① 注释参与匹配。判据只该看装配代码，但源码里到处是「胶囊 chip」这类说明，
     R2 于是把 `updatePage.setPadding(20,10,20,24)`（页级上下留白，与胶囊无关）
     判成「含胶囊的容器上下不等」。现在扫描前先把 `//` 与 `/* */` 挖成空白
     （保留换行，行号不变），判据只看代码。
  ② 名字撞车。开关的轨道 drawable 也叫 `pill(color)`，R4/R5 把它当按钮胶囊，
     于是「没有 minWidth / 不在有标题的卡里」。那份 drawable 已改名 `trackShape`；
     R5 同时承认 `row(` —— 设置页的卡既有 `sectionLabel` 打的标题，也有
     「标题 — 值 — 动作」的行标题，两者都是标题，不该只认前者。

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
# 「容器里真的加了胶囊」才算胶囊容器：addView(chip(...)) / addView(checkChip) 这类。
CAP_ADD = re.compile(r"addView\(\s*(?:pill|chip)\s*\(|addView\(\s*\w*[Cc]hip\b")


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


def strip_comments(src):
    """把注释挖成空白（保留换行，行号与列宽都不变）。

    判据只该看装配代码：源码里「胶囊 chip」这类中文说明会被 CAP 匹配，
    把无关的 setPadding 判成「含胶囊的容器」（alpha12 发版就是这么被挡的）。

    必须按字符扫，不能用正则：字符串里的 `"https://…"` 会被 `//` 规则咬掉半截引号，
    后面的括号配对全乱（R1 会误报）。
    """
    out = []
    i, n = 0, len(src)
    state = None            # None / 'line' / 'block' / 'str' / 'char'
    while i < n:
        c = src[i]
        nxt = src[i + 1] if i + 1 < n else ""
        if state is None:
            if c == "/" and nxt == "/":
                state = "line"; out.append("  "); i += 2; continue
            if c == "/" and nxt == "*":
                state = "block"; out.append("  "); i += 2; continue
            if c == '"':
                state = "str"
            elif c == "'":
                state = "char"
            out.append(c); i += 1; continue
        if state == "line":
            if c == "\n":
                state = None; out.append(c)
            else:
                out.append(" ")
            i += 1; continue
        if state == "block":
            if c == "*" and nxt == "/":
                state = None; out.append("  "); i += 2; continue
            out.append("\n" if c == "\n" else " "); i += 1; continue
        # 字符串 / 字符字面量：原样保留，只处理转义与收尾
        out.append(c)
        if c == "\\" and i + 1 < n:
            out.append(src[i + 1]); i += 2; continue
        if (state == "str" and c == '"') or (state == "char" and c == "'"):
            state = None
        i += 1
    return "".join(out)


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
    text = strip_comments(read(src))

    # ── R1 分隔线只夹在两行之间 ────────────────────────────────────────
    bad = []
    for m in re.finditer(r"addView\(dividerLine\(\)\)", text):
        arg, _ = arg_after(text, m.end())
        arg = arg.lstrip()                          # `addView(` 后换行再写 `row(` 也是同一行
        ok = (
            arg.startswith("row(")
            or re.match(r"^[A-Za-z_]\w*Row\b", arg) is not None
            or arg.startswith("TextView(")          # 说明段落：连着两行标题的一段文字
            or arg.startswith("mutedNote(")
        ) and "LinearLayout(" not in arg
        if not ok:
            bad.append("第 %d 行 → addView(%s)" % (line_of(text, m.end()), arg.split("\n")[0][:40]))
    ck("R1 分隔线两侧都是行（不接自造容器）", not bad, "; ".join(bad[:3]))

    # ── R2 含胶囊的容器上下留白相等 ───────────────────────────────────
    # 「含」= 这个容器里 addView 了胶囊，不是「附近出现过 chip( 这个字」：
    # 页级 setPadding（更新页 上 10 / 下 24，上顶导航、下留呼吸）旁边就是胶囊
    # 工厂的定义，按字符窗口判会把它算成胶囊容器（alpha12 就是这么误红的）。
    bad = []
    for m in re.finditer(r"setPadding\(px\((\d+)\),\s*px\((\d+)\),\s*px\((\d+)\),\s*px\((\d+)\)\)", text):
        top, bottom = int(m.group(2)), int(m.group(4))
        window = text[m.start(): m.start() + 1200]
        prev = text[max(0, m.start() - 600): m.start()]
        if CAP_ADD.search(window) or CAP_ADD.search(prev):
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
        # 标题有三种写法都算：`sectionLabel(...)` 打的小标题卡、`row(...)` 的
        # 「标题 — 值 — 动作」行标题（更新页的状态卡就是后者，稿 Q/V/W），以及
        # 自造的两行行容器——它把行名 TextView 标成 `tag = TAG_TYPED`（「已在代码里
        # 按稿排好的字：行名 / 读数 / 箭头」），更新页卡 1 的「检查更新 / 版本线 + chip」
        # 就是这一型（稿 Q 卡 1 是 `<div class="r">` 两行，没有小节标题）。
        if ("sectionLabel(" not in head and "row(" not in head
                and "tag = TAG_TYPED" not in head):
            bad.append("第 %d 行" % line_of(text, m.start()))
    ck("R5 胶囊所在卡有标题（sectionLabel / 行标题）", not bad, "; ".join(bad[:3]))

    print("\n结果：%d 项 / %d 红" % (len(oks) + len(fails), len(fails)))
    return 0 if not fails else 1


if __name__ == "__main__":
    sys.exit(main())
