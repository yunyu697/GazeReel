#!/usr/bin/env python3
"""退出 VR 的亮度交接判据（3.0.3 重写）。

为什么要有这个脚本：退出 VR 后「亮度跟随环境光」是用户反复报的一条 ——
2.10.5 起靠「手动 → 自动」两次 `SCREEN_BRIGHTNESS_MODE` 写来逼自动亮度重采样，
2.10.6 补了 `WRITE_SETTINGS` 授权出口，2.10.10 又把两次写压到窗口覆盖底下避免闪一下。
三次都在改，可**真机上用户仍然说「不跟随」**，因为他已经授权了 —— 问题在别处：

旧实现只要两次 `putInt` 返回 true 就写日志「已重新触发（退出 VR 后跟随环境光）」。
而设置项的两次写要走 SettingProvider 并有观察者去抖，90ms 间隔会被合并成一次空操作；
OEM 侧又是异步采样。结果是：日志说成功，面板一个像素都没动，用户看到的是「没反应」。

3.0.3 的判据只有一条主线：**每一次交接都要有读回来的读数**。
  · `SystemBrightness.handoffAutoMode()` 返回 `Handoff(beforeRaw, afterRaw, waitedMs, landed)`；
  · 两写间隔 300ms（不再 90ms），写完按 60ms 轮询 `SCREEN_BRIGHTNESS` 直到换值或超时；
  · `VrActivity` 读到 `landed` 才提前放行押后的撤覆盖，否则走满 1.6 秒上限；
  · 手机页那行是三态：没授权 / 已允许 / **系统未开自动亮度**（后者才是「授权了也不跟随」的常见成因）。

判据（源码静态，改回去就红）：

1. 遮挡时长 1200–2000ms，且必须大于两写间隔；
2. `SystemBrightness` 里两写间隔是 300ms、有轮询读 `SCREEN_BRIGHTNESS`、`landed` 由读数算出；
3. 三个「不用遮」的早退分支各 `return 0`；
4. `onPause` 不许自己先撤覆盖；押后函数 `postDelayed(releaseHold`；
5. 后台线程读到 `landed` 要能提前放行，且放行前必须判 `releaseHeld`（回到 VR 不许误撤）；
6. 三个收尾点各 `cancelHeldRelease()`；`onStop` 兜底 `releaseWindowBrightness()`；
7. 手机页三态齐全：`settings_lum_auto_off` 存在且被 `isAutoMode()` 分支引用。

用法：python tools/check_exit_brightness.py
"""

import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
ACT = ROOT / "app/src/main/java/com/gazereel/vr/ui/VrActivity.kt"
BRIGHT = ROOT / "app/src/main/java/com/gazereel/vr/player/SystemBrightness.kt"
SETUP = ROOT / "app/src/main/java/com/gazereel/vr/ui/SetupActivity.kt"
STRINGS = ROOT / "app/src/main/res/values/strings.xml"

HOLD_MIN, HOLD_MAX = 2800, 3400    # 最长遮挡的合理区间（毫秒）
TOGGLE_GAP = 800                   # 两次 SCREEN_BRIGHTNESS_MODE 写之间的间隔
LAND_MIN, LAND_MAX = 1500, 2500    # 等面板换值的上限区间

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
    m = re.search(rf"\bfun\s+{re.escape(name)}\s*\(", src)
    if not m:
        return None
    i = src.find("{", m.end())
    if i < 0:
        return None
    depth = 0
    for j in range(i, len(src)):
        if src[j] == "{":
            depth += 1
        elif src[j] == "}":
            depth -= 1
            if depth == 0:
                return src[i:j + 1]
    return None


def body(src, name):
    return fun_range(src, name)


def num(src, name, default=None):
    m = re.search(rf"const\s+val\s+{re.escape(name)}\s*=\s*(-?\d+)", src)
    return int(m.group(1)) if m else default


