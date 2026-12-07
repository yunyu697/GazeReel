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


def vrtheme_dark(src: str) -> str:
    """2.5.1-alpha22：中性 / 玻璃 / 浮层令牌不再是 `const val` —— 它们由
    `applyPalette()` 按明暗整表赋值（light 分支在前、dark 在后）。

    门禁要的是**暗色**这套（默认皮）。这里按行扫，不赌缩进宽度和行尾。
    """
    lines = src.replace("\r\n", "\n").split("\n")
    start = None
    for i, ln in enumerate(lines):
        if ln.strip().startswith("private fun applyPalette"):
            start = i
            break
    if start is None:
        return ""
    in_else = False
    out = []
    for ln in lines[start:]:
        if not in_else:
            if ln.strip() == "} else {":
                in_else = True
            continue
        if ln.strip() == "}":
            break
        out.append(ln)
    return "\n".join(out)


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
    "top": r"GLASS_TOP = (0x[0-9A-Fa-f]+)",
    "bottom": r"GLASS_BOTTOM = (0x[0-9A-Fa-f]+)",
    "cardLift": r"CARD_LIFT = (0x[0-9A-Fa-f]+)",
}
GLASS_DARK = vrtheme_dark(text(THEME))
for key, pattern in GLASS_RX.items():
    hit = re.search(pattern, GLASS_DARK)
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

# --- A8 图标：必须是 Lucide + ISC，且 glyph() 不再手绘、不出现 Unicode 字形
ICON_META = IMPL.get("icons", {})
ICON_LIB = ROOT / ICON_META.get("lib", "")
ok(ICON_LIB.exists(), "Icons.kt 不存在")
if ICON_LIB.exists():
    ic = text(ICON_LIB)
    ok(ICON_META.get("set", "") and ICON_META["set"] in ic,
       "Icons.kt 未标注图标集来源")
    ok(ICON_META.get("license", "") and ICON_META["license"] in ic,
       "Icons.kt 未保留许可声明（ISC 要求分发时保留）")
    ok(f'private const val BOX = {ICON_META.get("box")}f' in ic,
       f"Icons.BOX 与令牌 {ICON_META.get('box')} 不一致")
    n = len(re.findall(r'^        "([A-Z_]+)" to "', ic, re.M))
    ok(n == ICON_META.get("count"),
       f"Icons.DATA 有 {n} 条，令牌写 {ICON_META.get('count')} 条")
    layer_g = text(ROOT / "app/src/main/java/com/gazereel/vr/render/VrUiLayer.kt")
    body = re.search(r"private fun glyph\((?:.|\n)*?\n    \}\n", layer_g)
    ok(body is not None, "VrUiLayer.glyph() 未找到")
    if body:
        ok("Icons.draw(" in body.group(0), "glyph() 没有走 Icons")
        ok("Path()" not in body.group(0), "glyph() 又回退成手绘 Path")
    # 枚举里每个图标都得在 DATA 里有对应条目，否则运行时静默不画。
    for k in ("CHEVRON_LEFT", "GEAR", "POWER", "GRID", "CLOCK", "CC", "FRAME",
              "PLAY", "PAUSE", "PREV", "NEXT", "SEEK_BACK", "SEEK_FORWARD",
              "MORE", "SLIDERS", "SPEAKER", "SUN", "FILTER", "LIST", "MOON"):
        ok(f'"{k}" to "' in ic, f"图标 {k} 在 Icons.DATA 里没有路径")

# --- A9 进度条：轨道粗细、未播色、播放头直径必须与令牌一致
PROG = IMPL.get("progress", {})
layer_p = text(ROOT / "app/src/main/java/com/gazereel/vr/render/VrUiLayer.kt")
half = PROG.get("trackPx", 0) / 2
ok(f"RectF(barL, barY - {half:g}f, barR, barY + {half:g}f)" in layer_p,
   f"进度条轨道不是令牌的 {PROG.get('trackPx')}px")
ok(PROG.get("trackIdle", "") in layer_p,
   f"进度条未播色与令牌 {PROG.get('trackIdle')} 不一致")
ok(f"canvas.drawCircle(knobX, barY, {PROG.get('knobPx', 0) / 2:g}f, fill)" in layer_p,
   f"播放头直径与令牌 {PROG.get('knobPx')} 不一致")

