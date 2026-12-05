#!/usr/bin/env python3
"""visionOS 皮肤令牌校验（DPP §7.2 + 本皮肤合同 §2/§3）。

两类判据分开算：
  A. 令牌自身（现在就能过）：换算一致、kit 登记齐全、结构与出处齐全
  B. 与实现比对（现在必然不通，只报告，不计失败）：VrTheme / UiGrid 的现值 vs 令牌

退出码：A 类有失败 -> 1；否则 0（B 类差异作为迁移清单打印）。
"""

import json
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
TOKENS = ROOT / "design/visionos/tokens.json"
THEME = ROOT / "app/src/main/java/com/gazereel/vr/render/VrTheme.kt"
GRID = ROOT / "app/src/main/java/com/gazereel/vr/render/UiGrid.kt"

CHECKS = 0
FAILS = []


def ok(cond, message):
    global CHECKS
    CHECKS += 1
    if not cond:
        FAILS.append(message)


def text(path):
    return path.read_text(encoding="utf-8")


data = json.loads(text(TOKENS))

# --- A1 kit 登记四项（DPP §7.2 强制项）
kit = data.get("kit", {})
for field in ("name", "version", "source", "file"):
    ok(bool(kit.get(field)), f"kit 登记缺 {field}")
ok(bool(kit.get("pagesRead")), "kit 缺 pagesRead（取值组件名）")

# --- A2 换算一致：pxPerPt 由两端实数推出，不是手填
m = data["mapping"]
expect_ratio = m["ourPanelPx"][0] / m["referenceWindowPt"][0]
ok(abs(m["pxPerPt"] - expect_ratio) < 0.0005,
   f"pxPerPt {m['pxPerPt']} 与 824/1280={expect_ratio:.5f} 不一致")

# --- A3 每档字号：px = pt × ratio，且四种字段齐全
for name, t in data["typography"].items():
    for field in ("sizePt", "linePt", "sizePx", "linePx", "src"):
        ok(field in t, f"typography.{name} 缺 {field}")
    if "sizePt" in t and "sizePx" in t:
        ok(abs(t["sizePx"] - t["sizePt"] * m["pxPerPt"]) <= 0.15,
           f"typography.{name} sizePx {t['sizePx']} 与 {t['sizePt']}pt 换算不符")
    if "linePt" in t and "linePx" in t:
        ok(abs(t["linePx"] - t["linePt"] * m["pxPerPt"]) <= 0.15,
           f"typography.{name} linePx {t['linePx']} 与 {t['linePt']}pt 换算不符")

# --- A4 每个材质层必须是合法颜色或已知标签
LAYER = re.compile(r"^rgba\(\d+,\d+,\d+,0?\.\d+\)$")
for name, mat in data["materials"].items():
    if name == "cornerSmoothing":
        continue
    for layer in mat.get("layers", []):
        ok(layer == "radial-gradient" or bool(LAYER.match(layer)),
           f"materials.{name} 层格式异常：{layer}")

# --- A5 A 档形状：VrTheme 圆角必须等于 implementation.radius（改一处就要同步一处）
IMPL = data.get("implementation", {})
RADIUS_RX = {
    "panelPx": r"const val R_PANEL = ([\d.]+)f",
    "cardPx": r"const val R_CARD = ([\d.]+)f",
    "buttonPx": r"const val R_BUTTON = ([\d.]+)f",
}
for key, pattern in RADIUS_RX.items():
    hit = re.search(pattern, text(THEME))
    want = IMPL.get("radius", {}).get(key)
    if hit is None or want is None:
        ok(False, f"implementation.radius.{key} 与 VrTheme 读不到")
        continue
    ok(abs(float(hit.group(1)) - float(want)) < 0.01,
       f"VrTheme.{key} = {hit.group(1)} 与令牌 {want} 不一致")

