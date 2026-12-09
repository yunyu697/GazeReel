"""影院/投影几何自检：用**现存**常量算一遍，核对前后关系（2026-12-09 重写）。

为什么要有这个脚本：
17:2x 之前 `SCREEN_CENTER_Y = 0`，银幕半高 1.519 而地板在 −1.25，于是银幕下沿
陷进地板 27 厘米，前墙「洞口下方」那块 quad 的 y 范围是反的（−1.25 → −1.519）。
用户看到的就是「银幕立在地上」。这类错误编译通过、着色器链接通过，只能量。

⚠️ 2026-12-09 重写原因：影院档从「代码里搭一间厅」换成了**实拍全景**
（用户拍板「影院档换实拍清晰全景」），`SceneRoom.kt` 已被删除，厅的
FLOOR_Y / CEIL_Y / VALANCE_MIN / HALF_W / FRAME_* / SIDE_CURTAIN_W 全部下市。
旧版脚本第 30 行还在读那个文件，于是 `release.sh` 的全量断言里它永久 FAIL ——
红的是尺子，不是产品。本版只对**还在代码里的常量**下判据，并对「厅被删掉」
这件事本身留一条断言，防止厅以另一种形式悄悄回流而无人知晓。

同时 2.5.2-alpha13 起档位换成 40 / 50 / 60 / 70（四档全在 70° 阈值内，全部有厅），
旧版「90/110/130 必然暗场」的判据随之失效，本版按当前档位表重算。

用法：python tools/check_cinema_geometry.py
"""

import math
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
MESH = ROOT / "app/src/main/java/com/gazereel/vr/render/ProjectionMesh.kt"
STATE = ROOT / "app/src/main/java/com/gazereel/vr/ui/VrUiState.kt"
RENDER = ROOT / "app/src/main/java/com/gazereel/vr/render/VrRenderer.kt"
ROOM = ROOT / "app/src/main/java/com/gazereel/vr/render/SceneRoom.kt"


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
    mesh_src = MESH.read_text(encoding="utf-8")
    state_src = STATE.read_text(encoding="utf-8")
    render_src = RENDER.read_text(encoding="utf-8")
    m = consts(MESH)

    ok = True

    def ck(label: str, cond: bool, extra: str = "") -> None:
        nonlocal ok
        ok &= bool(cond)
        print(f"  {label:<44} {'OK' if cond else 'FAIL'} {extra}")

    print("── 常量（现役）──")
    dist = m.get("SCREEN_DISTANCE", 0.0)
    floor = m.get("ROOM_FLOOR_Y", 0.0)
    skirt = m.get("SCREEN_SKIRT", 0.0)
    room_max = int(re.search(r"ROOM_MAX_SPAN_DEG = (\d+)", mesh_src).group(1))
    ui_max = int(re.search(r"ROOM_MAX_SPAN_DEG = (\d+)", state_src).group(1))
    spans = [int(x) for x in re.search(
        r"SCREEN_SPAN_STEPS = intArrayOf\(([^)]+)\)", state_src
    ).group(1).replace(" ", "").split(",")]
    print(f"  观看距离 {dist:.2f} m · 地板 {floor:+.3f} m · 墙裙 {skirt:.5f} m")
    print(f"  暗场阈值 {room_max}°（UI {ui_max}°）· 档位 {spans}")

    ck("有观看距离", dist > 0)
    ck("地板在视线之下（负值）", floor < 0)
    ck("墙裙有高度", skirt > 0)
    ck("UI 与几何的暗场阈值同一条", room_max == ui_max, f"{room_max} / {ui_max}")
    ck("档位四档单调", spans == sorted(spans) and len(spans) == 4, str(spans))
    ck("当前四档全部在阈值内（都有厅）", all(s <= room_max for s in spans), str(spans))

    print("\n── 逐档（张角 → 平面尺寸 / 幕底 / 墙裙）──")
    for span in spans:
        w = plane_w(dist, span)
        h = w * 9 / 16
        cy = floor + h / 2 + skirt
        s_bot, s_top = cy - h / 2, cy + h / 2
        vfov = 2 * math.degrees(math.atan(h / 2 / dist))
        print(f"  {span:>3}°  平面 {w:.2f}×{h:.2f}  竖视场 {vfov:4.1f}°  "
              f"幕底 {s_bot:+.3f}（离地 {s_bot - floor:+.3f}）幕顶 {s_top:+.3f}")
        ck(f"{span}° 银幕不穿地", s_bot > floor + 0.01, f"{s_bot:+.3f}")
        ck(f"{span}° 墙裙 = SCREEN_SKIRT（恒定）", abs((s_bot - floor) - skirt) < 1e-4,
           f"{(s_bot - floor):+.5f}")
        ck(f"{span}° 竖向视场不超过 90°", vfov < 90, f"{vfov:.1f}°")
        ck(f"{span}° 幕顶不高于 {dist:.0f} m 观者头顶太多", s_top < dist * 0.7, f"{s_top:+.3f}")

    print("\n── 暗场 / 厅（一个判据）──")
    ck("判据是「曲面 或 张角过大」", "curved || spanDeg > ROOM_MAX_SPAN_DEG" in mesh_src)
    ck("暗场时画面中心回视线高度", "if (isImmersive(spanDeg, curved)) 0f" in mesh_src)
    # 2.5.2-alpha1：厅开/关收敛到 VrUiState.envInView 一处，渲染层不再自己重算
    # （两处判据漂移过一次：卡片按一套显隐、渲染按另一套铺厅）。
    ck("渲染层只认 envInView 决定铺什么",
       "settings.current.envInView" in render_src and "Environment.panoFor(" in render_src)
    ck("渲染层不再自己重算 isImmersive", "ProjectionMesh.isImmersive(" not in render_src)
    # 厅已由实拍全景替代：SceneRoom.kt 不应回流。回流意味着有人重新用几何搭厅，
    # 那时本脚本必须跟着重建逐档断言，而不是继续对着实拍图算假尺寸。
    ck("SceneRoom.kt 不存在（厅 = 实拍全景）", not ROOM.exists(),
       "" if not ROOM.exists() else "厅若重新建模，请重建逐档判据")

    print("\n判定：" + ("全部通过" if ok else "有 FAIL"))
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(main())
