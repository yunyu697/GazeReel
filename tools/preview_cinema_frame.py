"""逐档前墙正视图：为什么只有 70° 平面还能留住影厅。

alpha10 把档位从「幕宽百分比」换成等效横张角之后，旧版这张对照图（旧 vs 新幕穿地）
已经没有对象了：幕不再是固定尺寸，而是随档位现算。所以重写成**四档前墙正视**——
同一套公式（`screenWidth` / `screenHeight` / `screenCenterY` / `ceilingFor`）逐档画出来，
把「90/110/130 的幕框顶高过 2.9 m 的旧天花」这件事画成一个看得见的事实。

数值全部来自 Kotlin 常量与同一套三角公式，改代码后重跑即可。

用法：python tools/preview_cinema_frame.py
输出：../output/design/cinema-span-elevation.png
"""

import math
import re
import sys
from pathlib import Path

from PIL import Image, ImageDraw, ImageFont

ROOT = Path(__file__).resolve().parent.parent
OUT = ROOT.parent / "output/design/cinema-span-elevation.png"
MESH = ROOT / "app/src/main/java/com/gazereel/vr/render/ProjectionMesh.kt"
ROOM = ROOT / "app/src/main/java/com/gazereel/vr/render/SceneRoom.kt"

FONTS = ["C:/Windows/Fonts/msyh.ttc", "C:/Windows/Fonts/msyhbd.ttc"]

PANEL_W, PANEL_H = 660, 400
PAD = 18
BG = (16, 16, 19)
WALL = (34, 36, 42)
VELVET = (58, 22, 26)
VELVET_HI = (86, 34, 40)
SCREEN_DARK = (9, 9, 11)
FLOOR = (70, 56, 40)
INK = (226, 226, 232)
DIM = (140, 140, 150)
ACCENT = (120, 190, 255)
WARN = (240, 120, 120)

SPANS = (70, 90, 110, 130)


def consts(path: Path) -> dict:
    found = {}
    for raw in path.read_text(encoding="utf-8").splitlines():
        line = raw.split("//")[0]
        mm = re.search(r"const\s+val\s+([A-Z][A-Z0-9_]*)\s*(?::\s*\w+)?\s*=\s*(.+)$", line)
        if not mm:
            continue
        name, expr = mm.group(1), mm.group(2).strip().rstrip(",")
        if not re.fullmatch(r"[0-9fFlL.\s+\-*/()A-Z_]+", expr):
            continue
        py = re.sub(r"(\d)[fF]\b", r"\1", expr)
        try:
            found[name] = float(eval(py, {"__builtins__": {}}, dict(found)))  # noqa: S307
        except Exception:  # noqa: BLE001
            continue
    return found


def font(size: int):
    for p in FONTS:
        if Path(p).exists():
            try:
                return ImageFont.truetype(p, size)
            except Exception:  # noqa: BLE001
                continue
    return ImageFont.load_default()


def geom(span: int, m: dict, r: dict) -> dict:
    """与 ProjectionMesh / SceneRoom 同式，逐档算一遍。"""
    d = m["SCREEN_DISTANCE"]
    theta = math.radians(span)
    w = 2.0 * d * math.tan(theta / 2.0)
    h = w * 9.0 / 16.0
    arc = d * theta
    curved_h = arc * 9.0 / 16.0
    immersive = span > int(m["ROOM_MAX_SPAN_DEG"])
    cy = 0.0 if immersive else m["ROOM_FLOOR_Y"] + h / 2.0 + m["SCREEN_SKIRT"]
    top = cy + h / 2.0
    frame_top = top + r["FRAME_W"]
    # 反事实：若这一档仍按厅里的墙裙抬升（cy 由地板 + 半高 + 墙裙推），幕框顶会到哪
    cy_hall = m["ROOM_FLOOR_Y"] + h / 2.0 + m["SCREEN_SKIRT"]
    frame_top_hall = cy_hall + h / 2.0 + r["FRAME_W"]
    ceil_old = r["CEIL_Y"]
    ceil = max(ceil_old, frame_top + r["VALANCE_MIN"])
    return dict(span=span, w=w, h=h, arc=arc, curved_h=curved_h, immersive=immersive,
                 cy=cy, top=top, bottom=cy - h / 2.0, frame_top=frame_top,
                 frame_top_hall=frame_top_hall, ceil=ceil, ceil_old=ceil_old)


