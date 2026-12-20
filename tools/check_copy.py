#!/usr/bin/env python3
"""文案门禁：把「口语化」变成可判定的红，而不是每轮靠谁的口味。

为什么单独一支脚本（2026-12-20）：
    手机端稿在 `4ee44d4` 做过一次去口语化（51 处），口径是「名词化状态 + 完整式动词 +
    不劝人不给建议」。但那条口径只落在 `phone-ui.html` 上：VR 侧的稿与代码继续写
    「片库是空的」「这里还没有影片」「解不了」「转头……然后别动」，而且我又在
    `bee68f6` 里把口语补回稿里 —— 因为没有任何机制记得「口径已经定过了」。
    于是文案的正确性完全依赖当轮写它的人。这支门禁把口径变成数据。

判据（全部只认 `docs/design/copy-rules.md`，不认脚本里的私有词表）：
  1) 规则文件存在，`banned` 块与 `allowed` 块都在 —— 缺任一块判红
     （把禁用词删空 = 关掉门禁，所以空表也算红）
  2) 上屏字面量不含禁用词。范围是**会显示出来的那些**：
     - Kotlin 只扫 `render/` 与 `ui/` 两个包（文案住在这儿），注释不算、日志格式串豁免
     - 资源字符串扫 `res/values*/strings.xml`（`getString()` 拿到的也是上屏文案；
       2026-12-20 之前没人扫过这里，手机上「重扫」「点一下加入」都住在这儿）
     - 设计稿只扫 UI 元素里的文本（`class` 命中 UI_COPY_CLASSES、h2/h3/h4、title），
       正文说明段落不算 —— 说明段是给人读的文档，不是上屏文案
  3) 比对前先剔掉 `allowed` 里的已批准写法，否则「添加片库」会被「加片库」误伤
  4) 每条命中打印 文件:行 与命中的词

用法：
    python tools/check_copy.py
    python tools/check_copy.py -v      # 额外打印扫描基数
"""

import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
RULES = ROOT / "docs" / "design" / "copy-rules.md"
KT_PACKAGES = ("render", "ui")
KT_ROOT = ROOT / "app" / "src" / "main" / "java" / "com" / "gazereel" / "vr"
RES_ROOT = ROOT / "app" / "src" / "main" / "res"
DRAFT_ROOT = ROOT / "docs" / "design"

CJK = re.compile(r"[\u4e00-\u9fff]")

# 承载上屏文案的 class：与各稿的 CSS 同名，不另立一套词。
UI_COPY_CLASSES = (
    "k", "k2", "t", "m", "st", "sd", "hero", "sub", "btn", "chip", "cap",
    "act", "clear", "count", "ttl", "n", "d", "v", "cmd", "link", "addrow",
    "resume", "pageno", "eyebrow", "title", "body", "hint",
)

# 日志 / 格式串：上不了屏。每一条都要能指着说「这是 log」，不许拿来夹带上屏文案。
LOG_HINTS = (
    "%s", "%d", "%f", "%.", "[perf]", "[peek]", "[adjust]",
    "轨道", "落档", "命中矩形", "绘浮条", "left=", "key=", "x=", "=",
)


def load_block(name):
    if not RULES.exists():
        return None, f"规则文件不存在：{RULES.relative_to(ROOT)}"
    text = RULES.read_text(encoding="utf-8")
    m = re.search(rf"<!-- {name}:begin -->(.*?)<!-- {name}:end -->", text, re.S)
    if not m:
        return None, f"规则文件里找不到 <!-- {name}:begin --> 标记块"
    words = [ln.strip() for ln in m.group(1).splitlines() if ln.strip()]
    if not words:
        return None, f"{name} 块是空的（把判据删空等于关掉门禁）"
    return words, None


def kotlin_literals(src):
    """字符级扫描，返回 [(行号, 字面量)]；注释里的中文不会进来。"""
    out = []
    i, n, line = 0, len(src), 1
    state = "code"
    buf = []
    start_line = 1
    while i < n:
        ch = src[i]
        nxt = src[i + 1] if i + 1 < n else ""
        if ch == "\n":
            line += 1
        if state == "code":
            if ch == "/" and nxt == "/":
                state = "line_comment"
                i += 2
                continue
            if ch == "/" and nxt == "*":
                state = "block_comment"
                i += 2
                continue
            if ch == '"':
                if src[i : i + 3] == '"""':
                    state = "raw_str"
                    buf = []
                    start_line = line
                    i += 3
                    continue
                state = "str"
                buf = []
                start_line = line
                i += 1
                continue
            i += 1
            continue
        if state == "line_comment":
            if ch == "\n":
                state = "code"
            i += 1
            continue
        if state == "block_comment":
            if ch == "*" and nxt == "/":
                state = "code"
                i += 2
                continue
            i += 1
            continue
        if state == "str":
            if ch == "\\":
                buf.append(src[i : i + 2])
                i += 2
                continue
            if ch == '"':
                out.append((start_line, "".join(buf)))
                state = "code"
                i += 1
                continue
            if ch == "\n":  # 未闭合的普通串，别把整文件吞掉
                state = "code"
                i += 1
                continue
            buf.append(ch)
            i += 1
            continue
        if state == "raw_str":
            if src[i : i + 3] == '"""':
                out.append((start_line, "".join(buf)))
                state = "code"
                i += 3
                continue
            buf.append(ch)
            i += 1
            continue
    return out


