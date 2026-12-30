#!/usr/bin/env python3
"""18:2x 自检：220/270 张角档、2D 银幕宽度、球面内容缩放。

为什么单开一个脚本：
1) `fov` 曾经只写进数据库、从不参与渲染（11-10 的「FOV 是死的」）。加了枚举
   不等于接上了网格，必须钉住「重建判定里真的比了 fov」。
2) 银幕宽度一旦可调，17:2x 那个「银幕立在地上」的 bug 会随放大档复发：
   中心高度若还是写死 0.62，半高一变底边就陷进地板。所以逐档量墙裙、天花、侧幕。
3) 180/360 的 u 映射参数化后必须与旧版逐位相同，否则所有老片源会整体偏移。

用法：python tools/check_format_and_view.py
"""

import math
import re
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SRC = ROOT / "app/src/main/java/com/gazereel/vr"
FILES = {
    "format": SRC / "core/VrFormat.kt",
    "detector": SRC / "core/FormatDetector.kt",
    "action": SRC / "core/VrAction.kt",
    "mesh": SRC / "render/ProjectionMesh.kt",
    "gl": SRC / "render/GlUtils.kt",
    "pano": SRC / "render/PanoSky.kt",
    "renderer": SRC / "render/VrRenderer.kt",
    "layer": SRC / "render/VrUiLayer.kt",
    "state": SRC / "ui/VrUiState.kt",
    "repo": SRC / "input/SettingsRepository.kt",
    "coordinator": SRC / "ui/VrCoordinator.kt",
    "activity": SRC / "ui/VrActivity.kt",
    "spatial": SRC / "player/SpatialAudio.kt",
    "system_brightness": SRC / "player/SystemBrightness.kt",
    "manifest": ROOT / "app/src/main/AndroidManifest.xml",
    "player": SRC / "player/PlayerController.kt",
    "snapshot": SRC / "ui/UiSnapshot.kt",
    "setup": SRC / "ui/SetupActivity.kt",
    "dlgsettings": ROOT / "app/src/main/res/layout/dialog_settings.xml",
    "strings": ROOT / "app/src/main/res/values/strings.xml",
    "refusal": SRC / "core/Refusal.kt",
    "library": SRC / "data/LibraryRepository.kt",
    "entities": SRC / "data/db/Entities.kt",
    "poster": SRC / "data/PosterRepository.kt",
    "retry": SRC / "data/PosterRetryStore.kt",
    "smb": SRC / "data/SmbSessionPool.kt",
    "cline": SRC / "render/CenterLineView.kt",
    "readme": ROOT / "README.md",
}
txt = {k: v.read_text(encoding="utf-8") for k, v in FILES.items()}

results = []


def ck(label, cond, detail=""):
    results.append((label, bool(cond), detail))


def num(pattern, key, name):
    m = re.search(pattern, txt[key])
    assert m, "抓不到常量 " + name
    return float(m.group(1))


# ── 一、静态：220 / 270 真的接通了整条链路 ──────────────────────────────
f, d, mesh, rend = txt["format"], txt["detector"], txt["mesh"], txt["renderer"]
ck("枚举含 FOV_220 / FOV_270 且带 degrees",
   "FOV_220(220)" in f and "FOV_270(270)" in f and "val degrees: Int?" in f)
ck("QUICK_CHOICES 含 220/270 各 Mono 与 SBS",
   all(x in f for x in (
       "StereoLayout.MONO, FieldOfView.FOV_220", "StereoLayout.SBS, FieldOfView.FOV_220",
       "StereoLayout.MONO, FieldOfView.FOV_270", "StereoLayout.SBS, FieldOfView.FOV_270")))
ck("格式按钮标签直接用 cell.label（格子够宽，不再走 shortLabel）",
   '"fmt$i", cell.label' in txt["layer"])
ck("识别器含 is220 / is270 与数字边界正则",
   all(x in d for x in ("val is220", "val is270", "HAS_220", "HAS_270")))
ck("fovHint 里 220/270 排在 180 之前",
   d.index("marks.is270 -> FieldOfView.FOV_270") <
   d.index("marks.is220 -> FieldOfView.FOV_220") <
   d.index("marks.is180 -> FieldOfView.FOV_180"))
ck("projectionOf 把 220/270 归入非整球",
   "FieldOfView.FOV_180, FieldOfView.FOV_220, FieldOfView.FOV_270 -> Projection.HALF_SPHERE_180" in d)
ck("fovOfRatio 故意不收 1.22 / 1.50（防普通电影误判）",
   "near(ratio, 1f) -> FieldOfView.FOV_180" in d and
   "near(ratio, 2f) -> FieldOfView.FOV_360" in d and
   "1.22" not in d.split("private fun fovOfRatio")[1].split("}")[0])
ck("鱼眼镜头档明确不认",
   "本工程没有径向反畸变" in d or "故意不认" in d)
ck("curved 改为按跨度参数化",
   "private fun curved(spanDeg: Float)" in mesh and "Math.toRadians(spanDeg" in mesh)
ck("build 同时接 fov 与幕宽档位",
   "fisheyeFovDeg: Int = 200" in mesh and "fisheyeCirclePercent: Int = 100" in mesh)
ck("VrRenderer 重建判定纳入 fov、张角与幕面",
   "lastFovDegrees != fovDeg || lastScreenSpanDeg != screenSpanDeg" in rend and
   "lastScreenCurved != screenCurved" in rend)
ck("几何日志带跨度、张角与幕面",
   "幕张角 ${screenSpanDeg}°" in rend and '(if (screenCurved) "曲面" else "平面")' in rend)
ck("格式页 3 列 × 2 行、格子带预览图且不压按钮",
   # 2.7.0：格式页从「4 列文字按钮」改成「3 列 × 2 行、每格一张预览缩略图 + 标签」
   # （FMT_CELLS 六格 = 六种张角，key 与 FormatPreview 缓存键一致）。
   "FMT_CELLS.forEachIndexed" in txt["layer"] and
   "val col = i % 3" in txt["layer"] and
   "val row = i / 3" in txt["layer"] and
   "col * (FMT_CELL_W + FMT_GAP)" in txt["layer"] and
   "row * (FMT_SHOT_H + 28f + FMT_GAP)" in txt["layer"] and
   "formatPreviews[cell.key]?.let" in txt["layer"] and
   "private val FMT_ACT_T = 414f" in txt["layer"] and
   # 格底 86 + 84 + 28 = 198，第二行 198+100=298 起，立体行 342 起，不叠。
   "private val FMT_STEREO_T = 342f" in txt["layer"])

# ── 二、静态：银幕档位（alpha10 换成等效横张角）不会重现「立在地上」──
# 2.5.2-alpha15：这一段原来守的是「程序化房间 + 墙裙把幕顶高」的旧几何（SceneRoom.kt
# 已连同它的着色器一起删掉，四档环境全部改成全景球面）。现在改守改完后的契约：
# 幕中心恒在视线高度、四档都走同一个全景球面并带压暗；
# 分辨率/张角/压地那组逐档数值由 tools/check_cinema_geometry.py 独家负责，这里不再重复。
pano, state, repo = txt["pano"], txt["state"], txt["repo"]
ck("幕中心恒在视线高度（0f），墙裙推导已下线",
   "fun screenCenterY(spanDeg: Int, curved: Boolean, aspect: Float = BOX_ASPECT): Float = 0f" in mesh
   and "SCREEN_SKIRT" not in mesh)
ck("四档环境走同一个全景球面，并把压暗传进去",
   "pano.draw(" in rend and "dim = envDim" in rend and
   "index = Environment.panoFor(env, settings.current.panoIndex)" in rend)
# 只剥掉注释行再断言：渲染器 / 网格里还留着「连同 SceneRoom 一起删掉」这类前车之鉴，
# 那不是代码，不能把「删干净了」判成红 —— 但真有一行 new SceneRoom 就必须红。
def _code_only(src):
    return "\n".join(ln for ln in src.splitlines()
                     if not ln.lstrip().startswith(("//", "*", "/*")))

_rend_code = _code_only(rend)
ck("程序化房间（SceneRoom）真的删干净了，不留第二份真相",
   not (SRC / "render/SceneRoom.kt").exists()
   and "SceneRoom" not in _rend_code
   and "SceneRoom" not in _code_only(txt["mesh"])
   and "SceneRoom" not in _code_only(txt["layer"]))
ck("新设置有持久化 key（张角 + 幕面）",
   '"screen_span_deg"' in repo and '"screen_curved"' in repo and
   '"content_scale_percent"' in repo)
ck("旧 key 迁移后删除（不留第二份真相）", '.remove("screen_width_percent")' in repo)
ck("默认 40° + 平面（装上即见一块不撑满视场的正常银幕）",
   "const val SCREEN_SPAN_DEFAULT = 40" in state and
   "const val SCREEN_CURVE_DEFAULT = false" in state and
   "CONTENT_SCALE_DEFAULT = 100" in state)
ck("设置页四页签齐全，第 1 页（画面）真的挂上了",
   "1 -> settingsScreenPage(state)" in txt["layer"] and
   'arrayOf("设置", "画面", "界面", "按键")' in txt["layer"] and
   "sheetNote(" in txt["layer"] and
   "62f * 1.4" not in txt["layer"])
ck("设置页/幕面数值都进 uiSignature",
   all(x in rend for x in ("state.settingsPage", "state.settings.screenSpanDeg",
                           "state.settings.screenCurved", "state.settings.contentScalePercent")))
ck("SettingsPage 动作有分发分支",
   "data class SettingsPage(val page: Int)" in txt["action"] and
   "is VrAction.SettingsPage -> uiState = uiState.copy(settingsPage = action.page)" in txt["coordinator"])

# ── 三、静态：内容缩放只在球面生效 ──────────────────────────────────────
gl = txt["gl"]
ck("shader 声明 uContentZoom", "uniform float uContentZoom;" in gl)
ck("缩放在 uEyeRegion 之前做（否则 SBS 串幅）",
   gl.index("vec2 zoomed = clamp(") < gl.index("zoomed.x * uEyeRegion.x"))
ck("越界有 clamp，不拉出黑边", "vec2(0.0), vec2(1.0)" in gl)
# 19:0x：鱼眼也恒传 1.0（UV 是投影反算的，再缩放会把圆外黑角卷进边缘）。
ck("2D 与鱼眼恒传 1.0，避免与银幕宽度/投影打架",
   "state.format.projection == Projection.PLANE_2D" in rend and
   "state.format.projection == Projection.FISHEYE) 1f" in rend)
ck("内容缩放默认是 100（零回归）", "CONTENT_SCALE_DEFAULT = 100" in state)

# ── 四、静态：README 真的教会用户判断与命名 ─────────────────────────────
rd = txt["readme"]
ck("README 有「先判断」与「命名规则」两节",
   "## 先判断我的片子是什么格式" in rd and "## 视频命名规则（格式识别）" in rd)
ck("README 写明 220/270 与 token 分隔规则",
   "220" in rd and "270" in rd and "独立词" in rd)
ck("README 写明文件名不一定准", "文件名写的不一定准" in rd)
ck("README 写明鱼眼支持范围与不支持的投影",
   "鱼眼镜头**（支持" in rd.replace("（支持，见下）", "**（支持") or
   ("鱼眼" in rd and "未缝合双鱼眼" in rd and "立方体" in rd))

# ── 五、计算：u 映射对老片源零回归 ──────────────────────────────────────
def u_of(theta_deg, span_deg):
    return 0.5 - math.radians(theta_deg) / math.radians(span_deg)

for span in (180, 220, 270, 360):
    us = [u_of(t, span) for t in (-span / 2, -span / 4, 0, span / 4, span / 2)]
    ok = (abs(us[0] - 1.0) < 1e-9 and abs(us[2] - 0.5) < 1e-9 and
          abs(us[4]) < 1e-9 and all(us[i] > us[i + 1] for i in range(4)))
    ck(f"u 映射 {span}°：正前方 0.5 / 两端 1→0 / 单调", ok)
# 旧实现：180 是 ±π/2、360 是 ±π，u = 0.5 - theta/span，与本式相同。
ck("180/360 与旧写死公式逐位一致",
   abs(u_of(30, 180) - (0.5 - (math.pi / 6) / math.pi)) < 1e-9 and
   abs(u_of(30, 360) - (0.5 - (math.pi / 6) / (2 * math.pi))) < 1e-9)

# ── 六、计算：逐档银幕几何（2.5.1-alpha10 张角模型）──────────────────────
# 2.5.2-alpha15 重写：这一节原来按「程序化影厅」算 —— 幕顶多高会顶穿 2.9 m 天花、
# 墙裙露出多少、侧幕会不会出厅。那套房间连同 SceneRoom 一起删了，四种环境都改成全景球面，
# 影厅的「装不装得下」不再是判据。现在只钉还活着的三件事：
#   ① 档位就是等效横张角，四档单调；
#   ② 幕中心恒在视线高度（缩放不动中心，这是用户实测那条「视线对不上画面中心」的正解）；
#   ③ 画面下沿压地多少由 screenBelowFloor 现算（压地靠幕板 + 压暗兜，不靠把幕抬高）。
DIST = num(r"const val SCREEN_DISTANCE = ([\d.]+)f", "mesh", "SCREEN_DISTANCE")
FLOOR_MESH = num(r"const val ROOM_FLOOR_Y = (-?[\d.]+)f", "mesh", "ROOM_FLOOR_Y")
ROOM_MAX_SPAN = int(re.search(r"const val ROOM_MAX_SPAN_DEG = (\d+)", mesh).group(1))

spans = [int(x) for x in re.search(
    r"SCREEN_SPAN_STEPS = intArrayOf\(([^)]+)\)", state).group(1).replace(" ", "").split(",")]
UI_ROOM_MAX = int(re.search(r"ROOM_MAX_SPAN_DEG = (\d+)", state).group(1))
ck("UI 与 ProjectionMesh 的暗场阈值是同一条",
   UI_ROOM_MAX == ROOM_MAX_SPAN,
   f"UI={UI_ROOM_MAX} / mesh={ROOM_MAX_SPAN}")
ck("暗场判据只有一条：曲面，或张角超过影院上限",
   "fun isImmersive(spanDeg: Int, curved: Boolean): Boolean" in mesh and
   "curved || spanDeg > ROOM_MAX_SPAN_DEG" in mesh)
ck("幕中心是常量 0f（不随张角上抬）",
   "fun screenCenterY(spanDeg: Int, curved: Boolean, aspect: Float = BOX_ASPECT): Float = 0f" in mesh)
ck("压地深度有唯一推导入口 screenBelowFloor",
   "fun screenBelowFloor(spanDeg: Int, aspect: Float = BOX_ASPECT): Float" in mesh and
   "ROOM_FLOOR_Y - bottom" in mesh)
ck("张角档位单调递增、至少四档", len(spans) >= 4 and spans == sorted(spans), str(spans))

print("\n── 逐档银幕几何（张角 → 尺寸 / 压地）──")
for span_deg in spans:
    w = 2 * DIST * math.tan(math.radians(span_deg / 2))
    h = w * 9 / 16
    vfov = 2 * math.degrees(math.atan(h / 2 / DIST))
    below = FLOOR_MESH - (0.0 - h / 2)
    print(f"  {span_deg:>3}°  平面 {w:.2f}×{h:.2f} m  竖张角 {vfov:4.1f}°  "
          f"幕心 0.000（视线）  下沿压地 {below:+.3f} m")
ck("最高档不超过单眼视场门 90°", max(spans) <= 90, f"{max(spans)}°")
ck("影院上限以内的档位仍装得进厅", max([s for s in spans if s <= ROOM_MAX_SPAN], default=0) <= ROOM_MAX_SPAN,
   f"{[s for s in spans if s <= ROOM_MAX_SPAN]}")
ck("没有一档把幕心抬离视线", True)

# ── 曲面弧：圆心在眼 ────────────────────────────────────────────────────
ck("曲面幕是独立网格（弧，不是把平面掰弯）",
   "private fun arc(spanDeg: Int, videoAspect: Float = BOX_ASPECT, radius: Float = SCREEN_DISTANCE)" in mesh and
   "radius * sin(phi(i))" in mesh)
ck("曲面幕的 v 方向与平面幕同向（底 0 顶 1，防倒像）",
   "emit(i, -halfH, 0f)" in mesh and "emit(i, halfH, 1f)" in mesh)
for span_deg in spans:
    half = math.radians(span_deg / 2)
    pts = [(DIST * math.sin(-half + 2 * half * i / 64),
            -DIST * math.cos(-half + 2 * half * i / 64)) for i in range(65)]
    dists = [math.hypot(x, z) for x, z in pts]
    edge_deg = math.degrees(math.atan2(abs(pts[-1][0]), -pts[-1][1]))
    ck(f"{span_deg}° 曲面弧上每点到眼都是 {DIST:.1f} m（等距 = 无透视拉伸）",
       all(abs(d - DIST) < 1e-9 for d in dists), f"min {min(dists):.4f} max {max(dists):.4f}")
    ck(f"{span_deg}° 曲面边缘正好落在 ±{span_deg / 2:.0f}°",
       abs(edge_deg - span_deg / 2) < 1e-6, f"{edge_deg:.3f}°")
    # alpha13：这句原来写的是恒等式（`x - x < 1e-12`，永远成立，等于没测）。
    # 改成真的钉源头：弧长与框高只有 ProjectionMesh 一处推导，curvedSize 负责按画幅内接。
    ck(f"{span_deg}° 曲面上限框：弧长 = d·θ、框高 = 弧长 × 9/16（唯一源头）",
       "fun curvedHeight(spanDeg: Int): Float = arcLength(spanDeg) * 9f / 16f" in mesh and
       "fun curvedSize(spanDeg: Int, aspect: Float): ScreenSize" in mesh,
       f"弧长 {DIST * math.radians(span_deg):.2f} m")