# --- A10 玻璃背板：抓帧尺寸/节流/模糊核与令牌一致，且玻璃真的把背板画进去
BD = IMPL.get("backdrop", {})
BD_LIB = ROOT / BD.get("src", "")
ok(BD_LIB.exists(), "GlassBackdrop.kt 不存在")
if BD_LIB.exists():
    bd = text(BD_LIB)
    ok(f"const val W = {BD.get('w')}" in bd, f"GlassBackdrop.W 与令牌 {BD.get('w')} 不一致")
    ok(f"const val H = {BD.get('h')}" in bd, f"GlassBackdrop.H 与令牌 {BD.get('h')} 不一致")
    iv = BD.get("intervalFrames") or {}
    ok(f"const val INTERVAL_GPU = {iv.get('gpu')}" in bd,
       f"真机抓帧节流与令牌 {iv.get('gpu')} 不一致")
    ok(f"const val INTERVAL_SOFT = {iv.get('software')}" in bd,
       f"软件渲染抓帧节流与令牌 {iv.get('software')} 不一致")
    # 必须按渲染器分档，写死一档就是在某一类设备上必然出事
    ok("GL_RENDERER" in bd and "pickInterval" in bd,
       "抓帧节流没有按 GL_RENDERER 分档")
    ok(f"private const val CROP = {BD.get('crop')}f" in bd,
       f"取景比例与令牌 {BD.get('crop')} 不一致")
    # 模糊必须是多点平均而不是单点采样，否则「玻璃后面」还是原始画面
    ok(bd.count("texture2D(uVideo") == 5,
       f"背板模糊核不是 5 点（实际 {bd.count('texture2D(uVideo')} 次采样）")
    ok("glReadPixels" in bd, "背板没有读回像素")
    # 步长的判据是**角跨度**，不是裸的 uv 数。192×96 上 0.02 = 跨 3.8 texel、总跨度 3.6°，
    # 才是「贴着一层磨砂玻璃」的半径；0.06 在 96×48 上勉强能用（10.8°），
    # 搬到 192×96 就变成跨 12 texel / 总跨 21.6°——比控制台的高度（17.5°）还大，
    # 5 点平均退化成整块均值，网格又糊成一片雾（2026-12-05 实拍）。
    # 所以门禁卡「采样点间距落在 2°–8°」，与分辨率解耦。
    step = re.search(r"GlassTune\.step \?: ([\d.]+)f", bd)
    step_v = float(step.group(1)) if step else 0.0
    span_deg = step_v * 180.0
    ok(2.0 <= span_deg <= 8.0,
       f"背板模糊跨度 {span_deg:.1f}° 不在 2–8°（<2° 等于没模糊，>8° 退化成整块均值）")
    ok(BD.get("blur") and f"{step_v:g}" in BD.get("blur"),
       f"令牌 blur 没跟到 step {step_v:g}")
    ok("GlassTune.veil ?: VrTheme.PANEL_VEIL"
       in text(ROOT / "app/src/main/java/com/gazereel/vr/render/VrUiLayer.kt"),
       "面板 veil 没有走 GlassTune 热调回落")
    # 浮层（提示胶囊 / 失败卡 / 拒绝卡 / 「戴稳了？」/ 亮度 HUD / 定正前方 / 姿态确认 / 缓冲 / 片尾）。
    # 教训：按 `drawGlass` 的调用点去数浮层，永远数不到「压根没走玻璃」的那些 ——
    # 「戴稳了？」那屏当时就是这么漏的，而它是进 VR 看到的第一眼。
    # 现在九处全部玻璃化：胶囊 3 处、卡片 6 处；任何一处退回纯色板都算失败。
    layer_src = text(ROOT / "app/src/main/java/com/gazereel/vr/render/VrUiLayer.kt")
    # 2.5.1 起浮层统一走 sceneVeil()（分场景提亮），热调仍下沉到 VrTheme.floatVeil。
    # 两条都要在：调用点计数防漏、sceneVeil 内部必须调 floatVeil 防「分层把热调吃掉」。
    ok(layer_src.count("sceneVeil(VrTheme.PILL_VEIL)") >= 7
       and layer_src.count("sceneVeil(VrTheme.CARD_VEIL)") >= 2
       and "VrTheme.floatVeil(" in layer_src,
       "浮层底没有全部走 sceneVeil / 热调被分层吃掉（冷调 7 处 / 暖调 2 处）")
    ok("PANEL_VEIL_LIT" in layer_src and "isLitScene()" in layer_src,
       "面板没有按场景分亮度（片库/设置需要自己发亮）")
    for dead in ("0xF5161A20", "0xF5181113", "0xF016161A", "0xF216161A",
                 "0xD9101013", "0xE6161A20"):
        ok(dead not in layer_src, f"浮层还留着 {dead} 纯色板（背板白接）")
    tune_src = text(ROOT / "app/src/main/java/com/gazereel/vr/render/GlassTune.kt")
    ok("KEY_FLOAT" in tune_src and "floatAlpha" in tune_src,
       "GlassTune 没有浮层不透明度通道")
    theme_src = text(ROOT / "app/src/main/java/com/gazereel/vr/render/VrTheme.kt")
    for name, key in (("PILL_VEIL", "floatPill"), ("CARD_VEIL", "floatCard")):
        tok = IMPL.get("glass", {}).get(key, "")
        hit = re.search(rf"{name} = (0x[0-9A-Fa-f]+)", vrtheme_dark(theme_src))
        ok(hit is not None and tok and int(hit.group(1), 16) == int(tok, 16),
           f"VrTheme.{name} 与令牌 {key}={tok} 不一致")
    # 2.5.1-alpha22：明暗是第二条轴 —— 亮色分支必须在；播放页必须压回暗色。
    ok(re.search(r"if \(mode == MODE_LIGHT\) \{", theme_src) is not None,
       "VrTheme.applyPalette 没有亮色分支（明暗切不动）")
    ok("fun applyMode(id: String)" in theme_src, "VrTheme 没有 applyMode")
    ok("private set" in theme_src and "var PANEL_VEIL = " in theme_src,
       "VrTheme 令牌没有改成带 private set 的 var")
    ok("VrTheme.applyMode(" in layer_src
       and "state.overlay == VrOverlay.NONE" in layer_src,
       "VrUiLayer 没有按页压回暗色（播放页会被白玻璃压住画面）")
    # 抓帧是**整幅**抓、每面板自己裁，所以尺寸下限由「一块面板能分到多少 texel」决定：
    # 面板在 180° 画面上是 46°×17.5°，160×80 给到 41×8，是「背后还认得出网格走向」的底线。
    ok(BD.get("w") >= 160 and BD.get("h") >= 80,
       f"抓帧尺寸 {BD.get('w')}×{BD.get('h')} 太小，面板背后只剩匀色雾（下限 160×80）")
    ok(BD.get("w") == BD.get("h") * 2,
       "抓帧宽高比不是 2:1（等距柱状半幅的宽是高的两倍）")

