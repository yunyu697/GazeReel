#!/usr/bin/env python3
"""焦点浮条 `.peek` 的数值对账（2026-12-09）。

为什么要有它：这块浮条此前被认成稿里的 `.hud`（682×210 卡片），量了三轮全错。
现在把「稿里的数」和「代码里的数」做成一条机器判据，**不靠截图、不靠手感**：

- 期望值只从设计稿 `GazeReel-界面.html` 的 CSS 声明里读（`--draft` 可指定路径）；
- 实际值只从 `VrUiLayer.kt` 的 `drawPeekPill()` 函数体里读；
- 每一条都打印「稿选择器:属性 → 代码字面量」，缺一条就失败退出。

用法：
    python tools/check_peek_parity.py
    python tools/check_peek_parity.py --draft D:\\path\\GazeReel-界面.html
"""

import argparse
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
UI = ROOT / "app/src/main/java/com/gazereel/vr/render/VrUiLayer.kt"
# 设计稿在仓库上一级的 output/design-compare/，按仓库根推出来，不写死谁的机器。
DEFAULT_DRAFT = ROOT.parent / "output" / "design-compare" / "GazeReel-界面.html"

ok = True


def ck(name, cond, detail=""):
    global ok
    print(f"  {name:<46} {'OK' if cond else 'FAIL'}" + (f"  {detail}" if detail and not cond else ""))
    if not cond:
        ok = False


def px(value):
    """'280px' / '1.5px' / '.22s' → 数值。"""
    m = re.search(r"-?\d+(?:\.\d+)?", value)
    return float(m.group(0)) if m else None


