"""
在本地真正编译一遍**环境全景那支着色器** —— 不是「看起来对」，是让 GL 驱动判它能不能过。

## 为什么换成 PanoSky

原来的对象是 `SceneRoom` 的程序化房间（`SCENE_VERTEX` / `SCENE_FRAGMENT`，带 aNormal、
aMat、uLightDir、uLuma）。2.5.2-alpha13 起四档环境全部改成摄影全景，整套房间连同它的
着色器一起删了 —— 那支脚本从此只能报「没找到 SCENE_VERTEX」，它守的东西已经不存在。

现在唯一的环境着色器是 `PanoSky` 的 `VERTEX` / `FRAGMENT`（GLSL ES 1.00：attribute /
varying / texture2D / gl_FragColor）。这里继续让驱动真编一遍，并把**采样约定**钉死：
正前方 -Z 落在图心 u=0.5，`lat = asin(y)+uHorizon`、`v = 0.5 - lat/π`（图的上沿是天顶）。这两条改错一个数，
全景会整体转 90° 或上下颠倒，而日志里什么都不会说。

## 转换

ES 1.00 → 桌面 GLSL 330：`attribute`→`in`、片元 `varying`→`in`、`texture2D`→`texture`、
`gl_FragColor`→自定义 `out`。桌面与 ES 的类型系统、函数重载、内建函数一致，这一步能抓到
绝大多数会让真机编译失败的问题（类型不匹配、未声明标识符、参数个数、语法错误）。

运行：python tools/check_scene_shader.py
"""

import re
import sys
import textwrap
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
SRC = ROOT / "app/src/main/java/com/gazereel/vr/render/PanoSky.kt"

FAILS = []


def ck(name, cond, detail=""):
    print(f"  {'OK  ' if cond else 'FAIL'} {name}" + (f"  {detail}" if detail else ""))
    if not cond:
        FAILS.append(name)


def extract(source, name):
    m = re.search(rf'private const val {name} = """(.*?)"""', source, re.S)
    if not m:
        raise SystemExit(f"没找到 PanoSky.{name}")
    return textwrap.dedent(m.group(1)).strip("\n")


def to_desktop(glsl, stage):
    """ES 1.00 → 桌面 330。按 stage 区分 attribute/varying 的改写方向。"""
    body = []
    for line in glsl.splitlines():
        s = line.strip()
        if s.startswith("#version"):
            continue
        if s.startswith("precision ") and s.endswith(";"):
            continue
        body.append(line)
    text = "\n".join(body)
    text = re.sub(r"\battribute\b", "in", text)
    if stage == "fragment":
        text = re.sub(r"\bvarying\b", "in", text)
        text = re.sub(r"\btexture2D\b", "texture", text)
        text = re.sub(r"\bgl_FragColor\b", "fragColor", text)
        text = "out vec4 fragColor;\n" + text
    else:
        text = re.sub(r"\bvarying\b", "out", text)
    return "#version 330 core\n" + text


def main():
    src = SRC.read_text(encoding="utf-8")
    vs_es = extract(src, "VERTEX")
    fs_es = extract(src, "FRAGMENT")

    print("── 源码契约（改错这里，全景会整体转 90°/上下颠倒，日志不会说）──")
    ck("正前方 -Z 落在图心：u = atan(z, x)/2π + 0.75",
       "atan(d.z, d.x) * 0.15915494 + 0.75" in fs_es)
    # 2.5.2-alpha27 起：采样纬度多了一个 uHorizon 平移（放映厅全景的地平线在图心下方，
    # 不偏移就会把幕压在台口地面上）。契约仍是「图的上沿是天顶」，只是纬度先平移再夹住：
    #   lat = clamp(asin(y) + uHorizon, ±π/2), v = 0.5 - lat/π
    # 判据跟着改成**结构式**（平移 + 夹住 + 0.5 减），这样 uHorizon=0 时与原契约逐字等价。
    lat_shifted = re.search(r"float\s+lat\s*=\s*clamp\(\s*asin\(\s*clamp\(d\.y, -1\.0, 1\.0\)\s*\)\s*\+\s*uHorizon", fs_es)
    ck("纬度 = asin(y) 平移 uHorizon 后再夹住（图上沿是天顶）",
       lat_shifted is not None and re.search(r"0\.5\s*-\s*lat\s*\*\s*0\.31830989", fs_es) is not None)
    ck("纬度做了 clamp（asin 出界会变 NaN）", "clamp(d.y" in fs_es and lat_shifted is not None)
    ck("顶点位置本身就是方向（不用反算 viewProjection）", "vDir = aPosition" in vs_es)
    ck("球半径 6 m（幕 2.8 m 之后、SDK 远平面之内）", re.search(r"const val R = 6f", src) is not None)
    ck("只画一层底：不开深度测试、不写深度",
       "GLES20.GL_DEPTH_TEST" in src and "glDepthMask(false)" in src)
    ck("内翻球必须关背面剔除（否则整张图被剔没）",
       "GLES20.GL_CULL_FACE" in src and "glDisable(GLES20.GL_CULL_FACE)" in src)
    ck("压暗下限 0.05（uDim 不许到 0，否则环境黑成一片）",
       "dim.coerceIn(0.05f, 1f)" in src)
    ck("只认 uMvp / uDim / uPano / uHorizon / aPosition 接口",
       all(n in src for n in ("uMvp", "uDim", "uPano", "uHorizon", "aPosition")))

    print("\n── 驱动编译（桌面 330 近似）──")
    vs = to_desktop(vs_es, "vertex")
    fs = to_desktop(fs_es, "fragment")

    try:
        import moderngl
    except Exception as e:  # noqa: BLE001
        print(f"  没有 moderngl，跳过编译：{e}")
        print("\n判定：源码契约通过（未做驱动编译）")
        return 0 if not FAILS else 1

    try:
        ctx = moderngl.create_standalone_context(require=330)
    except Exception as e:  # noqa: BLE001
        print(f"  建 GL 上下文失败（机器没有可用 GL 驱动？）：{e}")
        return 2

    print(f"  上下文：{ctx.info.get('GL_VERSION', '?')}")
    try:
        prog = ctx.program(vertex_shader=vs, fragment_shader=fs)
    except Exception as e:  # noqa: BLE001
        print("\n编译/链接失败，驱动日志如下：\n")
        print(e)
        return 1

    print(f"  [SHADER] 编译并链接通过 · 顶点 {len(vs.splitlines())} 行 / 片元 {len(fs.splitlines())} 行")
    got_attrib = {n for n in prog if n in {"aPosition"}}
    got_uniform = {n for n in prog if n in {"uMvp", "uDim", "uPano", "uHorizon"}}
    print(f"  [ATTRIB]  {sorted(got_attrib)}")
    print(f"  [UNIFORM] {sorted(got_uniform)}")
    ck("aPosition 在着色器里存在（否则 attrib() = -1）", got_attrib == {"aPosition"})
    ck("uMvp / uDim / uPano / uHorizon 四个 uniform 都在",
       got_uniform == {"uMvp", "uDim", "uPano", "uHorizon"})

    print()
    if FAILS:
        print("判定：有 FAIL，不要交付")
        return 1
    print("判定：全部通过")
    return 0


if __name__ == "__main__":
    sys.exit(main())

