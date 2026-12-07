"""影院几何自检：把 SceneRoom / ProjectionMesh 里的常量算一遍，核对前后关系。

为什么要有这个脚本：
17:2x 之前 `SCREEN_CENTER_Y = 0`，银幕半高 1.519 而地板在 −1.25，于是银幕下沿
陷进地板 27 厘米，前墙「洞口下方」那块 quad 的 y 范围是反的（−1.25 → −1.519），
等于那块墙根本不存在。用户看到的就是「银幕立在地上」。

这类错误看不出、也测不出（编译通过、着色器链接通过），只能量。
所以每次改 SCREEN_* / FLOOR_Y / FRAME_* / CEIL_Y 都要先跑这个脚本。

2.5.1-alpha10：档位从「宽度百分比」换成「等效横张角」。这里跟着改了三件事：

1. 逐档量的是**张角**，尺寸由 2·d·tan(θ/2) 现算，没有第二个真相源；
2. 70° 是唯一装得进厅的档，但它的幕框顶 3.323 m **高过原来的固定天花 2.9 m** ——
   所以天花必须由幕推导（幕框顶 + VALANCE_MIN）。这一条是本轮几何改动的核心，
   量不出来就会重演「洞比天花开得还高」；
3. 90/110/130 在 2.9 m 的厅里必然穿顶 —— 这是「必须暗场」的几何依据，
   不是审美选择，脚本要把这个数字打出来。

用法：python tools/check_cinema_geometry.py
"""

import math
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
MESH = ROOT / "app/src/main/java/com/gazereel/vr/render/ProjectionMesh.kt"
ROOM = ROOT / "app/src/main/java/com/gazereel/vr/render/SceneRoom.kt"
STATE = ROOT / "app/src/main/java/com/gazereel/vr/ui/VrUiState.kt"


def consts(path: Path) -> dict:
    """抓 `const val NAME = <数字表达式>`，表达式就地求值（只放行数字与已知标识符）。

    按行扫描而不是整文件正则：`SCREEN_HEIGHT = SCREEN_WIDTH * 9f / 16f` 里的 `/`
    会被当成注释开头，把表达式截断成 `SCREEN_WIDTH * 9`，得出 48.6 米这种荒谬值。
    """
    found = {}
    for raw in path.read_text(encoding="utf-8").splitlines():
        line = raw.split("//")[0]
        mm = re.search(
            r"const\s+val\s+([A-Z][A-Z0-9_]*)\s*(?::\s*\w+)?\s*=\s*(.+)$", line
        )
        if not mm:
            continue
        name = mm.group(1)
        expr = mm.group(2).strip().rstrip(",")
        # 只处理能安全求值的：数字、四则运算、已解析过的常量名
        if not re.fullmatch(r"[0-9fFlL.\s+\-*/()A-Z_]+", expr):
            continue
        py = re.sub(r"(\d)[fF]\b", r"\1", expr)
        try:
            found[name] = float(eval(py, {"__builtins__": {}}, dict(found)))  # noqa: S307
        except Exception:  # noqa: BLE001
            continue
    return found


def plane_w(dist: float, span_deg: float) -> float:
    return 2 * dist * math.tan(math.radians(span_deg / 2))


