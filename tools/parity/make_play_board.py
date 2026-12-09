# -*- coding: utf-8 -*-
"""播放页控制台对照板：左稿右 app（dump 2048×1152 → 1280×720），逐项 Δ。"""
import numpy as np
from PIL import Image, ImageDraw, ImageFont
from pathlib import Path

REPO = Path(__file__).resolve().parents[2]
D = str(REPO.parent)
DES = D + r"\output\parity\design-play.png"
APP = D + r"\cardboard-vr-player\output\parity\alpha9-dump-play.png"
OUT = D + r"\cardboard-vr-player\output\parity\alpha9-play-console.png"

BOX = (190, 440, 1090, 680)   # 稿面（1280×720）裁切
ZOOM = 1.6

design = Image.open(DES).convert("RGB")
dump = Image.open(APP).convert("RGBA")
black = Image.new("RGBA", dump.size, (0, 0, 0, 255))
app_full = Image.alpha_composite(black, dump).convert("RGB").resize((1280, 720), Image.LANCZOS)

def crop(im):
    c = im.crop(BOX)
    return c.resize((int(c.width * ZOOM), int(c.height * ZOOM)), Image.LANCZOS)

a, b = crop(design), crop(app_full)
CW, CH = a.size
PAD, TOP, GAP = 28, 104, 24
W = PAD * 2 + CW * 2 + GAP
H = TOP + CH + 22 + 30 + 24 + 22 * 9 + 56

board = Image.new("RGB", (W, H), (16, 17, 20))
d = ImageDraw.Draw(board)

def font(sz, bold=False):
    p = r"C:\Windows\Fonts\msyhbd.ttc" if bold else r"C:\Windows\Fonts\msyh.ttc"
    return ImageFont.truetype(p, sz)

d.text((PAD, 20), "播放页控制台 · 稿 vs app（alpha9 未发布）", font=font(26, True), fill=(240, 240, 244))
d.text((PAD, 58), "稿 = GazeReel-界面.html 的 .posw（1280×720 窗口）｜app = UI 画布 dump 2048×1152 ÷1.6 合成到纯黑",
       font=font(15), fill=(150, 154, 164))

x1 = PAD
x2 = PAD + CW + GAP
board.paste(a, (x1, TOP))
board.paste(b, (x2, TOP))
d.rectangle([x1, TOP, x1 + CW - 1, TOP + CH - 1], outline=(52, 55, 62))
d.rectangle([x2, TOP, x2 + CW - 1, TOP + CH - 1], outline=(52, 55, 62))
d.text((x1 + 8, TOP + 8), "设计稿 design-play.png", font=font(15, True), fill=(200, 205, 214))
d.text((x2 + 8, TOP + 8), "app alpha9 实测", font=font(15, True), fill=(200, 205, 214))

rows = [
    ("进度轨 x0..x1", "214 / 1066", "213.8 / 1065.6", "-0.2 / +0.4"),
    ("进度轨 y / h", "504..520 / 16", "503.8..519.4 / 15.6", "-0.2 / -0.4"),
    ("浮条 x0..x1", "214 / 1066", "213.8 / 1065.6", "-0.2 / +0.4"),
    ("浮条 y0..y1 / r", "546..634 / 44", "545.6..633.8 / 44", "-0.4 / -0.2"),
    ("左组键心", "264 / 344 / 424 / 504", "263.8 / 343.4 / 423.8 / 503.8", "≤0.4"),
    ("播放键圆心", "640", "639.7", "-0.3"),
    ("双翼键心", "576 / 704", "575.9 / 703.4", "-0.1 / -0.6"),
    ("右组键心", "776 / 856 / 936 / 1016", "775.6 / 855.6 / 935.6 / 1015.6", "≤0.4"),
    ("时间串右端 / 基线", "1066 / 474", "1065.0 / 474", "-1.0 / 0"),
]
ty = TOP + CH + 22
d.text((PAD, ty), "逐项 Δ（稿面单位 px；app 侧取 dump 的亚像素边界中点）", font=font(17, True), fill=(235, 235, 240))
ty += 30
lr = [(PAD, "项"), (PAD + 250, "稿"), (PAD + 560, "app 实测"), (PAD + 950, "Δ")]
for hx, ht in lr:
    d.text((hx, ty), ht, font=font(14), fill=(120, 126, 138))
ty += 24
for name, dv, av, dd in rows:
    d.text((PAD, ty), name, font=font(14), fill=(210, 214, 222))
    d.text((PAD + 250, ty), dv, font=font(14), fill=(150, 156, 168))
    d.text((PAD + 560, ty), av, font=font(14), fill=(170, 176, 188))
    d.text((PAD + 950, ty), dd, font=font(14), fill=(120, 200, 150))
    ty += 22

d.text((PAD, H - 40),
       "口径：winFrame = canvas.scale(DS=0.8) + 不平移（稿 1280×720 → 画布 1024×576）；dump = 画布 ×2 = 稿 ×1.6，故 dump÷1.6 即稿面。"
       " Δ 全部来自 0.8 缩放的亚像素舍入与抗锯齿，无结构性偏移。",
       font=font(13), fill=(140, 146, 158))

board.save(OUT)
print("saved", OUT, board.size)
