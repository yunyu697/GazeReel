# -*- coding: utf-8 -*-
"""设置页「背景全黑」修前/修后对照板。
左 = alpha6 的 scrim 版（板外被压暗），右 = 去掉自带底色的版本（板外就是房间）。
数字取自同一点位的实测像素，环境同为起居厅，可比。
"""
from PIL import Image, ImageDraw, ImageFont
from pathlib import Path

REPO = Path(__file__).resolve().parents[2]
D = str(REPO / "output" / "parity")
OUT = D + r"\fix2-bg-before-after.png"
F = r"C:\Windows\Fonts\msyh.ttc"

W, PAD, GAP = 1720, 44, 16
CW = (W - PAD * 2 - GAP) // 2
AR = 2400 / 1080
CH = int(CW / AR)

def font(sz, bold=False):
    return ImageFont.truetype(F, sz, index=1 if bold else 0)

bg = (18, 21, 25)
canvas = Image.new("RGB", (W, 10), bg)
dr = ImageDraw.Draw(canvas)

def block(paths, labels, notes):
    """一行 N 张，返回新画布高度（直接画在临时画布上再拼接）"""
    h = 34 + CH + (18 + 26 * len(notes) if notes else 12)
    img = Image.new("RGB", (W, h), bg)
    d = ImageDraw.Draw(img)
    for i, (p, lb) in enumerate(zip(paths, labels)):
        x = PAD + i * (CW + GAP)
        d.text((x, 6), lb, font=font(17, True), fill=(226, 232, 240))
        im = Image.open(p).convert("RGB").resize((CW, CH), Image.LANCZOS)
        img.paste(im, (x, 30))
        d.rectangle([x, 30, x + CW - 1, 30 + CH - 1], outline=(60, 66, 74))
    y = 30 + CH + 12
    for n in notes:
        d.text((PAD, y), n, font=font(15), fill=(150, 158, 168))
        y += 26
    return img

def stack(parts):
    h = sum(p.height for p in parts)
    out = Image.new("RGB", (W, h), bg)
    y = 0
    for p in parts:
        out.paste(p, (0, y))
        y += p.height
    return out

parts = []
# 标题
t = Image.new("RGB", (W, 92), bg)
d = ImageDraw.Draw(t)
d.text((PAD, 20), "GazeReel 设置页背景：修前 / 修后", font=font(30, True), fill=(238, 242, 246))
d.text((PAD, 60), "alpha6（左，板外被压暗 39,37,35）→ 本轮（右，同一处 86,76,67 = 起居厅本色）",
       font=font(16), fill=(140, 148, 158))
parts.append(t)

parts.append(block(
    [D + r"\alpha5-fix-set0-vr.png", D + r"\fix2-set0-vr.png"],
    ["修前：alpha6 · scrim 压暗（板外整片变黑）", "修后：不画底色（板外就是房间）"],
    ["实测同一点 (300,700) 画布外沿：39,37,35 → 86,76,67；板边缘不再有暗带",
     "板内材质未变（PANEL_VEIL_LIT），文字对比度不受影响"]))

# 影院暗场（同版本另一环境，证明暗场也成立）
parts.append(block(
    [D + r"\fix2-set2-vr.png"],
    ["修后：影院厅（暗场）· p2 界面与手势 —— 板四周的红幕与木地板都在"],
    ["暗场像素 (380,150)=4,4,4 = 影院厅自身的黑，不是 UI 铺的黑；板内仍有玻璃反光"]))

out = stack(parts)
rest = canvas.crop((0, 0, W, max(0, canvas.height - 10)))
final = stack([out, rest]) if rest.height else out

# 页脚
fh = 132
foot = Image.new("RGB", (W, fh), bg)
f = ImageDraw.Draw(foot)
lines = [
    "改法：drawSettings() 不再调用任何底色函数（sheetScrim 已删），板直接走 sheetFrame → panel()，",
    "      与片库同一套 GlassTune 材质（PANEL_VEIL_LIT + backdrop blur）；sheetVeil(0x99383B40) 已删。",
    "门禁：tools/check_ui_grid.py 新增「浮层不铺整窗不透明底」—— 全画布 drawRect / UiGrid.win() / 不透明 0xFF 常量 直接 FAIL。",
]
for i, s in enumerate(lines):
    f.text((PAD, 16 + i * 26), s, font=font(15), fill=(158, 166, 176))
final = stack([final, foot])
final.save(OUT)
print("OK", OUT, final.size)