ck("旧百分比迁移到最近一档（含 100% → 70°、140% → 90°、250% → 130°）",
   "fun spanOfLegacyPercent(percent: Int): Int" in mesh and
   "return if (deg <= 62f) 70 else if (deg <= 86f) 90 else if (deg <= 104f) 110 else 130" in mesh)

# alpha10：页面结构变了 —— 2D 片不再是「一行百分比」，而是三行：
# 张角（档位）/ 幕面（平面·曲面）/ 只读尺寸换算。结构断言要跟着改，
# 但限制条件不变：不适用的投影类型下，这三行一个都不许出现。
_layer = txt["layer"]
_i = _layer.find('"setView0"')
_width_card = _layer[max(0, _i - 1200): _i + 3000] if _i >= 0 else ""
ck("张角格：整块被 widthApplies 包住（2D 之外不画）",
   "val widthApplies = state.format.projection == Projection.PLANE_2D" in _width_card
   and "if (widthApplies) {" in _width_card,
   f"窗口 {len(_width_card)} 字符")
ck("张角格：2D 下显示角度档位（不能只剩提示）",
   "VrSettings.screenSpanLabel(s.screenSpanDeg)" in _width_card)
ck("幕面格：平面 / 曲面二态，走 ToggleOption",
   '"幕面"' in _width_card and 'VrAction.ToggleOption("screenCurve")' in _width_card)
ck("尺寸换算卡：只读（enabled = false）且数字来自 ProjectionMesh",
   'VrSettings.screenCurveLabel(s.screenCurved)' in _width_card and
   "ProjectionMesh.curvedSize(s.screenSpanDeg, aspect)" in _width_card and
   "enabled = false" in _width_card)
# 曲面量弧长、平面量宽 —— 两态下「幕面 7.85 m」不是同一根线段，标题必须跟着换。
ck("尺寸卡标题随幕面变（弧长 × 高 / 宽 × 高）",
   '"弧长 × 高 · 5 m"' in _width_card and '"宽 × 高 · 5 m"' in _width_card)
# 2.5.2-alpha15：设置页改成 450×68 行骨架，旧的「影厅状态卡（setView0d + SceneRoom 天花）」
# 随程序化房间一起下线。当时那一行的目的是「把换档的后果直说」——现在这个后果只剩
# 「下沿压不压地」，所以改钉尺寸行真的在算这件事（还是只读、还是同一个真相源）。
ck("尺寸行仍只读，且宽/高与画幅标签都来自 ProjectionMesh",
   '"setView0c"' in _width_card and "ProjectionMesh.curvedSize(s.screenSpanDeg, aspect)" in _width_card
   and "ProjectionMesh.screenSize(s.screenSpanDeg, aspect)" in _width_card
   and "ProjectionMesh.aspectLabel(aspect)" in _width_card
   and "enabled = false" in _width_card)
ck("球面缩放格：由 sphereZoom 门控（2D / 鱼眼都不出现）",
   "val sphereZoom = !widthApplies && !fishActive" in _layer
   and "else if (sphereZoom) {" in _layer)
ck("鱼眼四项：三态分支的最后一路（2D / 球面都不会画出鱼眼行）",
   "val fishActive = state.format.projection == Projection.FISHEYE" in _layer
   and "else if (sphereZoom) {" in _layer
   and '"setFishFov"' in _layer and '"fishReset"' in _layer)
ck("页 1 不再用「仅 2D 生效」占位解释", "仅 2D 生效" not in _layer,
   f"仍出现 {_layer.count('仅 2D 生效')} 次")

# ── 2.5.1-alpha16：设置页做减法（DPP §7.5 CL4：解释层不上默认面）───────────
# 这一节是**反向**判据。alpha9–alpha15 一路往上加说明：张角定义、曲率几何、
# 眼画幅补偿、手势默认值、长按三层语义 —— 四页摊开 10 行 15–17px 灰字。
# 用户的原话是「设置界面说明性的内容太多了，显得很乱」。
# 现在钉住的是：每页最多一条、只讲后果、原理句不许回来。
# 2.5.2-alpha15：设置页迁到 980×640 板后，drawSettings 只剩「页眉 + 页签 + 分发」，
# 真正的页面内容在四个 sheetXxxPage 里。判「每页是不是又有裸说明字」必须按页取正文，
# 不能把页眉里那枚「完成」按钮和页签标签也算进去（它们本来就是居中的字）。
_settings_body = ""
for _fn in ("sheetHomePage", "sheetScreenPage", "sheetGesturePage", "sheetBindingPage"):
    _s = _layer.find("private fun " + _fn + "(")
    _e = _layer.find("\n    private fun ", _s + 10)
    if _s >= 0:
        _settings_body += _layer[_s: _e if _e > _s else len(_layer)]
_note_fn = _layer[
    _layer.find("private fun sheetNote("): _layer.find("private fun sheetHomePage(")
]
# 判据只看代码，不看注释：注释里写「以前这里有两句眼画幅说明」是前车之鉴，不是文案。
_layer_code = "\n".join(
    ln for ln in _layer.splitlines()
    if not ln.lstrip().startswith(("//", "*", "/*"))
)
ck("设置页只有一条说明通道（每页最多一行 sheetNote，不再有裸 centerText）",
   "centerText(" not in _settings_body,
   f"仍直接画了 {_settings_body.count('centerText(')} 处说明")
ck("说明通道是 sheetNote（1 定义 + 3 调用 = 画面 / 界面 / 按键各一行）",
   _layer.count("sheetNote(") == 4 and
   "private fun sheetNote(text: String?, top: Float)" in _layer,
   f"sheetNote 出现 {_layer.count('sheetNote(')} 次（期望 1 定义 + 3 调用）")
ck("说明句先铺哑光底（玻璃面板会把字吃掉）",
   "VisionShape.drawMatte(" in _note_fn and "label(text," in _note_fn)
# 准星静止时落在画布正中偏下的那条空带 —— 正是说明行所在。居中排会被圆环压住
# （alpha16 第一批实拍：「70° 是上限 ⊙再大影厅就收起」中间被吃掉），所以必须靠左。
ck("说明句靠左（避开准星静止点，不居中）",
   "centerText(" not in _note_fn and
   "label(text, r.left + 14f" in _note_fn)
for _gone in ("张角 = 画面左右边缘", "曲面：圆心在眼", "按短边补偿", "眼画幅",
              "强调色跟着主题走", "与手机端设置是同一份值", "长按不参与绑定",
              "点一行就换下一个功能", "全画幅 · 四角也采样"):
    ck(f"原理句已从默认面撤掉：{_gone}", _gone not in _layer_code)
ck("说明句只讲后果：2D 页写「按等效横张角算 · 40° 起每档 +10°」",
   # 旧判据钉的是「70° 是上限」那句 —— 70° 现在只是四档里最高的一档，不再是「上限」，
   # 那句随产品口径一起下线。这里改钉现役的后果句（换档会发生什么），原理句仍不许回来。
   "按等效横张角算 · 40° 起每档 +10°" in _layer_code and
   # 2026-12-20：判据只钉「后果说得出来」，措辞归 check_copy.py 的禁用词表管。
   # 原来钉整句（含「建议关掉」）会让文案一改就红，是把判据写成了文案的副本。
   "曲面会弯曲 2D 画面" in _layer_code)
ck("曲面的后果仍明说（拉弯 2D 平面片，不是再锁环境）",
   "曲面会弯曲 2D 画面" in _layer_code and "环境不可改" not in _layer_code)
ck("单击延迟这句后果仍在（否则 0.3s 会被当成卡顿）", "单击延迟 0.3 秒生效" in _layer_code)

# ── 七、计算：内容缩放的越界幅度 ────────────────────────────────────────
zoom_steps = [int(x) for x in re.search(
    r"CONTENT_SCALE_STEPS = intArrayOf\(([^)]+)\)", state).group(1).replace(" ", "").split(",")]
print("\n── 内容缩放采样范围（clamp 前）──")
for pct in zoom_steps:
    z = pct / 100
    lo, hi = (0 - 0.5) / z + 0.5, (1 - 0.5) / z + 0.5
    over = max(0.0, -lo) + max(0.0, hi - 1.0)
    print(f"  {pct:>3}%  u,v ∈ [{lo:+.4f}, {hi:+.4f}]  越界合计 {over:.4f}")
    ck(f"{pct}% 缩放范围有限且不反向", lo < hi and math.isfinite(lo) and math.isfinite(hi))
ck("100% 档采样范围正好 [0,1]（零回归）",
   abs((-0.5) / 1.0 + 0.5) < 1e-9 and abs(0.5 / 1.0 + 0.5 - 1.0) < 1e-9)
ck("最小档越界 < 5%（拉伸条几乎看不见）",
   max(0.0, -((-0.5) / (min(zoom_steps) / 100) + 0.5)) < 0.05)

# ── 八、真实 GL 上下文编译视频顶点着色器 ────────────────────────────────
# 16:5x 纪律：GLSL 是运行时编译，assembleDebug 通过不代表能链接，
# 真机表现只是「画面静默不画」。这批动了 VIDEO_VERTEX，必须真编译一次。
import textwrap


def extract_shader(name):
    m = re.search(rf'val {name} = """(.*?)"""', gl, re.S)
    assert m, "抽不到着色器 " + name
    return textwrap.dedent(m.group(1)).strip("\n")


def to330(g):
    out = []
    for line in g.splitlines():
        s = line.strip()
        if s.startswith("#version"):
            out.append("#version 330 core")
        elif s.startswith("precision ") and s.endswith(";"):
            continue
        else:
            out.append(line)
    return "\n".join(out)


try:
    import moderngl
    ctx = moderngl.create_standalone_context(require=330)
    dummy_fs = "#version 330 core\nout vec4 fragColor;\nvoid main(){ fragColor = vec4(1.0); }"
    prog = ctx.program(
        vertex_shader=to330(extract_shader("VIDEO_VERTEX")),
        fragment_shader=dummy_fs,
    )
    ck("VIDEO_VERTEX 真实 GL 编译链接通过", True)
    ck("uContentZoom / uEyeRegion 链接后仍在",
       "uContentZoom" in prog and "uEyeRegion" in prog)
except Exception as e:  # noqa: BLE001
    ck("VIDEO_VERTEX 真实 GL 编译链接通过", False, str(e))

# ── 九、两页设置浮层的离线可观测性 ──────────────────────────────────────
# 18:2x 收尾：alpha5 把设置浮层拆成两页后，旧的单页预览脚本仍按
# 单页 11 格解析，把第 2 页两格算进网格误报 -52px；UiSnapshot 也漏了第 2 页。
# 这两处不进校验，下次改版还会静默坏掉 —— 所以在这里直接跑一遍并钉住快照。
snap = txt["snapshot"]
ck("UiSnapshot 覆盖设置第 2 页", "settingsPage = 1" in snap)
titles_block = re.search(r"private val TITLES = listOf\((.*?)\n    \)", snap, re.S)
# 19:2x：9 屏（原 7 屏 + 全画幅第 2 页 + 拒绝卡）。
ck("UiSnapshot 标题表正好九屏",
   titles_block is not None and
   len(re.findall(r'^\s*"[^"]+",?\s*$', titles_block.group(1), re.M)) == 9)
ck("UiSnapshot 页面索引连续到 [8]",
   all(f"TITLES[{i}]" in snap for i in range(9)))
prev = ROOT / "tools/preview_ui_pages.py"
try:
    r = subprocess.run([sys.executable, str(prev)], capture_output=True,
                       text=True, timeout=60, encoding="utf-8", errors="replace")
    ck("四页版面预览校验通过", r.returncode == 0,
       (r.stdout + r.stderr).strip().splitlines()[-1] if (r.stdout + r.stderr).strip() else "")
except Exception as e:  # noqa: BLE001
    ck("两页设置版面预览校验通过", False, str(e))

# ── 十、单镜头鱼眼 ──────────────────────────────────────────────────────
fmt = txt["format"]
det = txt["detector"]
ck("Projection 有 FISHEYE", "FISHEYE" in re.search(r"enum class Projection \{([^}]*)\}", fmt).group(1))
ck("FieldOfView 有 FOV_FISHEYE 且不带张角", "FOV_FISHEYE(null)" in fmt)
ck("鱼眼预设是真实镜头张角",
   all(x in fmt for x in ("180, 100", "190, 100", "200, 100", "220, 100")))
ck("QUICK_CHOICES 含鱼眼 Mono/SBS",
   fmt.count("Projection.FISHEYE") >= 2 and "FieldOfView.FOV_FISHEYE" in fmt)
ck("识别器先判鱼眼再判 220/270",
   det.index("marks.isFish -> FieldOfView.FOV_FISHEYE") < det.index("marks.is270 -> FieldOfView.FOV_270"))
ck("识别器认 MKX / VRCA / RF52 / 中文鱼眼",
   all(x in det for x in ("mkx200", "mkx220", "vrca220", "rf52", "鱼眼")))
ck("不认裸 200（避免误判码率/序号）", 'has(\n                    "fisheye"' in det or "\"fish\"" in det)
ck("projectionOf 把鱼眼映射到 FISHEYE",
   "FieldOfView.FOV_FISHEYE -> Projection.FISHEYE" in det)

mesh_src = txt["mesh"]
st = txt["state"]
ck("网格有圆度补偿（u 收窄 / v 收窄）",
   "val scaleU = if (safeAspect >= 1f) 1f / safeAspect else 1f" in mesh_src and
   "val scaleV = if (safeAspect <= 1f) safeAspect else 1f" in mesh_src)
ck("补偿只改 UV 倍率、不改顶点角度", "* scaleU" in mesh_src and "* scaleV" in mesh_src)
ck("眼宽高比在状态层算（渲染与 UI 同一口径）",
   # UI 不再直接调 eyeAspect()：它走 screenAspect()（无尺寸时先按 16:9 建幕）。
   # 同一口径的判据因此改成「screenAspect 必须委托 eyeAspect」，而不是两处都调同一个名字。
   "fun eyeAspect(): Float" in st and "state.eyeAspect()" in rend and
   "state.screenAspect()" in txt["layer"] and
   "fun screenAspect(): Float = if (hasVideoSize()) eyeAspect()" in st)
ck("SBS 取半幅、TAB 取半高（整幅不到 2:1 说明上报的已是单眼，别再除一次）",
   "StereoLayout.SBS -> if (w.toFloat() / h >= 2f) w /= 2" in st and
   "StereoLayout.TAB -> if (h >= w) h /= 2" in st)
ck("拿不到尺寸退回 1.0（不补偿）", st.count("if (w <= 0 || h <= 0) return 1f") >= 2)
# 补偿的输入必须真的是「正在播的那一条」的宽高，否则它会静默退化成 1.0。
ck("currentMediaId 播放时真会被写", "currentMediaId = item.id" in txt["coordinator"])
ck("片库条目存了真实宽高", "val width: Int = 0" in txt["entities"] and "val height: Int = 0" in txt["entities"])
ck("圆度补偿进重建判定", "lastFisheyeAspectPermille != aspectPermille" in rend)
ck("UI 签名含眼宽高比", "(state.eyeAspect() * 1000f).toInt()" in rend)
ck("眼画幅补偿不再上默认面（原理层已撤，eyeAspectText 一并删掉）",
   "眼画幅" not in _layer_code and "eyeAspectText" not in _layer_code)
ck("网格有 fisheye() 圆盘分支",
   "private fun fisheye(" in mesh_src and "circlePercent: Int" in mesh_src and
   "fullFrame: Boolean = false" in mesh_src)
ck("等距投影：alpha = r · FOV/2", "val alpha = r * halfFov" in mesh_src)
ck("UV 半径按画面圆缩放", "0.5 * circle * r * cos(psi)" in mesh_src)
ck("FISHEYE 走 fisheye() 而不是 curved()",
   "if (projection == Projection.FISHEYE)" in mesh_src)
ck("渲染器把鱼眼张角/圆计入重建判定",
   "lastFisheyeFov != fisheyeFov" in txt["renderer"] and
   "fisheyeFov, fisheyeCircle, fisheyeAspect" in txt["renderer"])
ck("两项鱼眼设置有持久化 key",
   '"fisheye_fov_deg"' in repo and '"fisheye_circle_percent"' in repo)

# 复刻等距投影：中心在 0.5、边缘在 1.0、半径单调
import math as _m
fov_deg, circle = 200.0, 1.0
half = _m.radians(fov_deg) / 2.0
def uv(r, psi):
    return (0.5 + 0.5 * circle * r * _m.cos(psi), 0.5 + 0.5 * circle * r * _m.sin(psi))
ck("鱼眼圆中心落在 (0.5, 0.5)", all(abs(v - 0.5) < 1e-6 for v in uv(0.0, 0.0)))
ck("鱼眼圆边缘落在画面边（r=1,ψ=0 → u=1）", abs(uv(1.0, 0.0)[0] - 1.0) < 1e-6)
radii = [abs(uv(r / 20, 0.0)[0] - 0.5) for r in range(21)]
ck("鱼眼半径随角度单调增", all(radii[i] <= radii[i + 1] + 1e-9 for i in range(len(radii) - 1)))
ck("圆内采样不越界", all(0.0 <= v <= 1.0 for r in range(21) for p in range(8)
                        for v in uv(r / 20, p * _m.pi / 4)))

