#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""说明行折叠：静态契约（2.8.3）

2.8.2 及以前，设置页的说明「折成一行」是折住了，但**点不开**：
`foldNote` 把「装上点击」放进了 `tv.post{}`，还要求 `tv.width > 0`；
而 `foldNotes(view.root)` 是在 `nav.open()` 之前跑的——那一刻六张子页全是
GONE、宽度 0，于是除当前打开的那一页外，别的页说明折着却永远展开不了
（点了没反应，全文也再看不全）。程序里现搭的说明（`mutedNote`）更是从来
没被折过：XML 的说明带 `android:tag="note"`，代码建的不带。

判据只锁「行为契约」不锁行号：
  N1 `foldNote` 里必须先装可点、再接布局回调（等页面可见再判「本来就一行」）
  N2 不许再用 `tv.measure()` 试量后读 `tv.layout`（量完不走 layout，读到的还是旧布局）
  N3 全文行数用 `StaticLayout` 按当前宽度算
  N4 `mutedNote` 建的说明同样带 NOTE_TAG
  N5 展开态跨重建保留（expandedNotes）
  N6 `showSettings` 里仍然调用 `foldNotes`
"""

import os
import re
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SRC = os.path.join(ROOT, "app/src/main/java/com/gazereel/vr/ui/SetupActivity.kt")

oks, fails = [], []


def ck(name, cond, detail=""):
    (oks if cond else fails).append(name if cond else "%s（%s）" % (name, detail))
    print(("  ok   " if cond else "  FAIL ") + name + (("  ← " + detail) if not cond and detail else ""))


def slice_fun(text, signature):
    """从函数签名处切到下一个同缩进的 `    private fun` / `    fun` 之前。"""
    i = text.find(signature)
    if i < 0:
        return ""
    j = text.find("\n    private fun ", i + len(signature))
    k = text.find("\n    fun ", i + len(signature))
    ends = [x for x in (j, k) if x > 0]
    end = min(ends) if ends else len(text)
    return text[i:end]


def strip_comments(src):
    """去掉 // 行注释与 /* */ 块注释：判据只看代码，注释里解释旧写法不算数。"""
    src = re.sub(r"/\*.*?\*/", "", src, flags=re.S)
    return "\n".join(line.split("//")[0] if "//" in line else line for line in src.split("\n"))


def main():
    if not os.path.exists(SRC):
        print("找不到 %s" % SRC)
        return 1
    text = open(SRC, encoding="utf-8").read()

    fold = strip_comments(slice_fun(text, "private fun foldNote("))
    ck("N0 foldNote 存在", bool(fold))

    # N1 可点先装、布局回调后接
    i_click = fold.find("isClickable = true")
    i_layout = fold.find("addOnGlobalLayoutListener")
    ck("N1 可点先装（isClickable 在布局回调之前）",
       0 <= i_click < i_layout, "click=%d layout=%d" % (i_click, i_layout))
    ck("N1b 没有再被 `post{}` 拖到下一帧才装",
       "tv.post" not in fold and "tv.post {" not in fold)

    # N2 不靠试量读 layout
    ck("N2 不用 tv.measure() 试量", "tv.measure(" not in fold and ".measure(" not in fold)

    # N3 StaticLayout 算行数
    ck("N3 行数用 StaticLayout 算", "StaticLayout.Builder" in text and "noteLineCount(" in text)

    # N4 mutedNote 带 NOTE_TAG
    muted = slice_fun(text, "fun mutedNote(")
    ck("N4 mutedNote 的说明带 NOTE_TAG", "tag = NOTE_TAG" in muted)

    # N5 展开态跨重建保留
    ck("N5 展开态记在 expandedNotes 里", "expandedNotes" in text and
       re.search(r"expandedNotes\.(add|remove)\(", fold) is not None)

    # N6 showSettings 里仍然折
    show = slice_fun(text, "private fun showSettings(")
    ck("N6 showSettings 仍然调用 foldNotes", "foldNotes(" in show)

    # N7~N10（2.8.6）：说明行也是可点件，得跟别的族一样补 48dp；
    # 「本来一行」关掉时必须连扩展带一起撤，否则就成了点得中但没反应的死靶区。
    settle = slice_fun(text, "private fun settleNote(")
    ck("N7 foldNote 给说明行补 48dp", "padTouchHeight(tv, true)" in fold)
    ck("N8 判成一行时撤掉扩区", "padTouchHeight(tv, false)" in settle)
    i_clear = settle.find("setOnClickListener(null)")
    i_off = settle.find("isClickable = false")
    ck("N9 先清监听再关 clickable", 0 <= i_clear < i_off,
       "setOnClickListener(null)=%d isClickable=false=%d" % (i_clear, i_off)
       + "（反过来写会自己把刚关的又打开，2.8.5 的死靶区就是这么来的）")
    ck("N10 翻页后按当前宽度重判一遍",
       "settleNotes(" in slice_fun(text, "fun open(which: Int)"))

    print("\n结果：%d 项 / %d 红" % (len(oks) + len(fails), len(fails)))
    return 0 if not fails else 1


if __name__ == "__main__":
    sys.exit(main())