if SHAPE.exists():
    shp2 = text(SHAPE)
    ok("backdrop: Bitmap? = null" in shp2, "VisionShape.drawGlass 没有 backdrop 参数")
    ok("canvas.drawBitmap(backdrop" in shp2, "drawGlass 没有把背板画进面板")
    # 裁切必须走「角度 → 视频 UV」，不能回到「画布比例」。差 3 倍，网格片上一眼穿帮
    # （用户原话「半透明区域的画面和视频画面对不上」，2026-12-05）。
    ok("degPerPxU" in shp2 and "videoFovDeg" in shp2,
       "drawGlass 没按角度换算背板取样区（退化回画布比例，会差 3 倍）")
    ok("0.5f + (rect.left - cxu) * cu" in shp2.replace("\n", " ")
       or "0.5f + (rect.left - cxu) * cu" in shp2,
       "drawGlass 的 u 没有绕视线中心换算")
    lift = IMPL.get("glass", {}).get("lift", "")
    hit = re.search(r"private const val LIFT = (0x[0-9A-Fa-f]+)", shp2)
    ok(hit is not None and lift and int(hit.group(1), 16) == int(lift, 16) if lift else False,
       f"VisionShape.LIFT 与令牌 {lift} 不一致")

layer_b = text(ROOT / "app/src/main/java/com/gazereel/vr/render/VrUiLayer.kt")
# 三处浮层 + 面板 + 控制台都要拿到背板，漏一处那块玻璃就退回「实底」
ok(layer_b.count("backdrop = backdrop") >= 5,
   f"只有 {layer_b.count('backdrop = backdrop')} 处玻璃接了背板，应至少 5 处")