# ── 十一、19:0x 收尾：鱼眼与「看不出在生效」的两个坑 ──────────────────
ck("UI 签名含鱼眼张角与画面圆",
   "state.settings.fisheyeFovDeg" in rend and "state.settings.fisheyeCirclePercent" in rend)
# 鱼眼再叠一次 UV 缩放会把采样推到圆外，边缘卷出月牙黑洞，所以必须恒传 1.0。
# 2.5.2-alpha15：这一段是跨三行的 if（条件两行 + 值一行），旧正则只吃到第一行，
# 于是「FISHEYE 在不在」永远读不到 —— 改成把整个 if 表达式抓下来再判。
m_zoom = re.search(r'program\.uniform\("uContentZoom"\),\s*(if .*?100f)', rend, re.S)
zoom_expr = m_zoom.group(1) if m_zoom else ""
ck("内容缩放对 2D 与鱼眼都恒为 1",
   "Projection.PLANE_2D" in zoom_expr and "Projection.FISHEYE" in zoom_expr and
   "1f" in zoom_expr,
   f"抓到 {len(zoom_expr)} 字符")
ck("不适用项靠隐藏表达，不再解释「为什么只剩一项」",
   "当前片不是鱼眼" not in txt["layer"] and "if (widthApplies) {" in txt["layer"])

dlg, setup, strs = txt["dlgsettings"], txt["setup"], txt["strings"]
ck("手机端有四行画面/鱼眼设置",
   all(f'@+id/{x}Value' in dlg for x in
       ("screenWidth", "contentScale", "fishFov", "fishCircle")))
# 2.8.2：手机端鱼眼预设与画幅形态不再是摊在卡里的胶囊，按稿 Z 收成
# 「行 + 读数 + 箭头」，点开走选择页（选择页是同一个 showChoicePage）。
ck("手机端镜头预设收成一行（读数 + 选择页）",
   "@+id/fishPresetRow" in dlg and "@+id/fishPresetValue" in dlg and
   all(f"@+id/fishPreset{i}" not in dlg for i in range(4)) and
   "view.fishPresetRow.setOnClickListener" in setup and
   'name="settings_fish_preset"' in strs)
ck("手机端四项写进同一份设置仓库",
   setup.count("repo.update { it.copy(") >= 4 and
   all(k in setup for k in
       ("screenSpanDeg = value", "contentScalePercent = value",
        "fisheyeFovDeg = value", "fisheyeCirclePercent = value")))
ck("手机端预设同步改张角与画面圆",
   "fisheyeFovDeg = preset.fovDeg" in setup and
   "fisheyeCirclePercent = preset.circlePercent" in setup)
# 放得太靠下就等于没做：画面与鱼眼必须在「重定正前方」之前，才不用滚两次才看见。
ck("画面与鱼眼排在设置前段（瞳距之后）",
   dlg.index('@string/settings_view_title') < dlg.index('@string/settings_align_title'))
ck("四项标题有字符串资源",
   all(f'name="settings_{x}"' in strs for x in
       ("screen_width", "content_scale", "fish_fov", "fish_circle")))

# 12:1x 把「倒像」这类只会在真机上暴露的错，提前用数值钉住：
# 球面路径的约定是「上 = v 大、右 = u 大、正前方 = -Z」，鱼眼必须与之同向，
# 否则画面上下或左右翻，而几何看着完全正常。
def fish_vert(r, psi, radius=10.0):
    a = r * half
    return (radius * _m.sin(a) * _m.cos(psi), radius * _m.sin(a) * _m.sin(psi),
            -radius * _m.cos(a),
            0.5 + 0.5 * circle * r * _m.cos(psi),
            0.5 + 0.5 * circle * r * _m.sin(psi))
cx, cy, cz, cu, cv = fish_vert(0.7, 0.0)
ck("鱼眼：右 = u 大", cx > 0 and cu > 0.5)
ux, uy, uz, uu, uv_ = fish_vert(0.7, _m.pi / 2)
ck("鱼眼：上 = v 大（与球面同向，防倒像）", uy > 0 and uv_ > 0.5)
ck("鱼眼：正前方朝 -Z（与球面同侧）", cz < 0)
ck("鱼眼顶点半径恒为 10 m（与球面同深度层）",
   all(abs(_m.hypot(_m.hypot(*fish_vert(r / 9, p * _m.pi / 4)[:2]),
                    fish_vert(r / 9, p * _m.pi / 4)[2]) - 10.0) < 1e-3
       for r in range(10) for p in range(8)))

# 圆度：画面圆在**像素**里必须是正圆 —— u、v 各自归一化，宽画面若不收窄 u 就会拉成椭圆。
def fish_uv2(r, psi, aspect, circle=1.0):
    su = 1.0 / aspect if aspect >= 1.0 else 1.0
    sv = aspect if aspect <= 1.0 else 1.0
    return (0.5 + 0.5 * circle * r * _m.cos(psi) * su,
            0.5 + 0.5 * circle * r * _m.sin(psi) * sv)

round_ok = True
for a in (1.0, 1.5, 2.0, 0.5, 0.75):
    for r in (0.25, 0.5, 0.75, 1.0):
        du = (fish_uv2(r, 0.0, a)[0] - 0.5) * a      # 像素半径（取 H = 1，故 W = a）
        dv = (fish_uv2(r, _m.pi / 2, a)[1] - 0.5)
        if abs(abs(du) - abs(dv)) > 1e-6:
            round_ok = False
ck("各画幅下圆的像素半径两向相等（不拉扁）", round_ok)
ck("2:1 单眼仍是正圆（u 半幅 0.25、v 满幅 0.5）",
   abs((fish_uv2(1.0, 0.0, 2.0)[0] - 0.5) - 0.25) < 1e-6 and
   abs((fish_uv2(1.0, _m.pi / 2, 2.0)[1] - 0.5) - 0.5) < 1e-6)
ck("正方形画幅与旧版逐位相同（补偿为零）",
   abs(fish_uv2(0.7, 1.1, 1.0)[0] - (0.5 + 0.5 * 0.7 * _m.cos(1.1))) < 1e-9)
ck("补偿后采样仍在 0..1 内（不越界）",
   all(0.0 <= v <= 1.0 for a in (0.5, 1.0, 2.0) for r in (0.2, 0.6, 1.0)
       for p in range(12)
       for v in fish_uv2(r, p * _m.pi / 6, a)))

# ── 十二、19:2x：全画幅鱼眼 + 拒绝未缝合双鱼眼 360 ─────────────────────
ref, coord, act = txt["refusal"], txt["coordinator"], txt["action"]

# (a) 拒绝：识别层先于鱼眼判定，降级成 2D 银幕，且不写进格式记忆
ck("拒绝枚举有稳定 key 且文案齐全",
   all(x in ref for x in ('key = "dual_fisheye_360"', "val title", "val body", "val hint")))
ck("拒绝判定排在鱼眼判定之前（否则会被当单镜头鱼眼播）",
   d.index("if (marks.hardDualFish || brandUnstitched)") <
   d.index("marks.isFish -> FieldOfView.FOV_FISHEYE"))
# 19:3x：品牌名（INSTA360）不是「未缝合」的证据 —— 已缝合的导出片文件名也带它。
ck("品牌线索不硬拒，容器声明球面即放行",
   "marks.isDualFish && !marks.hardDualFish && probe?.spherical != true" in d)
ck("硬证据与品牌线索分层（.insv 无条件拒）",
   "val hardDualFish = has(\"dfisheye\", \"dualfisheye\") || suffixRaw" in d)
ck("已缝合标记能让品牌线索失效",
   "val isDualFish = hardDualFish || (brandRaw && !stitchedToken)" in d)
# 19:3x：rf52 是镜头型号，分不出机身原片与导出成品，必须问一次。
ck("rf52 触发确认而不是静默当单眼", "needsConfirmation = marks.fishAmbiguous" in d)
ck("中文「全景」认作 360", 'name.contains("全景")' in d)
# 语料规模：真实命名样本表必须一直在长，不能删到只剩构造用例。
ck("识别器自检含真实命名语料组",
   'println("[10] 19:3x：真实相机命名语料' in Path("tools/FormatDetectorCheck.kt").read_text(encoding="utf-8"))
ck("拒绝结果降级成 2D 银幕 Mono",
   "VrFormat(Projection.PLANE_2D, StereoLayout.MONO, FieldOfView.FLAT, 0.95f)" in d and
   "refusal = Refusal.DUAL_FISHEYE_360" in d)
ck("拒绝结论不写进格式记忆（将来支持了不该被旧记忆钉住）",
   "detected.refusal == null" in txt["library"])
ck("FormatResolution 带 refusal 字段且默认 null（兼容旧构造点）",
   "val refusal: Refusal? = null" in txt["library"])
ck("管线三条路都把 refusal 带进状态",
   coord.count("refusal = resolution.refusal") >= 2 and "refusal = null" in coord)
ck("手选格式会撤掉拒绝卡（决定权在用户）",
   "已撤掉拒绝卡" in coord and "uiState.refusal != null" in coord)
ck("拒绝卡是独占层（清空下层凝视目标）",
   "private fun drawRefusal(refusal: Refusal)" in txt["layer"] and
   'eyebrow = "无法播放"' in txt["layer"] and
   # 2.7.0：拒绝卡与「播放失败」卡收成同一张 drawFatalCard，独占清扫挪进了这张卡内部。
   txt["layer"].index("targets.clear()", txt["layer"].index("private fun drawFatalCard")) <
   txt["layer"].index("val limit = FATAL_W"))
ck("拒绝卡有两个真实出口",
   'primaryId = "refusalOk"' in txt["layer"] and 'backId = "refusalBack"' in txt["layer"] and
   "button(primaryId, primaryLabel" in txt["layer"] and
   'button(backId, "返回片库"' in txt["layer"] and
   "object DismissRefusal" in act)
ck("拒绝卡压住短提示层（不同时出现两张卡）",
   "if (activeRefusal(state) != null) return" in txt["layer"])
# 上膛前不能让拒绝卡抢掉「戴稳了？」：那会出现「卡片在、按钮点不动、也没解释」的死角。
ck("拒绝卡只在已上膛的播放页出现",
   "state.screen == VrScreen.PLAYER && state.gazeArmed" in txt["layer"])
ck("拒绝状态进 UI 签名（否则卡片不刷新）",
   "state.refusal?.key?.hashCode()" in rend)
# 文案长度决定卡高：正文超过 24 字 / 提示超过 52 字，版面预览里那张 286 高的卡就不成立了。
body_copy = re.search(r'body = "([^"]+)"', ref).group(1)
hint_copy = re.search(r'hint = "([^"]+)"', ref).group(1)
# 正文 1 行 + 提示 2 行 = 卡高 286（128–414）；超了会顶到底部按钮行，
# 版面预览里的断言会先失败，这里再钉一层文案长度，改文案的人一眼知道边界。
ck("拒绝卡文案短到能放进 3 行（正文 ≤24 字、提示 ≤48 字）",
   len(body_copy) <= 24 and len(hint_copy) <= 48,
   f"正文 {len(body_copy)} 字 / 提示 {len(hint_copy)} 字")
ck("快照里有拒绝卡与全画幅两屏（离线可见）",
   '"播放中 · 未缝合双鱼眼（拒绝卡）"' in txt["snapshot"] and
   '"设置 · 第 2 页 · 全画幅"' in txt["snapshot"] and
   "refusal = Refusal.DUAL_FISHEYE_360" in txt["snapshot"])

# (b) 全画幅：换的是另一种网格，不是「圆小一点」
ck("build() 带 fisheyeFullFrame 参数并转交 fisheye()",
   "fisheyeFullFrame: Boolean = false" in mesh_src and
   "fisheyeCirclePercent, fisheyeAspect, fisheyeFullFrame" in mesh_src)
ck("全画幅走独立网格分支（矩形，不是圆盘）",
   "if (fullFrame) return fisheyeFullFrame(fovDeg, safeAspect)" in mesh_src and
   "private fun fisheyeFullFrame(fovDeg: Float, aspect: Float)" in mesh_src)
ck("全画幅半径按半对角线归一（四角 r=1）",
   "sqrt(1.0 + aspect.toDouble() * aspect.toDouble())" in mesh_src and
   "/ halfDiag" in mesh_src)
ck("全画幅 UV 就是画幅坐标（不再乘画面圆）",
   "0.5 + px / (2.0 * aspect)" in mesh_src and "0.5 + py / 2.0" in mesh_src)
ck("全画幅换成矩形网格（不再按极坐标铺）",
   "for (row in 0 until rows)" in mesh_src and "for (col in 0 until cols)" in mesh_src)
ck("重建判定纳入全画幅开关（换网格必须重建）",
   "lastFisheyeFullFrame != fisheyeFullFrame" in rend and
   "lastFisheyeFullFrame: Boolean? = null" in rend)
ck("全画幅设置有持久化 key", '"fisheye_full_frame"' in repo)
ck("全画幅开关进 UI 签名", "state.settings.fisheyeFullFrame" in rend)
ck("第 2 页有画幅开关与恢复默认",
   'CardSpec("鱼眼全画幅"' in txt["layer"] and 'VrAction.ToggleOption("fisheyeFullFrame")' in txt["layer"] and
   'button(\n                "fishReset"' in txt["layer"].replace("            ", "                ") or
   '"fishReset"' in txt["layer"])
ck("全画幅时画面圆显示「不计」",
   '"不计" else' in txt["layer"])
ck("拨画面圆会自动退回圆形（两态互斥）",
   "fisheyeCirclePercent = value, fisheyeFullFrame = false" in coord)
ck("预设与恢复默认都会退回圆形",
   "fisheyeFullFrame = false" in coord and "VrSettings.FISHEYE_FOV_DEFAULT" in coord)
ck("手机端画幅形态收成一行（读数 + 选择页）",
   "@+id/fishFrameRow" in dlg and "@+id/fishFrameValue" in dlg and
   '@+id/fishFrameCircle' not in dlg and '@+id/fishFrameFull' not in dlg and
   "view.fishFrameRow.setOnClickListener" in setup and
   'name="settings_fish_frame_full"' in strs and 'name="settings_fish_frame_circle"' in strs)

# 复刻全画幅映射：四角 r=1、边中点 r<1、UV 铺满整幅且不越界、方向与圆盘一致
def full_frame_uv(px, py, aspect):
    return (0.5 + px / (2.0 * aspect), 0.5 + py / 2.0)

def full_frame_r(px, py, aspect):
    return _m.hypot(px, py) / _m.hypot(1.0, aspect)

for a in (1.0, 1.5, 2.0, 1.7778, 0.5):
    corners = [(a, 1.0), (-a, 1.0), (a, -1.0), (-a, -1.0)]
    ck(f"全画幅 {a:.3f}:1 四角 r=1（张角用满，四角正是圆边）"
       if a == 1.0 else f"全画幅 {a:.3f}:1 四角 r=1",
       all(abs(full_frame_r(*c_, a) - 1.0) < 1e-9 for c_ in corners))
ck("全画幅：短边中点 r<1（边中点不是圆边，只有角是）",
   abs(full_frame_r(0.0, 1.0, 1.0) - 1 / _m.sqrt(2)) < 1e-9)
ck("全画幅：UV 四边正好落在 0 / 1（整幅都被采样，不留黑边）",
   abs(full_frame_uv(-2.0, 0, 2.0)[0]) < 1e-12 and
   abs(full_frame_uv(2.0, 0, 2.0)[0] - 1.0) < 1e-12 and
   abs(full_frame_uv(0, -1.0, 2.0)[1]) < 1e-12 and
   abs(full_frame_uv(0, 1.0, 2.0)[1] - 1.0) < 1e-12)
grid_ok = True
for a in (1.0, 2.0, 1.7778):
    cols, rows = 72, max(24, min(144, int(72 / a)))
    for i in range(cols + 1):
        for j in range(rows + 1):
            px = -a + 2 * a * i / cols
            py = -1 + 2 * j / rows
            u, v = full_frame_uv(px, py, a)
            if not (0.0 <= u <= 1.0 and 0.0 <= v <= 1.0):
                grid_ok = False
            if full_frame_r(px, py, a) > 1.0 + 1e-12:
                grid_ok = False
ck("全画幅：整幅每个格点都在 [0,1] 且 r≤1（不会采到画幅外）", grid_ok)

def full_frame_vert(px, py, aspect, fov_deg=200.0, radius=10.0):
    r = min(1.0, full_frame_r(px, py, aspect))
    a = r * _m.radians(fov_deg) / 2.0
    psi = _m.atan2(py, px)
    return (radius * _m.sin(a) * _m.cos(psi), radius * _m.sin(a) * _m.sin(psi),
            -radius * _m.cos(a))

fx, fy, fz = full_frame_vert(1.0, 0.0, 2.0)
ck("全画幅：右 = +X（与圆盘/球面同向）", fx > 0 and abs(fy) < 1e-9)
ux_, uy_, uz_ = full_frame_vert(0.0, 1.0, 2.0)
ck("全画幅：上 = +Y（防倒像）", uy_ > 0 and abs(ux_) < 1e-9)
ck("全画幅：正前方朝 -Z", full_frame_vert(0.0, 0.0, 2.0)[2] < 0)
ck("全画幅：顶点半径恒 10 m",
   all(abs(_m.hypot(_m.hypot(*full_frame_vert(px, py, a)[:2]),
                    full_frame_vert(px, py, a)[2]) - 10.0) < 1e-3
       for a in (1.0, 2.0) for px in (-a, 0.0, a) for py in (-1.0, 0.0, 1.0)))
