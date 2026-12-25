#!/usr/bin/env python3
"""设置页步进钮（±）判据：命中区、长按连发、到位即停、松手不补步。

为什么单列一条门禁：这七组 ± 的尺寸与连发都在代码里定（XML 只是壳），
`styleSettingsPages` 会把它们重新排成 34dp 圆钮；任何一次「顺手改回 34×34」
或「把 attachHoldRepeat 换回裸 setOnClickListener」都不会让编译红，
但会立刻退回到「按十几次才能拨到端头、手抖点空」的老手感。

判据：
  H1  attachHoldRepeat 存在：起跑延迟/连发间隔两个常量、ACTION_CANCEL 撤回调、
      长按后松手不补步
  H2  七组 ±（银幕张角/画面缩放/鱼眼张角/鱼眼画面圆/界面大小/快进步长/复位倒计时）
      全部经 attachHoldRepeat 接线
  H3  尺寸仍是稿面 34dp 圆，命中区靠父容器转发补到 48dp（不改视图高度）
  H4  三个 delta 型动作在端头返回 false（连发才知道该停）
  H5  没有残留的 ± 裸 setOnClickListener
"""
import re
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]


def read_sources() -> str:
    out = subprocess.run(
        ["git", "ls-files", "-z", "*.kt"], cwd=str(ROOT), capture_output=True, check=True
    ).stdout.decode("utf-8", "replace")
    files = [ROOT / p for p in out.split("\0") if p.strip()]
    if not files:
        raise SystemExit("git ls-files 没列出 .kt，判据中止")
    return "\n".join(p.read_text(encoding="utf-8", errors="replace") for p in files)


def strip_comments(s: str) -> str:
    s = re.sub(r"/\*.*?\*/", "", s, flags=re.S)
    s = re.sub(r"^\s*//[^\n]*", "", s, flags=re.M)
    return s


