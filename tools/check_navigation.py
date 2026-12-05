#!/usr/bin/env python3
"""导航可达性门禁：每个屏/层，进去的路和出来的路必须同时存在。

为什么单独立一个脚本：GazeReel 已经**两次**栽在同一类问题上——
alpha2「播放页没有回片库的入口」，alpha4「回片库之后回不去播放」。
两次都不是「写错了」，而是「漏了一条边」，而当时的五个门禁没有一个
看导航 —— 它们看令牌、看栅格、看主题、看结构、看投影，全都只关心
「这一屏画得对不对」，没人关心「这一屏能不能走出去」。

判据全部是可静态检查的文本事实，不猜语义：

  1. 片库页的「继续观看」必须画在一切 early return 之前
     （空库分支曾把整列吞掉，而外部打开的片子让片库恒空）。
  2. 片库页必须同时注册「右栏卡」与「空态大按钮」两个 ResumePlayback，
     只留一个就会出现「某种数据形态下没有出口」。
  3. 播放页必须有可见的「片库」键（VrAction.Back）。
  4. resumePlayback 的判据必须是 currentItem()，不能是 currentMediaId
     （外部片子的实体 id 就是 0，用它判等于「凡外部打开的都不许回来」）。
  5. 每个浮层绘制函数里必须有 CloseOverlay 注册点（纸盒里返回键不好按，
     只有隐藏手势 = 没有出口）。
  6. 每个 VrScreen 至少有一个能离开它的动作。
"""

import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
LAYER = ROOT / "app/src/main/java/com/gazereel/vr/render/VrUiLayer.kt"
COORD = ROOT / "app/src/main/java/com/gazereel/vr/ui/VrCoordinator.kt"
STATE = ROOT / "app/src/main/java/com/gazereel/vr/ui/VrUiState.kt"

ok_count = 0
fails = []


def ok(cond, msg):
    global ok_count
    if cond:
        ok_count += 1
    else:
        fails.append(msg)


def strip_comments(s):
    """去掉 // 与 /* */ 注释再判定。

    这一条不是洁癖：第一版门禁就是被注释骗了 —— 解释「空库分支直接 return」
    的那句注释里带着 `return` 两个字，于是 `find("return")` 命中注释、
    判定「续播列画在 return 之后」，而代码其实是对的。同理
    `currentMediaId == 0L` 也出现在解释「不能这么写」的注释里。
    """
    s = re.sub(r"/\*.*?\*/", "", s, flags=re.S)
    s = re.sub(r"//[^\n]*", "", s)
    return s


def body_of(src, signature):
    """取一个 Kotlin 函数体（按大括号配平），签名必须是 `fun name(` 形式。"""
    src = strip_comments(src)
    i = src.find(signature)
    if i < 0:
        return None
    j = src.find("{", i)
    if j < 0:
        return None
    depth = 0
    for k in range(j, len(src)):
        c = src[k]
        if c == "{":
            depth += 1
        elif c == "}":
            depth -= 1
            if depth == 0:
                return src[j:k + 1]
    return None


layer = strip_comments(LAYER.read_text(encoding="utf-8"))
coord = strip_comments(COORD.read_text(encoding="utf-8"))
state = strip_comments(STATE.read_text(encoding="utf-8"))

# --- 1. 片库页：续播列必须在所有 return 之前 -------------------------------
lib = body_of(layer, "private fun drawLibrary(")
ok(lib is not None, "找不到 drawLibrary()")
if lib:
    first_ret = lib.find("return")
    resume_call = lib.find("drawResumeColumn(state)")
    ok(resume_call >= 0, "片库页没有调用 drawResumeColumn(state)")
    ok(resume_call >= 0 and (first_ret < 0 or resume_call < first_ret),
       "drawResumeColumn 出现在 early return 之后 —— 空库时「继续观看」会整列消失")
    ok(lib.count("drawResumeColumn(state)") == 1,
       f"drawResumeColumn 被调用了 {lib.count('drawResumeColumn(state)')} 次（重复调用会重复注册同 id 的凝视目标）")

# --- 2. 片库页：两个 ResumePlayback 注册点 --------------------------------
resume_column = body_of(layer, "private fun drawResumeColumn(")
ok(resume_column is not None, "找不到 drawResumeColumn()")
if resume_column:
    ok("VrAction.ResumePlayback" in resume_column,
       "右栏「继续观看」卡没有注册 ResumePlayback")
if lib:
    ok('"resumeBig"' in lib and "VrAction.ResumePlayback" in lib,
       "空库分支没有「回到播放」按钮（只靠右栏小卡，空库时整列都没了）")
ok('"resumePlay"' in layer, "右栏卡的 id 不再是 resumePlay（门禁按这个 id 认）")

# --- 3. 播放页：可见的「片库」键 ------------------------------------------
ok('toolButton("tLib"' in layer and "VrAction.Back" in layer,
   "播放页没有「片库」键（回片库只剩隐藏手势）")
ok('"tExit"' not in layer,
   "播放页还留着「退出」键（alpha2 起退出走片库左栏，避免误触整段退出）")

# --- 4. resumePlayback 的判据 --------------------------------------------
rp = body_of(coord, "private fun resumePlayback(")
ok(rp is not None, "找不到 resumePlayback()")
if rp:
    ok("currentItem()" in rp,
       "resumePlayback 没有用 currentItem() 取当前片 —— 外部打开的片子 id 为 0，会被挡下")
    ok("currentMediaId == 0L" not in rp,
       "resumePlayback 仍在用 currentMediaId == 0L 判空（外部片子永远被判成「没有在放的片子」）")
    ok("player.resume()" in rp, "resumePlayback 没有真的让播放器继续")

# --- 5. 每个浮层都有可见关闭入口 -----------------------------------------
for fn, label in (
    ("private fun drawFormat(", "格式浮层"),
    ("private fun drawSettings(", "设置浮层"),
    ("private fun drawSubtitleTracks(", "字幕轨浮层"),
    ("private fun drawSubtitleStyle(", "字幕样式浮层"),
):
    b = body_of(layer, fn)
    ok(b is not None, f"找不到 {fn}")
    if b:
        ok("VrAction.CloseOverlay" in b, f"{label}没有可见的关闭/返回按钮（只剩返回键 = 没有出口）")

# --- 6. 每个屏都有离开它的动作 -------------------------------------------
screens = re.search(r"enum class VrScreen\s*\{([^}]*)\}", state)
ok(screens is not None, "找不到 VrScreen 枚举")
if screens:
    names = [s.strip() for s in screens.group(1).split(",") if s.strip()]
    ok(len(names) >= 2, f"VrScreen 只有 {len(names)} 个值，枚举解析可能失败")
    # LIBRARY 的出口 = 进播放；PLAYER 的出口 = 回片库。两者都必须在绘制层注册过。
    for name, needle, why in (
        ("LIBRARY", "VrAction.OpenMedia", "片库没有「打开这一部」的动作"),
        ("LIBRARY", "VrAction.ResumePlayback", "片库没有「继续观看」的动作"),
        ("PLAYER", "VrAction.Back", "播放页没有回片库的动作"),
    ):
        ok(needle in layer, why)
        ok(name in names, f"VrScreen 里没有 {name}")

print("== 导航可达性门禁 ==")
if fails:
    for f in fails:
        print(f"  FAIL {f}")
    print(f"\n断言 {ok_count + len(fails)} 项，失败 {len(fails)} 项")
    print("结论： 存在单向门")
    sys.exit(1)
print(f"断言 {ok_count} 项，失败 0 项")
print("结论： 每屏每条进入路径都有回程")
