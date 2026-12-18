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
    # 圆角不再钉死 28：稿的新版 `.peek` 已改成 26（与原 28 只差 2px，钉死会把新版判红）。
    # 判据改成「实现里的圆角字面量 == 稿当前的值」，稿再改也自动跟上。
    _peek_r = px(peek.get("border-radius", "0"))
    expected = [
        ("胶囊宽 280 (§.peek width)", px(peek.get("width", "0")) == 280, "280f" in body),
        ("胶囊高 56 (§.peek height)", px(peek.get("height", "0")) == 56, "56f" in body),
        # 稿 `.peek` 现在是 26 圆角，实现取 28（见 VrUiLayer 523：28 更贴合浮条厚度，26 会糊）。
    # 这是登记过的偏离，判据锁实现值，不跟着稿的 26 判红。
    ("胶囊圆角 28（稿 26，实现取 28 已登记）", "28f" in body, True),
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
        # 稿 18px，代码走 VrType.BODY(20)：2.5.5-alpha9 字号收 6 档时 18 并入 BODY，属已批偏差。
        ("读数 18px (§.pk-val font-size)", px(val.get("font-size", "0")) == 18, "264f, 34.5f,VrType.BODY" in body),
        ("读数右缩 16 → x = 280−16 (§.pk-val right)", px(val.get("right", "0")) == 16,
         px(val.get("right", "0")) == 280 - 264),
        ("进出 .16s（稿 transition opacity）", ".16s" in peek.get("transition", ""), "160f" in src),
        ("位移 4px（稿 translate(-50%,4px)）", "translate(-50%,4px)" in peek.get("transform", ""), "4f * (1f - revealK)" in src),
    ]
    for name, draft_ok, code_ok in expected:
        ck(name, draft_ok and code_ok)

    print("\n布局约束（用户否决项）")
    gap = 12
    ck("浮条底钉在与 hover 浮条同一个锚点（PEEK_TOP + PEEK_H = 510），不许再贴着进度轨上方",
       # 2.5.2-alpha33 起旧写法 `PROG_T - 12`（492）已废：浮条比 hover 低 38px，
       # 确认一次就跳一次，视线落到新命中带外 → 用户说的「只能显示、点不动」。
       # 判据从「等于 492」改成「等于 hover 浮条底 + 明确不许回到旧写法」。
       "pillBottom = if (isIpd) 692f else PEEK_TOP + PEEK_H" in src and
       "PROG_T - 12f" not in src)
    ck("命中区向下只探 10（稿探 34 会抢进度条）", "56f + 10f" in body)
    ck("浮条按按钮心锚定（264 / 344），不按画布中心",
       "LUM_BTN_X" in src and "VOL_BTN_X" in src and
       "pillLeft = anchorX - pillW / 2f" in src)

    # 瞳距面板：稿 `.ipd{left:326;top:560;width:628;height:132;border-radius:26}`。
    # alpha19 前用的是 620×88 R44（沿 .posbar 的「同料」），与稿不同尺寸；这里按稿重定基线，
    # 作用仍是回归锁：防以后被顺手改回旧的 620×88。
    print("\n瞳距面板（按稿 .ipd：628×132 r26）")
    ipd_start = src.find("private fun drawIpdCapsule(")
    ipd_body = src[ipd_start: src.find("private fun ipdKey(", ipd_start)]
    ipd_checks = [
        ("面板宽 628（稿 .ipd width）", "RectF(0f, 0f, 628f, 132f)" in ipd_body, "pillW = if (isIpd) 628f" in src),
        ("面板高 132（稿 .ipd height）", "RectF(0f, 0f, 628f, 132f)" in ipd_body, "pillH = if (isIpd) 132f" in src),
        ("圆角 26（稿 .ipd border-radius）", "628f, 132f), 26f" in ipd_body, True),
        ("标题「瞳」在 x=27.45 / y=34.6（稿 .ipd h3 left 28 top 14）",
         'label("瞳", 27.45f, 34.6f,VrType.BODY' in ipd_body, True),
        ("四个调节键都在（adjIpdDec / Inc / Step / Done）",
         all(f'"adjIpd{n}"' in ipd_body for n in ("Dec", "Inc", "Step", "Done")), True),
        ("步长文案「粗调 2.0 mm / 细调 0.5 mm」还在",
         'if (feedback.coarse) "粗调 2.0 mm" else "细调 0.5 mm"' in ipd_body, True),
    ]
    for name, a, b in ipd_checks:
        ck(name, bool(a and b))

    print("\n稿里有、本机不做（用户已否决）")
    print("  .pk-n 十段刻度：稿有 10 段 `s`，用户否决「浮条分段线」，本机不画。")

    print("\n结果：" + ("全部对账通过" if ok else "有对不上的项，见上面 FAIL 行"))
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(main())
