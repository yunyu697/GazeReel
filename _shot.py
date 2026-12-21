# -*- coding: utf-8 -*-
"""量机侧截图里的开关与滑块（用户贴的「播放与显示」页）。"""
from PIL import Image

P = r"C:\Users\Tyler Zhang\AppData\Local\Doubao\User Data\ClipboardTemp\7ff0d308-537b-43b9-a84c-522a2642c67c.png"
im = Image.open(P).convert("RGB")
W, H = im.size
px = im.load()
print("image", W, H)


def iscard(c):
    return abs(c[0] - 0x12) < 6 and abs(c[1] - 0x20) < 6 and abs(c[2] - 0x36) < 6


def iscyan(c):
    return c[0] < 160 and c[1] > 200 and c[2] > 200


def dark(c):
    return c[0] < 40 and c[1] < 40 and c[2] < 40


# 卡左沿：找一条完整的卡色横带
row = None
for y in range(H // 2):
    run = 0
    for x in range(W):
        run = run + 1 if iscard(px[x, y]) else 0
        if run > W * 0.6:
            row = y
            break
    if row:
        break
y = row
xs = [x for x in range(W) if iscard(px[x, y])]
cl, cr = min(xs), max(xs)
scale = (cr - cl + 1) / 371.8
print("卡片横带 y=%d  x=%d..%d  宽=%dpx  scale=%.3f px/dp" % (y, cl, cr, cr - cl + 1, scale))

# 青色轨道横带（开关）
found = []
yy = 0
while yy < H:
    run = best = 0
    for x in range(W):
        run = run + 1 if iscyan(px[x, yy]) else 0
        best = max(best, run)
    if 30 * scale / 2 < best < 120 * scale / 2:
        y0 = yy
        while yy < H:
            run = 0
            for x in range(W):
                run = run + 1 if iscyan(px[x, yy]) else 0
                if run >= best - 2:
                    break
            if run < best - 2:
                break
            yy += 1
        xs2 = [x for x in range(W) if iscyan(px[x, (y0 + yy) // 2])]
        if xs2:
            found.append((y0, yy - y0, min(xs2), max(xs2)))
    yy += 1

print("\n青色块（开关轨道）：%d 处" % len(found))
for y0, h, x0, x1 in found[:8]:
    # 轨道内的深色圆钮
    darkx = [x for x in range(x0, x1 + 1) for yq in range(y0, y0 + h) if dark(px[x, yq])]
    darky = [yq for yq in range(y0 - 30, y0 + h + 30) for x in range(x0, x1 + 1) if dark(px[x, yq])]
    print("  y=%4d 高 %5.1fdp (%dpx)  宽 %5.1fdp (%dpx)  x %d..%d"
          % (y0, h / scale, h, (x1 - x0 + 1) / scale, x1 - x0 + 1, x0, x1))
    if darkx and darky:
        print("      深色圆钮 宽 %.1fdp 高 %.1fdp（y 范围 %d..%d，轨道 %d..%d）"
              % ((max(darkx) - min(darkx) + 1) / scale, (max(darky) - min(darky) + 1) / scale,
                 min(darky), max(darky), y0, y0 + h))

# 关闭态开关：浅灰圆钮
print("\n浅色圆钮（关闭态）")
light = [(x, y) for y in range(H) for x in range(W)
         if px[x, y][0] > 180 and abs(px[x, y][0] - px[x, y][2]) < 30 and px[x, y][1] > 190]
if light:
    xs3 = [p[0] for p in light]
    ys3 = [p[1] for p in light]
    print("  bbox x %d..%d  y %d..%d  → %.1f × %.1f dp"
          % (min(xs3), max(xs3), min(ys3), max(ys3),
             (max(xs3) - min(xs3) + 1) / scale, (max(ys3) - min(ys3) + 1) / scale))