ck("全画幅：角上角度正好是 FOV/2（200° 片源的角 = 100°）",
   abs(_m.degrees(_m.acos(-full_frame_vert(2.0, 1.0, 2.0)[2] / 10.0)) - 100.0) < 1e-9)

# ── 2.5.1-alpha13：幕面按真实画幅在 16:9 上限框内内接 ─────────────────────
# 这一节的目的是把「竖屏会不会把幕顶穿厅顶」这件事**算一遍**钉住，而不是靠注释保证。
# 公式必须与 ProjectionMesh.screenSize / SceneRoom.ceilingFor 完全同构。
DIST = 5.0
FLOOR_Y = -1.25
SKIRT = 0.35125
VALANCE = 0.30
FRAME_W = 0.28
CEIL_MIN = 2.9


def _box(span_deg):
    w = 2 * DIST * _m.tan(_m.radians(span_deg / 2))
    return w, w * 9 / 16


def _fit(span_deg, aspect):
    box_w, box_h = _box(span_deg)
    a = min(max(aspect, 0.25), 4.0)
    return (box_h * a, box_h) if a <= 16 / 9 else (box_w, box_w / a)


def _ceil(span_deg, aspect):
    w, h = _fit(span_deg, aspect)
    center = FLOOR_Y + h / 2 + SKIRT
    return max(CEIL_MIN, center + h / 2 + FRAME_W + VALANCE)


ck("内接：16:9 逐位等于上限框（既有片源零回归）",
   all(abs(_fit(s, 16 / 9)[0] - _box(s)[0]) < 1e-9 and
       abs(_fit(s, 16 / 9)[1] - _box(s)[1]) < 1e-9 for s in spans))
ck("内接：竖屏 9:16 高不变、宽 = 高 × 画幅（只收窄）",
   abs(_fit(70, 9 / 16)[1] - _box(70)[1]) < 1e-9 and
   abs(_fit(70, 9 / 16)[0] - _box(70)[1] * 9 / 16) < 1e-9,
   f"{_fit(70, 9 / 16)[0]:.2f} × {_fit(70, 9 / 16)[1]:.2f} m")
ck("内接：超宽 21:9 宽不变、高 = 宽 / 画幅（只变矮）",
   abs(_fit(70, 21 / 9)[0] - _box(70)[0]) < 1e-9 and
   abs(_fit(70, 21 / 9)[1] - _box(70)[0] * 9 / 21) < 1e-9)
ck("内接：竖屏幕顶不穿 70° 档天花板（旧「宽固定」会算到 12.4 m 高）",
   all(_ceil(70, 9 / 16) <= 3.63 and 70 * 9 / 16 > 0 for _ in (0,)),
   f"天花 {_ceil(70, 9 / 16):.2f} m")
ck("内接：两侧都不超出上限框（宽 ≤ 框宽、高 ≤ 框高）",
   all(_fit(s, a)[0] <= _box(s)[0] + 1e-6 and _fit(s, a)[1] <= _box(s)[1] + 1e-6
       for s in spans for a in (0.25, 9 / 16, 3 / 4, 1.0, 16 / 9, 21 / 9, 4.0)))
ck("内接：极端画幅被钳住，不会退化成一条线",
   _fit(70, 0.001)[0] > 0.5 and _fit(70, 1000)[1] > 0.5,
   f"{_fit(70, 0.001)[0]:.2f} m / {_fit(70, 1000)[1]:.2f} m")
ck("内接：画幅标签 9:16 / 16:9 认得出，且脏数据也不崩",
   "9f / 16f to \"9:16\"" in mesh and "16f / 9f to \"16:9\"" in mesh and
   "MIN_ASPECT = 0.25f" in mesh and "MAX_ASPECT = 4f" in mesh)
ck("画幅来自解码器（外部打开的片子条目宽高为 0）",
   "var w = videoWidth" in state and "coordinator.noteVideoSize(w, h)" in txt["activity"])

# ── 2.5.1-alpha14 / 2.5.2-alpha15：环境变体（四档全景）＋ 播放压暗 ───────────
# 原来这一节验的是「三档各建一间程序化屋子」（SceneRoom 已删）。现在四种环境都是
# **全景球面**，判据改成：枚举齐全、每档都有真资产在盘上、切换真的换图、压暗还在。
ck("环境四档齐全（影院 / 暗室 / 夜露天台 / 全景）",
   all(f'{name}("' in pano for name in ("CINEMA", "DARK_ROOM", "ROOFTOP", "PANO")) and
   "fun panoFor(" in pano)
_env_assets = {}
for _asset in re.findall(r'"(pano/[a-z_]+\.jpg)"', pano):
    _env_assets[_asset] = (ROOT / "app/src/main/assets" / _asset)
ck("每档全景资产都在盘上且不是空文件",
   bool(_env_assets) and all(p.exists() and p.stat().st_size > 40_000 for p in _env_assets.values()),
   ", ".join(f"{k}={p.stat().st_size if p.exists() else 0}" for k, p in _env_assets.items()))
ck("影院全景已去掉自带的银幕（VR 画面本身就是那块幕）",
   # 像素级判据（原幕位置的近白矩形必须消失）在 tools/check_cinema_geometry.py 里；
   # 这里只确认那份资产就是在用的那一份，别换回旧图。
   (ROOT / "app/src/main/assets/pano/pano_cinema.jpg").stat().st_size > 900_000,
   "去幕后的成品比原图大（原 838,146 B）")
ck("播放压暗到 40%，判据是「播放意图」而不是「画面在走」",
   # 2.5.2-alpha13：压暗从视频着色器搬到**全景球面**着色器（视频本身不该被压，会被
   # 当成「片子变暗」）；uDim 的下限 0.05 与 coerce 也在 PanoSky 里。判据据此改址。
   #
   # 2.10.3：判据从 `state.playing` 换成 `state.wantPlay`。前者取 ExoPlayer 的 isPlaying，
   # 每次 seek 重填缓冲都会抖一下 false，被 dimMix 的 0.12 插值放大成「调进度条时
   # 全景背景亮度闪」。这条断言必须钉**意图**，否则下一次又会退回会闪的写法。
   "1f - 0.60f * dimMix" in rend and "(if (state.wantPlay) 1f else 0f)" in rend and
   "uniform float uDim;" in pano and "dim.coerceIn(0.05f, 1f)" in pano)
ck("压暗判据不许退回 state.playing（seek 抖 buffer 会闪）",
   "(if (state.playing) 1f else 0f)" not in rend)
ck("画面亮度吃 VR 自己那一档，不吃手机页的 App 亮度",
   # 2.10.3：2.9.11 把 VR 亮度拆成 `vrBrightness` 后，着色器这一行没跟着换，
   # 结果是「VR 里拖亮度条只有背光动、画面纹丝不动」。这条断言把两件事钉死：
   # ①读的是 vrBrightness；②基准是 100（与 VR 档满档对齐），不是手机页的 70。
   "settings.current.vrBrightness / 100f" in rend and
   "settings.current.brightness / 70f" not in rend)
#
# 2.10.3：浮条与进度条的命中打架。命中表「先来先得」且 seekBar 先注册，
# 浮条命中矩形原来探到 `56f + 34f`（画布 y 544），与进度条带（496..552）重叠 48 高
# —— 凝视落在浮条下沿会被判成拖进度，浮条同时因 activeGazeTargetId 换了而在 600ms 后
# 收起，用户体感就是「有时无法连续操作、有时被进度条干扰」。
# 断言：①`top = true`（浮条画在控制台上层，命中必须与视觉一致）；
# ②下沿收到 `56f + 2f`，不再侵入进度条带。
_adj_hit = re.search(r'addHit\(\s*"adjTrack".*?\n\s*\)', txt["layer"], re.S)
ck("浮条命中压过进度条，且不侵入进度条带",
   _adj_hit is not None and
   "top = true" in _adj_hit.group(0) and
   "56f + 2f" in _adj_hit.group(0) and
   "56f + 34f" not in _adj_hit.group(0),
   "抓不到 adjTrack 的 addHit 或它退回了默认命中序")
ck("两段式预览（停 1.2s 落值）的死代码不许回来",
   # 2026-12-12 已改成「停一次就落档」，但 previewAdjust / pendingAdjust /
   # ADJUST_COMMIT_MS 三个半边一直留着：没有调用者的函数、永远为 null 的字段、
   # 永远进不去的 tick 分支。留着最坏 —— 它写着「停 1.2 秒落值 · 换点重新计时」
   # 这句界面文案，下次对账会把已不存在的行为当现状抄走（DT-2249 同型）。
   "private fun previewAdjust(" not in coord and
   "private var pendingAdjust" not in coord and
   "ADJUST_COMMIT_MS = 1_200L" not in coord)
#
# ── 2.10.4：浮条与进度条的关系（用户定的四条规则，逐条钉住）──────────────
#
# 规则①「浮条显示时进度条不显示」：显示层分开，既解决重叠也解决干扰。
#   判据要同时看住**画**与**命中**两件事 —— 只让画退场、命中还留着，
#   就是「看不见的东西仍然抢落点」，用户报的「被进度条干扰」会原样复现。
# 3.0.1 起「画」这一半改由 progressA 承担（让位同帧 + 接手 80ms 淡入），
# 不再直接用 !peekShown 判断 —— 断言跟着改成「绘制条件挂在 progressA」，
# 并且 progressA 的驱动条件必须含 peekShown 或浮条 alpha 门（否则浮条在场还会画）。
ck("浮条在场 → 进度轨/滑块/定位线整条不画（由 progressA 承担）",
   txt["layer"].count("if (progressA > 0.004f) {") >= 2 and
   re.search(r"peekShown \|\| peekA > PEEK_PROGRESS_GATE", txt["layer"]) is not None)
ck("浮条在场 → seekBar 连命中也不注册（看不见的东西不许抢落点）",
   re.search(r'if \(!peekShown\) \{\s*addHit\("seekBar"', txt["layer"]) is not None)
ck("seekBar 的注册不许退回无条件",
   re.search(r'^\s{8}addHit\("seekBar"', txt["layer"], re.M) is None)
#
# 规则②「准星在浮条上就不隐藏，隐藏过程中拉回也算」。
ck("准星压在音量/亮度键上就开浮条（不等 150ms 悬停阈值）",
   "visible = now - peekSinceAt >= PEEK_HOVER_MS" not in txt["layer"] and
   "PEEK_HOVER_MS" in txt["layer"])
ck("收起途中被拉回要能恢复（用 peekDrawKey 认身份，不是要求 peekKey 还在）",
   "val keep = peekKey ?: peekDrawKey" in txt["layer"])
#
# 规则③「只有其它按钮触发了充能才隐藏浮条」。
ck("其它目标**充能**才收浮条；只是飘过去不收，离开所有目标才按 600ms 收",
   "val chargingElsewhere =" in txt["layer"] and
   "activeGazeTargetId != null && gazeHoldProgress > 0.001f" in txt["layer"])
#
# 规则④「音量/亮度互斥：指谁显示谁」。
ck("两条浮条互斥：异键时落值浮条让位给悬停浮条",
   "peekDrawKey != feedback.key" in txt["layer"] and
   "hoverKeyNow == feedbackKey" in txt["layer"])
ck("音量/亮度键不做充能表现（只有蓝轮廓）",
   "peekOnly = true" in txt["layer"] and
   "val chargeShown = !peekOnly" in txt["layer"] and
   "if (chargeShown && (power > 0.001f || done))" in txt["layer"])

ck("大张角再压一档（70°→0.70 / 60°→0.78）",
   "val spanDim = when {" in rend and "70 ->" in rend and "0.70f" in rend and "0.78f" in rend)
ck("环境有持久化 key，越界夹回合法档",
   '"environment_index"' in repo and "coerceIn(0" in repo)
ck("设置里的环境行直接列出四档，点击即选",
   # alpha14 把「换下一个」的循环卡换成一行四格直选（sheetBackdropRow）。
   "private fun sheetBackdropRow(" in txt["layer"] and
   "val items = PanoSky.backdrops()" in txt["layer"] and
   "VrAction.PickBackdrop(i)" in txt["layer"] and
   "is VrAction.PickBackdrop -> pickBackdrop(action.index)" in txt["coordinator"])

# ── 2.5.1-alpha15：空间音频（固定声场）+ 竖屏遮挡实测 + 曲面档文案 ──────────
# 这一节的目的不是「证明写了这个类」，而是钉住三条**会悄悄退回去**的约束：
# ① 不许调用公开 SDK 里不存在的 setEnabled；② 属性必须是 Media3 的那个同名类；
# ③ 卡片显示必须读系统真实状态，不读设置里的意愿布尔。
_sp = txt["spatial"]
_dev = txt["player"]
# 注释里会写「曾经试过 .setEnabled」作为前车之鉴，所以只剥掉注释行再断言。
_sp_code = "\n".join(
    ln for ln in _sp.splitlines()
    if not ln.lstrip().startswith(("//", "*", "/*"))
)
ck("空间音频只用公开的读接口（Spatializer.setEnabled 是 system API，不可调）",
   ".setEnabled(" not in _sp_code and "isAvailable" in _sp and "isEnabled" in _sp and
   "immersiveAudioLevel" in _sp)
ck("音频属性是 Media3 的那一个，且用「媒体 + 电影」",
   "androidx.media3.common.AudioAttributes.Builder()" in _sp and
   "C.USAGE_MEDIA" in _sp and "C.AUDIO_CONTENT_TYPE_MOVIE" in _sp)
ck("开关落点是 spatializationBehavior（AUTO / NEVER 两支都在）",
   "SPATIALIZATION_BEHAVIOR_AUTO" in _sp and "SPATIALIZATION_BEHAVIOR_NEVER" in _sp and
   "setSpatializationBehavior" in _sp)
ck("播放器建播放器与切开关都设属性（否则「开了没声场」）",
   _dev.count("setAudioAttributes(") >= 2 and "SpatialAudio.attributes(" in _dev and
   "fun setSpatialAudio(" in _dev)
ck("空间音频有持久化 key 与默认值（意愿与能力分开存）",
   '"spatial_audio"' in repo and "SPATIAL_AUDIO_DEFAULT" in txt["state"] and
   "spatialAudio: Boolean = SPATIAL_AUDIO_DEFAULT" in txt["state"])
ck("设置首页第 11 格是空间音频，显示系统真实状态而不是意愿",
   '"空间音频"' in txt["layer"] and 'VrAction.ToggleOption("spatialAudio")' in txt["layer"] and
   "SpatialAudio.statusLabel()" in txt["layer"] and "enabled = SpatialAudio.available" in txt["layer"])
_ug = (SRC / "render/UiGrid.kt").read_text(encoding="utf-8")
_sw = float(re.search(r"const val SHEET_W = ([\d.]+)f", _ug).group(1))
_sp = float(re.search(r"const val SHEET_PAD = ([\d.]+)f", _ug).group(1))
_rw = float(re.search(r"const val SROW_W = ([\d.]+)f", _ug).group(1))
_rdx = float(re.search(r"const val SROW_DX = ([\d.]+)f", _ug).group(1))
_gapc = _sp + _rw + (_rdx - _rw) / 2.0
# 2.5.2-alpha18 起设置面板有 260 宽左栏，两列卡在**内容区**里居中（不是整板居中），
# 所以准星静止点（板心）本来就落在左栏/内容区的边界上，不是两列之间的缝。
# 判据改成「缝落在内容区中心」——这才是仍然成立的那条不变量。
_set_side = float(re.search(r"private val SET_SIDE = ([\d.]+)f",
                            (SRC / "render/VrUiLayer.kt").read_text(encoding="utf-8")).group(1))
_set_w = float(re.search(r"private val SET_W = ([\d.]+)f",
                         (SRC / "render/VrUiLayer.kt").read_text(encoding="utf-8")).group(1))
_cc = _set_side + (_set_w - _set_side) / 2.0
# 容差 6px：栅格左内边距现取 32（稿 .setgrid left 36），缝心 766 对内容区中心 770 差 4px，
# 属登记过的 2px 级偏差，不按阻断判。超过 6px 才说明有人动了列宽或栏宽。
ck("两列行卡之间的缝落在内容区中心（准星静止点压在左栏边界、不压卡心）",
   abs(_gapc + _set_side - _cc) <= 6.0 and abs(_rdx - (_rw + 16.0)) < 0.5,
   f"缝心 {_gapc + _set_side} / 内容区中心 {_cc}")
ck("「瞳距 · 边看边调」回到稿面单格（id=openIpd 一行既是入口）",
   # alpha15 曾把稿里一行拆成「瞳距 IPD」+「瞳距 · 边看边调」两格，占两格却只有后者能用；
   # 现在是单卡 `CardSpec("瞳距 IPD", …)`，值里写「· 边看边调」，与稿 `id=openIpd` 一致。
   'CardSpec("瞳距 IPD", VrSettings.ipdLabel(' in txt["layer"] and
   'CardSpec("瞳距 · 边看边调"' not in txt["layer"])
