# -*- coding: utf-8 -*-
"""手机弹层/流程屏的机侧采集：走 `-e page` 验收通道，一屏一条命令。

为什么不用点击流
----------------
`capture_phone_screens.py` 靠点首页齿轮进设置目录，那是**唯一入口**所以必须点。
E/F/G/H/I/J/U 这七屏各有直达通道（`SetupActivity.debugOpenPage`），而且其中几屏
要连着命中两个可点元素（片库卡 › 更多操作 › 删除片库…），模拟器 `input tap`
会间歇丢事件。按通道直达，一屏一命令，可重复。

拿不到就报 MISS
---------------
每屏给一个「出现即算采到」的关键串（标题或首行）。采完读回 dump 校验，不含即 MISS
并返回退出码 1 —— 与 `capture_phone_screens.py` 同一口径：拿不出图不许绿。

用法
----
    python tools/parity/capture_phone_direct.py
"""
import io
import os
import subprocess
import sys
import time

ADB = r"C:\Users\Tyler Zhang\AppData\Local\Android\Sdk\platform-tools\adb.exe"
RUN = ["-s", "emulator-5554"]
REPO = os.path.abspath(os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", ".."))
PKG = "com.gazereel.vr"

# (tag, `-e page` 取值, 采到的判据串)
# page 留空 = 不传 `-e page`，直接起首页（采「首屏 · 有片库」主态那一屏）。
SCREENS = [
    ("a_home", "", "片库"),
    ("e_add", "picker", "添加片库"),
    ("f_lan", "lan:mock:scan", "局域网设备"),
    ("g_manual", "manual", "手动输入地址"),
    ("h_folder", "dialog:folder", "选择文件夹"),
    ("i_detail", "edit", "客厅 NAS"),
    ("j_delete", "dialog:delete", "删除「VR」？"),
    ("u_lan_empty", "lan:empty", "局域网设备"),
    # 3.0.2：稿 B/C/D/Y 首页四态 + V/W/X/AA 更新页四屏。
    # 这八屏以前没有通道：空仓要真删库、扫描中只存在几秒、失败要真断网、
    # 下载中要真下 35 MB —— 版式一屏也没法单独拍。走 `-e page` 假数据直达。
    ("b_home_empty", "home:empty", "尚未添加片库"),
    ("c_home_scan", "home:scanning", "正在重新扫描"),
    ("d_home_fail", "home:failed", "重试"),
    ("y_home_emptylib", "home:empty-lib", "0 个视频"),
    # `update:available` 的判据串用假清单里的版本号：这一屏的字面全是变量
    # （`3.0.1 → 3.0.3 · 33.4 MB`），拿「可更新」这种词判会永远 MISS。
    ("v_upd_avail", "update:available", "3.0.3"),
    ("w_upd_dl", "update:downloading", "正在下载"),
    ("x_upd_mirror", "update:mirror", "镜像"),
    ("aa_upd_mirror_open", "update:mirror:open", "镜像"),
]


def sh(*a):
    return subprocess.run([ADB, *RUN, *a], capture_output=True, text=True,
                          encoding="utf-8", errors="replace").stdout


def dump():
    for _ in range(3):
        sh("shell", "rm", "-f", "/sdcard/w.xml")
        sh("shell", "uiautomator", "dump", "/sdcard/w.xml")
        x = sh("shell", "cat", "/sdcard/w.xml")
        if "<hierarchy" in x:
            return x
        time.sleep(1.2)
    return ""


def main():
    apks = [os.path.join(REPO, "app", "build", "outputs", "apk", "debug", n)
            for n in os.listdir(os.path.join(REPO, "app", "build", "outputs", "apk", "debug"))
            if n.endswith(".apk")] if os.path.isdir(
        os.path.join(REPO, "app", "build", "outputs", "apk", "debug")) else []
    if not apks:
        print("红：没有 debug apk，先构建")
        return 1
    apk = max(apks, key=os.path.getmtime)
    print(sh("install", "-r", "-d", apk)[-60:])
    # 竖屏、竖屏尺寸：这批屏都按 1080x2400 拍，与九屏同一把尺子。
    sh("shell", "wm", "size", "reset")
    sh("shell", "settings", "put", "system", "accelerometer_rotation", "0")
    sh("shell", "settings", "put", "system", "user_rotation", "0")
    time.sleep(1.0)

    shots = os.path.join(REPO, "output", "shots")
    miss = []
    for tag, page, key in SCREENS:
        sh("shell", "am", "force-stop", PKG)
        time.sleep(0.6)
        args = ["shell", "am", "start", "-n", PKG + "/com.gazereel.vr.ui.SetupActivity"]
        if page:
            args += ["-e", "page", page]
        sh(*args)
        time.sleep(4.0)
        xml = dump()
        png = os.path.join(shots, "s_%s.png" % tag)
        with open(png, "wb") as f:
            f.write(subprocess.run([ADB, *RUN, "exec-out", "screencap", "-p"],
                                   capture_output=True).stdout)
        io.open(os.path.join(shots, "s_%s.xml" % tag), "w", encoding="utf-8").write(xml)
        ok = key in xml
        print("%-12s %-16s %s  %s" % (tag, page, os.path.getsize(png), "OK" if ok else "MISS"))
        if not ok:
            miss.append(tag)
    if miss:
        print("红：这些屏没采到 → %s" % ", ".join(miss))
        return 1
    print("done %d/%d" % (len(SCREENS), len(SCREENS)))
    return 0


if __name__ == "__main__":
    sys.exit(main())
