# -*- coding: utf-8 -*-
"""手机九屏交付门禁：三把锁，任何一把松了就不让提交。

为什么要这个
------------
2026-12-21 之前的毛病不是「某一次没对稿」，而是**对稿这件事没有留下任何会自己报警的东西**：
改完只量一遍、出图一张，下次动代码时没人知道哪屏被悄悄改坏了。这里把三件事变成硬约束：

1. **文案锁**（`docs/design/phone-copy.lock`）
   手机设置页用到的全部中文文案，逐条落锁。加字、改字、删字都会红——界面文案不是随笔，
   改一句就得连 lock 一起改，改 lock 就是一次有意识的决定。

2. **界面码指纹**（`docs/design/phone-pairs.json` 里的 `code_fp`）
   `SetupActivity.kt` / `LogActivity.kt` / `VrType.kt` / `strings.xml` 任一变动，指纹就变，
   于是要求同一提交里更新 `phone-pairs.json`——而更新它只能靠真的重跑一遍
   「稿侧渲染 + 机侧采集」，拿不出图就通不过。

3. **成对证据**（`phone-pairs.json` 里的每屏 `draft_sha256` / `device_sha256`）
   九屏每屏记两张图的哈希。图被换掉、或代码变了图没重出，都会对不上。
   DPP §7.7：只认稿侧渲染 + 机侧截图这两张原图。

用法
----
    python tools/parity/gate_phone.py check     # 提交前跑，红则退出码 1
    python tools/parity/gate_phone.py refresh   # 重出九屏 + 重算三份锁（需模拟器在线）
    python tools/parity/gate_phone.py refresh --no-device   # 只更新文案锁与指纹
"""
import hashlib
import io
import json
import os
import re
import subprocess
import sys

