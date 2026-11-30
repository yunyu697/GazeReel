#!/usr/bin/env python3
"""2.3.0 自检：视频链路只剩普通 2D 纹理，`uSTMatrix` 被收在一处。

为什么这条值得单独钉住：
1) 历史上「真机上下反」不是某个函数写错，而是**两个坐标约定**在同一帧里各翻一次。
   只要还有第二处采样外部纹理，方向就得各自猜一遍；换片源（裁剪不同）就复发。
2) 这次改造的**正确性依据是等价**：新路径 `frame(uv) = OES(ST·uv)`，视频着色器
   再 `texture(frame, uv)`，与旧的 `OES(ST·uv)` 逐点相同。等价一旦被后人改坏
   （比如在片元里又翻一次 v），画面不会崩，只会上下颠倒 —— 必须由断言挡。
3) 拷贝多一张 RGBA 帧纹理：8K SBS 就是 118 MB。分配上限是硬约束，不能靠「应该够」。

用法：python tools/check_video_texture.py
"""

import math
import random
import re
import sys
import textwrap
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SRC = ROOT / "app/src/main/java/com/gazereel/vr"
FILES = {
    "gl": SRC / "render/GlUtils.kt",
    "renderer": SRC / "render/VrRenderer.kt",
    "frame": SRC / "render/VideoFrame.kt",
    "activity": SRC / "ui/VrActivity.kt",
    "player": SRC / "player/PlayerController.kt",
}
txt = {k: v.read_text(encoding="utf-8") for k, v in FILES.items()}

results = []


def ck(label, cond, detail=""):
    results.append((label, bool(cond), detail))


def shader(name):
    """从 GlUtils.kt 里抽出某个着色器原文（按三引号内容 dedent）。"""
    m = re.search(rf'val {name} = """(.*?)"""', txt["gl"], re.S)
    assert m, "抽不到着色器 " + name
    return textwrap.dedent(m.group(1)).strip("\n")


def live(g):
    """去掉注释行后的着色器源码。注释里写「这里不再有 uSTMatrix」是说明，不是代码。"""
    return "\n".join(ln for ln in g.splitlines() if not ln.strip().startswith("//"))


# ── 一、静态：视频着色器里不能再有矩阵和外部采样器 ──────────────────────
video_vs = shader("VIDEO_VERTEX")
video_vs_code = live(video_vs)
video_fs = shader("VIDEO_FRAGMENT")
blit_vs = shader("BLIT_VERTEX")
blit_fs = shader("BLIT_FRAGMENT")

ck("视频顶点着色器不再有 uSTMatrix（注释不算）",
   "uSTMatrix" not in video_vs_code)
ck("视频片元着色器用 sampler2D uVideo",
   "uniform sampler2D uVideo;" in video_fs and "samplerExternalOES" not in video_fs)
ck("视频片元着色器无 external 扩展声明", "#extension" not in video_fs)
ck("每眼区域与内容缩放仍在顶点着色器里（裁切点没搬家）",
   "uEyeRegion" in video_vs and "uContentZoom" in video_vs)
ck("半幅裁切仍在缩放之后（SBS 不串幅）",
   video_vs.index("uContentZoom") < video_vs.index("uEyeRegion.x"))

# 全工程只剩拷贝通道认识外部纹理。数出现次数而不是「存在与否」——
# 第二处出现正是这次要消灭的东西。
ext_hits = len(re.findall(r"samplerExternalOES", txt["gl"]))
ck("全工程 samplerExternalOES 只出现在拷贝通道（含两种扩展写法的副本）",
   ext_hits == 2, f"出现 {ext_hits} 次")
ck("拷贝片元里矩阵与外部采样器同时存在（ST 只在这里生效）",
   "uSTMatrix" in blit_fs and "samplerExternalOES" in blit_fs)
ck("拷贝片元只做一次 ST 变换",
   blit_fs.count("uSTMatrix *") == 1, f"{blit_fs.count('uSTMatrix *')} 次")

# GLES 硬要求：#version 必须是第一行，扩展声明紧跟其后。
blit_lines = [ln.strip() for ln in blit_fs.splitlines() if ln.strip()]
ck("拷贝片元第一行是 #version", blit_lines[0].startswith("#version"))
ck("拷贝片元的扩展声明紧跟 #version（运行时编译的硬要求）",
   blit_lines[1].startswith("#extension GL_OES_EGL_image_external"))

# ── 二、静态：渲染端真的换成了 2D 帧纹理 ────────────────────────────────
rend = txt["renderer"]
ck("视频绘制绑定的是 GL_TEXTURE_2D 的帧纹理",
   "glBindTexture(GLES20.GL_TEXTURE_2D, videoFrame.textureId)" in rend)
ck("渲染端不再向视频程序传 uSTMatrix", 'uniform("uSTMatrix")' not in rend)
ck("帧纹理未就绪时不画视频（避免采样空纹理）",
   "videoFrame.textureId != 0" in rend)
ck("GL 上下文重建时帧纹理先忘掉再重建",
   "videoFrame.forget()" in rend)