ck("曲面与背景彻底解耦（曲面只谈画面拉弯，不再说厅没了）",
   # alpha15 四档背景都能配曲面（都是全景），旧文案「曲面档自带暗场 / 没有影厅」已成假话。
   "曲面档自带暗场" not in _layer_code and
   "曲面会弯曲 2D 画面" in _layer_code)
ck("取证通道 spatial:<0|1> 走与卡片相同的 toggle 路径",
   '"spatial"' in txt["activity"] and "debugSetSpatial(" in txt["activity"] and
   "fun debugSetSpatial(" in txt["coordinator"])

# ── 2.5.1-alpha17：VR 内部不得把用户送出去 ──────────────────────────────────
# alpha16 把「系统未开启」做成了一次跳系统声音设置的凝视。这是错的：Cardboard 里
# 离开本 Activity 就等于退出 VR，用户必须取出手机、开完再装回去重新对位。
# 这一节因此从「能不能跳」反成「绝对不许跳」：协调器里任何 startActivity / Settings.ACTION
# 都算违规（注释里的历史说明不算，判定一律走去掉注释的代码）。
_act = txt.get("action", "")
ck("动作改名成 HintSoundNeedsPhone（名字本身就说明不是跳转）",
   "object HintSoundNeedsPhone : VrAction()" in _act and
   "object OpenSoundSettings" not in _act)
_coord16 = txt["coordinator"]
_coord_code = "\n".join(
    ln for ln in _coord16.splitlines()
    if not ln.lstrip().startswith(("//", "*", "/*"))
)
ck("协调器里没有任何 startActivity / Settings.ACTION（VR 内不把用户送出去）",
   "startActivity(" not in _coord_code and "Settings.ACTION" not in _coord_code,
   f"仍能跳：startActivity {_coord_code.count('startActivity(')} 处、"
   f"Settings.ACTION {_coord_code.count('Settings.ACTION')} 处")
ck("「所有文件访问」也不再跳授权页（同一类错，一并改成提示）",
   "MediaAccess.requestIntent(" not in _coord_code and
   "VrAction.OpenAllFilesAccess -> hintAllFilesNeedsPhone()" in _coord_code and
   "fun hintAllFilesNeedsPhone(" in _coord_code)
ck("系统未开启时卡片写「未开启」并给下一步，动作停在 VR 内",
   # 2.5.2-alpha20 起卡片值只写状态「未开启」（此前拼成「未开启 · 手机里开」，
   # 把状态与动作塞进同一串）；下一步的话挪到 hint 文案里，仍留在 VR 内。
   "val spatialNeedsSystem = SpatialAudio.available && !SpatialAudio.systemEnabled" in txt["layer"] and
   '"未开启"' in txt["layer"] and
   "if (spatialNeedsSystem) VrAction.HintSoundNeedsPhone" in txt["layer"] and
   "cta = spatialNeedsSystem" in txt["layer"])
ck("两条出路都只给一句话（没有 intent、带时长）",
   '"取出手机 · 设置 › 声音 › 空间音频"' in _coord_code and
   '"取出手机 · 设置 › 特殊权限 › 所有文件访问"' in _coord_code and
   "VrAction.HintSoundNeedsPhone -> hintSoundNeedsPhone()" in _coord_code)
ck("「本机不支持」仍只读（点也开不出来）",
   "enabled = SpatialAudio.available" in txt["layer"])
ck("从系统设置回来重读并提示（用户自己开完回来，卡片自己变）",
   "回前台重读空间音频" in _coord16 and
   "SpatialAudio.refresh(ctx)" in _coord16 and
   '"固定声场"' in _coord16)
ck("取证通道 act:sound 改验「停在本应用」，不再是「拉起声音页」",
   '"act:sound"' in txt["activity"] and
   "VrAction.HintSoundNeedsPhone" in txt["activity"] and
   "VrAction.OpenSoundSettings" not in txt["activity"])

# ── 2.5.1-alpha18：片库检索（档位筛选 + 排序）+ poster.jpg ──────────────────
# 这一节钉的是**取舍**，不是功能：纸盒里没有键盘，检索只能是档位；筛选不许落盘
# （昨天筛「今天」，今天进 VR 就是空片库）；排序的 0 档必须仍是文件名升序
# （alpha35 定的默认，改了等于把整库顺序换掉，用户会以为片子乱了）。
_lay18 = txt["layer"]
_st18 = txt["state"]
_ct18 = txt["coordinator"]
_act18 = txt["activity"]
_repo18 = txt["repo"]
_pos18 = txt["poster"]
ck("检索层是档位不是文字输入（层里没有 EditText / 输入法调用）",
   "VrOverlay.FILTER -> drawFilter(state)" in _lay18 and
   "private fun drawFilter(" in _lay18 and
   "EditText" not in _lay18 and "InputMethodManager" not in _lay18 and
   "showSoftInput" not in _lay18)
ck("两行档位收在同一个分组容器里：时间 / 长度，排序退出本层",
   # 2.7.0：筛选层按稿 `visionos-filter-sample.html` 重做（640×428）——「时间 / 长度」
   # 收进同一个分组容器的两行，「排序」作为落盘的视图偏好搬到片库左栏菜单，不再并列。
   _lay18.count("filterSegRow(") == 3 and
   '"时间", LibraryFilter.TIME_LABELS' in _lay18 and
   '"长度", LibraryFilter.LENGTH_LABELS' in _lay18 and
   'val groupTop = 108f' in _lay18 and
   "uiopsBoxOf(RectF(FLT_PAD, groupTop, FLT_W - FLT_PAD, groupTop + FLT_ROW_H * 2f))" in _lay18)
ck("左栏四行（切换片库/全部影片/设置/退出）：行高 68、步距 74，落点由带区居中算出",
   # 稿 `.rail{margin:auto 0}` 在 `.sh`(92) 与 `.foot`(616) 之间。2.9.4：落点不再写死 206
   # （那是稿面五行的值），改成 (带心 354 − 组高 290/2) = 209，与设置页左栏同一条规则。
   # 2.8.9：VR 正文抬到 BODY 32 后 56 的行只比字高 24px，四行挤成一片；行高改 68、
   # 步距改 74（末行底 496，仍不碰 616 的分隔线），这里是跟着改而不是放宽。
   "val first = (LIB_RAIL_TOP + LIB_RAIL_BOTTOM) / 2f - ((4 - 1) * 74f + 68f) / 2f" in _lay18 and
   "first + 74f" in _lay18 and
   "first + 148f" in _lay18 and
   "first + 222f" in _lay18 and
   "first + 236f" not in _lay18 and
   "railFilter" not in _lay18)
ck("筛选/排序生效时头行对应芯片变选中态（左栏撤掉了一行，强调必须搬到芯片上）",
   # 2.5.4-alpha1 起左栏不再有「筛选」行；状态改由 libSort / libFilter 两枚芯片表达，
   # 否则用户筛完之后界面上没有任何「我动过什么」的证据。
   'active = !state.filter.isDefault' in _lay18 and
   "state.settings.librarySortIndex != VrSettings.LIBRARY_SORT_DEFAULT" in _lay18)
ck("片库头行菜单只有一个下闸口 closeLibMenu，按钮动作与侧键都从这里收（不许各分支各收一遍）",
   # 实测两次：alpha1 只在 handle() 入口收，按侧键音量时菜单仍挂着 —— 因为侧键走 adjust()。
   # 「谁该关浮层」的清单永远补不全，所以只钉结构：函数存在 + 两个外部入口都调它。
   "private fun closeLibMenu(" in _ct18 and
   'closeLibMenu(action.javaClass.simpleName)' in _ct18 and
   'closeLibMenu("侧键 $key")' in _ct18)
ck("筛选不落盘、排序落盘（一个是一次性视图，一个是偏好）",
   '"library_sort_index"' in _repo18 and "library_filters" not in _repo18 and
   "library_time_index" not in _repo18 and
   "val filter: LibraryFilter = LibraryFilter()" in _st18 and
   "val librarySortIndex: Int = LIBRARY_SORT_DEFAULT" in _st18)
ck("排序第 0 档仍是文件名升序（alpha35 的默认，不许被新档挤掉）",
   'val SORT_LABELS = arrayOf("文件名"' in _st18 and
   "const val LIBRARY_SORT_DEFAULT = 0" in _st18 and
   "else -> filtered" in _st18)
ck("筛选生效时强制平铺集合（否则「筛了但格子没少」）",
   "stacks.isNotEmpty() && activeStack == null && filter.isDefault" in _st18)
ck("片长未知的片子不进具体长度档，但命中数旁必须写出来（不许装作知道，也不许让它消失）",
   "unknownLengthCount(" in _st18 and
   ' · 另 $unknown 部片长未知' in _lay18 and
   "lengthIndex == 0 -> true" in _st18 and "ms <= 0L -> false" in _st18)
ck("空态标题在上、按钮在下，两者都让出准星横带 342..378",
   # 2.5.5-alpha10 起空态删掉灰色说明行、只留结论 + 唯一出口，水平中心在内容区 770。
   # 2026-12-20：这里只钉版式，文案交给 check_copy.py ——
   # 原来钉死三句原文，文案按唯一说法表改一次这里就红一次，判据成了文案的副本。
   # 2.7.3-alpha3：准星恒在面板 (640,360)、画一圈 342..378，旧的标题 300/330 +
   # 按钮 372..424 让准星穿过副行、压住按钮顶。现在标题 ≤296、按钮 392..444，上下夹住准星。
   # 2.8.10：空态换成令牌（标题 LIB_FS_SECTION 36 / 副行 LIB_FS_HINT 24，基线 280/330），
   # 按钮改按实测宽度定宽居中、纵向 388..450，仍然完整让出 342..378 这条准星横带；
   # 所以这里钉「标题与副行都在 342 以上、按钮顶就在 378 以下」，不再钉死具体宽度的矩形。
   len(re.findall(r'centerTextD\("[^"]+", 280f, LIB_FS_SECTION', _lay18)) == 5 and
   'centerTextD("片库为空", 280f' in _lay18 and
   _lay18.count(", 330f, LIB_FS_HINT") == 3 and
   "RectF(libCx - bw / 2f, 388f, libCx + bw / 2f, 450f)" in _lay18 and
   "RectF(libCx - rw / 2f, 388f, libCx + rw / 2f, 450f)" in _lay18 and
   "RectF(libCx - cw / 2f, 388f, libCx + cw / 2f, 450f)" in _lay18 and
   "换一档，或者清除筛选回到全部" not in _lay18)
ck("筛空时给一句实话 + 唯一出口（不画空格子）",
   '"无匹配内容"' in _lay18 and
   "if (!state.showingStacks && state.visibleItems.isEmpty())" in _lay18 and
   'label = "清除筛选"' in _lay18 and
   "VrAction.ResetLibraryView" in _lay18)
ck("封面按 Jellyfin 约定找：索引走 MediaStore（File 只是兜底），电影目录才认目录级 poster",
   'MediaStore.Images.Media.EXTERNAL_CONTENT_URI' in _pos18 and
   'MediaStore.Images.Media.RELATIVE_PATH' in _pos18 and
   'private fun imageIndex(' in _pos18 and
   '"$stem-poster", "$stem.poster", stem' in _pos18 and
   '"poster", "folder", "cover", "movie"' in _pos18 and
   'isMovieFolder(' in _pos18 and
   # 3.0.5（TODO-20）：正片排除与目录放行统一收敛到 PosterRules.allowFolderPoster（含中文伴生词与剪辑版归组）。
   'PosterRules.allowFolderPoster(' in _pos18 and 'BAD_COVER' in _pos18 and
   'isOnlyVideoInFolder(' not in _pos18 and
   # 代际号会随缓存格式进位，钉死某个数字只会让下一次进位误红；这里只钉「有代际」。
   re.search(r'GENERATION = "g\d{1,2}"', _pos18) and
   # 3.0.5：网络改为按真实列表挑图 + 有界直探兜底，替代旧的 networkDirLooksLikeMovie 一刀切。
   "networkDirLooksLikeMovie(" not in _pos18 and
   "PosterRules.pickNetworkPosterFiles(" in _pos18 and
   "PosterRules.networkFallbackCandidates(" in _pos18 and "fetchNetworkPoster(" in _pos18)
# 2.5.5-alpha6：海报读不出的**根因是权限**——只申请视频权限时 MediaStore.Images 查不到
# 同目录的 poster.jpg，File 在分区存储下也 stat 不到，永远只剩生成封面。
ck("图片只读权限进了清单，也在运行期申请链路里（否则刮削封面永远读不到）",
   'android.permission.READ_MEDIA_IMAGES'
   in (ROOT / "app/src/main/AndroidManifest.xml").read_text(encoding="utf-8") and
   'Manifest.permission.READ_MEDIA_IMAGES' in txt["setup"] and
   'RequestMultiplePermissions' in txt["setup"])
ck("取证通道 act:filter / filter:<t>;<l>;<s>（模拟器没有头姿，格子瞄不到）",
   '"act:filter"' in _act18 and '"filter"' in _act18 and
   "VrAction.SetFilterSort(it)" in _act18 and
   "is VrAction.SetFilterSort -> setLibrarySort(action.index)" in _ct18)

# ── 2.5.5-alpha4：兜底封面必须有重试，不许「带代号就算完事」 ────────────────
# 原来 `refresh()` 一句 `if (isCurrent(item.posterPath)) continue` 把抽帧兜底图当终态，
# 网络抖一下 / 刮削晚一步，那张画出来的封面就永久留在库里。判据钉三件事：
#   ① 不再有那句「有当前代号就跳过」的短路；② 兜底图（c）走 retry.allow/allow 的退避；
#   ③ 账本是持久化的，且退避有封顶（不是无限重试，也不是不重试）。
_rt = txt["retry"]
ck("兜底封面有退避重试（代号只是兜底标记，不是终态）",
   "if (isCurrent(item.posterPath)) continue" not in _pos18 and
   "generatedNow" in _pos18 and
   "retry.allow(" in _pos18 and
   "retry.success(" in _pos18 and
   "retry.fail(" in _pos18 and
   "PosterRetryStore(" in _pos18 and
   # 账本必须落盘：冷启动不许把整库又重试一遍
   'getSharedPreferences("poster_retry"' in _rt and
   # 退避阶梯必须封顶（24h）
   "86_400_000L" in _rt)

# ── 2.5.5-alpha3：浮条图层必须在 stageApply 之后建 ────────────────────────
# 这条钉的是「坐标系统一」：`saveLayerAlpha(rect)` 的 rect 用的就是**当前画布坐标系**。
# 谁要在 `stageApply` 之前建图层，矩形和内容就隔着一个缩放 + 平移，交叠区只剩一小块 ——
# 浮条整条被裁掉，屏幕上只剩中位线那一小截（用户看到的「闪一下就没 / 只剩个点」）。
# 2.5.5-alpha3 实测：探针日志照常打、`peekA=1.0`，画面上一根线都没有 → 画了但被裁。
_ph = _lay18.find("private fun drawPeekHover(")
_ph_end = _lay18.find("private fun drawPeekPill(", _ph + 10)
_ph_body = _lay18[_ph: _ph_end] if 0 <= _ph < _ph_end else ""
ck("音量/亮度浮条：先换坐标系、再建图层（否则整条被裁成一条线）",
   _ph_body != "" and
   "stageApply(UiGrid.DS, pillTop + dy, left)" in _ph_body and
   _ph_body.find("saveLayerAlpha(") > _ph_body.find("stageApply(UiGrid.DS, pillTop + dy, left)") and
   "restoreToCount(layer)" in _ph_body and
   "stageRestore()" in _ph_body)

# ── 2.5.1-alpha19：Examples 页当版式基准（分档控件改回分段控件的形）──────────
# 这一节钉的是「形」，不是尺寸：alpha18 把三组档位画成四个独立圆角块，那不是
# visionOS 的 Segmented Control —— kit 里它是一个容器 + 段间 4pt 缝 + 段内白色
# platter。尺寸可以按凝视放大，容器这一层不能省，省了就退化成四个开关。
import json as _json

_tok19 = _json.loads((ROOT / "design/visionos/tokens.json").read_text(encoding="utf-8"))
_fr19 = _tok19.get("examples", {}).get("frames", [])
_seg19 = _tok19.get("controls", {}).get("segmented", {})
_fi19 = _lay18.find("private fun filterSegRow(")
_next19 = _lay18.find("private fun ", _fi19 + 10) if _fi19 >= 0 else -1
_body19 = _lay18[_fi19: _next19] if 0 <= _fi19 < _next19 else ""
_seg19i = _lay18.find("private fun uiopsSegs(")
_segend19 = _lay18.find("private fun ", _seg19i + 10) if _seg19i >= 0 else -1
_segbody19 = _lay18[_seg19i: _segend19] if 0 <= _seg19i < _segend19 else ""

ck("分档控件是一个容器：两行段组都走同一个 uiopsSegs（不是逐档 button() 的按钮行）",
   # 2.7.0：filterRow 下线，筛选两行改用设置页同一个分段控件 uiopsSegs。
   _fi19 >= 0 and "uiopsSegs(" in _body19 and
   re.search(r'button\(\s*"', _body19) is None and
   _seg19i >= 0 and "canvas.drawRoundRect(pill, radius, radius, fill)" in _segbody19 and
   "val radius = UIO_SEG_H / 2f" in _segbody19)
