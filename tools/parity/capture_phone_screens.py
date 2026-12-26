# -*- coding: utf-8 -*-
"""手机九屏机侧采集：装包 → 逐页点进 → 截图 + 存 uiautomator 树。

2026-12-21 修「静默空转」：
  原来冷启动只 sleep 9s 就去找「设置」按钮，找不到就整轮空转，八个页全打 MISS，
  但脚本照样 exit 0，refresh 于是把**上一轮的旧图**哈希写进 phone-pairs.json——
  门禁看着全绿，证据其实是旧的。这套流程要的就是「拿不出图就不许绿」，所以：
    · 冷启动轮询等首页（最多 45s），不再靠固定 sleep；
    · 每页点进去后校验页标题真的在树上，采集成功才算数；
    · 任何一页没采到 → 退出码 1，refresh 据此拒绝写 pairs。
"""
import glob
import io
import os
import re
import subprocess
import sys
import time

ADB = r"C:\Users\Tyler Zhang\AppData\Local\Android\Sdk\platform-tools\adb.exe"
RUN = ["-s", "emulator-5554"]

# 3.0.2 批四：同一套九屏点击流要出两套颜色。
# 浅色走**真实路径**——把系统夜模式关掉，app 默认的 `phone_look=system` 自己就变浅，
# 不去 run-as 改 prefs（那等于绕过判据，而且改完还得靠重启才生效，取证变味）。
LIGHT = "--light" in sys.argv
PREFIX = "s_light_" if LIGHT else "s_"


def sh(*a):
    return subprocess.run([ADB, *RUN, *a], capture_output=True, text=True,
                          encoding="utf-8", errors="replace").stdout


def dump():
    # 2026-12-21：uiautomator 偶发 "ERROR: null root node returned"，此时 /sdcard/w.xml
    # 还是**上一页**的旧树 —— 旧脚本照读，于是把上一页的标题当成这一页采下来（about 采成
    # 「外观」）。先删文件、失败就重试，取不到就返回空树，让上层判 MISS。
    for _ in range(3):
        sh("shell", "rm", "-f", "/sdcard/w.xml")
        sh("shell", "uiautomator", "dump", "/sdcard/w.xml")
        x = sh("shell", "cat", "/sdcard/w.xml")
        if "<hierarchy" in x:
            return x
        time.sleep(1.2)
    return ""


