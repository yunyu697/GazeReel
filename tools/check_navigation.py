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
TRIG = ROOT / "app/src/main/java/com/gazereel/vr/input/TriggerDispatcher.kt"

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
    resume_call = lib.find("drawResumeRow(state)")
    ok(resume_call >= 0, "片库页没有调用 drawResumeRow(state)")
    ok(resume_call >= 0 and (first_ret < 0 or resume_call < first_ret),
       "drawResumeRow 出现在 early return 之后 —— 空库时「继续观看」会整行消失")
    ok(lib.count("drawResumeRow(state)") == 1,
       f"drawResumeRow 被调用了 {lib.count('drawResumeRow(state)')} 次（重复调用会重复注册同 id 的凝视目标）")

# 2.5.1-alpha24：右栏按稿面删掉，改成中栏底部一行「继续观看」。
ok("drawResumeColumn(" not in layer, "右栏 drawResumeColumn 又回来了（alpha24 已改成一行）")

# --- 2. 片库页：两个 ResumePlayback 注册点 --------------------------------
resume_column = body_of(layer, "private fun drawResumeRow(")
ok(resume_column is not None, "找不到 drawResumeRow()")
if resume_column:
    ok("VrAction.ResumePlayback" in resume_column,
       "「继续观看」行没有注册 ResumePlayback")
    ok('"resumePlay"' in resume_column, "「继续观看」行的 id 不再是 resumePlay")
if lib:
    ok('"resumeBig"' in lib and "VrAction.ResumePlayback" in lib,
       "空库分支没有「回到播放」按钮（只靠右栏小卡，空库时整列都没了）")
ok('"resumePlay"' in layer, "右栏卡的 id 不再是 resumePlay（门禁按这个 id 认）")

# 「回到播放」大按钮不能压在准星原点上：凝视 1.2 秒就自动确认，
# 按钮盖住画布正中 = 一进片库就被弹回播放，左栏右栏根本来不及看。
# 这条是实拍抓到的（alpha8），不是设计洁癖：alpha5 把按钮放在正中时，
# `adb` 一进片库 2.2 秒就被自动 resumePlayback 顶回去。
rb = re.search(
    r'id = "resumeBig"[\s\S]{0,400}?RectF\(([^)]*)\)',
    strip_comments(layer),
)
ok(rb is not None, "找不到 resumeBig 的矩形（门禁按 RectF 解析）")
if rb:
    # 2.7.0：矩形改成以内容区中心 libCx 推导（libCx - 72f …），纯数字正则再也读不到。
    # 这里按源码里的两个常量代入求值：libCx = 770（内容区 296..1244 的中心）。
    _args = [a.strip().replace("f", "") for a in rb.group(1).split(",")]
    _env = {"libCx": 770.0, "libCy": 288.0}
    try:
        l, t, r, b = (float(eval(a, {"__builtins__": {}}, _env)) for a in _args)
    except Exception:
        l = t = r = b = float("nan")
    ok(not (l <= 1024.0 / 2 <= r and t <= 288.0 <= b),
       f"「回到播放」大按钮压住了准星原点（512,288）：进片库 1.2 秒会被自动弹回播放（实测 {l},{t},{r},{b}）")

# --- 3. 播放页：可见的「片库」键 ------------------------------------------
# 2.5.2-alpha9：播放控制台换成稿的浮条（`.posw`），键名从 toolButton("tLib")
# 变成 posButton("pLib")。判据只认「有一枚可见、id 是 pLib/tLib 的键发 Back」，
# 不认具体是哪个画法 —— 否则每次换控制台形态都要改门禁，红项就不再指向真问题。
ok(
    ('posButton("pLib", "片库"' in layer or 'toolButton("tLib"' in layer)
    and "VrAction.Back" in layer,
    "播放页没有「片库」键（回片库只剩隐藏手势）",
)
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
        holder = b
        # 2.5.2-alpha5：设置页拆成「页眉 sheetHeader（标题 + 说明 + 完成胶囊）+
        # 页签 sheetTabs + 四页 body」；2.5.2-alpha8：五个浮层统一走 overlayFrame(
        # 标题 + 右上 70×70 关闭钮）。出口因此不在 drawXxx 的函数体里，而在它调的
        # 那个 helper 里，所以这里顺着一层调用把 helper 体也算进来。
        if label == "设置浮层":
            # 2.5.2-alpha18 重定基线：设置页已从「页眉 + 四页签 + 板高」的
            # sheetHeader/sheetTabs/sheetH 骨架，换成「左侧栏分组 + 页标题 + 四页 body」
            # 的 settingsFrame 骨架（用户要求按功能分区，不要页签长条）。
            # 出口（「完成」胶囊，hit id setDone）在 settingsTitle 里，所以顺这一层调用
            # 把 helper 体也算进来；判据看的是「有没有可见出口」，不是「用哪个 helper 画页眉」。
            rail = body_of(layer, "private fun settingsRail(")
            ok(rail is not None, "找不到 settingsRail()（设置的「完成」胶囊在这里，左侧栏底部）")
            if rail:
                ok("VrAction.CloseOverlay" in rail,
                   "设置左侧栏没有「完成」按钮（没有可见出口）")
            # 注意：settingsFrame 是尾随 lambda 写法（`settingsFrame {`），不带左括号。
            for call in ("settingsFrame", "settingsRail(", "settingsTitle("):
                ok(call in b, f"drawSettings 没有调用 {call}（该页没有面板/左侧栏/页标题）")
            holder = b + (rail or "")
        else:
            frame = body_of(layer, "private fun overlayFrame(")
            ok(frame is not None, "找不到 overlayFrame()（浮层关闭钮在这里）")
            ok("overlayFrame(" in b, f"{label}没有走 overlayFrame（板框/标题/关闭钮会各写一遍）")
            if frame:
                holder = b + frame
        ok("VrAction.CloseOverlay" in holder,
           f"{label}没有可见的关闭/返回按钮（只剩返回键 = 没有出口）")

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