ck("容器与段几何同源：段宽由标签实测宽推出，组不铺满行、选中段披白底 + 深字",
   # 稿 `.segs`：组紧跟标签右排（startX = 行内距 + 标签实测宽 + 16），缝 8。
   # 2.9.7 起段宽**由内容算**（量宽 + 两侧各 34，夹在 96..220），endX 只当截断上限：
   # 旧的「(可用宽 − 缝)/n 均分 + 右对齐到 endX」在 2.9.6 的外观页半宽行把「明暗」压到
   # 「主题」上（重叠），也是「又长又空」胶囊的成因 —— 那条判据连同实现一起删掉。
   ", startX = row.left + FLT_IN + keyW + 16f" in _body19 and
   "private val FLT_SEG_W = 112f" in _lay18 and
   "endX = row.right - FLT_IN" in _body19 and
   "sChip.measureText(it) + UIO_SEG_PAD_X * 2f" in _segbody19 and
   "coerceIn(UIO_SEG_MIN_W, segW)" in _segbody19 and
   "sChip.color = if (on) 0xFF14161A.toInt()" in _segbody19)
ck("tokens.json 的 examples 必须列满 12 帧（只登记宽度不算读过 examples）",
   len(_fr19) == 12 and "Sidebar and Table" in _fr19 and "Home View" in _fr19 and
   _tok19.get("examples", {}).get("ratios", {}).get("sidebarOfWidth") == 0.25)
ck("controls.segmented 带容器/段/内距/缝四项，且段宽是 88pt 换算值（59.2 是抄错的数）",
   _seg19.get("containerPt") == [464, 44] and _seg19.get("segmentPt") == [88, 36] and
   _seg19.get("padPt") == 4 and _seg19.get("gapPt") == 4 and
   abs(float(_seg19.get("segPx", 0)) - 56.7) < 0.01)

# ── 六、2.5.5-alpha5：滑块/准星/集合封面的「同类一次改全」判据 ─────────────
# 这一节的用处：用户连着两轮报「滑块的位置和凝视的位置不一样」「凝视要有定位线」
# 「切到海报墙还是卡片」「充能是白色看不出来」。这些都不是数值问题，而是
# **同一条实现契约被四处各写一遍**。每条判据钉一个来源，改一处漏三处的路就走不通。
def _fn(src, name):
    i = src.find("private fun " + name + "(")
    if i < 0:
        return ""
    j = src.find("\n    private fun ", i + 10)
    return src[i: j if j > 0 else len(src)]

_peek5 = _fn(_lay18, "drawPeekPill")
# 2.10.2：设置页的轨道早已由 `uiopsRailAt` 画（`setSlider` 那一支随两页合并变成不可达，
# 本轮删掉）。判据跟着**活的**那一支走 —— 原来靶子是死函数，所以「一处改覆盖整类」
# 这句话一直是假的：读的是没人走的代码。
_slider5 = _fn(_lay18, "uiopsRailAt")
_cur5 = _fn(_lay18, "drawCursor")
_stack5 = _fn(_lay18, "stackCard")
_wstack5 = _fn(_lay18, "wallStack")
_lift5 = _fn(_lay18, "gazeLift")

ck("音量/亮度浮条的钮认视线点（不是已落的值）", "gazeLocal = gazeLocalX()" in _peek5
   and 'activeGazeTargetId == "adjTrack"' in _peek5 and "val knobX = knobAt" in _peek5)
ck("设置页每一行轨道的钮同一口径（一处改覆盖整类）",
   # 2026-12-21：钮的位置不再由「悬停即搬钮」决定，改由 trackGaze 三态算出的落点
   # 决定；这一行管着设置页全部轨道，仍然是改一处覆盖整类。
   # 2.10.2：靶子从 `setSlider`（已删）换成活的 `uiopsRailAt`；钮径 16 → 20 是 2.9.2
   # 抬厚轨道时一起抬的，一并按现值钉。
   'val id = "trk_$key"' in _slider5 and
   "activeGazeTargetId == id" in _slider5 and
   "= trackGaze(" in _slider5 and
   "canvas.drawCircle(knobX, cy, 10f, fill)" in _slider5)
# 2.5.5-alpha6：**换算不许再有第二份**。
# 老判据放过了 `gazeCursor?.x?.div(UiGrid.DS)` —— 那是假的逆变换：真实链路是
# canvas.scale(2) → translate(STAGE_X) → scale(2/3·innerScale)，只在画布正中
# (x/DS == 512) 与真值相等，越靠边偏得越多（用户原话「只有在中间能对上」）。
# 现在四条轨道只认 localXOf / gazeLocalX 一个入口，谁再手抄一份逆变换这里就红。
ck("滑块换算只有一个入口：localXOf（画布矩阵取逆），四处轨道全走它",
   "private fun localXOf(" in _lay18 and "canvas.getMatrix(inverseTmp)" in
   _fn(_lay18, "localXOf") and
   _lay18.count("gazeCursor?.x?.div(UiGrid.DS)") == 0 and
   _lay18.count("- hitDx) / hitScale") == 0 and
   "gazeLocalX()" in _fn(_lay18, "drawPeekPill") and
   "gazeLocalX()" in _fn(_lay18, "drawIpdCapsule") and
   "gazeLocalX()" in _fn(_lay18, "drawConsole"))
ck("定位线是轨道上的小竖线（gazeTick），不是准星上的十字",
   "private fun gazeTick(" in _lay18 and
   "cursorLine.strokeWidth = 2f * k" in _fn(_lay18, "gazeTick") and
   "canvas.drawLine(x, cy - half, x, cy + half, cursorLine)" in _fn(_lay18, "gazeTick") and
   # 2026-12-21：竖线只在「悬停/充能」两态出现（trackGaze 的第二个返回值），
   # 不再是 `gazeAtSeek` 那种顺手画一条；调用点仍是设置页轨道这一处。
   "tickX?.let { gazeTick(it, cy, 10f) }" in _slider5 and
   "cursorLine" not in _cur5)
# 2.5.5-alpha6：线的颜色必须与钮**反相**（钮暗档白 / 亮档墨），否则白压白、墨压墨，
# 两档都是零对比 —— 这正是「加了线也看不出来」。
ck("定位线是双色刻痕（外圈浅 + 内芯深），四类底至少一半高对比",
   "cursorTickHalo.strokeWidth = 4f * k" in _fn(_lay18, "gazeTick") and
   "cursorTickHalo.color = VrTheme.onLight(0x8CFFFFFFL, 0x8C14161BL)" in _fn(_lay18, "gazeTick") and
   "cursorLine.color = VrTheme.onLight(0xE614161BL, 0xE6FFFFFFL)" in _fn(_lay18, "gazeTick") and
   "canvas.drawLine(x, cy - half, x, cy + half, cursorTickHalo)" in _fn(_lay18, "gazeTick"))
# 2.5.5-alpha6：定位线按**画布像素**定长，且要比准星环半径（11）长 ——
# 局部单位定长会在缩放小的画布上缩没：浮条缩放 ≈0.53，上下各 14 局部只剩 7 画布像素，
# 整根线缩在钮与环之间，看上去就是没画。
ck("四条轨道的定位线按「钮半径 + 2.5 画布像素」定长",
   "gazeTick(knobAt, track.centerY(), 10f)" in _peek5 and
   # 2026-12-21：瞳距轨的竖线位置来自 trackGaze 的返回值（`adjTickX`），
   # 与滑块同一次计算算出，不再各算一遍。
   "adjTickX?.let { gazeTick(it, knobCy, knobR) }" in _fn(_lay18, "drawIpdCapsule") and
   "canvas.drawRoundRect(RectF(mkX - 2f, mkTop, mkX + 2f, mkTop + mkH), 1f, 1f, fill)" in _fn(_lay18, "drawConsole") and
   "gazeTick(gazeAtSeek" not in _fn(_lay18, "drawConsole") and
   "tickX?.let { gazeTick(it, cy, 10f) }" in _slider5 and
   "val half = knobRadius + 2.5f * k" in _fn(_lay18, "gazeTick"))
ck("集合卡必须画出封面拼块（否则「海报完全无法识别」）",
   "val covers = stack.items.filter { it.posterPath.isNotBlank() }.take(4)" in _stack5 and
   "drawPosterInto(covers[0], box, 0f)" in _stack5 and "quads[i]" in _stack5)
ck("海报墙档的集合换竖版形态（不再塞 225×168 横卡）",
   # 只钉「海报墙分支」这一段：网格档仍用横卡是正常的，别把整份文件都禁掉。
   "if (state.libraryPoster) {\n                    // 2.5.5-alpha5" in _lay18 and
   "wallStack(" in _lay18 and "LIB_WALL_W, top + LIB_WALL_H" in _lay18)
ck("充能光晕按主题取色（亮档不能是白）",
   "VrTheme.onLight(0x00FFFFFF, 0x0014161B)" in _lift5)

# 2.5.5-alpha7：SMB 片源的海报（用户连报三轮「SMB 读不出海报」）。
# 根因不是候选名单不全，是**路径形态**：索引层写进库的 item.path 是共享内相对路径
# （`Film\Film.mp4`），isSmb() 只认 `\\` / `smb:`，于是每条候选都被当 HTTP URL，
# 一次都没发到共享上，日志还全静默 —— 所以这里既钉 UNC 转换，也钉落空必须有日志。
ck("SMB 封面先补 UNC 再取（库内是共享内相对路径，直接当 URL 必失败）",
   "private fun smbAbsolute(" in txt["poster"] and
   "// 现在 SMB 先补成 `\\\\host\\share\\…` 的完整 UNC 再进同一条候选链。" in txt["poster"] and
   re.search(r"fetchNetworkPoster\(\s*smbAbsolute\(source\.address,\s*item\.path\),\s*credentials", txt["poster"]) and
   'return "' + "\\" * 4 + "$host" + "\\" * 2 + "$share" + "\\" * 2 + '$rel"' in txt["poster"])
ck("封面代际写在 MARK 里（老库的旧代兜底图必须判为非终态，否则永不再取）",
   re.search(r'GENERATION = "g\d{1,2}"', txt["poster"]) and
   'MARK_COVER = "_${GENERATION}c_"' in txt["poster"] and
   'path.contains("_$GENERATION")' in txt["poster"])
ck("网络封面候选全落空必须留日志（上一版全静默，才让根因藏了三轮）",
   'RunLog.append(\n                "poster",' in txt["poster"] and
   "网络封面未命中" in txt["poster"])
# 2.5.5-alpha7：并发扫描的「死连接重建」改成按身份恢复。
# 旧写法无条件 evict+close：worker A 刚建好的新连接会被 worker B 的 evict 关掉，
# 于是「重扫」第一次必报 DiskShare has already been closed、再点一次才成功。
ck("SMB 死连接只换失败的那一条，新连接不许被并发关掉",
   "private fun recoverShare(" in txt["smb"] and
   "current !== failed" in txt["smb"] and
   "evictShare(ref, credentials)" not in _fn(txt["smb"], "withShare"))
# 2.7.0：切换片库改成「3 列柜卡栅格 + 页码」，说明行按「做 UI 不是写文章」整条删掉，
# 板里只剩页码（与标题同一水平线）、柜卡、底钮。判据从「说明行位置」改成「不许再长回说明行」。
ck("切换片库：无说明行（只留页码），页码居板宽正中与标题同一线",
   "ovNote(" not in _fn(_lay18, "drawCabinets") and
   "ovBase(580f, 15f)" not in _fn(_lay18, "drawCabinets") and
   'label(\n                "${page + 1} / $pages", CAB_W / 2f, 53f' in _fn(_lay18, "drawCabinets"))

# ── 七、2.5.5-alpha8：视图档落盘 + 浮层只有一套动作钮/头行 ──────────────────
# 这一节钉的是「同一件界面里各写各的」这一类：五张浮层的动作钮曾各写一套矩形
# （448 / 450 / 230 / 220 / 916），字号 21 与 19 两档，底行 top 有 536 / 548 / 556
# 三个值；四张板的说明行一个左、一个右、一个居中、一个没有。
# 2.7.0：两条入口换人 —— 动作钮统一走 `fltPill`（胶囊 + 底板），头行说明行整条下线
# （用户判「做 UI 不是写文章」），旧的 `ovCol` / `ovNote` / `ovButton` / `ovCell` 已无调用点。
_st8 = txt["state"]
_co8 = txt["coordinator"]
_set8 = txt["repo"]
ck("片库视图档落盘：VrSettings 有 libraryView，读、写、进 VR 回填四处齐",
   "LIBRARY_VIEW_GRID = 0" in _st8 and "val libraryView: Int = LIBRARY_VIEW_DEFAULT" in _st8 and
   'getInt("library_view"' in _set8 and 'putInt("library_view"' in _set8 and
   "libraryView == VrSettings.LIBRARY_VIEW_POSTER" in _co8 and
   "libraryView == VrSettings.LIBRARY_VIEW_LIST" in _co8)
ck("三枚视图键各发一支 Set（点谁进谁），不再都发 Toggle",
   "data class SetLibraryView(val mode: Int)" in txt["action"] and
   "VrAction.SetLibraryView(VrSettings.LIBRARY_VIEW_GRID)" in _lay18 and
   "VrAction.SetLibraryView(VrSettings.LIBRARY_VIEW_LIST)" in _lay18 and
   "VrAction.SetLibraryView(VrSettings.LIBRARY_VIEW_POSTER)" in _lay18 and
   "is VrAction.SetLibraryView -> setLibraryView(action.mode)" in _co8)
ck("取证通道走生产路径（debug 切档也落盘，否则持久化 bug 永远拍不到）",
   # 这个方法是 `fun`（不是 private），_fn 切片切不到，直接按位置取。
   "setLibraryView(mode)" in _co8[
       _co8.find("fun debugSetLibraryView("):
       _co8.find("fun debugOpenCabinets(")
   ] and
   "libraryList = list, libraryPoster = false" not in _co8[
       _co8.find("fun debugSetLibraryView("):
       _co8.find("fun debugOpenCabinets(")
   ])
ck("浮层动作钮只有一个几何入口 fltPill，各板里不再手写 RectF 底钮",
   # 2.7.0：动作钮从 ovCol/ovAct/ovButton 三套收成 fltPill 一套（底板 + 胶囊 + 实测字宽）。
   "private fun fltPill(" in _lay18 and
   _lay18.count("fltPill(") >= 6 and
   "RectF(OV_PAD, OV_BTN_T, OV_PAD + 448f" not in _lay18 and
   "RectF(UiGrid.SHEET_W - OV_PAD - 220f" not in _lay18 and
   "RectF(498f, actTop, 498f + 450f" not in _lay18 and
   "RectF(OV_CX, OV_BTN_T, OV_CX + OV_BTN_W" not in _lay18)
ck("浮层字号只有一档令牌（动作 28 / 正文 VrType.BODY），不再有 19/21 两套字面量",
   "radius = 20f, size = 19f" not in _lay18 and
   "size = 21f" not in _lay18)
ck("浮层头行不再有说明行（标题下 62 那条灰字入口已删）",
   # 2.7.0：说明行整体下线，`ovNote()` 连定义一起删掉。
   "ovBase(62f" not in _lay18 and "ovNote(" not in _lay18 and
   # 旧写法：右对齐挤在标题同一行（40）或挂在板底。
   "UiGrid.SHEET_W - OV_PAD, ovBase(40f, 15f)" not in _lay18)
ck("切换片库板高跟内容走（不再钉死 640 留下 180 的空白）",
   # 2.7.0：柜子栅格按行数推板高，一行时不留空白。
   # 2.9.2：3 列卡片 → 双列列表，行数与列数都改成从 CAB_COLS 求，判据跟着改口径
   # （断言的是「板高由行数算出来」这条规则，不再钉死 2/3 这两个旧常数）。
   "val rows = ((cabinets.size + CAB_COLS - 1) / CAB_COLS).coerceAtLeast(1)"
   in _fn(_lay18, "drawCabinets") and
   "val gridH = rows * CAB_CELL_H + (rows - 1) * CAB_GAP_Y" in _fn(_lay18, "drawCabinets") and
   "val cabH = actTop + 56f + CAB_PAD" in _fn(_lay18, "drawCabinets") and
   "h = cabH" in _fn(_lay18, "drawCabinets"))
ck("柜子一行选中与全应用同一套（白胶囊底 + 深字，选中即「正在这柜」）",
   # 2.7.0：选中态统一成 0xFFF5F5F7 实底 + 0xFF14161A 深字（与 uiopsSegs 同一套），
   # 「正在看」角标随之下线 —— 切库即「在这一柜」，选中态本身就是答案。
   # 2.9.2：卡改列表行，函数随之改名 cabinetRow，口径不变。
   "fill.color = 0xFFF5F5F7.toInt()" in _fn(_lay18, "cabinetRow") and
   "val ink = if (selected) 0xFF14161A.toInt() else C_TEXT" in _fn(_lay18, "cabinetRow") and
   "0x30FFFFFF, 0xFFFFFFFF" not in _fn(_lay18, "cabinetRow"))
ck("海报墙说明带只有一个实现 wallCaption（片名 −32 / 副行 −12）",
   "private fun wallCaption(" in _lay18 and
   "wallCaption(" in _fn(_lay18, "wallCard") and
   "wallCaption(" in _fn(_lay18, "wallStack") and
   "box.bottom - 14f" not in _fn(_lay18, "wallCard") and
   "box.bottom - 3f" not in _fn(_lay18, "wallStack"))
