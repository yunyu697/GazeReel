"""设置页四屏 1:1 对照板：左=稿面 render，右=真机 ui-dump，逐页一行，底部附实测量测值。

用法：python tools/parity/make_setp_board.py
"""
from pathlib import Path

from PIL import Image, ImageDraw, ImageFont

ROOT = Path(__file__).resolve().parents[2]
PAR = ROOT / "output" / "parity"
DSG = ROOT.parent / "output" / "parity"
OUT = PAR / "alpha5-set-parity.png"

W, H = 1280, 720
SC = 0.5                      # 每屏缩到 640×360
BAR = 30
BG = (16, 18, 22)
FG = (232, 236, 242)
DIM = (150, 158, 168)


def font(sz, bold=False):
    for p in (r"C:\Windows\Fonts\msyhbd.ttc" if bold else r"C:\Windows\Fonts\msyh.ttc",
              r"C:\Windows\Fonts\msyh.ttc"):
        try:
            return ImageFont.truetype(p, sz)
        except OSError:
            continue
    return ImageFont.load_default()


def load_design(p):
    im = Image.open(p).convert("RGB")
    return im.resize((int(W * SC), int(H * SC)), Image.LANCZOS)


def load_app(p):
    im = Image.open(p).convert("RGBA").resize((int(W * SC), int(H * SC)), Image.LANCZOS)
    bg = Image.new("RGB", im.size, (8, 10, 13))
    bg.paste(im, (0, 0), im)
    return bg


tiles = []
for p in range(4):
    tiles.append((p, load_design(DSG / f"design-set-p{p}.png"), load_app(PAR / f"alpha5-dump-set{p}.png")))

tw, th = tiles[0][1].size
body_h = len(tiles) * (th + BAR)
foot_lines = [
    "实测（app ui-dump 2048×1152 折算回稿面 1280×720）：板 L150 / R1130 / T40  ·  页签轨 T114  ·  首行顶 170.6（稿 171）  ·  卡左 182.5（稿 183）",
    "板高按稿算术「末行下沿 + 104」：p0 640（6 行）、p1 2D/鱼眼 606、p1 球面 454（3 行）、p2 606（5 行）、p3 454（2 行 + 动作行）；p1 右图为球面档，稿渲染是 2D 档",
    "行距 76 / 行高 68 / 列 183–633 与 649–1099 / 动作行 360 宽居中 —— 全部读自稿 .setgrid/.srow/.srow.act.wide，未乘任何二次缩放",
    "已知差异：① 开关是 visionOS 白强调色（稿为蓝） ② 稿 p1/p2 板高 530，本机各多一行故收 606",
]
fh = 30
board = Image.new("RGB", (tw * 2 + 3 * 12, body_h + 70 + fh * len(foot_lines) + 16), BG)
d = ImageDraw.Draw(board)

y = 8
for p, ref, app in tiles:
    d.text((14, y + 4), f"p{p}", font=font(17, True), fill=FG)
    board.paste(ref, (12, y + BAR))
    board.paste(app, (12 + tw + 12, y + BAR))
    d.text((12, y + BAR - 18), "稿 design-set-p%d.png" % p, font=font(13), fill=DIM)
    d.text((12 + tw + 12, y + BAR - 18), "app ui-dump set%d" % p, font=font(13), fill=DIM)
    y += BAR + th

pad = 14
ty = y + 6
for i, t in enumerate(foot_lines):
    d.text((pad, ty + i * fh), t, font=font(15), fill=DIM if i else FG)

board.save(OUT)
print(OUT, board.size)