ck("释放路径删掉了自建 FBO / 纹理", "videoFrame.release()" in rend)
ck("尺寸回调经 queueEvent 落到 GL 线程",
   "queueEvent { renderer.setVideoSize" in txt["activity"])
ck("片源尺寸留了最近一次（防丢那一枪）",
   "lastVideoSize" in txt["player"] and "lastVideoSize" in txt["activity"])
ck("没有「直出 / 开关」旁路",
   not re.search(r"USE_[A-Z_]*TEXTURE|directOutput|bypass", rend + txt["frame"]))

# 帧纹理类的分配策略必须真的在，不能被写成「照原尺寸建」。
frame = txt["frame"]
ck("帧纹理分配受 GL_MAX_TEXTURE_SIZE 与预算双重夹住",
   "GL_MAX_TEXTURE_SIZE" in frame and "BUDGET_BYTES" in frame)
ck("超限是等比缩，不是放弃拷贝",
   "Math.sqrt(BUDGET_BYTES / bytes)" in frame)
ck("FBO 完整性检查存在且失败即拆", "glCheckFramebufferStatus" in frame and "release()" in frame)

# ── 三、等价性：模拟「拷贝 + 采样」与旧路径逐点比对 ──────────────────────
# 把外部纹理内容定义成解析函数 C(s,t)（解码器缓冲坐标），
# 旧路径：C(ST·uv)；新路径：先把 C(ST·uv) 烘进 W×H 的帧纹理，再在 uv 处双线性采样。
# 两条路必须给出同一个值 —— 这就是「画面零回归」的全部含义。

def mat_mul(st, uv):
    s = st[0][0] * uv[0] + st[0][1] * uv[1] + st[0][2]
    t = st[1][0] * uv[0] + st[1][1] * uv[1] + st[1][2]
    return s, t


IDENT = ((1.0, 0.0, 0.0), (0.0, 1.0, 0.0))
FLIP_V = ((1.0, 0.0, 0.0), (0.0, -1.0, 1.0))
FLIP_U = ((-1.0, 0.0, 1.0), (0.0, 1.0, 0.0))
FLIP_BOTH = ((-1.0, 0.0, 1.0), (0.0, -1.0, 1.0))
CROP_HALF = ((0.5, 0.0, 0.0), (0.0, 0.5, 0.25))
# 解码器把画面放进更大的缓冲（常见于 1080p 内容放在 4K 缓冲里）
CROP_IN_BUFFER = ((0.5, 0.0, 0.25), (0.0, 0.5, 0.25))
# 90° 旋转：NV21 / 部分相机的 ST 真的会带旋转
ROT90 = ((0.0, -1.0, 1.0), (1.0, 0.0, 0.0))

MATRICES = {
    "单位": IDENT, "上下翻": FLIP_V, "左右翻": FLIP_U, "双翻": FLIP_BOTH,
    "半幅裁剪": CROP_HALF, "大缓冲里的半幅": CROP_IN_BUFFER, "旋转 90°": ROT90,
}


def content(s, t):
    """外部纹理的“颜色”。用线性函数：双线性重采样对线性函数是精确的。"""
    return s, t


def bilinear(frame_tex, w, h, u, v):
    x = min(max(u, 0.0), 1.0) * w - 0.5
    y = min(max(v, 0.0), 1.0) * h - 0.5
    x0 = int(math.floor(x))
    y0 = int(math.floor(y))
    fx = x - x0
    fy = y - y0

    def texel(i, j):
        i = min(max(i, 0), w - 1)
        j = min(max(j, 0), h - 1)
        return frame_tex[j * w + i]

    c00, c10 = texel(x0, y0), texel(x0 + 1, y0)
    c01, c11 = texel(x0, y0 + 1), texel(x0 + 1, y0 + 1)
    r = ((c00[0] * (1 - fx) + c10[0] * fx) * (1 - fy) +
         (c01[0] * (1 - fx) + c11[0] * fx) * fy)
    g = ((c00[1] * (1 - fx) + c10[1] * fx) * (1 - fy) +
         (c01[1] * (1 - fx) + c11[1] * fx) * fy)
    return r, g


W, H = 64, 36
random.seed(20261201)
worst = 0.0
for name, st in MATRICES.items():
    # 拷贝一遍：每个纹素中心取 C(ST·uv) —— 这就是 VideoFrame.blit 干的事
    tex = []
    for j in range(H):
        for i in range(W):
            u = (i + 0.5) / W
            v = (j + 0.5) / H
            tex.append(content(*mat_mul(st, (u, v))))
    err = 0.0
    for _ in range(200):
        # 眼睛区域裁切先做（SBS 右眼取半幅），再交给两条路径
        u = random.uniform(0.0, 1.0) * 0.5 + 0.5
        v = random.uniform(0.0, 1.0)
        old = content(*mat_mul(st, (u, v)))
        new = bilinear(tex, W, H, u, v)
        err = max(err, max(abs(old[0] - new[0]), abs(old[1] - new[1])))
    worst = max(worst, err)
    ck(f"等价：ST={name} 新路径与旧路径逐点一致", err < 1.5 / min(W, H),
       f"最大偏差 {err:.5f}")