# --- 7. 长按 = 返回进入点（alpha9 语义）------------------------------------
# alpha8 曾把长按在片库页固定成「回到播放」。用户指出这在逻辑上不成立：
# 「回到播放」本身就是返回，长按应当是「从哪进来就回哪去」，到退出才二次确认。
# 现在判据钉三件事：
#   ① 长按一律发 BackToOrigin，不再按屏幕/浮层/当前片分支（任何一页都能用）；
#   ② coordinator 里 backToOrigin 先走「有上层就 back」，片库且从播放退回来才回播放；
#   ③ 首页没有上一层时交给 back()，退出仍是两段式（exitArmedUntilMs），长按一次退不出去。
trig = strip_comments(TRIG.read_text(encoding="utf-8"))
lp = body_of(trig, "fun onTrigger(")
ok(lp is not None, "找不到 TriggerDispatcher.onTrigger()")
if lp:
    ok("TriggerKind.LONG_PRESS" in lp and "VrAction.BackToOrigin" in lp,
       "长按没有映射到 BackToOrigin（长按仍按分支/绑定走，不是统一的返回）")
    ok("VrAction.ResumePlayback" not in lp,
       "长按仍在片库页特判成 ResumePlayback（alpha9 已改为按进入点返回）")
    ok("VrScreen.LIBRARY" not in lp,
       "长按仍被屏幕条件限住（长按应当是页面无关的返回）")

bto = body_of(coord, "fun backToOrigin(")
ok(bto is not None, "找不到 backToOrigin()")
if bto:
    ok("back()" in bto, "backToOrigin 没有复用 back() 的逐层收起与甩头防护")
    ok("libraryFromPlayer" in bto,
       "backToOrigin 没有判「片库是不是从播放退回来的」（会把两层片库都当首页）")
    ok("currentItem()" in bto,
       "backToOrigin 回播放前没有判 currentItem()（片库空着时等于空动作）")
    ok("resumePlayback()" in bto, "backToOrigin 没有真的回到那一部")
    # 退出必须是两段式：首页分支只能落到 back()，不能直接 onExit()。
    ok("onExit()" not in bto,
       "backToOrigin 直接调用了 onExit()（长按一次就退出 VR，绕过了二次确认）")

bk = body_of(coord, "private fun back(")
ok(bk is not None, "找不到 back()")
if bk:
    ok("libraryFromPlayer = true" in bk,
       "back() 从播放退到片库时没有记住来源（长按就不知道该回哪去）")
    ok("exitArmedUntilMs" in bk, "back() 没有退出上膛时间戳（退出不是两段式）")

# --- 8. 档位型设置项必须一次凝视落档 -------------------------------------
# 「银幕宽度只能一级一级点」是实拍里最费时间的操作：100% → 250% 要凝视点 6 次。
# 判据钉两件事：六项都改走 OpenAdjust（不是 Adjust 逐级），且轨道按序号落档。
for key in ("screenSpan", "contentZoom", "fisheyeFov", "fisheyeCircle", "uiScale", "seekStep"):
    ok(f'VrAction.OpenAdjust("{key}")' in layer,
       f"设置项 {key} 没有改走 OpenAdjust（仍是一级一级点）")
    ok(f'VrAction.Adjust("{key}", 1)' not in layer,
       f"设置项 {key} 还留着逐级 +1 的卡（点一次只走一档）")
ok("VrSettings.indexedSteps" in coord,
   "setAdjustGaze/调节卡没有共用 VrSettings.indexedSteps（轨道与落档会各写一套）")
# 2026-12-09：浮条按稿重做后，音量/亮度不再是「一格一格的光柱」，而是稿里的
# `.pk-trk` 连续填充（`filled = track.width() * fraction`）。所以这条判据改为盯
# 「填到哪」和「落到哪」是不是同一个 fraction：渲染按 fraction 画，协调器按
# `indexedSteps` + `indexAt` 把同一个 fraction 解析成档位。
ok("track.width() * fraction" in layer,
   "浮条填充与落档没有共用同一个 fraction（看到的填充位置会和落到的那一档对不上）")
# 2.5.5-alpha1：协调器里这个 fraction 的变量名是 `f`（`indexAt(steps, f)`），
# 判据原先逐字写 `indexAt(steps, fraction)` —— 改名就红，红得与行为无关。
ok("VrSettings.indexAt(steps, " in coord,
   "档位型项没有按序号落档（不均匀档位会让条中段落到不是用户指的地方）")

print("== 导航可达性门禁 ==")
if fails:
    for f in fails:
        print(f"  FAIL {f}")
    print(f"\n断言 {ok_count + len(fails)} 项，失败 {len(fails)} 项")
    print("结论： 存在单向门")
    sys.exit(1)
print(f"断言 {ok_count} 项，失败 0 项")
print("结论： 每屏每条进入路径都有回程")