# --- A6 A 档玻璃分层：三个十六进制常量必须与令牌逐位相同
GLASS_RX = {
    "top": r"const val GLASS_TOP = (0x[0-9A-Fa-f]+)",
    "bottom": r"const val GLASS_BOTTOM = (0x[0-9A-Fa-f]+)",
    "cardLift": r"const val CARD_LIFT = (0x[0-9A-Fa-f]+)",
}
for key, pattern in GLASS_RX.items():
    hit = re.search(pattern, text(THEME))
    want = IMPL.get("glass", {}).get(key)
    if hit is None or want is None:
        ok(False, f"implementation.glass.{key} 与 VrTheme 读不到")
        continue
    ok(int(hit.group(1), 16) == int(want, 16),
       f"VrTheme.{key} = {hit.group(1)} 与令牌 {want} 不一致")

# --- A7 形状库存在，且三个组件确实走 VisionShape，没有回退到正圆弧
SHAPE = ROOT / IMPL.get("shapeLib", "")
ok(SHAPE.exists(), "VisionShape.kt 不存在")
if SHAPE.exists():
    shp = text(SHAPE)
    for key, pattern in (("extend", r"const val EXTEND = ([\d.]+)f"),
                         ("ctrl", r"const val CTRL = ([\d.]+)f")):
        hit = re.search(pattern, shp)
        want = IMPL.get("shapeApprox", {}).get(key)
        ok(hit is not None and want is not None and abs(float(hit.group(1)) - float(want)) < 0.001,
           f"VisionShape.{key} 与令牌 {want} 不一致")
    layer = text(ROOT / "app/src/main/java/com/gazereel/vr/render/VrUiLayer.kt")
    # 只禁止「同一 rect + 同一圆角」回退到正圆弧；开关这类药丸形仍可用 drawRoundRect。
    RADIUS_OF = {"panel": "R_PANEL", "settingCard": "R_CARD", "button": "R_BUTTON"}
    for fn in ("panel", "settingCard", "button"):
        body = re.search(
            rf"private fun {fn}\((?:.|\n)*?\n    \}}\n", layer
        )
        ok(body is not None, f"VrUiLayer.{fn}() 未找到")
        if body:
            src = body.group(0)
            ok("VisionShape.draw" in src,
               f"VrUiLayer.{fn}() 没有走 VisionShape")
            ok(f"drawRoundRect(rect, VrTheme.{RADIUS_OF[fn]}" not in src,
               f"VrUiLayer.{fn}() 仍用正圆弧画卡片本体")

# --- B 与实现比对（只报告）
def grab(path, pattern, label):
    if not path.exists():
        return None
    hit = re.search(pattern, text(path))
    return float(hit.group(1)) if hit else None


impl = {
    "body": grab(THEME, r"val BODY\s*=\s*([\d.]+)f", "BODY"),
    "title": grab(THEME, r"val TITLE\s*=\s*([\d.]+)f", "TITLE"),
    "row": grab(GRID, r"val H_ROW\s*=\s*([\d.]+)f", "H_ROW"),
}

print("== visionOS 令牌校验 ==")
print(f"kit: {kit.get('name')} / {kit.get('version')}")
print(f"换算: 1pt = {m['pxPerPt']}px = {m['degPerPt']}deg")

targets = {"body": data["typography"]["body"]["sizePx"], "title": data["typography"]["title1"]["sizePx"]}
print("\n-- 迁移对照（令牌 vs 现值，仅报告）")
for key, now in impl.items():
    want = targets.get(key, data["controls"]["listRow"]["regularPx"] if key == "row" else None)
    if now is None or want is None:
        print(f"  {key}: 读不到实现值，跳过")
        continue
    print(f"  {key}: 现值 {now} / 令牌 {want} / 差 {now - want:+.1f} ({(now / want - 1) * 100:+.0f}%)")

print(f"\nA 类断言 {CHECKS} 项，失败 {len(FAILS)} 项")
for f in FAILS:
    print("  FAIL", f)
print("结论：", "令牌自洽" if not FAILS else "令牌不自洽")
print("状态：pending-baseline（无定稿设计 HTML，未接 P6 门禁）")
sys.exit(1 if FAILS else 0)