def nodes(x):
    out = []
    for m in re.finditer(r"<node[^>]*>", x):
        t = m.group(0)
        b = re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', t)
        if not b:
            continue
        v = [int(i) for i in b.groups()]
        tx = re.search(r'text="([^"]*)"', t)
        ds = re.search(r'content-desc="([^"]*)"', t)
        out.append({"t": (tx.group(1) if tx else ""), "d": (ds.group(1) if ds else ""),
                    "c": ((v[0] + v[2]) // 2, (v[1] + v[3]) // 2)})
    return out


def tn(n, w=1.5):
    sh("shell", "input", "tap", str(n["c"][0]), str(n["c"][1]))
    time.sleep(w)


PAGES = [("外观", "ap"), ("画面与环境", "env"), ("头部动作", "head"), ("播放与显示", "show"),
         ("界面与操作", "uiop"), ("更新", "upd"), ("关于", "about"), ("运行日志", "log")]


def wait_home(limit=45):
    """冷启动到首页：桌面「设置」按钮是 content-desc，出现即可点。"""
    t0 = time.time()
    while time.time() - t0 < limit:
        ns = nodes(dump())
        g = [n for n in ns if n["d"] == "设置"]
        if g:
            return g[0]
        time.sleep(2.0)
    return None


def to_dir(limit=8):
    """回到设置左侧目录页（标题行是 text=设置）。"""
    for _ in range(limit):
        ns = nodes(dump())
        if any(n["t"] == "设置" for n in ns):
            return True
        g = [n for n in ns if n["d"] == "设置"]          # 首页的齿轮
        if g:
            tn(g[0], 2.0)
            continue
        b = [n for n in ns if n["d"] == "返回"]
        if b:
            tn(b[0], 1.6)
            continue
        time.sleep(1.5)
    return False


def cap(tag):
    for _ in range(3):                                  # 页内滚到顶，九屏都按「页头态」对稿
        sh("shell", "input", "swipe", "540", "700", "540", "1600", "160")
        time.sleep(0.5)
    time.sleep(0.8)
    xml = dump()
    path = os.path.join("output", "shots", PREFIX + "%s.xml" % tag)
    io.open(path, "w", encoding="utf-8").write(xml)
    png = os.path.join("output", "shots", PREFIX + "%s.png" % tag)
    with open(png, "wb") as f:
        f.write(subprocess.run([ADB, *RUN, "exec-out", "screencap", "-p"],
                               capture_output=True).stdout)
    texts = [n["t"] for n in nodes(xml) if n["t"]]
    print(tag, os.path.getsize(png), texts[:2])
    return texts


def log_trim():
    """采「运行日志」前把 run_log.txt 截到尾部 3 KB（原文备份，采完还原）。

    为什么：日志页整页是一个 TextView，`uiautomator dump` 要遍历它。3.0.2 现场
    实测 110 KB 的日志 → dump 三次重试全返回 **0 字节**（`dump()` 拿不到树，
    上层判 MISS，但页其实是好的）；截到尾部 3 KB → 树 14 KB 立刻出来，
    页标题「运行日志」在树上。这是「拿不出图就红」的假红，不是页面缺陷。
    """
    sh("shell", "run-as", "com.gazereel.vr", "sh", "-c",
       "'cp files/run_log.txt files/run_log.cap'")
    sh("shell", "run-as", "com.gazereel.vr", "sh", "-c",
       "'tail -c 3000 files/run_log.cap > files/run_log.txt'")


def log_restore():
    """还原采前的日志原文（采这几秒内新写的行会随之丢掉，取证场景可接受）。"""
    sh("shell", "run-as", "com.gazereel.vr", "sh", "-c",
       "'mv files/run_log.cap files/run_log.txt'")


apks = glob.glob(os.path.join("app", "build", "outputs", "apk", "debug", "*.apk"))
if not apks:
    print("红：没有 debug apk，先构建")
    sys.exit(1)
apk = max(apks, key=os.path.getmtime)
print(sh("install", "-r", "-d", apk)[-30:])

# 采完必须还原，否则下一轮深色采集会在浅色系统上跑，图上就成了浅色。
night_saved = ""
if LIGHT:
    night_saved = sh("shell", "cmd", "uimode", "night").strip()      # 形如 "Night mode:auto"
    sh("shell", "cmd", "uimode", "night", "no")
    print("夜模式 → no（原值 %s）" % night_saved)
    time.sleep(1.5)

sh("shell", "am", "force-stop", "com.gazereel.vr")
sh("shell", "am", "start", "-n", "com.gazereel.vr/com.gazereel.vr.ui.SetupActivity")

g = wait_home()
if g is None:
    print("红：45s 内没等到首页（设置按钮）")
    sys.exit(1)
tn(g, 2.0)
if not to_dir():
    print("红：进不到设置目录页")
    sys.exit(1)

miss = []
if not any(t == "设置" for t in cap("dir")):
    miss.append("dir")

log_trim()                      # 见 log_trim()：只影响这几屏的 dump 可行性与还原
for title, tag in PAGES:
    if not to_dir():
        print("MISS(目录)", title)
        miss.append(tag)
        continue
    ns = nodes(dump())
    hit = [n for n in ns if n["t"] == title]
    if not hit:
        print("MISS(入口)", title)
        miss.append(tag)
        continue
    tn(hit[0], 2.2)
    texts = cap(tag)
    if title not in texts[:4]:
        print("MISS(页标题不是 %s，实到 %s)" % (title, texts[:3]))
        miss.append(tag)

log_restore()

if LIGHT and night_saved:
    keep = night_saved.split(":")[-1].strip() or "auto"
    sh("shell", "cmd", "uimode", "night", keep)
    print("夜模式已还原 → %s" % keep)

if miss:
    print("红：这些页没采到 → %s" % ", ".join(miss))
    sys.exit(1)
print("done 9/9")