def main() -> int:
    src = strip_comments(read_sources())
    red = []

    def need(name: str, ok: bool, detail: str = "") -> None:
        print(("[ok] " if ok else "[红] ") + name + (("  " + detail) if detail else ""))
        if not ok:
            red.append(name)

    helper = re.search(r"private fun attachHoldRepeat\((.*?)\n    \}", src, flags=re.S)
    body = helper.group(0) if helper else ""
    need("H1a attachHoldRepeat 存在", bool(helper))
    need("H1b 起跑延迟常量", "STEP_HOLD_DELAY_MS" in body and "postDelayed(arm" in body)
    need("H1c 连发间隔常量", "STEP_HOLD_INTERVAL_MS" in body and "postDelayed(this" in body)
    need("H1d 取消也撤回调", "ACTION_CANCEL" in body and body.count("removeCallbacks") >= 2)
    need("H1e 长按后松手不补步", "repeated" in body and "return@setOnClickListener" in body)
    need("H1f 页面关闭后残留回调不执行", "isAttachedToWindow" in body)

    explicit = ["uiScale", "seekStep", "align"]
    missing = [p for p in explicit if not re.search(r"attachHoldRepeat\(view\.%s(Minus|Plus)\)" % p, src)]
    need("H2a 三组行内 ± 直接接线", not missing, "缺：" + ",".join(missing) if missing else "")
    need("H2b bindStepper 内两枚都接线",
         "attachHoldRepeat(minusView)" in src and "attachHoldRepeat(plusView)" in src)
    stepped = ["SCREEN_SPAN_STEPS", "CONTENT_SCALE_STEPS", "FISHEYE_FOV_STEPS", "FISHEYE_CIRCLE_STEPS"]
    not_stepped = [n for n in stepped if not re.search(r"bindStepper\(\s*VrSettings\.%s" % n, src)]
    need("H2c 四组画面参数走 bindStepper", not not_stepped,
         "缺：" + ",".join(not_stepped) if not_stepped else "")

    # 2.8.4 首版曾把视图拔到 34×48，命中区是够了，但「界面与操作」卡1 被顶到
    # 248dp（稿 243），九屏数值对账当场拦下。所以这里判的是「尺寸不动、命中区
    # 由父容器补」：谁把视图改回非 34dp、或把转发删掉，都会红。
    need("H3a 圆钮仍是稿面 34dp（宽高都 34）",
         re.search(r"width = px\(34\);\s*height = px\(34\)", src) is not None)
    need("H3b 命中高度常量 48dp", "STEP_TOUCH_HEIGHT_DP = 48" in src)
    need("H3c 连发接线顺带扩命中区", "padTouchHeight(view)" in body)
    pad = re.search(r"private fun padTouchHeight\((.*?)\n    \}", src, flags=re.S)
    pad_body = pad.group(0) if pad else ""
    # 2.8.5 的血：滑块自己量出来 48dp，但底边压在行容器底边上被祖先裁掉 16px，
    # 实机可点带只有 41.9dp；按 view.height 算 extra 得 0，补丁整体空转。
    # 所以判据要求「先量被祖先裁过的真实带」，不许直接拿 view.height 当高度。
    need("H3d 扩区按被祖先裁过的真实可点带算",
         bool(pad) and "STEP_TOUCH_HEIGHT_DP * resources.displayMetrics.density" in pad_body
         and "getLocationInWindow" in pad_body and "band.intersect(" in pad_body
         and "band.height()" in pad_body)
    need("H3e 同一宿主共用一份转发器，且宿主装得下整条扩展带",
         "padDelegates.getOrPut(host)" in pad_body and "touchDelegate = it" in pad_body
         and "bottom <= host.height" in pad_body)
    need("H3f 转发走 dispatchTouchEvent（走 OnTouchListener）",
         "hit.view.dispatchTouchEvent(event)" in src
         and "hit.view.onTouchEvent" not in src)
    # 2.8.5 前一版把「rect 相对视图的偏移」当成坐标换算，扩展带里的点被算成负坐标，
    # 开关这类不认坐标的件假成功、滑块当场露馅。换算必须是「减视图在宿主里的原点」。
    need("H3h 坐标按视图原点换算，不按 rect 偏移",
         "-hit.ox" in src and "-hit.oy" in src and "hit.rect.left - hit.ox" not in src)
    # 命中区不止 ± 一族：滑块、分段页签、开关、小胶囊、明暗三段都得挂上。
    # 2.10.5：手机页亮度控件整块删除，`view.brightnessSlider` 已不存在（判据里留着它会
    # 永远缺一项、永远红 —— 假红和假绿一样要命），这里只钉仍然存在的音量滑块。
    pads = ("padTouchHeight(view.volumeSlider)",
            "padTouchHeight(sw)", "padTouchHeight(tab)", "padTouchHeight(this)")
    lack = [p for p in pads if p not in src]
    need("H3i 滑块/页签/开关/胶囊/明暗三段都挂了扩区", not lack,
         "缺：" + ",".join(lack) if lack else "")
    need("H3g 没有靠 inset 拔高视图",
         "insetTop = px(" not in src and "insetBottom = px(" not in src)
    # 2.8.6 的血：两条扩展带会互相抢。说明行压在明暗三段下面，上下各补一半时上带和
    # 三段的扩展带叠在一起（548~557），实机由更深的子节点收走，说明行只剩 44.6dp。
    # 判据：算带时要登记已占用的带、并在一侧被占时整条让到另一侧；关掉可点要连登记一起撤。
    need("H3j 扩展带避让邻居已登记的带（一侧被占就整条让到另一侧）",
         "padBands" in pad_body and "nearTop" in pad_body and "nearBottom" in pad_body
         and "topExtra = 0" in pad_body and "padBands.remove(view)" in pad_body)
    need("H3k 关掉可点时连命中带登记一起撤",
         "padWanted[view] != true" in pad_body and "it.remove(view)" in pad_body)

    for fn in ("applyAlign", "applyScale", "applyStep"):
        need("H4 %s 到端头回 false" % fn, re.search(r"fun %s\([^)]*\): Boolean" % fn, src) is not None)

    stray = re.findall(r"view\.\w+(Minus|Plus)\.setOnClickListener", src)
    need("H5 无 ± 裸 setOnClickListener", not stray, "残留：%d" % len(stray))

    print("== 结果：%d 红 ==" % len(red))
    return 1 if red else 0


if __name__ == "__main__":
    sys.exit(main())