def draw_panel(d, ox: int, oy: int, g: dict, r: dict):
    floor = r["FLOOR_Y"]
    hall = r["HALF_W"]
    curtain = r["SIDE_CURTAIN_W"]
    frame = r["FRAME_W"]
    frame_b = r["FRAME_BOTTOM"]

    half_w, half_h = g["w"] / 2, g["h"] / 2
    s_bot, s_top = g["cy"] - half_h, g["cy"] + half_h

    # 画区：标题两行（62 px）+ 结论一行（48 px）之外的矩形。所有内容按世界包围盒缩放，
    # 不靠手调比例 —— 130° 的 12.07 m 幕才会自己收进格子里。
    ix0, iy0 = ox + 14, oy + 62
    ix1, iy1 = ox + PANEL_W - 14, oy + PANEL_H - 48

    x_half = max(hall, half_w + frame + curtain)
    y_hi = max(g["ceil"] if not g["immersive"] else s_top + frame, s_top + frame)
    y_lo = min(floor if not g["immersive"] else s_bot - frame_b, s_bot - frame_b)
    if not g["immersive"]:
        y_lo = min(y_lo, floor - 0.40)   # 留一条地板，墙裙才看得出「悬在离地」
    s = min((ix1 - ix0) / (2 * x_half), (iy1 - iy0) / (y_hi - y_lo))
    cx = (ix0 + ix1) / 2

    def px(x):
        return cx + x * s

    def py(y):
        return iy0 + (y_hi - y) * s

    def box(xa, xb, ya, yb):
        return [min(px(xa), px(xb)), min(py(ya), py(yb)),
                max(px(xa), px(xb)), max(py(ya), py(yb))]

    # 厅（暗场档不画：这正是结果本身）
    if not g["immersive"]:
        d.rectangle(box(-hall, hall, floor, g["ceil"]), fill=WALL)
        d.rectangle(box(-hall, hall, y_lo, floor), fill=FLOOR)

    # 银幕 + 幕框
    d.rectangle(box(-half_w, half_w, s_bot, s_top), fill=SCREEN_DARK)
    fL, fR = -half_w - frame, half_w + frame
    fT, fB = s_top + frame, s_bot - frame_b
    d.rectangle(box(fL, fR, s_top, fT), fill=VELVET)
    d.rectangle(box(fL, -half_w, fB, fT), fill=VELVET)
    d.rectangle(box(half_w, fR, fB, fT), fill=VELVET)
    d.rectangle(box(fL, fR, fB, s_bot), fill=VELVET)

    if not g["immersive"]:
        # 侧幕只在厅内：越出厅宽就画到厅外，反而说明「装不下」
        cL, cR = max(fL - curtain, -hall), min(fR + curtain, hall)
        d.rectangle(box(cL, fL, floor, fT), fill=VELVET_HI)
        d.rectangle(box(fR, cR, floor, fT), fill=VELVET_HI)
        d.rectangle(box(cL, cR, fT, g["ceil"]), fill=VELVET_HI)
        d.line([px(-hall), py(floor), px(hall), py(floor)], fill=(96, 78, 52), width=2)
        d.line([px(-hall), py(g["ceil"]), px(hall), py(g["ceil"])], fill=(58, 60, 68), width=2)

    # 旧天花 2.9 m：红虚线，穿顶就穿在它上面
    y_old = py(g["ceil_old"])
    for x in range(ix0, ix1, 16):
        d.line([x, y_old, x + 8, y_old], fill=(150, 70, 70), width=2)
    d.text((ix1, y_old - 7), f"旧天花 {g['ceil_old']:.1f} m",
           font=font(12), fill=(190, 100, 100), anchor="rb")

    # 视线 0 m：暗场档的幕中心就落在它上面，有厅档则高出墙裙
    y_eye = py(0.0)
    for x in range(ix0, ix1, 10):
        d.line([x, y_eye, x + 4, y_eye], fill=(70, 78, 92), width=1)
    d.text((ix0, y_eye + 6), "视线 0 m", font=font(12), fill=(108, 118, 134), anchor="la")

    if not g["immersive"]:
        d.text((ix0, py(g["ceil"]) + 6), f"天花 {g['ceil']:.2f} m",
               font=font(12), fill=(120, 132, 150), anchor="la")
        d.text((ix1, py(g["cy"]) - 18), f"幕中心 {g['cy']:.2f} m",
               font=font(12), fill=(176, 186, 204), anchor="ra")

    # 标题与结论
    d.text((ox + PAD, oy + 8), f"{g['span']}° · 平面", font=font(19), fill=INK, anchor="la")
    d.text((ox + PAD, oy + 33),
           f"平面 {g['w']:.2f} × {g['h']:.2f} m　曲面弧 {g['arc']:.2f} × {g['curved_h']:.2f} m",
           font=font(13), fill=DIM, anchor="la")
    if g["immersive"]:
        d.text((ox + PAD, oy + PANEL_H - 36),
               f"暗场：幕高 {g['h']:.2f} m，下沿 {g['bottom']:.2f} m 穿地板；"
               f"抬到墙裙上顶到 {g['frame_top_hall']:.2f} m，远高于 {g['ceil_old']:.1f} m 的厅",
               font=font(13), fill=WARN, anchor="la")
    else:
        d.text((ox + PAD, oy + PANEL_H - 36),
               f"厅保留：幕框顶 {g['frame_top']:.2f} m，天花推到 {g['ceil']:.2f} m"
               f"（幕框顶 + 幕头 {r['VALANCE_MIN']:.2f} m）",
               font=font(13), fill=ACCENT, anchor="la")