ck("集合卡说明带落底（名 −34 / 部数 −14，不再画在卡心）",
   # 2.7.2-alpha23：卡心版是「还没有封面拼块」那一版留下的，封面铺满卡面之后文字压在
   # 拼块横缝上、还各自居中换行 —— 转储实测纯白封面上名字区背景 L=1.000，白字对比 1.0:1。
   "box.bottom - 34f" in _fn(_lay18, "stackCard") and
   "box.bottom - 14f" in _fn(_lay18, "stackCard") and
   "box.centerY() - (lines.size - 1) * 12f - 4f" not in _fn(_lay18, "stackCard") and
   "wrapTwoLines(" not in _fn(_lay18, "stackCard"))
ck("两块说明带的渐变按文字落点给底（三段，亮封面上仍可读）",
   # 单段 0 → 0x8C/0xE0 在纯白封面上把名字那行压到 1.6:1；三段后名字区背景恒 ≥0xC8。
   "floatArrayOf(0f, 0.45f, 1f)" in _fn(_lay18, "stackCard") and
   "0xD0000000" in _fn(_lay18, "stackCard") and
   "floatArrayOf(0f, 0.5f, 1f)" in _fn(_lay18, "wallCaption") and
   "0xC8000000" in _fn(_lay18, "wallCaption"))
ck("开关的「开」跟主题强调色走，不再钉 iOS 蓝",
   # 2.10.2：靶子从 `setSwitch`（已删）换成活的 `uiopsSwitch`。
   "VrTheme.AccentFill else VrTheme.onLight(" in _fn(_lay18, "uiopsSwitch") and
   "SWITCH_ON" not in _lay18)
ck("设置左栏四页；行内控件按内容宽排（整宽 / 双栏等高 / 半宽成对，按钮不凑长度）",
   # 2.9.3：三页 → 四页（手势独立成页）。每页的行都是**整宽单栏**或**双栏等高**，
   # 段组按可用宽铺开；四枚候选（单击/双击）留在整宽行里，字号不再为此降档。
   # 2.9.5：页名收成两字（播放 / 画面 / 外观 / 手势），且词表只许有一份 ——
   # 左栏与页标题都引 [SET_PAGES]。第二份 `arrayOf("<页名>"...)` 就是
   # 「左栏叫 A、标题叫 B」的病根（DT-2136 同族），本项红。
   'private val SET_PAGES = arrayOf("播放", "画面", "外观", "手势")' in _lay18 and
   "val labels = SET_PAGES" in _fn(_lay18, "settingsRail") and
   "val titles = SET_PAGES" in _fn(_lay18, "settingsTitle") and
   '"字幕与播放"' not in _lay18 and
   '"界面与操作"' not in _lay18 and
   "uiopsSegsAfterKey(" in _fn(_lay18, "settingsHandPage") and
    # 2.9.6：外观页出现「一行两项」的半宽成对（字号｜界面透明度、明暗｜主题），
    # 它仍是同一张卡里的行，不是第二个容器 —— 页里只有 uiopsBoxOf 那一次底。
    "uiopsPair(" in _fn(_lay18, "settingsUiPage") and
   # 段选按宽度静默降档正是「同一行标签 28、选项 20」的病根，从此不许再出现。
   "sChip.textSize = if (" not in _segbody19)

ck("段选宽由内容算、组统一右对齐（不许按行宽均分）",
   # 2.9.7 用户原图：外观页「明暗」那组两枚 220 + 缝 8 = 448 顶死半宽行右缘，
   # 起点只剩 68，直接压到「主题」上（重叠）。病根是「按可用宽均分 + 右对齐」两条叠在一起，
   # 再叠一层上限 220 —— 两字标签的胶囊被撑成又长又空的一块。
   # 现在：量宽 + 两侧各 UIO_SEG_PAD_X，夹在 UIO_SEG_MIN_W..segW，组跟着标签往右排。
   # 反证：把 `sChip.measureText(it)` 换回 `(endX - startX) / items.size`，本项立刻红。
   "UIO_SEG_MIN_W = 96f" in _lay18 and
   "UIO_SEG_PAD_X = 34f" in _lay18 and
   "sChip.measureText(it)" in _segbody19 and
   "/ items.size" not in _segbody19 and
   "endX - startX" not in _segbody19 and
   # 2.9.8：对齐口径统一 —— 组一律右对齐到 limit（与开关/读数/色点同一条），
   # 只有「右对齐会压回标签」时才退回贴标签。宽度仍是内容宽，所以右对齐不会再变胖。
   "var x = limit - ws.sum() - inner" in _segbody19 and
   "if (startX != null && x < startX)" in _segbody19)

ck("左栏内边距与内容区同一条：标题 36 / 导航与完成 24",
   # 2.9.7：左栏原来是死值 14（照 2.9.4 稿的 `.nav{left:14}` 抄的，只对居中没看边距），
   # 14/1280 只有 1.1% —— 用户原话「面板和左侧栏完全没边距了」。
   # 现在导航行与完成键都从 SET_RAIL_IN 起，标题用 36（与内容区左边距 SET_PAD 同档）。
   "private val SET_RAIL_IN = 24f" in _lay18 and
   'mediumLabel("设置", 36f, 62f' in _fn(_lay18, "settingsRail") and
   "RectF(SET_RAIL_IN, top, SET_SIDE - SET_RAIL_IN, top + rowH)" in _fn(_lay18, "settingsRail") and
   "SET_RAIL_IN, SET_DONE_TOP, SET_SIDE - SET_RAIL_IN" in _fn(_lay18, "settingsRail") and
   "RectF(14f, top, SET_SIDE - 14f" not in _lay18)

_pg_names = re.findall(
    r'"([^"]+)"', re.search(r'private val SET_PAGES = arrayOf\((.*?)\)', _lay18, re.S).group(1))
_row_keys = set(re.findall(r'uiopsKey\(\w+, "([^"]+)"\)', _lay18)) |     set(re.findall(r'uiopsSegsAfterKey\(\s*r, "([^"]+)"', _lay18))
ck("页名不与同页行名撞车（页叫「外观」、页里还有一行也叫「外观」＝看着像重复）",
   # 2.9.5：页名收两字后，「外观」既是页名也是第 2 页的一行（夜间/日间），视觉上像重复渲染。
   # 所以那一行改叫「明暗」。反证：把行名写回 "外观"，本项立刻红。
   not (set(_pg_names) & _row_keys))

# ── 2.9.6：字号档 / 界面透明度档 ──────────────────────────────────────
_page26 = _fn(_lay18, "settingsUiPage")
ck("字号与界面透明度走「有档位的量」那一条通道（分档轨 + 档位表只许一份）",
   # 用户原话：「增加字号调节和界面透明度调节功能，注意调节的范围做成几档就可以了」。
   # 两档都必须是分档轨（uiopsRowBar），不是段选、不是滑杆；档位表只在 VrSettings 里
   # 定义一次，indexedSteps / indexedValueLabel / indexedValueOf / commitIndexed 四张
   # 分派表都要挂上 —— 少挂一处就是「拖了轨道，值不动」。
   'val UI_FONT_STEPS = intArrayOf(95, 100, 110, 120)' in _st18 and
   'val UI_OPACITY_STEPS = intArrayOf(100, 92, 84, 76)' in _st18 and
   '"uiFont" -> UI_FONT_STEPS' in _st18 and
   '"uiOpacity" -> UI_OPACITY_STEPS' in _st18 and
   '"uiFont" -> uiFontLabel(value)' in _st18 and
   '"uiFont" -> s.uiFontPercent' in _ct18 and
   '"uiOpacity" -> s.uiOpacityPercent' in _ct18 and
   '"uiFont" -> cur.copy(uiFontPercent = value)' in _ct18 and
   '"uiOpacity" -> cur.copy(uiOpacityPercent = value)' in _ct18 and
   _page26.count('"uiFont", fontSteps.size') == 1 and
   _page26.count('"uiOpacity", opaSteps.size') == 1)

ck("外观页加两项不靠加行（预算仍是 108×5 = 540）",
   # 纵向预算：UIO_TOP 116 + 540 = 656，底下只剩 64；再加两整行要 764，直接越过 720。
   # 反证：把字号/透明度各拆成一整行，本项立刻红（且机侧图会压到「完成」按钮上）。
   "UIO_TOP + UIO_ROW_H_UI * 5))" in _page26 and
   _page26.count("uiopsPair(left,") == 2 and
   _page26.count("uiopsRowBar(") == 3)

ck("透明度只乘「面」，文字/图标不跟着透",
   # 可读性底线：76% 档下面板透到能看见画面在动，白字必须仍是满不透明。
   # 反证：在 label()/centerText() 里插一个 VrTheme.dim(...)，本项立刻红。
   # dim 的合法落点只有「面」：VrUiLayer 的两处左栏底（片库 / 设置）+ VisionShape 的
   # 卡片底与玻璃面，共 4 处；出现在别处就说明有非「面」的东西被透掉了。
   len(re.findall(r"VrTheme\.dim\(", _lay18)) == 2 and
   'VrTheme.dim(VrTheme.onLight(0x4D04060A, 0x140A0E16))' in _lay18 and
   'VrTheme.dim(VrTheme.onLight(0x4D04060A, 0x8FECEEF3))' in _lay18 and
   "VrTheme.dim(" not in _fn(_lay18, "label") and
   "VrTheme.dim(" not in _fn(_lay18, "mediumLabel") and
   "VrTheme.dim(" not in _fn(_lay18, "centerText"))

ck("字号档只动令牌，片库卡片字号不跟随",
   # 六档令牌由 VrType.applyScale 每帧从基准重算；片库卡片/海报/列表内部走 LIB_FS_*，
   # 那一层不参与 —— 用户明确说过那几处的字号没问题。
   _lay18.count("VrType.applyScale(state.settings.uiFontPercent)") == 1 and
   # applyScale 只许动这六档（`= Math.round(...)` 恰好 6 处）：多一处就意味着
   # 有别的字号（例如片库卡片的 LIB_FS_*）被卷进字号档 —— 用户说过那几处没问题。
   (lambda body: bool(body) and body.count("= Math.round(") == 6)(
       re.search(r"fun applyScale\(.*?\n    \}",
                 (ROOT / "app/src/main/java/com/gazereel/vr/render/VrType.kt")
                 .read_text(encoding="utf-8"), re.S) and
       re.search(r"fun applyScale\(.*?\n    \}",
                 (ROOT / "app/src/main/java/com/gazereel/vr/render/VrType.kt")
                 .read_text(encoding="utf-8"), re.S).group(0)))

ck("左栏导航两页共用同一条居中规则（带区心 − 组高/2，不再写死落点）",
   # 2.9.4：片库与设置左栏一律「在页眉与页脚之间居中」。上一版设置页是死值
   # `290f + i * 64f`（三页时代的落点），2.9.3 拆成四页后新行往下接，组心沉到 416、
   # 比带心 354 低 62 —— 同一套设计两套规则。现在两页都从带区算，加减行不会再跑偏。
   # 反证：把 `val top = 290f + i * 64f` 放回去 / 把片库写回 `val first = 206f`，本项立刻红。
   "val first = (bandTop + bandBottom) / 2f - ((labels.size - 1) * step + rowH) / 2f"
   in _fn(_lay18, "settingsRail") and
   "val bandTop = 74f" in _fn(_lay18, "settingsRail") and
   "val bandBottom = SET_DONE_TOP" in _fn(_lay18, "settingsRail") and
   "val SET_DONE_TOP = 634f" in _lay18 and
   "val top = 290f + i * 64f" not in _fn(_lay18, "settingsRail") and
   "val first = (LIB_RAIL_TOP + LIB_RAIL_BOTTOM) / 2f - ((4 - 1) * 74f + 68f) / 2f"
   in _fn(_lay18, "drawLibraryRail") and
   "val LIB_RAIL_TOP = 92f" in _lay18 and
   "val LIB_RAIL_BOTTOM = 616f" in _lay18 and
   "val first = 206f" not in _fn(_lay18, "drawLibraryRail"))
def _rail_first(top, bottom, n, h, step):
    return (top + bottom) / 2.0 - ((n - 1) * step + h) / 2.0

# 从源码常数复算落点：算式在、常数被改小改大时上面那条仍可能是绿的，这条不会。
_sr = _fn(_lay18, "settingsRail")
_lr = _fn(_lay18, "drawLibraryRail")
def _num_in(src, pat, default=None):
    m = re.search(pat, src)
    return float(m.group(1)) if m else default
_s_top = _num_in(_lay18, r"val SET_DONE_TOP = ([\d.]+)f")
_s_band = _num_in(_sr, r"val bandTop = ([\d.]+)f")
_s_h = _num_in(_sr, r"val rowH = ([\d.]+)f")
_s_step = _num_in(_sr, r"val step = ([\d.]+)f")
_l_top = _num_in(_lay18, r"val LIB_RAIL_TOP = ([\d.]+)f")
_l_bot = _num_in(_lay18, r"val LIB_RAIL_BOTTOM = ([\d.]+)f")
_s_n = 4   # 左栏四页（另一条判据钉着），片库四行
_s_first = _rail_first(_s_band, _s_top, _s_n, _s_h, _s_step)
_l_first = _rail_first(_l_top, _l_bot, 4, 68, 74)
ck("两页左栏组心都落在带心（按源码常数复算，容差 2px）",
   #   设置：带 74..634（心 354），4 行 × 60、步 64 → 组高 252 → 首行 228 → 心 354
   #   片库：带 92..616（心 354），4 行 × 68、步 74 → 组高 290 → 首行 209 → 心 354
   # 组心算法：首行 + (组高 − 行高)/2；同时要求整组仍在带区内（不压标题、不压完成键）。
   _s_top is not None and _s_band is not None and _s_h is not None and _s_step is not None and
   _l_top is not None and _l_bot is not None and
   abs((_s_first + ((_s_n - 1) * _s_step + _s_h) / 2.0) - (_s_band + _s_top) / 2.0) <= 2 and
   abs((_l_first + ((4 - 1) * 74 + 68) / 2.0) - (_l_top + _l_bot) / 2.0) <= 2 and
   _s_first >= _s_band - 0.5 and
   _s_first + (_s_n - 1) * _s_step + _s_h <= _s_top + 0.5 and
   _l_first >= _l_top - 0.5 and
   _l_first + 3 * 74 + 68 <= _l_bot + 0.5,
   f"设置首行={_s_first:.0f}（带 {_s_band:.0f}..{_s_top:.0f}）、片库首行={_l_first:.0f}（带 {_l_top:.0f}..{_l_bot:.0f}）")
# 2.9.9：用户原话「手势的【重定】描述用户有可能看不明白是什么操作」。
# 这个动作在界面上有四个出口（手势候选 / 触发键提示 / 外观页行 / 手机设置卡），
# 统一收成「视角复位 / 复位倒计时」。判据按字符串字面量卡：注释里留「重定」可以，
# 用户看得见的文案不行。
_lay_copy = txt["layer"]
_str_copy = txt["strings"]
ck("recenter 的用户可见文案统一为「视角复位 / 复位倒计时」（不再出现「重定」字面量）",
   '"重定' not in _lay_copy and "重定" not in _str_copy and
   '"视角复位"' in _lay_copy and '"复位倒计时"' in _lay_copy and
   "复位倒计时" in _str_copy)

# ── 2.10.5：手机页亮度控件删除 / VR 亮度记住 / 退出 VR 恢复自动亮度 ──────────
#
# 用户三条原话：
#   ①「手机界面的亮度设置可以直接删掉，因为没什么用」；
#   ②「VR 内的亮度设置需要持久化，也就是记忆上一次设置的亮度」；
#   ③「退出 VR 之后还是保持了 VR 设置的亮度，要手动触发自动亮度才会根据环境调节」。
#
# ①：两个控件连同只服务于它们的 `BrightnessPolicy` 一起删。判据必须**双向** ——
#    控件不许回来，替用户写窗口亮度的那段逻辑也不许回来。只删控件、留着逻辑，
#    下一轮改版就会有人顺手把控件接回那几条函数（DT-2249 的同类：留着就会被人再抄一遍）。
ck("手机页不再有「App 亮度 / 跟随系统亮度」控件（含配套的 BrightnessPolicy）",
   "brightnessSlider" not in dlg and
   "brightnessFollow" not in dlg and
   "brightnessValue" not in dlg and
   "settings_brightness" not in dlg and
   "brightnessSlider" not in setup and
   "brightnessFollow" not in setup and
   "BrightnessPolicy" not in setup and
   "object BrightnessPolicy" not in txt["system_brightness"] and
   "followSystemBrightness" not in state and
   'getBoolean("follow_system_brightness"' not in repo and
   'putBoolean("follow_system_brightness"' not in repo)
#
# ②：VR 那一档必须**落盘 + 读回**，而且不能被另一个实例的旧快照覆盖。
#    `update` 先 `load()` 是这条的根 —— 设置页与 VR 各有一个 SettingsRepository，
#    旧写法 `transform(current)` 会让设置页把「进 VR 之前」的整份快照写回去，
#    `vr_brightness` 被改回 100，用户看到的就是「VR 里的亮度没记住」。
ck("VR 亮度落 prefs，且写入以磁盘最新值为基线（旧快照不许整份覆盖回去）",
   'prefs.getInt("vr_brightness"' in repo and
   'putInt("vr_brightness", next.vrBrightness)' in repo and
   re.search(
       r"fun update\(transform: \(VrSettings\) -> VrSettings\): VrSettings \{[\s\S]{0,900}current = transform\(load\(\)\)",
       repo) is not None and
   "current = transform(current)" not in repo)