REPO = os.path.abspath(os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", ".."))
LOCK = os.path.join(REPO, "docs", "design", "phone-copy.lock")
PAIRS = os.path.join(REPO, "docs", "design", "phone-pairs.json")
PAIRS_LIGHT = os.path.join(REPO, "docs", "design", "phone-pairs-light.json")
STRINGS = os.path.join(REPO, "app", "src", "main", "res", "values", "strings.xml")
CODE = [
    os.path.join(REPO, "app", "src", "main", "java", "com", "gazereel", "vr", "ui", "SetupActivity.kt"),
    os.path.join(REPO, "app", "src", "main", "java", "com", "gazereel", "vr", "ui", "LogActivity.kt"),
    os.path.join(REPO, "app", "src", "main", "java", "com", "gazereel", "vr", "render", "VrType.kt"),
    STRINGS,
]
SHOTS = os.path.join(REPO, "output", "shots")
TAGS = ["dir", "ap", "env", "head", "show", "uiop", "upd", "about", "log"]


def sha(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def code_fp():
    h = hashlib.sha256()
    for p in CODE:
        h.update(os.path.basename(p).encode("utf-8"))
        with open(p, "rb") as f:
            h.update(f.read())
    return h.hexdigest()


def ui_copy():
    """手机设置页 + 运行日志页用到的中文文案：name=值，按 name 排序。"""
    xml = io.open(STRINGS, encoding="utf-8").read()
    out = []
    for m in re.finditer(r'<string name="([^"]+)"([^>]*)>(.*?)</string>', xml, re.S):
        name, attrs, val = m.group(1), m.group(2), m.group(3)
        if 'translatable="false"' in attrs:
            continue
        if not re.search(r"[\u4e00-\u9fff]", val):
            continue
        out.append("%s=%s" % (name, val.replace("\n", "\\n")))
    return sorted(out)


def cmd_refresh(no_device=False):
    lines = ui_copy()
    io.open(LOCK, "w", encoding="utf-8", newline="\n").write("\n".join(lines) + "\n")
    print("文案锁：%d 条 → %s" % (len(lines), LOCK))

    if not no_device:
        print("重出九屏（机侧采集 + 稿侧渲染）…")
        cp = subprocess.run([sys.executable, os.path.join(REPO, "tools", "parity",
                                                          "capture_phone_screens.py")], cwd=REPO)
        # 采不到图就不许写 pairs：否则会把上一轮的旧图哈希当成新证据，
        # 门禁全绿而证据是旧的（2026-12-21 第一次 refresh 就是这么空转的）。
        if cp.returncode != 0:
            print("红：机侧采集没采满九屏，pairs 不更新。先让模拟器停在设置目录页再跑。")
            return 1
        anchors = [("dir", "<!-- K -->", "<!-- L -->"), ("ap", "<!-- L -->", "<!-- M -->"),
                   ("env", "<!-- M -->", "<!-- N -->"), ("head", "<!-- N -->", "<!-- O -->"),
                   ("show", "<!-- O -->", "<!-- P -->"), ("uiop", "<!-- P -->", "<!-- Q -->"),
                   ("upd", "<!-- Q -->", "<!-- Q2 -->"), ("about", "<!-- Q2 -->", "<!-- R -->"),
                   ("log", "<!-- R -->", "<!-- S -->")]
        for tag, a, b in anchors:
            subprocess.run([sys.executable, os.path.join(REPO, "tools", "parity",
                                                         "render_phone_cell.py"),
                            a, b, "draft_%s.png" % tag, "974", "2400"], cwd=REPO,
                           stdout=subprocess.DEVNULL)

    pairs = {"code_fp": code_fp(), "screens": {}}
    for t in TAGS:
        d = os.path.join(SHOTS, "draft_%s.png" % t)
        m = os.path.join(SHOTS, "s_%s.png" % t)
        pairs["screens"][t] = {
            "draft_sha256": sha(d) if os.path.exists(d) else None,
            "device_sha256": sha(m) if os.path.exists(m) else None,
        }
    io.open(PAIRS, "w", encoding="utf-8", newline="\n").write(
        json.dumps(pairs, ensure_ascii=False, indent=2) + "\n")
    print("成对证据：%d 屏 → %s" % (len(TAGS), PAIRS))
    miss = [t for t in TAGS if not pairs["screens"][t]["draft_sha256"]
            or not pairs["screens"][t]["device_sha256"]]
    if miss:
        print("缺图：" + ", ".join(miss))
    return 0


def cmd_check():
    red = 0
    if not os.path.exists(LOCK):
        print("红：缺文案锁 %s，跑 refresh" % LOCK)
        return 1
    want = io.open(LOCK, encoding="utf-8").read().splitlines()
    got = ui_copy()
    if want != got:
        add = [x for x in got if x not in want]
        rem = [x for x in want if x not in got]
        print("红：文案锁对不上（新增 %d / 消失 %d）" % (len(add), len(rem)))
        for x in add[:8]:
            print("  + " + x)
        for x in rem[:8]:
            print("  - " + x)
        print("  确认要改，跑 refresh 重建 lock（这一步就是签名）")
        red += 1
    else:
        print("OK  文案锁 %d 条" % len(want))

    if not os.path.exists(PAIRS):
        print("红：缺成对证据 %s，跑 refresh" % PAIRS)
        return red + 1
    pairs = json.load(io.open(PAIRS, encoding="utf-8"))
    if pairs.get("code_fp") != code_fp():
        print("红：界面代码变了，但 phone-pairs.json 没跟着更新——先重出九屏再提交")
        red += 1
    else:
        print("OK  界面码指纹一致")

    for t in TAGS:
        rec = pairs["screens"].get(t) or {}
        d = os.path.join(SHOTS, "draft_%s.png" % t)
        m = os.path.join(SHOTS, "s_%s.png" % t)
        if not os.path.exists(d) or not os.path.exists(m):
            print("红：%s 缺稿图或机图（draft_%s.png / s_%s.png）" % (t, t, t))
            red += 1
            continue
        if sha(d) != rec.get("draft_sha256") or sha(m) != rec.get("device_sha256"):
            print("红：%s 的图与清单里的哈希不一致（换过图但没 refresh）" % t)
            red += 1
    if red == 0:
        print("OK  九屏成对证据 %d 屏" % len(TAGS))
    print("\n结果：%s" % ("全绿" if red == 0 else "%d 红" % red))
    return 1 if red else 0


def cmd_write_light_pairs():
    """浅色九屏的成对清单。

    为什么单独一份：九屏证据一直是深色 + 界面大小 140% 采的，而默认主题是浅色。
    浅色从没进过门禁，于是「深色刚好、浅色看不见」的写法能一路绿灯（2.7.8 的
    日志框小标题 2.67:1 就是这么漏的）。浅色图由人工按同一组 tag 采：
    s_light_<tag>.png（机侧）+ draft_light_<tag>.png（稿侧 light 渲染）。
    """
    pairs = {"code_fp": code_fp(), "look": "light", "screens": {}}
    for t in TAGS:
        d = os.path.join(SHOTS, "draft_light_%s.png" % t)
        m = os.path.join(SHOTS, "s_light_%s.png" % t)
        pairs["screens"][t] = {
            "draft_sha256": sha(d) if os.path.exists(d) else None,
            "device_sha256": sha(m) if os.path.exists(m) else None,
        }
    io.open(PAIRS_LIGHT, "w", encoding="utf-8", newline="\n").write(
        json.dumps(pairs, ensure_ascii=False, indent=2) + "\n")
    miss = [t for t in TAGS if not pairs["screens"][t]["draft_sha256"]
            or not pairs["screens"][t]["device_sha256"]]
    print("浅色成对证据：%d 屏 → %s" % (len(TAGS) - len(miss), PAIRS_LIGHT))
    if miss:
        print("缺图：" + ", ".join(miss))
        return 1
    return 0


def cmd_check_light():
    """浅色九屏：与深色同一把尺子，只换成 light 命名。"""
    red = 0
    if not os.path.exists(PAIRS_LIGHT):
        print("红：缺浅色成对证据 %s，跑 refresh-light" % PAIRS_LIGHT)
        return 1
    pairs = json.load(io.open(PAIRS_LIGHT, encoding="utf-8"))
    if pairs.get("code_fp") != code_fp():
        print("红：界面代码变了，但 phone-pairs-light.json 没跟着更新——先重出浅色九屏")
        red += 1
    else:
        print("OK  浅色界面码指纹一致")
    for t in TAGS:
        rec = pairs["screens"].get(t) or {}
        d = os.path.join(SHOTS, "draft_light_%s.png" % t)
        m = os.path.join(SHOTS, "s_light_%s.png" % t)
        if not os.path.exists(d) or not os.path.exists(m):
            print("红：%s 缺浅色稿图或机图（draft_light_%s.png / s_light_%s.png）" % (t, t, t))
            red += 1
            continue
        if sha(d) != rec.get("draft_sha256") or sha(m) != rec.get("device_sha256"):
            print("红：%s 的浅色图与清单里的哈希不一致（换过图但没 refresh-light）" % t)
            red += 1
    if red == 0:
        print("OK  浅色九屏成对证据 %d 屏" % len(TAGS))
    print("\n结果：%s" % ("全绿" if red == 0 else "%d 红" % red))
    return 1 if red else 0


if __name__ == "__main__":
    mode = sys.argv[1] if len(sys.argv) > 1 else "check"
    if mode == "refresh":
        sys.exit(cmd_refresh("--no-device" in sys.argv))
    if mode == "refresh-light":
        sys.exit(cmd_write_light_pairs())
    if mode == "check-light":
        sys.exit(cmd_check_light())
    sys.exit(cmd_check())
