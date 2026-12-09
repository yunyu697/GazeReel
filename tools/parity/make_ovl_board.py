# -*- coding: utf-8 -*-
"""五浮层 1:1 对照板：左稿 / 右 app（dump 纹理，板外补暗场）。

稿面统一 1280×720；app dump 是 2048×1152（=稿面 1.6 倍），先缩到 1280×720，
再把板框（150,40,980,640, r30）以外补成暗场，避免白底干扰观感。
每行下方写该屏的实测偏差（锚点 L/T/W/H）。
"""
import os
from pathlib import Path
from PIL import Image, ImageDraw, ImageFont

REPO = Path(__file__).resolve().parents[2]
WORK = str(REPO.parent)
D = os.path.join(WORK, "output", "parity")
OD = os.path.join(WORK, "cardboard-vr-player", "output", "parity")
OUT = os.path.join(OD, "alpha8-ovl-parity.png")

W, H = 1280, 720
SW, SH = 640, 360          # 每半边缩放后尺寸
ROW_LABEL = 34
FOOT = 96

SCREENS = [
    ("filter", "筛选与排序 .flt", "三段轨道 + 共 N 部 + 230×70 双钮",
     "三段选中 platter 全对：ΔL −1 / ΔT −3 / ΔW 0 / ΔH −1（0.8 缩放的次像素舍入）"),
    ("fmt", "格式确认 .fmt", "4×3 格 217×120 + 居中返回钮",
     "选中格 216×119 @(182,215)，稿 (183,216)：ΔL −1 / ΔT −1 / ΔW 0 / ΔH 0"),
    ("sub", "字幕轨 .subt", "916 宽行 + 470 动作行",
     "选中行 915×69 @(182,145)，稿 (183,146)：ΔL −1 / ΔT −1 / ΔW 0 / ΔH 0；本机仅 2 轨，板内中段留白"),
    ("styl", "字幕样式 .styl", "五组行 82 步进 + 3×211 自 262 起",
     "四枚选中格 ΔL −1 / ΔT −1 / ΔW 0 / ΔH 0（第 3 枚与邻格亮度粘连，量出 +14 宽）"),
    ("cab", "换片库 .cab", "2×448 卡片格 + 空态提示",
     "空态无选中块可锚；标题/电源钮/空态句/448×70 返回钮按稿位摆放"),
]


def app_view(name):
    im = Image.open(os.path.join(OD, f"alpha8-dump-{name}.png")).convert("RGB")
    im = im.resize((W, H), Image.BOX)
    # 板外补暗场（模拟真实场景透出的房间），板内保留玻璃
    dark = Image.new("RGB", (W, H), (18, 20, 24))
    mask = Image.new("L", (W, H), 0)
    ImageDraw.Draw(mask).rounded_rectangle([150, 40, 1129, 679], radius=30, fill=255)
    out = Image.composite(im, dark, mask)
    return out


def design_view(name):
    p = os.path.join(D, f"design-{'cab0' if name == 'cab' else name}.png")
    return Image.open(p).convert("RGB")


def font(sz, bold=False):
    for f in (r"C:\Windows\Fonts\msyhbd.ttc" if bold else r"C:\Windows\Fonts\msyh.ttc",
              r"C:\Windows\Fonts\msyh.ttf"):
        if os.path.exists(f):
            try:
                return ImageFont.truetype(f, sz)
            except Exception:
                pass
    return ImageFont.load_default()


def build():
    rows = len(SCREENS)
    hh = rows * (SH + ROW_LABEL + 34) + 92 + FOOT
    board = Image.new("RGB", (SW * 2 + 60, hh), (12, 13, 15))
    dr = ImageDraw.Draw(board)
    f_t = font(26, True)
    f_l = font(17, True)
    f_s = font(15)
    f_d = font(14)
    dr.text((28, 26), "GazeReel 2.5.2-alpha8 · 五个浮层迁稿面（980×640 @150,40 · DS 0.8）",
            font=f_t, fill=(236, 238, 242))
    dr.text((28, 62), "左 = 设计稿 1280×720 1:1 渲染    右 = app ui-dump（板外补暗场）    "
                      "锚点 = 选中 platter 的实心块，逐屏比 L/T/W/H", font=f_s, fill=(150, 156, 166))
    y = 92
    for i, (name, title, sub, delta) in enumerate(SCREENS):
        d = design_view(name).resize((SW, SH), Image.LANCZOS)
        a = app_view(name).resize((SW, SH), Image.LANCZOS)
        board.paste(d, (20, y))
        board.paste(a, (SW + 40, y))
        dr.rectangle([20, y, SW + 19, y + SH - 1], outline=(70, 74, 82))
        dr.rectangle([SW + 40, y, SW * 2 + 39, y + SH - 1], outline=(70, 74, 82))
        dr.text((22, y - 26), f"{i + 1}. {title}", font=f_l, fill=(226, 230, 236))
        dr.text((SW + 42, y - 26), sub, font=f_s, fill=(150, 156, 166))
        dr.text((22, y + SH + 8), delta, font=f_d, fill=(196, 202, 212))
        y += SH + ROW_LABEL + 34
    foot = [
        "口径：稿面坐标唯一换算 DS=0.8 —— 稿 1280×720 · 画布 1024×576 · 纹理 2048×1152；"
        "所有数值取自 GazeReel-界面.html 的 .flt/.fmt/.subt/.styl/.cab（729–848 行）。",
        "五屏板高一律 640（稿值），不再按内容缩板；内容不足时（本机 2 条字幕轨、片库 0 部）板内下方留白，"
        "按钮位置不动，避免选中态跳位。",
        "界面层仍不铺不透明底：板外是真实房间（影院厅红幕/木地板），板内是玻璃 + blur，"
        "与片库、设置页同一套 panel(veilBase)；DT-466 规矩继续生效。",
    ]
    fy = y + 12
    for line in foot:
        dr.text((24, fy), line, font=f_d, fill=(150, 156, 166))
        fy += 24
    board.save(OUT)
    print(f"→ {OUT}  {board.size[0]}×{board.size[1]}")


build()