def main() -> int:
    m = consts(MESH)
    r = consts(ROOM)
    missing = [k for k in ("SCREEN_DISTANCE", "ROOM_FLOOR_Y", "SCREEN_SKIRT", "ROOM_MAX_SPAN_DEG")
               if k not in m]
    missing += [k for k in ("FLOOR_Y", "HALF_W", "CEIL_Y", "FRAME_W", "FRAME_BOTTOM",
                            "SIDE_CURTAIN_W", "VALANCE_MIN") if k not in r]
    if missing:
        print("常量解析失败，缺", missing)
        return 1

    head = 78
    img = Image.new("RGB", (PANEL_W * 2 + PAD * 3, head + PANEL_H * 2 + PAD * 2 + 74), BG)
    d = ImageDraw.Draw(img)
    d.text((PAD, 14), "逐档前墙正视 · 数值读自 Kotlin 常量（各格比例不同，标注为米）",
           font=font(18), fill=INK, anchor="la")
    d.text((PAD, 42),
           f"平面 宽=2d·tan(θ/2)，曲面 弧长=d·θ（d={m['SCREEN_DISTANCE']:.1f} m）；"
           f"暗场判据 = 曲面 或 θ > {int(m['ROOM_MAX_SPAN_DEG'])}°",
           font=font(13), fill=DIM, anchor="la")

    for i, span in enumerate(SPANS):
        g = geom(span, m, r)
        ox = PAD + (i % 2) * (PANEL_W + PAD)
        oy = head + (i // 2) * (PANEL_H + PAD)
        draw_panel(d, ox, oy, g, r)
        print(f"  {span}° 平面 {g['w']:.2f}×{g['h']:.2f} 弧 {g['arc']:.2f}×{g['curved_h']:.2f} "
              f"幕框顶 {g['frame_top']:.2f} 天花 {g['ceil']:.2f} "
              f"{'暗场' if g['immersive'] else '有厅'}")

    OUT.parent.mkdir(parents=True, exist_ok=True)
    img.save(OUT)
    print(f"已输出 {OUT}  ({img.width}×{img.height})")
    return 0


if __name__ == "__main__":
    sys.exit(main())