ok("var backdrop: Bitmap? = null" in layer_b, "VrUiLayer 没有 backdrop 入口")

# --- A11 配色：控件层无彩色，且换主题必须真的换得动
# 用户的判词是「黄色很扎眼，高亮按钮可读性差」。琥珀不是对比度不够（11.59:1 过 AAA），
# 是高饱和实心大面积在暗场里像一块自发光色块。visionOS 的 material 不携带色相，
# 色相只允许来自被采样的背景 —— 所以控件层落到白，彩色只留 Warn / Danger。
PAL = IMPL.get("palette", {})
ACC = PAL.get("accent", {})
ok(PAL.get("themeId") == "vision", "令牌里的默认主题不是 vision")
theme_p = text(ROOT / "app/src/main/java/com/gazereel/vr/render/VrTheme.kt")
vm = re.search(r'"vision" -> \{(.+?)\n\s{12}\}', theme_p, re.S)
ok(vm is not None, "VrTheme.applyFor 没有 vision 分支")
if vm:
    vb = vm.group(1)
    for name in ("Accent", "AccentFill", "OnAccent", "AccentCache"):
        want = ACC.get(name, "")
        m2 = re.search(rf"{name} = (0x[0-9A-Fa-f]+)", vb)
        ok(m2 is not None and bool(want)
           and int(m2.group(1), 16) == int(want, 16),
           f"vision 主题 {name} 与令牌 {want} 不一致")
    m3 = re.search(r"Accent = 0x([0-9A-Fa-f]{8})", vb)
    ok(m3 is not None and m3.group(1)[2:4] == m3.group(1)[4:6] == m3.group(1)[6:8]
       and int(m3.group(1)[2:4], 16) >= 0xF0,
       "vision 的强调色不是无彩白（只要带色相就退回品牌色了）")
ok(not re.search(r"val Track = 0xFF555555", theme_p),
   "进度轨仍是不透明灰 #555555，不是半透明白（玻璃上会变成一条实心灰棒）")

# 默认值是三处联动，漏一处就是「换了主题但第一眼还是黄」
store = text(ROOT / "app/src/main/java/com/gazereel/vr/ui/ThemeStore.kt")
ok('const val VISION = "vision"' in store, "ThemeStore 没有 VISION")
ok("listOf(VISION," in store, "VISION 不是 ThemeStore.ids 首项（循环切换顺序错）")
ok("getString(KEY, VISION)" in store, "ThemeStore 默认值不是 VISION")
ok("else VISION" in store, "ThemeStore.set 的兜底不是 VISION")
state_src = text(ROOT / "app/src/main/java/com/gazereel/vr/ui/VrUiState.kt")
ok('val themeId: String = "vision"' in state_src, "VrUiState.themeId 默认值不是 vision")

# 快照陷阱（2026-12-05 实测真 bug）：companion object 里写 `val C_X = VrTheme.X`
# 会在类加载时把初始值拷死，applyFor 之后再改令牌，画面仍是旧色 ——
# 第一版改完重装，截图里还是黄圆按钮，原因就在这里。必须用自定义 getter。
ok(not re.search(r"private val C_\w+ = VrTheme\.", layer_b),
   "VrUiLayer 用 val 快照了 VrTheme 颜色，换主题不会生效（必须 get()）")

themes_xml = text(ROOT / "app/src/main/res/values/themes.xml")
ok('<style name="Theme.GazeReel.Vision"' in themes_xml,
   "themes.xml 缺 Theme.GazeReel.Vision（手机端会 setTheme 不到）")
vx = re.search(r'Theme\.GazeReel\.Vision"(.*?)</style>', themes_xml, re.S)
if vx:
    ok('<item name="gr_accent">#FFFFFFFF</item>' in vx.group(1),
       "主题里的 gr_accent 不是纯白")

# --- A12 向 visionOS 收敛的三条：亮度分场景 / 选中的形 / 图标形态
# 这三条来自用户判词「和 vision pro 的界面还是相差非常远」，一次做完。
theme_src = text(ROOT / "app/src/main/java/com/gazereel/vr/render/VrTheme.kt")
# 2.5.2-alpha1：底色回到设计稿 dark 的 `--winbg: rgba(30,33,40,.60)` = 0x991E2128。
# 上一版是 0xC036363C（#36363C、75% 不透明），为了压住「背后是纯黑」的观感，
# 但面板透光只剩 7%，玻璃变成实心板 —— 用户判词「那 UI 做透明的效果不就完全没有了吗」。
# 现在背后有全景，透光按设计稿给足 40%。
ok("PANEL_VEIL_LIT = 0x991E2128" in theme_src,
   "PANEL_VEIL_LIT 不是设计稿 --winbg 的 rgba(30,33,40,.60) = 0x991E2128")
