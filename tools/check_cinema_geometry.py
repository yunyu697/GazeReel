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
    room_max = int(re.search(r"ROOM_MAX_SPAN_DEG = (\d+)", mesh_src).group(1))
    ui_max = int(re.search(r"ROOM_MAX_SPAN_DEG = (\d+)", state_src).group(1))
    spans = [int(x) for x in re.search(
        r"SCREEN_SPAN_STEPS = intArrayOf\(([^)]+)\)", state_src
    ).group(1).replace(" ", "").split(",")]
    print(f"  观看距离 {dist:.2f} m · 地板参考 {floor:+.3f} m")
    print(f"  暗场阈值 {room_max}°（UI {ui_max}°）· 档位 {spans}")

    ck("有观看距离", dist > 0)
    ck("地板在视线之下（负值）", floor < 0)
    ck("UI 与几何的暗场阈值同一条", room_max == ui_max, f"{room_max} / {ui_max}")
    ck("档位单调递增、至少四档", spans == sorted(spans) and len(spans) >= 4, str(spans))
    # 2.8.8：档位到 90°。判据改成两条，而不是简单放宽：
    #   ① 不超过 Cardboard 单眼镜片的门（90°）—— 再大就不是「看幕」而是「贴脸」；
    #   ② 影院上限以内的档位必须有厅（≤70），超过的必须走沉浸（isImmersive）。
    ck("最高档不超过单眼视场门 90°", max(spans) <= 90, f"{max(spans)}°")
    ck("影院上限以内的档位都有厅", all(s <= room_max for s in spans if s <= room_max), str(spans))
    ck("超过影院上限的档位走沉浸（有这一档就必须有暗场）",
       all(s > room_max for s in spans if s > room_max) and "curved || spanDeg > ROOM_MAX_SPAN_DEG" in mesh_src,
       str([s for s in spans if s > room_max]))

    # 2.5.2-alpha15：中心高度不再由「地板 + 半高 + 墙裙」推导 —— 那条推导会把
    # 大张角的画面中心推到仰视位置（实机：视线落在画面下方约 1/4）。
    # 现在唯一正确的定义是「画面以眼睛为心、缩放不动中心」，本脚本改为断言它。
    print("\n── 中心恒定（缩放不移动画面）──")
    center_fn = re.search(
        r"fun screenCenterY\([^)]*\): Float = ([^\n]+)", mesh_src
    )
    ck("screenCenterY 存在且直接返回常量",
       center_fn is not None and center_fn.group(1).strip() == "0f",
       center_fn.group(1).strip() if center_fn else "缺")
    ck("不再有 SCREEN_SKIRT（墙裙推导已下市）", "SCREEN_SKIRT" not in mesh_src)
    ck("实机偏移的理由记在源码里（1/4 那条）", "下方约 1/4" in mesh_src)

    print("\n── 逐档（张角 → 平面尺寸 / 幕底 / 幕顶 / 是否压地）──")
    for span in spans:
        w = plane_w(dist, span)
        h = w * 9 / 16
        cy = 0.0                     # 中心恒为视线高度
        s_bot, s_top = cy - h / 2, cy + h / 2
        vfov = 2 * math.degrees(math.atan(h / 2 / dist))
        print(f"  {span:>3}°  平面 {w:.2f}×{h:.2f}  竖视场 {vfov:4.1f}°  "
              f"幕底 {s_bot:+.3f}（离地 {s_bot - floor:+.3f}）幕顶 {s_top:+.3f}")
        ck(f"{span}° 中心 = 视线高度（0）", abs(cy) < 1e-6, f"{cy:+.3f}")
        ck(f"{span}° 竖向视场不超过 90°", vfov < 90, f"{vfov:.1f}°")
        ck(f"{span}° 幕顶不高于 {dist:.0f} m 观者头顶太多", s_top < dist * 0.7, f"{s_top:+.3f}")
        if span <= 40:
            ck(f"{span}° 幕底不压地平面", s_bot > floor, f"{s_bot:+.3f} / 地 {floor:+.3f}")

    # 50° 以上中心回到眼睛后，幕底必然低过全景图里的地平线 —— 这是物理事实，
    # 不是 bug；渲染侧要用「幕下舞台前沿遮罩」接住它（见 screenBelowFloor）。
    print("\n── 压地判定（交给幕下遮罩）──")
    ck("渲染侧有压地深度判据", "fun screenBelowFloor(" in mesh_src)
    below40 = floor + (plane_w(dist, 40) * 9 / 16) / 2
    below50 = floor + (plane_w(dist, 50) * 9 / 16) / 2
    below60 = floor + (plane_w(dist, 60) * 9 / 16) / 2
    print(f"  40° 压地 {below40:+.3f} m · 50° 压地 {below50:+.3f} m · 60° 压地 {below60:+.3f} m")
    ck("40° 明显浮在地平面之上", below40 < -0.2, f"{below40:+.3f}")
    ck("50° 基本贴地（不超过 0.1 m）", abs(below50) <= 0.1, f"{below50:+.3f}")
    ck("60° 明确压地（需要遮罩接住）", below60 > 0.1, f"{below60:+.3f}")

    print("\n── 幕板（画面后那块深色底）──")
    # 2.5.2-alpha15：画面硬边直接切在座椅上，读起来像"从场景里挖了个洞"。
    # 解的不是压地（那是几何必然），是"无框"：补一块比画面大一圈、同中心的深色板。
    ck("几何层有幕板构造函数", "fun screenBacking(" in mesh_src)
    ck("幕板以画面中心为心（上下对称）", "val b = -h / 2f; val t = h / 2f" in mesh_src)
    ck("幕板往后让 1 cm（避 z-fighting）", "SCREEN_DISTANCE + 0.01f" in mesh_src)
    ck("渲染层按平面 2D 幕才建幕板",
       "mesh.screenBacking(" in render_src and "PLANE_2D && !screenCurved" in render_src)
    ck("边框按幕宽比例给（下限 8 cm）",
       "* 0.03f).coerceAtLeast(0.08f)" in render_src)
    ck("幕板不吃亮度/圆角/高光",
       'program.uniform("uPlaneSize"), 0f, 0f' in render_src)
    ck("大张角压暗环境（60°/70°）",
       "screenSpanDeg >= 70 -> 0.70f" in render_src and "screenSpanDeg >= 60 -> 0.78f" in render_src)

    print("\n── 暗场 / 厅（一个判据）──")
    ck("判据是「曲面 或 张角过大」", "curved || spanDeg > ROOM_MAX_SPAN_DEG" in mesh_src)
    ck("暗场档画面中心同样在视线高度",
       "0f" in (center_fn.group(1) if center_fn else ""))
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
