#!/usr/bin/env python3
"""退出 VR 的亮度交接判据（2.10.10）。

为什么要这个脚本：2.10.5 为了让「自动亮度」在退出 VR 后真的重跑一次采样，写了
`手动 → 90ms → 自动` 两下 toggle —— 这是唯一能逼 `AutomaticBrightnessController`
重算面板亮度的手段，躲不开。但当时的顺序是「onPause 先撤窗口覆盖 → onStop 再
toggle」，于是三次面板跳变（退到种子值 / 手动 / 自动）全落在肉眼可见的几百毫秒里，
用户只说得出「闪一下」。

2.10.10 的修法不是删 toggle，而是**换顺序**：onPause 那一刻窗口还没退场，
`window.screenBrightness` 仍压着面板，借这段重叠先起 toggle、把两跳压到覆盖底下，
等自动采样落位再撤覆盖。用户只剩一次变化：VR 那一档 → 环境光那一档。

判据（源码静态，改回去就红）：

1. `restoreAutoBrightnessAfterVr` 返回 `Int`，正常分支返回 `AUTO_BRIGHTNESS_HOLD_MS`；
2. 三个无需遮挡的早退分支（已触发 / 没授权 / 手动模式）各 `return 0`；
3. `AUTO_BRIGHTNESS_HOLD_MS` 在 200–400 之间（短了盖不住 90ms 的 toggle，长了屏幕迟迟不跟环境光）；
4. `onPause` 体内不许出现裸的 `coordinator.releaseWindowBrightness()`，
   必须走 `holdWindowThroughAutoBrightnessRestore()`；
5. 那个押后函数里有 `postDelayed(releaseHold`，且 `releaseHold` 里真的撤覆盖；
6. `onResume` / `onStop` / `onDestroy` 各 `cancelHeldRelease()`（回来要重新接管、
   销毁不留挂着的 Runnable）；
7. `onStop` 仍保留 `releaseWindowBrightness()` 兜底（onStop 时覆盖已失效，押后无意义）。

用法：python tools/check_exit_brightness.py
"""

import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
ACT = ROOT / "app/src/main/java/com/gazereel/vr/ui/VrActivity.kt"
BRIGHT = ROOT / "app/src/main/java/com/gazereel/vr/player/SystemBrightness.kt"

HOLD_MIN, HOLD_MAX = 200, 400    # 遮挡时长的合理区间（毫秒）
TOGGLE_SLEEP = 90                 # SystemBrightness 里两次写之间的睡眠

ok = True


def ck(name, cond, detail=""):
    global ok
    print(f"  {name:<56} {'OK' if cond else 'FAIL'}" + (f"  {detail}" if detail and not cond else ""))
    if not cond:
        ok = False


def read(p):
    return p.read_text(encoding="utf-8")


def fun_range(src, name):
    """按大括号配平取函数体行区间（1-based，含端点）。"""
    lines = src.split("\n")
    head = re.compile(r"^\s*(?:private |internal |public )?(?:override )?fun\s+" + re.escape(name) + r"\b")
    for i, l in enumerate(lines):
        if head.match(l):
            depth, started, j = 0, False, i
            while j < len(lines):
                depth += lines[j].count("{") - lines[j].count("}")
                if "{" in lines[j]:
                    started = True
                if started and depth <= 0:
                    return i + 1, j + 1
                j += 1
    return None


def body(src, name):
    r = fun_range(src, name)
    if not r:
        return None
    return "\n".join(src.split("\n")[r[0] - 1:r[1]])


def num(src, name, default=None):
    m = re.search(rf"\b{name}\s*=\s*([0-9.]+)", src)
    if not m:
        return default
    return float(m.group(1))


