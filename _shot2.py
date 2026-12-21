# -*- coding: utf-8 -*-
"""量机侧截图里的开关：把每个开关的「整块控件」和「圆钮」框出来。"""
from PIL import Image
import numpy as np
from collections import deque

P = r"C:\Users\Tyler Zhang\AppData\Local\Doubao\User Data\ClipboardTemp\7ff0d308-537b-43b9-a84c-522a2642c67c.png"
im = Image.open(P).convert("RGB")
W, H = im.size
SCALE = W / 411.43
a = np.asarray(im).astype(int)
print("image %dx%d  scale=%.3f px/dp" % (W, H, SCALE))

R, G, B = a[:, :, 0], a[:, :, 1], a[:, :, 2]
cyan = (R < 170) & (G > 195) & (B > 200)
dark = (R < 45) & (G < 45) & (B < 45)
lightthumb = (R > 170) & (R < 215) & (G > 185) & (G < 225) & (B > 200) & (B < 240)

region = np.zeros((H, W), bool)
region[:, int(W * 0.55):] = True

def comps(mask):
    seen = np.zeros_like(mask, bool)
    out = []
    ys, xs = np.where(mask)
    for y0, x0 in zip(ys, xs):
        if seen[y0, x0]:
            continue
        q = deque([(y0, x0)])
        seen[y0, x0] = True
        pts = []
        while q:
            y, x = q.popleft()
            pts.append((y, x))
            for dy, dx in ((1, 0), (-1, 0), (0, 1), (0, -1)):
                ny, nx = y + dy, x + dx
                if 0 <= ny < H and 0 <= nx < W and mask[ny, nx] and not seen[ny, nx]:
                    seen[ny, nx] = True
                    q.append((ny, nx))
        if len(pts) > 60:
            ys2 = [p[0] for p in pts]
            xs2 = [p[1] for p in pts]
            out.append((min(ys2), max(ys2), min(xs2), max(xs2), len(pts)))
    return out

for name, mask in (("青色轨道残块", cyan & region), ("深色圆钮", dark & region), ("浅色圆钮", lightthumb & region)):
    cs = sorted(comps(mask), key=lambda c: c[0])
    print("\n%s：%d 块" % (name, len(cs)))
    for y0, y1, x0, x1, n in cs[:10]:
        print("  y %4d..%4d x %4d..%4d  %.1f × %.1f dp  (%d px)"
              % (y0, y1, x0, x1, (x1 - x0 + 1) / SCALE, (y1 - y0 + 1) / SCALE, n))