def main():
    act, bright, setup, strings = read(ACT), read(BRIGHT), read(SETUP), read(STRINGS)

    restore = body(act, "restoreAutoBrightnessAfterVr")
    hold = body(act, "holdWindowThroughAutoBrightnessRestore")
    held_now = body(act, "releaseHeldNow")
    pause = body(act, "onPause")
    resume = body(act, "onResume")
    stop = body(act, "onStop")
    destroy = body(act, "onDestroy")
    handoff = body(bright, "handoffAutoMode")

    print("函数都在")
    for n, b in (("restoreAutoBrightnessAfterVr", restore),
                 ("holdWindowThroughAutoBrightnessRestore", hold),
                 ("releaseHeldNow", held_now),
                 ("onPause", pause), ("onResume", resume),
                 ("onStop", stop), ("onDestroy", destroy),
                 ("SystemBrightness.handoffAutoMode", handoff)):
        ck(f"{n} 可取到", b is not None)
    if not all((restore, hold, held_now, pause, resume, stop, destroy, handoff)):
        print("\n结论：存在 FAIL")
        return 1

    print("\n1. 遮挡时长是「上限」，不再是固定的 toggle 时长")
    ck("restoreAutoBrightnessAfterVr 返回 Int",
       re.search(r"fun\s+restoreAutoBrightnessAfterVr\s*\(\s*\)\s*:\s*Int", act) is not None)
    hold_ms = num(act, "AUTO_BRIGHTNESS_HOLD_MS")
    ck("AUTO_BRIGHTNESS_HOLD_MS 可取到", hold_ms is not None)
    if hold_ms is None:
        print("\n结论：存在 FAIL")
        return 1
    ck(f"时长在 {HOLD_MIN}–{HOLD_MAX} ms", HOLD_MIN <= hold_ms <= HOLD_MAX, f"实为 {hold_ms:g}")
    ck(f"时长盖得住两写间隔 {TOGGLE_GAP}ms 加等待落位",
       hold_ms >= TOGGLE_GAP + LAND_MIN + 100, f"{hold_ms:g} 太短")
    ck("正常触发分支返回 AUTO_BRIGHTNESS_HOLD_MS", "return AUTO_BRIGHTNESS_HOLD_MS" in restore)

    print("\n2. 交接要读回：间隔、轮询、landed 都由读数决定")
    gap = num(bright, "TOGGLE_GAP_MS")
    ck(f"TOGGLE_GAP_MS = {TOGGLE_GAP}", gap == TOGGLE_GAP, f"实为 {gap}")
    ck("两写之间 sleep(TOGGLE_GAP_MS)",
       re.search(r"Thread\.sleep\(\s*TOGGLE_GAP_MS\s*\)", bright) is not None)
    land = num(bright, "LAND_TIMEOUT_MS")
    ck(f"LAND_TIMEOUT_MS 在 {LAND_MIN}–{LAND_MAX}", land is not None and LAND_MIN <= land <= LAND_MAX,
       f"实为 {land}")
    ck("等落位靠轮询 SCREEN_BRIGHTNESS（raw() 在循环里）",
       re.search(r"while\s*\([\s\S]{0,240}?last\s*=\s*raw\(\)", handoff) is not None)
    ck("landed 由读数差算出（不是写成功就算）",
       re.search(r"landed\s*=\s*true", handoff) is not None
       and re.search(r"last\s*!=\s*before", handoff) is not None)
    ck("判落位看读数，且回读亮度模式（写被接受的最低证据）",
       re.search(r"val\s+modeAfter\s*=\s*currentMode\(\)", handoff) is not None
       and "val autoHeld: Boolean get()" in bright,
       "只看 putInt 的 true 会把「写被 ROM 吞掉」当成成功")
    ck("返回结构化读数（data class Handoff 含 beforeRaw / afterRaw / landed）",
       re.search(r"data\s+class\s+Handoff\([\s\S]{0,500}?beforeRaw[\s\S]{0,200}?afterRaw"
                 r"[\s\S]{0,400}?landed", bright) is not None)
    ck("Handoff 带回读模式 modeAfter",
       "modeAfter: Int" in bright)
    ck("未执行时带原因字段（不静默失败）", "reason: String" in bright)

    print("\n3. 三个「不用遮」的早退分支必须立刻放行（多押一段＝屏幕更晚跟环境光）")
    ck("已触发过 → return 0", re.search(r"if\s*\(\s*autoBrightnessRestored\s*\)\s*return\s+0", restore) is not None)
    ck("没授权 → return 0", re.search(r"canWrite\(\)[\s\S]{0,260}?return\s+0", restore) is not None)
    ck("自动亮度未开 → return 0", re.search(r"isAutoMode\(\)[\s\S]{0,260}?return\s+0", restore) is not None)

    print("\n4. onPause 先起交接，不许自己先把覆盖撤了")
    ck("onPause 调 holdWindowThroughAutoBrightnessRestore()",
       "holdWindowThroughAutoBrightnessRestore()" in pause)
    ck("onPause 体内没有裸的 releaseWindowBrightness()",
       "releaseWindowBrightness()" not in pause,
       "先撤覆盖就又回到「先掉回种子值再被 toggle 弹两下」")
    ck("postDelayed(releaseHold", "postDelayed(releaseHold" in hold)
    ck("不需要遮挡时立刻撤", re.search(r"holdMs\s*<=\s*0[\s\S]{0,160}?releaseWindowBrightness\(\)", hold) is not None)

    print("\n5. 押后的撤覆盖：到点会撤，读到落位会提前撤，回到 VR 不许误撤")
    rl = re.search(r"val\s+releaseHold\s*=\s*Runnable\s*\{(.*?)\n\s*\}", act, re.S)
    ck("releaseHold 可取到", rl is not None)
    if rl:
        ck("releaseHold 内撤覆盖", "releaseWindowBrightness()" in rl.group(1))
        ck("releaseHold 内清标志", "releaseHeld = false" in rl.group(1))
    ck("后台线程调 handoffAutoMode()", "handoffAutoMode()" in restore)
    ck("读到 landed 才提前放行",
       re.search(r"if\s*\(\s*h\.landed\s*\)\s*releaseHeldNow\(\)", restore) is not None)
    ck("日志带切换前后的真实读数",
       "h.beforeRaw" in restore and "h.afterRaw" in restore)
    ck("日志及读回模式（区分「已切回自动」与「写入被吞」）",
       "h.autoHeld" in restore and "h.modeAfter" in restore)
    ck("releaseHeldNow 先判 releaseHeld 再放行",
       re.search(r"if\s*\(\s*!\s*releaseHeld\s*\)\s*return@post", held_now) is not None)
    ck("releaseHeldNow 先摘掉押后的那条", "removeCallbacks(releaseHold)" in held_now)
    ck("releaseHeldNow 真的跑 releaseHold", "releaseHold.run()" in held_now)

    print("\n6. 三个收尾点各取消一次（回来要重新接管、销毁不留挂着的 Runnable）")
    for n, b in (("onResume", resume), ("onStop", stop), ("onDestroy", destroy)):
        ck(f"{n} 调 cancelHeldRelease()", "cancelHeldRelease()" in b)
    ck("cancelHeldRelease 清标志",
       re.search(r"fun\s+cancelHeldRelease[\s\S]{0,220}?releaseHeld = false", act) is not None)

    print("\n7. onStop 仍保留兜底（那时窗口已不可见，押后没有意义）")
    ck("onStop 调 releaseWindowBrightness()", "releaseWindowBrightness()" in stop)
    ck("onStop 再兜一次 restoreAutoBrightnessAfterVr()", "restoreAutoBrightnessAfterVr()" in stop)

    print("\n8. 手机设置页那一行是三态：授权了 ≠ 会跟随（系统自动亮度可能是关的）")
    ck("strings 有 settings_lum_auto_off",
       re.search(r'<string name="settings_lum_auto_off">', strings) is not None)
    ck("SetupActivity 引用 settings_lum_auto_off", "R.string.settings_lum_auto_off" in setup)
    ck("三态由 isAutoMode() 分流",
       re.search(r"autoOn\s*=\s*permitted\s*&&\s*lumAuto\.isAutoMode\(\)", setup) is not None)
    ck("强调色只在「需要动手」的两态",
       re.search(r"grColor\(if\s*\(\s*autoOn\s*\)\s*R\.attr\.gr_muted\s*else\s*R\.attr\.gr_accent\)",
                 setup) is not None)
    ck("已授权但系统没开 → 出口是系统显示设置",
       "Settings.ACTION_DISPLAY_SETTINGS" in setup)

    print()
    if ok:
        print(f"结论：全部通过（遮挡上限 {hold_ms:g}ms，两写间隔 {gap}ms，等落位上限 {land}ms）")
    else:
        print("结论：存在 FAIL")
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(main())