def main():
    act, bright = read(ACT), read(BRIGHT)

    restore = body(act, "restoreAutoBrightnessAfterVr")
    hold = body(act, "holdWindowThroughAutoBrightnessRestore")
    pause = body(act, "onPause")
    resume = body(act, "onResume")
    stop = body(act, "onStop")
    destroy = body(act, "onDestroy")

    print("函数都在")
    for n, b in (("restoreAutoBrightnessAfterVr", restore),
                 ("holdWindowThroughAutoBrightnessRestore", hold),
                 ("onPause", pause), ("onResume", resume),
                 ("onStop", stop), ("onDestroy", destroy)):
        ck(f"{n} 可取到", b is not None)
    if not all((restore, hold, pause, resume, stop, destroy)):
        print("\n结论：存在 FAIL")
        return 1

    print("\n1. 遮挡时长由 toggle 反过来决定（返回值就是「需要遮多久」）")
    ck("restoreAutoBrightnessAfterVr 返回 Int",
       re.search(r"fun\s+restoreAutoBrightnessAfterVr\s*\(\s*\)\s*:\s*Int", act) is not None)
    hold_ms = num(act, "AUTO_BRIGHTNESS_HOLD_MS")
    ck("AUTO_BRIGHTNESS_HOLD_MS 可取到", hold_ms is not None)
    if hold_ms is None:
        print("\n结论：存在 FAIL")
        return 1
    ck(f"时长在 {HOLD_MIN}–{HOLD_MAX} ms", HOLD_MIN <= hold_ms <= HOLD_MAX, f"实为 {hold_ms:g}")
    ck(f"时长盖得住 toggle 的 {TOGGLE_SLEEP}ms 睡眠", hold_ms > TOGGLE_SLEEP,
       f"{hold_ms:g} ≤ {TOGGLE_SLEEP}")
    ck(f"SystemBrightness 里两次写之间仍是 {TOGGLE_SLEEP}ms",
       re.search(rf"sleep\(\s*{TOGGLE_SLEEP}\s*\)", bright) is not None)
    ck("正常触发分支返回 AUTO_BRIGHTNESS_HOLD_MS",
       "return AUTO_BRIGHTNESS_HOLD_MS" in restore)

    print("\n2. 三个「不用遮」的早退分支必须立刻放行（多押一段＝屏幕更晚跟环境光）")
    ck("已触发过 → return 0", re.search(r"if\s*\(\s*autoBrightnessRestored\s*\)\s*return\s+0", restore) is not None)
    ck("没授权 → return 0", re.search(r"canWrite\(\)[\s\S]{0,220}?return\s+0", restore) is not None)
    ck("手动模式 → return 0", re.search(r"isAutoMode\(\)[\s\S]{0,220}?return\s+0", restore) is not None)

    print("\n3. onPause 先起 toggle，不许自己先把覆盖撤了")
    ck("onPause 调 holdWindowThroughAutoBrightnessRestore()",
       "holdWindowThroughAutoBrightnessRestore()" in pause)
    ck("onPause 体内没有裸的 releaseWindowBrightness()",
       "releaseWindowBrightness()" not in pause,
       "先撤覆盖就又回到「先掉回种子值再被 toggle 弹两下」")

    print("\n4. 押后的撤覆盖真的到点会撤")
    ck("postDelayed(releaseHold", "postDelayed(releaseHold" in hold)
    ck("不需要遮挡时立刻撤", re.search(r"holdMs\s*<=\s*0[\s\S]{0,160}?releaseWindowBrightness\(\)", hold) is not None)
    rl = re.search(r"val\s+releaseHold\s*=\s*Runnable\s*\{(.*?)\n\s*\}", act, re.S)
    ck("releaseHold 可取到", rl is not None)
    if rl:
        ck("releaseHold 内撤覆盖", "releaseWindowBrightness()" in rl.group(1))
        ck("releaseHold 内清标志", "releaseHeld = false" in rl.group(1))

    print("\n5. 三个收尾点各取消一次（回来要重新接管、销毁不留挂着的 Runnable）")
    for n, b in (("onResume", resume), ("onStop", stop), ("onDestroy", destroy)):
        ck(f"{n} 调 cancelHeldRelease()", "cancelHeldRelease()" in b)
    ck("cancelHeldRelease 清标志", re.search(r"fun\s+cancelHeldRelease[\s\S]{0,220}?releaseHeld = false", act) is not None)

    print("\n6. onStop 仍保留兜底（那时窗口已不可见，押后没有意义）")
    ck("onStop 调 releaseWindowBrightness()", "releaseWindowBrightness()" in stop)
    ck("onStop 再兜一次 restoreAutoBrightnessAfterVr()", "restoreAutoBrightnessAfterVr()" in stop)

    print()
    if ok:
        print(f"结论：全部通过（遮挡 {hold_ms:g}ms，toggle 睡眠 {TOGGLE_SLEEP}ms）")
    else:
        print("结论：存在 FAIL")
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(main())