def is_log_literal(s):
    return any(h in s for h in LOG_HINTS)


def clean_html(src):
    """去掉注释 / style / script，但**保留换行数**，否则报出来的行号全错。"""

    def blank(m):
        return "\n" * m.group(0).count("\n")

    src = re.sub(r"<!--.*?-->", blank, src, flags=re.S)
    src = re.sub(r"<style\b.*?</style>", blank, src, flags=re.S | re.I)
    src = re.sub(r"<script\b.*?</script>", blank, src, flags=re.S | re.I)
    return src


def html_copy_texts(src):
    """只取 UI 元素文本：[(行号, 文本)]。"""
    clean = clean_html(src)
    out = []
    # 带 class 的元素：<div class="hero">片库</div> / <span class="k">投影模式</span>
    for m in re.finditer(r'<[a-zA-Z0-9]+\b[^>]*class="([^"]*)"[^>]*>([^<>]{1,80})</', clean):
        classes = set(re.split(r"\s+", m.group(1).strip()))
        if not classes & set(UI_COPY_CLASSES):
            continue
        text = m.group(2).strip()
        if text and CJK.search(text):
            out.append((clean.count("\n", 0, m.start(2)) + 1, text))
    # 标题：h2/h3/h4/title 永远上屏
    for m in re.finditer(r"<(h2|h3|h4|title)\b[^>]*>([^<>]{1,80})</\1>", clean, re.I):
        text = m.group(2).strip()
        if text and CJK.search(text):
            out.append((clean.count("\n", 0, m.start(2)) + 1, text))
    return out


def xml_strings(src):
    """`<string name="x">文案</string>` 的正文：[(行号, 文本)]。"""
    out = []
    for m in re.finditer(r"<string\b[^>]*>(.*?)</string>", src, re.S):
        text = m.group(1).strip()
        if text and CJK.search(text):
            out.append((src.count("\n", 0, m.start(1)) + 1, text))
    return out


def strip_allowed(text, allowed):
    for a in allowed:
        text = text.replace(a, "")
    return text


def scan(items, banned, allowed, label, hits, counter):
    for line, text in items:
        counter[0] += 1
        probe = strip_allowed(text, allowed)
        for w in banned:
            if w in probe:
                shown = text if len(text) <= 42 else text[:42] + "…"
                hits.append((label, line, shown, w))
                break


def main(argv):
    verbose = "-v" in argv
    banned, err = load_block("banned")
    if err:
        print(f"[FAIL] {err}")
        return 1
    allowed, err = load_block("allowed")
    if err:
        print(f"[FAIL] {err}")
        return 1

    print(f"文案规则：docs/design/copy-rules.md（禁用 {len(banned)} 条 · 已批准 {len(allowed)} 条）")
    hits = []
    counter = [0]

    kt_files = []
    for pkg in KT_PACKAGES:
        kt_files += sorted((KT_ROOT / pkg).glob("*.kt"))
    if not kt_files:
        print(f"[FAIL] 找不到上屏文案所在的源码包：{'/'.join(KT_PACKAGES)}")
        return 1
    for path in kt_files:
        src = path.read_text(encoding="utf-8", errors="replace")
        lits = [
            (ln, s)
            for ln, s in kotlin_literals(src)
            if CJK.search(s) and not is_log_literal(s)
        ]
        scan(lits, banned, allowed, path.relative_to(ROOT).as_posix(), hits, counter)

    res_files = sorted(RES_ROOT.glob("values*/strings.xml"))
    for path in res_files:
        src = path.read_text(encoding="utf-8", errors="replace")
        scan(xml_strings(src), banned, allowed, path.relative_to(ROOT).as_posix(), hits, counter)

    drafts = sorted(DRAFT_ROOT.glob("*.html"))
    for path in drafts:
        src = path.read_text(encoding="utf-8", errors="replace")
        scan(html_copy_texts(src), banned, allowed, path.relative_to(ROOT).as_posix(), hits, counter)

    if verbose:
        print(f"扫描基数：Kotlin {len(kt_files)} 个文件 / 资源 {len(res_files)} 个 strings.xml / "
              f"稿 {len(drafts)} 份，含中文的 UI 文案共 {counter[0]} 条")

    print()
    if not hits:
        print("[ok] 未命中禁用词")
        return 0

    print(f"命中 {len(hits)} 处：")
    for label, line, text, w in hits:
        print(f"  {label}:{line}  「{w}」  ← {text}")
    print()
    print("[FAIL] 存在口语化文案：按 docs/design/copy-rules.md 第 2 节「唯一说法表」改写，")
    print("       稿与代码同一处同一次改完，别只改一边。")
    return 1


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