def main() -> int:
    m = consts(MESH)
    r = consts(ROOM)

    dist = m["SCREEN_DISTANCE"]
    floor = r["FLOOR_Y"]
    ceil_floor = r["CEIL_Y"]
    valance = r["VALANCE_MIN"]
    frame_w = r.get("FRAME_W", 0.28)
    frame_bot = r.get("FRAME_BOTTOM", 0.10)
    curtain = r.get("SIDE_CURTAIN_W", 0.0)
    half_w = r["HALF_W"]
    room_max = int(re.search(r"ROOM_MAX_SPAN_DEG = (\d+)", MESH.read_text(encoding="utf-8")).group(1))
    ui_max = int(re.search(r"ROOM_MAX_SPAN_DEG = (\d+)", STATE.read_text(encoding="utf-8")).group(1))

    spans = [int(x) for x in re.search(
        r"SCREEN_SPAN_STEPS = intArrayOf\(([^)]+)\)", STATE.read_text(encoding="utf-8")
    ).group(1).replace(" ", "").split(",")]

    ok = True

    def ck(label: str, cond: bool, extra: str = "") -> None:
        nonlocal ok
        ok &= bool(cond)
        print(f"  {label:<40} {'OK' if cond else 'FAIL'} {extra}")

    print("── 常量 ──")
    print(f"  观看距离 {dist:.2f} m · 厅 {half_w * 2:.1f} × ({floor:+.2f}…{ceil_floor:+.2f}) m")
    print(f"  天花下限 {ceil_floor:.2f} m · 幕头最小 {valance:.2f} m · 幕框 {frame_w:.2f} / 下框 {frame_bot:.2f}")
    print(f"  暗场上限 {room_max}°（UI {ui_max}°）· 档位 {spans}")
    ck("UI 与几何的暗场阈值同一条", room_max == ui_max, f"{room_max} / {ui_max}")
    ck("档位四档单调", spans == sorted(spans) and len(spans) == 4, str(spans))

    halls = []
    darks = []
    print("\n── 逐档（张角 → 平面尺寸 / 曲面弧长）──")
    for span in spans:
        w = plane_w(dist, span)
        h = w * 9 / 16
        arc = dist * math.radians(span)
        ch = arc * 9 / 16
        cy = floor + h / 2 + m["SCREEN_SKIRT"]
        s_bot, s_top = cy - h / 2, cy + h / 2
        f_bot = s_bot - frame_bot
        f_top = s_top + frame_w
        vfov = 2 * math.degrees(math.atan(h / 2 / dist))
        if span <= room_max:
            halls.append(span)
            ceil = max(ceil_floor, f_top + valance)
            curtain_out = w / 2 + frame_w + curtain
            print(f"  {span:>3}°  平面 {w:.2f}×{h:.2f}  竖 {vfov:4.1f}°  弧长 {arc:.2f}·高 {ch:.2f}")
            print(f"        底 {s_bot:+.3f}（离地 {s_bot - floor:+.3f}）顶 {s_top:+.3f} "
                  f"幕框顶 {f_top:+.3f} → 天花 {ceil:.3f} 侧幕外沿 {curtain_out:.2f}")
            ck(f"{span}° 银幕不穿地", s_bot > floor + 0.01, f"{s_bot:+.3f}")
            ck(f"{span}° 墙裙可见（>0.15m）", f_bot - floor > 0.15, f"{(f_bot - floor):+.3f}")
            ck(f"{span}° 下幕框不穿地", f_bot > floor, f"{f_bot:+.3f}")
            ck(f"{span}° 固定 {ceil_floor} m 天花装不下（故必须推导）", f_top > ceil_floor,
               f"幕框顶 {f_top:.3f}")
            ck(f"{span}° 推导后的天花封住幕头", ceil - f_top >= valance - 1e-9, f"幕头 {ceil - f_top:.3f}")
            ck(f"{span}° 洞上方有墙", ceil - s_top > 0.0, f"{ceil - s_top:+.3f}")
            ck(f"{span}° 侧幕不出厅", curtain_out < half_w, f"{curtain_out:.2f} / {half_w:.1f}")
        else:
            darks.append(span)
            print(f"  {span:>3}°  平面 {w:.2f}×{h:.2f}  竖 {vfov:4.1f}°  "
                  f"弧长 {arc:.2f}·高 {ch:.2f}  → 暗场")
            ck(f"{span}° 在 {ceil_floor} m 厅里必然穿顶", f_top > ceil_floor, f"幕框顶 {f_top:.2f}")

    print("\n── 判定 ──")
    ck("有厅的档只有 70°", halls == [70], str(halls))
    ck("90/110/130 全部暗场", darks == [90, 110, 130], str(darks))
    # 幕头封到天花：幕头顶到天花的下限是 VALANCE_MIN，不能为负也不能是 0。
    ck("幕头（valance）高度有下限", valance > 0.0)

    print("\n── 曲面弧（圆心在眼）──")
    for span in spans:
        half = math.radians(span / 2)
        pts = [(dist * math.sin(-half + 2 * half * i / 64),
                -dist * math.cos(-half + 2 * half * i / 64)) for i in range(65)]
        ds = [math.hypot(x, z) for x, z in pts]
        edge = math.degrees(math.atan2(abs(pts[-1][0]), -pts[-1][1]))
        ck(f"{span}° 弧上每点到眼 {dist:.1f} m", all(abs(d - dist) < 1e-9 for d in ds),
           f"[{min(ds):.4f}, {max(ds):.4f}]")
        ck(f"{span}° 边缘正好 ±{span / 2:.0f}°", abs(edge - span / 2) < 1e-6, f"{edge:.3f}°")

    print("\n── 与 UI 面板的关系（70° 平面幕）──")
    w = plane_w(dist, 70)
    h = w * 9 / 16
    cy = floor + h / 2 + m["SCREEN_SKIRT"]
    s_bot, s_top = cy - h / 2, cy + h / 2
    pitch = -13.0
    half_v = math.degrees(math.atan(0.6 / 2.0))
    top_deg, bot_deg = pitch + half_v, pitch - half_v
    print(f"  画布 y=0 → {top_deg:+.1f}° · y=512 → {bot_deg:+.1f}°")
    for y, name in ((22, "上唤醒锚点"), (488, "下唤醒锚点"), (240, "控制台上沿")):
        deg = top_deg - (y / 512) * (top_deg - bot_deg)
        inside = (math.degrees(math.atan(s_bot / dist)) <= deg
                  <= math.degrees(math.atan(s_top / dist)))
        print(f"  {name} y={y:>3} → {deg:+.1f}°  {'压在银幕画面上' if inside else '在银幕之外（厅内）'}")

    print("\n── 暗场（alpha10：一条判据）──")
    mesh_text = MESH.read_text(encoding="utf-8")
    render_text = (ROOM.parent / "VrRenderer.kt").read_text(encoding="utf-8")
    ck("判据是「曲面 或 张角过大」", "curved || spanDeg > ROOM_MAX_SPAN_DEG" in mesh_text)
    ck("暗场时中心回视线", "if (isImmersive(spanDeg, curved)) 0f" in mesh_text)
    # 2.5.2-alpha1：厅开/关的判据收敛到 VrUiState.envInView 一处 ——
    # 渲染层只认 envInView，不再自己重算 curved/span（两处判据漂移过一次：
    # 设置卡按一套判据显隐、渲染按另一套画厅，表现为「环境卡是灰的但背后有厅」）。
    ck("渲染层按判据不画厅",
       "settings.current.envInView" in render_text
       and "Environment.PANO" in render_text
       and "ProjectionMesh.isImmersive(" not in render_text)

    print("\n判定：" + ("全部通过" if ok else "有 FAIL"))
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(main())