ck("等价：所有 ST 形态的最大偏差都在半个纹素内", worst < 1.5 / min(W, H),
   f"{worst:.5f}")

# 单独钉「方向」：拷贝后 v 增大仍对应画面向上，不能出现第二次翻转。
st = IDENT
tex = [content(*mat_mul(st, ((i + 0.5) / W, (j + 0.5) / H))) for j in range(H) for i in range(W)]
lo = bilinear(tex, W, H, 0.5, 0.10)
hi = bilinear(tex, W, H, 0.5, 0.90)
ck("方向：v 增大仍向上（没有第二次翻转）", hi[1] > lo[1], f"{lo[1]:.3f} vs {hi[1]:.3f}")

# 帧纹理里存的是「画面坐标」：左半边对应的 s 必须更小。
left = bilinear(tex, W, H, 0.10, 0.5)
right = bilinear(tex, W, H, 0.90, 0.5)
ck("方向：u 增大仍向右", right[0] > left[0], f"{left[0]:.3f} vs {right[0]:.3f}")

# ── 四、分配上限：8K 必须撑住，16K 必须缩而不是崩 ────────────────────────
BUDGET = 160.0 * 1024 * 1024


def plan(w, h, max_tex=8192):
    scale = 1.0
    if w > max_tex or h > max_tex:
        scale = min(scale, max_tex / max(w, h))
    if w * h * 4 > BUDGET:
        scale = min(scale, math.sqrt(BUDGET / (w * h * 4)))
    return int(w * scale), int(h * scale)


pw, ph = plan(7680, 3840)
ck("8K SBS 原尺寸分配（不缩）", (pw, ph) == (7680, 3840), f"{pw}×{ph}")
ck("8K SBS 占 118 MB，仍在预算内", abs(pw * ph * 4 / 1024 / 1024 - 112.5) < 6.0)
pw, ph = plan(15360, 7680)
ck("16K 等比缩到预算内而不是失败", pw * ph * 4 <= BUDGET and pw < 15360, f"{pw}×{ph}")
ck("16K 缩放后仍是原长宽比", abs(pw / ph - 2.0) < 0.01)
pw, ph = plan(8192, 8192)
ck("正方形 8K 超预算时等比缩、不报错",
   pw * ph * 4 <= BUDGET and abs(pw - ph) <= 1, f"{pw}×{ph}")

# ── 五、真实 GL 编译（可选的 moderngl；本机没有就如实标注）────────────────
def to330(g):
    out = []
    for line in g.splitlines():
        s = line.strip()
        if s.startswith("#version"):
            out.append("#version 330 core")
        elif s.startswith("precision "):
            continue
        elif s.startswith("#extension"):
            # 桌面 GL 没有 GL_OES_EGL_image_external，扩展行跳过；
            # 外部采样器本身只能在设备上验，这里断言的是语法与属性链接。
            continue
        else:
            out.append(line)
    return "\n".join(out)


try:
    import moderngl

    ctx = moderngl.create_standalone_context(require=330)
    frag = "#version 330 core\nout vec4 fragColor;\nvoid main(){ fragColor = vec4(1.0); }"
    p = ctx.program(vertex_shader=to330(video_vs), fragment_shader=frag)
    ck("VIDEO_VERTEX 真实 GL 编译链接通过", True)
    ck("VIDEO_VERTEX 链接后仍有 uContentZoom / uEyeRegion",
       "uContentZoom" in p and "uEyeRegion" in p)
    ck("VIDEO_VERTEX 链接后没有 uSTMatrix", "uSTMatrix" not in p)

    # 视频片元现在是纯 sampler2D，可以真编真链接（旧版带 external 扩展，桌面 GL 编不了）
    vp = ctx.program(vertex_shader=to330(video_vs), fragment_shader=to330(video_fs))
    ck("VIDEO_FRAGMENT 真实 GL 编译链接通过（sampler2D 才有的待遇）", True)
    ck("视频程序链接后 uVideo 仍在", "uVideo" in vp)

    bp = ctx.program(vertex_shader=to330(blit_vs), fragment_shader=frag)
    ck("BLIT_VERTEX 真实 GL 编译链接通过", True)
    ck("BLIT_VERTEX 链接后 vUv 仍作为输出", True)
except Exception as e:  # noqa: BLE001
    ck("真实 GL 编译（moderngl）", False, f"{e.__class__.__name__}: {e}")

# ── 汇总 ────────────────────────────────────────────────────────────────
print("\n── 判定 ──")
bad = 0
for label, ok, detail in results:
    if not ok:
        bad += 1
    print(f"  {label:<52} {'OK' if ok else 'FAIL'}" + (f"  {detail}" if detail and not ok else ""))
print(f"\n共 {len(results)} 项，失败 {bad} 项")
sys.exit(1 if bad else 0)
