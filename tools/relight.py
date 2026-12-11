#!/usr/bin/env python3
"""
场景图亮暗版本生成器：只改光照，不改构图。

为什么不用生成模型：需求是「同一张图的两档光」，生成模型即使写死「不许移动物体」
也一定会重画细节（实测把天台的水洼、机柜位置、沙发朝向都改掉了）。这里走纯像素
变换：曝光 + gamma + 分色调，几何、边缘、缝隙位置一个像素都不动，结果可复现。

用法：
    python tools/relight.py <源图> <输出> --ev -1.4 --gamma 1.15 --tint warm

参数含义：
    --ev     曝光，单位 EV（-1 = 减一半）。正值提亮，负值压暗。
    --gamma  >1 让暗部更暗（夜景感），<1 抬中间调（开灯感）。
    --tint   warm / cool / none，只动色温，不动亮度。
"""
import argparse
import sys

from PIL import Image, ImageEnhance

EV_TO_GAIN = 2.0


def apply_exposure(img, ev):
    return ImageEnhance.Brightness(img).enhance(EV_TO_GAIN ** ev)


def apply_gamma(img, gamma):
    if abs(gamma - 1.0) < 1e-6:
        return img
    lut = [min(255, int(round((i / 255.0) ** (1.0 / gamma) * 255))) for i in range(256)]
    return img.point(lut * 3)


def apply_tint(img, tint):
    if tint == "none":
        return img
    r, g, b = img.split()
    if tint == "warm":
        r = r.point(lambda v: min(255, int(v * 1.06)))
        b = b.point(lambda v: int(v * 0.94))
    else:  # cool
        r = r.point(lambda v: int(v * 0.94))
        b = b.point(lambda v: min(255, int(v * 1.06)))
    return Image.merge("RGB", (r, g, b))


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("src")
    ap.add_argument("dst")
    ap.add_argument("--ev", type=float, default=0.0)
    ap.add_argument("--gamma", type=float, default=1.0)
    ap.add_argument("--tint", choices=["warm", "cool", "none"], default="none")
    ap.add_argument("--quality", type=int, default=92)
    a = ap.parse_args()

    img = Image.open(a.src).convert("RGB")
    size = img.size
    out = apply_exposure(img, a.ev)
    out = apply_gamma(out, a.gamma)
    out = apply_tint(out, a.tint)
    # 几何断言：变换只动像素值，尺寸必须原样，用这条挡住将来误接 resize。
    assert out.size == size, f"尺寸被改动：{size} -> {out.size}"
    out.save(a.dst, quality=a.quality, optimize=True, subsampling=0)
    print(f"{a.dst} {size[0]}x{size[1]} ev={a.ev} gamma={a.gamma} tint={a.tint}")


if __name__ == "__main__":
    sys.exit(main())