ok(re.search(r"val base = if \(isLitScene\(\)\) VrTheme\.PANEL_VEIL_LIT else VrTheme\.PANEL_VEIL", layer_b) is not None,
   "panel() 没按场景选底色，片库仍是一块沉进黑底的板")

# 亮场景的判定必须以播放页为界：播放页压着画面，必须退一档。
ok(re.search(r"private fun isLitScene\(\): Boolean =\s*currentState\?\.screen != VrScreen\.PLAYER", layer_b) is not None,
   "isLitScene() 不是「非播放页即亮场景」")

# 高亮按钮的两个色：底 AccentFill、字 OnAccent。白底白字是 1:1 死角，
# 这条断言就是防它回来。
ok("VrTheme.AccentFill, 0x2EFFFFFF, 0x30000000," in layer_b,
   "高亮按钮的底不是 AccentFill（白底白字回归）")
ok("text.color = if (highlighted) VrTheme.OnAccent else C_TEXT" in layer_b,
   "高亮按钮的字色没有翻成 OnAccent")
ok(layer_src.count("SUB_ON_ACCENT") >= 2,
   "高亮按钮副标题没有用白底上的深色")

# 选中的形：不得再出现「卡左侧 5~6px 竖条」这种列表标记法。
ok("box.left + 6f, box.top + 10f, box.left + 11f" not in layer_b
   and "rect.left + 8f, rect.top + 12f, rect.left + 14f" not in layer_b,
   "选中态还在画左侧强调竖条（visionOS 靠容器变亮，不靠标记）")
ok(layer_b.count("0x18FFFFFF") >= 2,
   "选中的卡面没有提亮（白 9% 叠面）")
ok("fill.color = 0x29FFFFFF" in layer_b,
   "底栏选中项没有淡白胶囊底")

# 播放页必须有一个看得见的「回片库」入口。旧版把这件事只写在隐藏手势上
# （长按触发键 → Back），而那条说明挂在已删除的板顶状态行里，用户看不到。
ok('toolButton("tLib", "片库", toolCenters[5], Glyph.GRID, VrAction.Back)' in layer_b,
   "播放页底栏没有可见的「片库」入口（回片库只剩隐藏手势）")
ok('toolButton("tExit"' not in layer_b,
   "播放页底栏还在放「退出整机」——会误触把 VR 关掉，退出应退回片库左栏")

# 底栏标签的字体规格必须来自 visionOS 26 kit，不许自己调（2026-12-05 · alpha3）。
# kit 实测：Tab Bar [3:70967] → State=Idle [121:91558]，Label fs=19 / SF Pro Medium / ls=0。
ok('sans-serif-medium' in layer_b,
   "缺少 Medium 字重的 Paint——kit 的 tab 标签是 SF Pro Medium，不是 Regular")
ok("medium.textSize = VrTheme.LABEL" in layer_b,
   "底栏标签没有走 LABEL 字号档（kit 值 19）")
ok("canvas.drawText(name, cx, 495f, medium)" in layer_b,
   "底栏标签没有用 medium 画 / 基线不是 495")
ok("tracking = 0.4f" not in layer_b,
   "底栏标签又加回了 0.4 字距——kit 的 ls=0，加字距是自己发明的")
ok("const val LABEL = 19f" in theme_src,
   "VrTheme 没有 LABEL = 19 这一档")

# 图标形态：SF Symbols 的圆头更粗，Lucide 默认 2px 在同尺寸下显细发灰。
icons_src = text(ROOT / "app/src/main/java/com/gazereel/vr/render/Icons.kt")
ok("strokePx: Float = 2.4f" in icons_src,
   "图标默认线宽没提到 2.4（仍是 Lucide 的 2px，远看发灰）")
ok("strokeCap = Paint.Cap.ROUND" in icons_src and "strokeJoin = Paint.Join.ROUND" in icons_src,
   "图标不是圆头圆角（SF Symbols 的形态）")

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