def block(css, selector):
    """取某个选择器的声明块（只看第一处），返回 {属性: 值}。"""
    idx = css.find(selector + "{")
    if idx < 0:
        return {}
    end = css.find("}", idx)
    body = css[idx + len(selector) + 1: end]
    out = {}
    for decl in body.split(";"):
        if ":" not in decl:
            continue
        k, v = decl.split(":", 1)
        out[k.strip()] = v.strip()
    return out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--draft", default=str(DEFAULT_DRAFT))
    args = ap.parse_args()

    draft = Path(args.draft)
    if not draft.exists():
        print(f"设计稿不在：{draft}")
        return 2
    html = draft.read_text(encoding="utf-8", errors="replace")
    if ".peek{" not in html and ".peek {" not in html:
        print("设计稿里找不到 `.peek` 规则 —— 对象可能又认错了")
        return 2

    css = html
    peek = block(css, ".peek")
    trk = block(css, ".pk-trk")
    mid = block(css, ".pk-trk u")
    knob = block(css, ".pk-knob")
    val = block(css, ".pk-val")

    print("稿侧（GazeReel-界面.html）")
    for sel, decl, keys in (
        ("  .peek", peek, ("width", "height", "border-radius", "bottom")),
        ("  .pk-trk", trk, ("left", "top", "width", "height", "border-radius")),
        ("  .pk-trk u", mid, ("width", "height", "top")),
        ("  .pk-knob", knob, ("left", "top", "width", "height")),
        ("  .pk-val", val, ("right", "font-size")),
    ):
        shown = "  ".join(f"{k}={decl.get(k, '?')}" for k in keys)
        print(f"{sel:<12} {shown}")

    src = UI.read_text(encoding="utf-8")
    start = src.find("private fun drawPeekPill(")
    end = src.find("private fun drawIpdCapsule(", start)
    if start < 0 or end < 0:
        print("VrUiLayer.kt 里找不到 drawPeekPill()/drawIpdCapsule()")
        return 2
    body = src[start:end]

    print("\n数值对账")
    # 稿 `.peek` 的 bottom: calc(100% + 58px)：胶囊底 = 按钮顶 − 58。
    # 本机按用户否决「往下放」后的方案：底 = 进度轨上沿(504) − 12。
    expected = [
        ("胶囊宽 280 (§.peek width)", px(peek.get("width", "0")) == 280, "280f" in body),
        ("胶囊高 56 (§.peek height)", px(peek.get("height", "0")) == 56, "56f" in body),
        ("胶囊圆角 28 (§.peek border-radius)", px(peek.get("border-radius", "0")) == 28, "28f" in body),
        ("轨道左 16 (§.pk-trk left)", px(trk.get("left", "0")) == 16, "RectF(16f, 24f, 224f, 32f)" in body),
        ("轨道上 24 (§.pk-trk top)", px(trk.get("top", "0")) == 24, "RectF(16f, 24f, 224f, 32f)" in body),
        ("轨道长 208 (§.pk-trk width)", px(trk.get("width", "0")) == 208,
         px(trk.get("width", "0")) == 224 - 16),
        ("轨道厚 8 (§.pk-trk height)", px(trk.get("height", "0")) == 8,
         px(trk.get("height", "0")) == 32 - 24),
        ("轨道圆角 4 (§.pk-trk radius)", px(trk.get("border-radius", "0")) == 4, "4f, 4f" in body),
        ("中位线宽 1.5 (§.pk-trk u width)", px(mid.get("width", "0")) == 1.5, "0.75f" in body),
        ("中位线高 16 (§.pk-trk u height)", px(mid.get("height", "0")) == 16, "track.top + 12f" in body),
        ("中位线上移 −4 (§.pk-trk u top)", px(mid.get("top", "0")) == -4, "track.top - 4f" in body),
        ("滑块直径 20 (§.pk-knob 20×20)", px(knob.get("width", "0")) == 20, "drawCircle(knobX, knobY, 10f" in body),
        ("滑块左起 6 → 圆心 = 轨道左 (§.pk-knob left)", px(knob.get("left", "0")) == 6,
         "track.left + track.width() * fraction" in body),
        ("读数 18px (§.pk-val font-size)", px(val.get("font-size", "0")) == 18, "264f, 34.5f, 18f" in body),
        ("读数右缩 16 → x = 280−16 (§.pk-val right)", px(val.get("right", "0")) == 16,
         px(val.get("right", "0")) == 280 - 264),
        ("进出 .16s（稿 transition opacity）", ".16s" in peek.get("transition", ""), "160f" in src),
        ("位移 4px（稿 translate(-50%,4px)）", "translate(-50%,4px)" in peek.get("transform", ""), "4f * (1f - revealK)" in src),
    ]
    for name, draft_ok, code_ok in expected:
        ck(name, draft_ok and code_ok)

    print("\n布局约束（用户否决项）")
    gap = 12
    ck("胶囊底 = 进度轨上沿 504 − 12（不压进度条）",
       "PROG_T - 12f" in src and gap + 56 <= 504 - (504 - 56 - gap))
    ck("命中区向下只探 10（稿探 34 会抢进度条）", "56f + 10f" in body)
    ck("浮条按按钮心锚定（264 / 344），不按画布中心",
       "LUM_BTN_X" in src and "VOL_BTN_X" in src and
       "pillLeft = anchorX - pillW / 2f" in src)

    # 瞳距胶囊：稿里没有这个形态（稿只有 280×56 那条），尺寸是用户定的「与 .posbar 同料」，
    # 所以这里对的是**已定稿的本机规格**，作用是回归锁，防以后被顺手改小。
    print("\n瞳距胶囊（稿中无此形态，用户已定为 620×88 R44，与 .posbar 同料）")
    ipd_start = src.find("private fun drawIpdCapsule(")
    ipd_body = src[ipd_start: src.find("private fun ipdKey(", ipd_start)]
    ipd_checks = [
        ("胶囊宽 620", "RectF(0f, 0f, 620f, 88f)" in ipd_body, "pillW = if (isIpd) 620f" in src),
        ("胶囊高 88", "RectF(0f, 0f, 620f, 88f)" in ipd_body, "pillH = if (isIpd) 88f" in src),
        ("胶囊圆角 44 (.posbar radius)", "620f, 88f), 44f" in ipd_body, True),
        ("中线 cy = 44", "val cy = 44f" in ipd_body, True),
        ("轨道 80 → 354（长 274）", "RectF(80f, cy - 4f, 354f, cy + 4f)" in ipd_body, True),
        ("读数右对齐 430", 'label(feedback.detail, 430f, 50f, 18f' in ipd_body, True),
        ("四键圆心 48 / 462 / 516 / 570",
         all(f'"adjIpd{n}", {x}f, cy' in ipd_body
             for n, x in (("Dec", 48), ("Inc", 462), ("Step", 516), ("Done", 570))), True),
        ("只有步长键吃 highlight（粗调显示强调环）", "highlight = feedback.coarse" in ipd_body, True),
        ("键直径 44（半径 22）", "22f" in src[src.find("private fun ipdKey("):], True),
        ("步长键双箭头 粗调 10 / 微调 4", "gap = if (feedback.coarse) 10f else 4f" in ipd_body, True),
    ]
    for name, a, b in ipd_checks:
        ck(name, bool(a and b))

    print("\n稿里有、本机不做（用户已否决）")
    print("  .pk-n 十段刻度：稿有 10 段 `s`，用户否决「浮条分段线」，本机不画。")

    print("\n结果：" + ("全部对账通过" if ok else "有对不上的项，见上面 FAIL 行"))
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(main())