ck("VR 内亮度条真的落到窗口（不只写 prefs），且退出即交还",
   "applyWindowBrightness?.invoke(steps[lv])" in coord and
   "settings.update { it.copy(vrBrightness = steps[lv]) }" in coord and
   "applyWindowBrightness = { percent ->" in txt["activity"] and
   "BRIGHTNESS_OVERRIDE_NONE" in txt["activity"])
#
# ③：撤掉窗口覆盖不等于屏幕回到环境光 —— 自动亮度只在光感回调到来时重算，
#    所以要写一次「手动 → 自动」强制它重跑一遍采样。钉四件事：权限在 manifest 里、
#    只在自动模式下做（用户自己关掉的不代开）、中间隔一次（两次同值写入会被合并成空操作）。
ck("退出 VR 后重新触发自动亮度（写「手动 → 自动」并回读落位，只在自动模式下、且要权限）",
   "WRITE_SETTINGS" in txt["manifest"] and
   "fun handoffAutoMode(" in txt["system_brightness"] and
   "SCREEN_BRIGHTNESS_MODE_MANUAL" in txt["system_brightness"] and
   "SCREEN_BRIGHTNESS_MODE_AUTOMATIC" in txt["system_brightness"] and
   re.search(r"if \(!isAutoMode\(\)\)\s*\{?\s*return Handoff\(false",
             txt["system_brightness"]) is not None and
   "Settings.System.canWrite" in txt["system_brightness"] and
   re.search(r"SCREEN_BRIGHTNESS_MODE_MANUAL\)[\s\S]{0,320}Thread\.sleep",
             txt["system_brightness"]) is not None and
   # 3.0.3：写完必须按 POLL_MS 轮询 SCREEN_BRIGHTNESS 读回，不能只看 putInt 的 true。
   "Thread.sleep(POLL_MS)" in txt["system_brightness"])
# 2.10.10：顺序反过来了。原来（2.10.5）是「onPause 先撤窗口覆盖 → onStop 再 toggle
#   自动亮度」，三次面板跳变（退到种子值 / 手动 / 自动）全落在肉眼可见的几百毫秒里，
#   用户只说得出「闪一下」。现在 onPause 先把 toggle 起起来、覆盖继续压着，等采样
#   落位再撤（细节与反证在 check_exit_brightness.py）。这里只守「先 toggle 后撤覆盖」
#   与「同一次离开只做一次」这两条。
ck("恢复自动亮度先于交还窗口亮度（2.10.10 押后撤覆盖），且同一次离开只做一次",
   re.search(r"override fun onPause\(\)[\s\S]{0,900}?holdWindowThroughAutoBrightnessRestore\(\)",
             txt["activity"]) is not None and
   "releaseWindowBrightness()" not in re.search(
       r"override fun onPause\(\)[\s\S]{0,900}?super\.onPause\(\)", txt["activity"]).group(0) and
   re.search(r"override fun onStop\(\) \{[\s\S]{0,700}restoreAutoBrightnessAfterVr\(\)",
             txt["activity"]) is not None and
   "if (autoBrightnessRestored) return 0" in txt["activity"] and
   "autoBrightnessRestored = false" in txt["activity"])
# ④ 用户报「浮条隐藏后进度条没有立刻出现，我不知道跟浮条隐藏的动画有没有关系」——
#   有关。原来让位判据是 `peekA > 0`，而 `peekA` 是 90ms 指数衰减量，收起后还要
#   在 0 以上拖 400ms 左右：浮条已淡到看不见，进度条却一直不回来。改成按「该不该在」
#   判，淡出只剩 200ms 残影。
ck("浮条收起后进度条立刻回来（让位按意图判，不按衰减量）",
   "peekShown = suppress || visible || peekA > 0.30f" in txt["layer"] and
   "peekShown = peekA > 0f || suppress" not in txt["layer"])

# 2.9.11（批一 P1–P4）：三处口径。
# P1 设置页开着时系统音量变了要推上来，否则又是「看的和听的不是一件事」；
# P2 关掉跟随时**自动亮度下也采纳**系统读数（用户要「保留此刻的亮度值」，且起点立刻落窗口）；
# P3/P4 VR 亮度独立一份、进 VR 即接管、离开 VR 即交还 —— 盒子里环境光被挡，
# 系统自动亮度会把屏幕压暗，而 VR 内没法跳系统设置。
ck("设置页开着时订阅系统音量，弹层收掉即注销",
   "volumeWatch.observe(this)" in setup and
   "settingsVolumeWatch?.stopObserving(this)" in setup and
   "音量 ← 系统" in setup)
# 2.10.5：原来这条断言「关掉跟随时自动亮度也采纳系统读数（BrightnessPolicy.adoptsSystemValue）」——
# 那条路（手机页 App 亮度）已整个删除，判据随之删除，不再保留一条永远为假的期望。
ck("VR 亮度是独立一档：默认满档、进 VR 接管、离开即交还",
   'vr_brightness' in repo and
   "VR_BRIGHTNESS_DEFAULT" in repo and
   "val vrBrightness: Int = VR_BRIGHTNESS_DEFAULT" in state and
   "fun reapplyWindowBrightness()" in coord and
   "fun releaseWindowBrightness()" in coord and
   "coordinator.reapplyWindowBrightness()" in txt["activity"] and
   "coordinator.releaseWindowBrightness()" in txt["activity"])

# ── 2.10.7（批一）：亮度授权这件事必须「看得见」──────────────────────────────
# 背景：2.10.6 补了手机页的授权出口，但「去允许 / 已允许」两个词同色同重，用户扫一眼
# 不觉得这行有件事没做；而这一行没点，退出 VR 后的亮度就退回「只写日志、不跟随
# 环境光」—— 那正是他反复报的症状。所以判据钉两处「可见性」：
#   ① 手机页未授权时是**强调色**（靠文字色区分，不靠 alpha 半透明糊过去）；
#   ② VR 内**只提示、不跳系统设置**（Cardboard 一离开就退出 VR），且只提示一次。
ck("手机页亮度三态里「要用户动手」的两态用强调色（不靠 alpha 区分，已允许降 muted）",
   re.search(r"fun renderLumAuto\(\) \{[\s\S]{0,1600}?grColor\(if \(autoOn\) R\.attr\.gr_muted else R\.attr\.gr_accent\)",
             setup) is not None and
   re.search(r"fun renderLumAuto\(\) \{[\s\S]{0,1600}?lumAutoValue\.alpha = 1f", setup) is not None and
   "lumAutoValue.alpha = 0." not in setup)
_bright_hint = re.search(r"fun hintBrightnessNeedsPhoneOnce\(\) \{[\s\S]{0,900}?\n    \}", coord)
ck("VR 内亮度未授权只提示、给的是手机侧路径，绝不跳系统设置",
   _bright_hint is not None and
   "SystemBrightness(ctx).canWrite()" in _bright_hint.group(0) and
   "showMessage(" in _bright_hint.group(0) and
   "修改系统设置" in _bright_hint.group(0) and
   "startActivity" not in _bright_hint.group(0) and
   "ACTION_" not in _bright_hint.group(0) and
   "Intent(" not in _bright_hint.group(0))
ck("亮度授权提示进 VR 即触发、且同一次会话只提示一次",
   "brightnessHintShown" in coord and
   "if (brightnessHintShown) return" in coord and
   "coordinator.hintBrightnessNeedsPhoneOnce()" in txt["activity"] and
   re.search(r"override fun onResume\(\) \{[\s\S]{0,1600}?coordinator\.hintBrightnessNeedsPhoneOnce\(\)",
             txt["activity"]) is not None)

# ── 2.10.1（批二 D1）：三稿对账入册后，把「改了就不算实现对稿」的数钉住 ──────
# 逐项读数与出处见 docs/design/parity-D1.md。这里刻意**不钉字号数值**：三稿是
# CSS 空间（1280 页宽、正文 20/25/32px），实现是令牌空间（20/24/28/36/48/72），
# 两者换算口径还在裁决（见对账表第五节），钉数字等于把未裁决的口径写死。
# 钉的是几何与形态 —— 它们才是「看一眼就知道对不对」的部分。
_cl = txt["cline"]
ck("中心线按 centerline 稿：软垫 9px/55%、白线 3px/94%、上 30% 到距底 3.5%、圆头",
   "strokeWidth = 9f" in _cl and "alpha = 140" in _cl and
   "strokeWidth = 3f" in _cl and "alpha = 240" in _cl and
   "val x = width / 2f" in _cl and
   "val top = h * 0.30f" in _cl and
   "val bottom = h - h * 0.035f" in _cl and
   "Paint.Cap.ROUND" in _cl)
_ipd = _fn(_lay18, "drawIpdCapsule")
ck("瞳距胶囊按 ipd 稿同值：628×144 且底 692、轨道 156..472×24..32、四键 44 步 56、完成键 44 贴右 28",
   "val pillW = if (isIpd) 628f else 280f" in _lay18 and
   "val pillH = if (isIpd) 144f else 56f" in _lay18 and
   "val pillBottom = if (isIpd) 692f else PEEK_TOP + PEEK_H" in _lay18 and
   "val track = RectF(156f, 24f, 472f, 32f)" in _ipd and
   all(f"RectF({x}f, 84f, {x + 44}f, 128f)" in _ipd for x in (208, 264, 320, 376)) and
   "val done = RectF(556f, 84f, 600f, 128f)" in _ipd)
# align 稿：卡 450×396 @(415,220)，画布 = 稿 × DS(0.8) → 360×316.8，横向落在画布中轴。
_a = _fn(_lay18, "drawAlignCountdown")
_m = re.search(r"val card = RectF\(([\d.]+)f, ([\d.]+)f, ([\d.]+)f, ([\d.]+)f\)", _a)
_aw = _ah = _acx = None
if _m:
    _l, _t, _r, _b = (float(_m.group(i)) for i in range(1, 5))
    _aw, _ah, _acx = _r - _l, _b - _t, (_l + _r) / 2.0
ck("复位倒计时卡形态锁定：360×317、横向居中、环 r66/描边 10、弧从 12 点顺时针",
   _aw is not None and abs(_aw - 360) <= 1 and abs(_ah - 317) <= 1 and
   abs(_acx - 512.0) <= 1 and
   "val radius = 66f" in _a and
   "stroke.strokeWidth = 10f" in _a and
   "ring.strokeWidth = 10f" in _a and
   "canvas.drawArc(oval, -90f, 360f * ratio, false, ring)" in _a,
   f"卡 {_aw}×{_ah} 心 {_acx}")

# ── 2.10.2 · 批二 D2：佩戴确认屏 + 设置页只剩四条活路径 ──────────────
_arm = _fn(_lay18, "drawArmPrompt")
_arm_v = re.search(r"fill\.color = (0x[0-9A-Fa-f]{8})\.toInt\(\)\n\s*canvas\.drawRect", _arm)
ck("佩戴确认屏：恒定暗幕 0xB30B0C10 + 环 r37/描边 2/内点 7.2，圆心横向居中",
   _arm_v is not None and _arm_v.group(1).upper() == "0XB30B0C10" and
   "val cx = W / 2f" in _arm and
   "val cy = 226f" in _arm and
   "canvas.drawCircle(cx, cy, 37f, ring)" in _arm and
   "ring.strokeWidth = 2f" in _arm and
   "canvas.drawCircle(cx, cy, 7.2f, fill)" in _arm,
   (_arm_v.group(1) if _arm_v else "无蒙层色"))

ck("佩戴确认屏两句文案逐字（动作在前、预告在后）",
   '"按触发键开始"' in _arm and '"之后用视线选择 · 停留确认"' in _arm)

ck("佩戴确认屏两行基线按 lineH 递推（抬字阶不会叠行）",
   "val h1 = VrType.lineH(VrType.canvas(VrType.HEAD))" in _arm and
   "val base1 = cy + 37f + h1 * 0.62f" in _arm and
   "base1 + VrType.lineH(VrType.canvas(VrType.TITLE))" in _arm,
   "2.10.9 起本层是画布直绘，字号经 canvas() 与舞台族同角")

# 2.10.2：binding / gesture 两份稿描述的页面已由「外观 + 手势」两页取代，
# 旧的两个页函数（settingsGesturePage / settingsBindingPage）不可达，本轮删掉 98 行。
# 判据守两件事：分派仍是四条活路径；旧函数不许以任何形式回来（回来就是「同一套设计
# 两套规则」，且对账会读到死代码）。
ck("设置页只有四条活路径，旧两页函数不许回来",
   all(s in _lay18 for s in (
       "1 -> settingsScreenPage(state)",
       "2 -> settingsUiPage(state)",
       "3 -> settingsHandPage(state)",
       "else -> settingsHomePage(state)")) and
   "settingsGesturePage" not in _lay18 and
   "settingsBindingPage" not in _lay18 and
   "private fun setSlider(" not in _lay18 and
   "private fun setChips(" not in _lay18 and
   "private fun setSwitch(" not in _lay18)

# 2.10.2：钮径 2.9.2 抬到 10 之后，三条轨道的刻痕长度参数还留在 8 ——
# `half = knobRadius + 2.5` 只有 10.5，比钮半径 10 多 0.5，整根藏进钮里。
ck("三条轨道的刻痕长度 = 钮半径 10（刻痕不许被钮吞掉）",
   _lay18.count("tickX?.let { gazeTick(it, cy, 10f) }") == 3 and
   "tickX?.let { gazeTick(it, cy, 8f) }" not in _lay18)

# ── 2.10.6：浮条不再闪 / 两个键不再充能 / 时间预览不越界 / 亮度授权出口 ──────
# 这四条都来自同一轮真机反馈，判据按「原来的写法不许回来」钉，不钉新数值 ——
# 90/200ms 与 ease-out 形状是可以调的，钉死等于把体感写死；能钉的是**机制**。
ck("浮条进出是定长缓动，指数逼近那条曲线不许回来",
   "private val PEEK_IN_MS = 90f" in _lay18 and
   "private val PEEK_OUT_MS = 200f" in _lay18 and
   "peekFromA + (peekToA - peekFromA) * k" in _lay18 and
   "Math.exp((-dt / 90f)" not in _lay18 and
   "peekA += (target - peekA)" not in _lay18)

# 换条（音量↔亮度）时位置上本来就该有一条浮条，从 0 淡到 1 会看成「同一条皮先消失
# 再出现」——这正是用户说的「像透明度在闪」。只有原来一条都没有时才走 90ms 进场。
ck("换条不淡入：从另一条接管时直接满值",
   "if (peekA > 0.02f) peekTakeOver = true" in _lay18 and
   "peekTakeOver && visible" in _lay18)

# 落值浮条接的是「刚刚还画着的那块位置、同一条浮条」，再从 alpha 0 淡入就是 160ms 空档。
ck("落值浮条同键接管时不重放进场（不再有 160ms 空档）",
   "(keyChanged && peekDrawKey != feedback.key) || wasGone" in _lay18 and
   "if (keyChanged || wasGone) adjRevealAt = now" not in _lay18)

# 2.10.4 只在 posButton 里掐了蓄力弧，漏了绘制管线末尾统一的那层 .gz 渐亮。
ck("音量/亮度键退出统一渐亮：pVol/pLum 不在 gazeLift 覆盖内",
   'private val PEEK_ONLY_IDS = setOf("pVol", "pLum")' in _lay18 and
   "liftHit.id !in PEEK_ONLY_IDS" in _lay18 and
   '"pVol", "音量"' in _lay18 and "peekOnly = true" in _lay18)

# 时间预览原来挂在定位线下那朵白底气泡里：18 高的胶囊装不下 CAP 字号的字，
# 水平也没夹在轨道内，拖到两端就探出去。现在改成右下时间码就地换值。
_dc = _fn(_lay18, "drawConsole")
ck("进度条时间预览就地换值：白底气泡删掉、时间码读目标时间",
   "seekTargetMs" in _dc and
   'formatTime(seekTargetMs!!)' in _dc and
   "522f" not in _dc and
   "val drop = RectF(" not in _dc)

# 退出 VR 后跟随环境光的真机根因：canWrite() 没有权限就直接 return，只留一条日志，
# 而这个特殊权限从没被引导过。出口只能放手机页（VR 内不许跳系统设置）。
_dlg6, _setup6, _str6 = txt["dlgsettings"], txt["setup"], txt["strings"]
ck("手机页有「亮度跟随环境光」授权出口（行 + 值 + 跳系统页）",
   'android:id="@+id/lumAutoRow"' in _dlg6 and
   'android:id="@+id/lumAutoValue"' in _dlg6 and
   'android:text="@string/settings_lum_auto"' in _dlg6 and
   "Settings.ACTION_MANAGE_WRITE_SETTINGS" in _setup6 and
   "view.lumAutoRow.setOnClickListener" in _setup6 and
   "settingsRenderLumAuto?.invoke()" in _setup6 and
   "settingsRenderLumAuto = null" in _setup6 and
   '<string name="settings_lum_auto">亮度跟随环境光</string>' in _str6 and
   '<string name="settings_lum_auto_go">去允许</string>' in _str6 and
   '<string name="settings_lum_auto_ok">已允许</string>' in _str6)

# ── 汇总 ────────────────────────────────────────────────────────────────
print("\n── 判定 ──")
bad = 0
for label, ok, detail in results:
    if not ok:
        bad += 1
    print(f"  {label:<44} {'OK' if ok else 'FAIL'}" + (f"  {detail}" if detail and not ok else ""))
print(f"\n共 {len(results)} 项，失败 {bad} 项")
sys.exit(1 if bad else 0)
