# -*- coding: utf-8 -*-
"""横屏四页采集：给 `check_landscape_fit.py` 备料。

为什么要单独一个采集器
----------------------
九屏门禁（`gate_phone.py`）只覆盖竖屏：稿侧渲染也只有竖屏那九张。横屏没有稿，
所以横屏不能走「像素对稿」，只能走**结构判据**——内容有没有吃满宽度、有没有被折线切掉。
结构判据要有料可判，于是这里把四页横屏的树 dump + 截图落到 `output/shots/land/`。

怎么拿横屏
----------
模拟器系统层旋转在这台 AVD 上会被卡住（`cmd window user-rotation lock 1` 之后
`dumpsys window` 里 mUserRotation=ROTATION_90，但 mRotation 仍是 0），所以用
`wm size 2400x1080` 把逻辑尺寸横过来：配置同样是 sw411dp w914dp h411dp、land，
导航条在下方而不是右侧（内容区窄 49dp、高一致），判据按 914dp 宽算即可。

用法
----
    python tools/parity/capture_landscape.py            # 采四页并复原竖屏
    python tools/parity/capture_landscape.py --keep     # 采完不复原（连着跑判据）
"""
import os
import subprocess
import sys
import time

REPO = os.path.abspath(os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", ".."))
OUT = os.path.join(REPO, "output", "shots", "land")
ADB = os.path.join(
    os.environ.get("LOCALAPPDATA", ""), "Android", "Sdk", "platform-tools", "adb.exe"
)
PKG = "com.gazereel.vr"
LAND_SIZE = "2400x1080"
# (文件名, `-e page` 的取值)
# 3.0.2 / TODO-11：稿里其实有横屏四块（`<!-- T -->` 主态、`<!-- T2 -->` 扫描中、
# `<!-- T3 -->` 空库、第二处 `<!-- T2 -->` 横屏设置），头注那句「横屏没有稿」已经过期。
# 四块各自配一条通道，横屏才有可对的原图；空串 = 不传 `-e page`，直接起首页。
PAGES = [
    ("picker", "picker"),
    ("lan", "lan:mock"),
    ("manual", "manual"),
    ("edit", "edit"),
    ("home", ""),
    ("home_scan", "home:scanning"),
    ("home_empty", "home:empty-lib"),
    ("settings", "settings:0"),
]


def adb(*args, **kwargs):
    return subprocess.run(
        [ADB, *args], capture_output=True, text=True, timeout=kwargs.get("timeout", 90)
    )


def shell(*args):
    return adb("shell", *args)


def main():
    if not os.path.exists(ADB):
        print("找不到 adb：%s" % ADB)
        return 2
    os.makedirs(OUT, exist_ok=True)
    shell("wm", "size", LAND_SIZE)
    time.sleep(2)
    for name, page in PAGES:
        shell("am", "force-stop", PKG)
        if page:
            shell("am", "start", "-n", "%s/.ui.SetupActivity" % PKG, "-e", "page", page)
        else:
            # 空 page 不能传 `-e page ""`：am 会把空串当「没这回事」，
            # 通道反而落到首页默认分支之外的分支上，所以整条参数都不给。
            shell("am", "start", "-n", "%s/.ui.SetupActivity" % PKG)
        time.sleep(5)
        png = os.path.join(OUT, "%s.png" % name)
        xml = os.path.join(OUT, "%s.xml" % name)
        shell("screencap", "-p", "/sdcard/land_%s.png" % name)
        adb("pull", "/sdcard/land_%s.png" % name, png)
        shell("uiautomator", "dump", "/sdcard/land_%s.xml" % name)
        adb("pull", "/sdcard/land_%s.xml" % name, xml)
        print("land %-6s -> %s" % (name, os.path.basename(png)))
    if "--keep" not in sys.argv:
        shell("wm", "size", "reset")
        print("已复原竖屏（wm size reset）")
    return 0


if __name__ == "__main__":
    sys.exit(main())
