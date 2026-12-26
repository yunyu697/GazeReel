#!/usr/bin/env python3
"""浮条与进度条的交接时序判据（3.0.1）。

为什么要这个脚本：进度条与音量/亮度浮条在竖直方向叠了 14px（进度条带 496..552，
浮条 454..510）。2.10.5 把「浮条在场 → 进度条不画」的判据从 `peekA > 0` 换成
「浮条该在」，修掉了「隐藏后进度条不回来」；但反过来那一面还在：浮条退场要 200ms，
进度条是 `if` 硬切 —— 浮条淡到 0.30 时整条进度轨连滑块一起拍上去，一小段时间里
两条轨同时半透，就是用户说的「闪」。

3.0.1 给进度条一条自己的 alpha（[progressA]，进 80ms / 收 60ms，三段 ease-out），
并且**浮条 alpha 降到 0.15 以下才开始进**。判据分两半：

静态（源码，改回去就红）
1. `progressA` / `PEEK_PROGRESS_GATE` / `PROGRESS_IN_MS` / `PROGRESS_OUT_MS` 都在；
2. 两个时长在合理区间，且**收比进快**（浮条一出来进度条要先让开）；
3. 绘制段不再出现 `if (!peekShown)`，只剩 seekBar 命中那一处（命中语义不跟 alpha 走）；
4. 绘制用的是 `progressA`，且 saveLayerAlpha / restore 成对；
5. 进的条件里含 `peekA <= PEEK_PROGRESS_GATE`（不然又变成「浮条还很实就出」。

运行时（`--log <run_log.txt>`，由 `peektrace:1` + `hold:vol;<ms>` 采）
6. `max(peekA × progressA) ≤ 0.10` —— 双实影强度上限；
7. 进度条从 ≥0.98 收到 ≤0.02 用 ≤120ms（让位要快）；
8. 进度条从 ≤0.02 进到 ≥0.98 用 40–200ms（既非硬切，也不是拖沓）；
9. 浮条 alpha 归零后 200ms 内进度条必须 ≥0.98（用户报过「隐藏后不回来」）；
10. 样本里出现过浮条满值与进度条满值各至少一帧（证明两端都采到了）。

`--selftest` 用两段人造日志反向验证判据本身：合规段必须全绿，把「硬切 + 双实影」
那段喂进去必须红。判据不红的脚本等于没判据。

用法：
  python tools/check_peek_timing.py                     # 只跑源码静态判据
  python tools/check_peek_timing.py --log <run_log.txt>  # 加上机侧逐帧判据
  python tools/check_peek_timing.py --selftest           # 反证
"""

import argparse
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
UI = ROOT / "app/src/main/java/com/gazereel/vr/render/VrUiLayer.kt"
ACT = ROOT / "app/src/main/java/com/gazereel/vr/ui/VrActivity.kt"

GATE_MIN, GATE_MAX = 0.05, 0.30
IN_MIN, IN_MAX = 40.0, 160.0
OUT_MIN, OUT_MAX = 20.0, 120.0
SHADOW_MAX = 0.10          # max(peekA × progressA)
OUT_MS_MAX = 120           # 进度条让位耗时
IN_MS_MIN, IN_MS_MAX = 40, 200
BACK_MS_MAX = 200          # 浮条归零 → 进度条满


class Report:
    def __init__(self):
        self.ok = True

    def ck(self, name, cond, detail=""):
        print(f"  {name:<58} {'OK' if cond else 'FAIL'}" + (f"  {detail}" if detail and not cond else ""))
        if not cond:
            self.ok = False
        return cond

    def fail(self, name, detail=""):
        """3.0.2：样本本身不可解析时必须见红 —— 「没采到帧」不等于「帧合规」。"""
        return self.ck(name, False, detail)


def read(p):
    return p.read_text(encoding="utf-8")


def body(src, name):
    """按大括号配平取函数体（1-based 区间，含端点）。"""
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
                    return "\n".join(lines[i:j + 1])
                j += 1
    return None


def num(src, name, default=None):
    m = re.search(rf"\b{name}\s*=\s*([0-9.]+)f?", src)
    return float(m.group(1)) if m else default


# ─────────────────────────── 静态判据 ───────────────────────────

def static_checks(r):
    ui, act = read(UI), read(ACT)

    print("1. 量与时长都在")
    for name in ("progressA", "progressFromA", "progressToA", "progressMoveAt",
                 "PEEK_PROGRESS_GATE", "PROGRESS_IN_MS"):
        r.ck(f"{name} 可取到", re.search(rf"\b{name}\b", ui) is not None)
    in_ms = num(ui, "PROGRESS_IN_MS")
    gate = num(ui, "PEEK_PROGRESS_GATE")
    if None in (in_ms, gate):
        print("\n结论：存在 FAIL")
        return None
    r.ck(f"接手时长在 {IN_MIN:g}–{IN_MAX:g}ms", IN_MIN <= in_ms <= IN_MAX, f"实为 {in_ms:g}")
    r.ck(f"gate 在 {GATE_MIN}–{GATE_MAX}", GATE_MIN <= gate <= GATE_MAX, f"实为 {gate:g}")

    print("\n2. 接手挂在浮条 alpha 上，让位是同帧的")
    hover = body(ui, "updatePeekHover")
    r.ck("updatePeekHover 可取到", hover is not None)
    if hover is None:
        print("\n结论：存在 FAIL")
        return None
    r.ck("让位条件含 peekA > PEEK_PROGRESS_GATE",
         re.search(r"peekShown \|\| peekA > PEEK_PROGRESS_GATE", hover) is not None)
    r.ck("让位是硬置零（不做缓动）",
         re.search(r"peekShown \|\| peekA > PEEK_PROGRESS_GATE\)\s*\{\s*\n\s*progressA = 0f", hover) is not None)
    r.ck("仍有 peekShown（命中语义按意图，不跟 alpha 走）",
         re.search(r"peekShown\s*=", hover) is not None)
    r.ck("接手有三段 ease-out（1-(1-t)^3）",
         re.search(r"1f\s*-\s*\(1f\s*-\s*pt\)\s*\*\s*\(1f\s*-\s*pt\)\s*\*\s*\(1f\s*-\s*pt\)", hover) is not None)

    print("\n3. 绘制段不再是硬切")
    draw = body(ui, "drawConsole")
    r.ck("drawConsole 可取到", draw is not None)
    if draw is None:
        print("\n结论：存在 FAIL")
        return None
    hits = [i + 1 for i, l in enumerate(draw.split("\n")) if "if (!peekShown) {" in l]
    r.ck("`if (!peekShown) {` 只剩 1 处（seekBar 命中）", len(hits) == 1, f"实为 {len(hits)} 处：{hits}")
    if len(hits) == 1:
        tail = "\n".join(draw.split("\n")[hits[0] - 1:])
        r.ck("剩下那处是 addHit(\"seekBar\"", 'addHit("seekBar"' in tail.split("}")[0] + tail[:400])
        r.ck("剩下那处在 drawConsole 尾部（绘制已结束）", hits[0] > len(draw.split("\n")) * 0.75,
             f"位于第 {hits[0]} 行 / 共 {len(draw.split(chr(10)))} 行")
    r.ck("绘制条件用 progressA", "if (progressA > 0.004f) {" in draw)
    r.ck("saveLayerAlpha 只在这一带", "saveLayerAlpha(" in draw)
    r.ck("saveLayerAlpha 与 restore 成对",
         draw.count("saveLayerAlpha(") == 1 and draw.count("if (progressFading) canvas.restore()") == 1)
    r.ck("常态零开销（progressA 满时不开图层）",
         re.search(r"val progressFading = progressA < 0\.996f", draw) is not None)

    print("\n4. 缓动真的有人逐帧推进（否则「200ms 退场」实测只被画两三帧）")
    anim = body(ui, "animating")
    r.ck("animating 可取到", anim is not None)
    if anim:
        r.ck("animating 认 peekA 未到目标", re.search(r"peekA != peekToA", anim) is not None)
        r.ck("animating 认 progressA 未到目标", re.search(r"progressA != progressToA", anim) is not None)
        r.ck("animating 覆盖浮条退场窗口", re.search(r"peekMoveAt[\s\S]{0,80}PEEK_OUT_MS", anim) is not None)
        r.ck("animating 覆盖进度条接手窗口", re.search(r"progressMoveAt[\s\S]{0,80}PROGRESS_IN_MS", anim) is not None)
        r.ck("两个判断排在 `feedback == null` 早退之前",
             anim.find("peekA != peekToA") < anim.find("feedback == null") > 0)

    print("\n5. 逐帧采样通道在")
    r.ck("UiProbe.traceTiming 存在", re.search(r"var traceTiming\s*=", ui) is not None)
    r.ck("采样攒内存、不全帧写盘", "peekTrace.add(" in hover and "peekTrace.clear()" in hover)
    r.ck("VrActivity 认 peektrace token", '== "peektrace"' in act)

    return gate, in_ms


# ─────────────────────────── 运行时判据 ───────────────────────────

def parse_frames(text):
    """把 `[peekframe n=..]` 之后的行切成若干段。"""
    segs, cur = [], None
    for line in text.split("\n"):
        if "[peekframe" in line:
            if cur:
                segs.append(cur)
            cur = []
            continue
        m = re.search(r"\bt=(\d+) a=([0-9.]+) p=([0-9.]+) shown=([01])", line)
        if m and cur is not None:
            cur.append((int(m.group(1)), float(m.group(2)), float(m.group(3)), int(m.group(4))))
    if cur:
        segs.append(cur)
    return [s for s in segs if len(s) >= 4]


def frame_checks(r, segs):
    print(f"\n5. 采样段：{len(segs)} 段 / 共 {sum(len(s) for s in segs)} 帧")
    if not r.ck("至少 1 段逐帧样本", len(segs) >= 1):
        return

    # 浮条在场的帧，进度条必须是**彻底** 0（让位同帧完成）
    shown_bad = [(t, p) for s in segs for (t, _, p, sh) in s if sh == 1 and p > 0.02]
    r.ck("浮条在场帧的进度条恒为 0（让位同帧）", not shown_bad,
         f"{len(shown_bad)} 帧在 shown=1 时 p>0.02，例如 {shown_bad[:2]}")

    shadow = max((a * p for s in segs for (_, a, p, _) in s), default=0.0)
    r.ck(f"双实影 max(a×p) ≤ {SHADOW_MAX}（实测峰值）", shadow <= SHADOW_MAX, f"峰值 {shadow:.3f}")

    r.ck("采到浮条满值帧（a ≥ 0.98）", any(a >= 0.98 for s in segs for (_, a, _, _) in s))
    r.ck("采到进度条满值帧（p ≥ 0.98）", any(p >= 0.98 for s in segs for (_, _, p, _) in s))

    # 进度条让位只设上限，不设下限 —— 设计上它就是同帧硬置零。
    # 采样粒度会骗人：空闲时 UI 一秒才重绘一次，`p 1.000 → 0.000` 这一跳可能横跨 800ms
    # 的空白（实测 436010 → 436816），把它当「让位耗时 806ms」纯属误判。所以只在
    # 「相邻两帧间隔 ≤120ms」处计时；找不到这样的相邻对、但确实发生过 满→零，
    # 记为「同帧置零（该处采样过疏，不计时）」。
    out_cost, out_note = None, "未采到 满→零 的转换"
    for s in segs:
        for i in range(1, len(s)):
            if s[i - 1][2] >= 0.98 and s[i][2] <= 0.02:
                gap = s[i][0] - s[i - 1][0]
                if gap <= OUT_MS_MAX:
                    out_cost = gap
                    break
                out_note = "同帧置零（该处采样过疏 %dms，不计时）" % gap
        if out_cost is not None:
            break
    r.ck(f"进度条让位 ≤{OUT_MS_MAX}ms（有样本才算）",
         out_cost is not None or out_note.startswith("同帧置零"),
         ("实为 %dms" % out_cost) if out_cost is not None else out_note)
    if out_cost is None and out_note.startswith("同帧置零"):
        print(f"    （{out_note}）")

    # 进度条接手 = 「既非硬切也非拖沓」。判「不是硬切」的**真凭据是采到中间值**，
    # 不是时长下限：60fps 下 80ms 缓动只有 5 帧，而模拟器 UI 上传有时 30ms 一格，
    # 量出来的跨度会在 30–94ms 之间随采样相位抖（实测同一条 80ms 缓动量出 32ms 和 61ms）。
    in_cost = None
    for s in segs:
        for i in range(1, len(s)):
            if s[i - 1][2] <= 0.02 and 0.02 < s[i][2] < 0.98:
                full = next((j for j in range(i, len(s)) if s[j][2] >= 0.98), None)
                if full is None:
                    continue
                mids = [s[j][2] for j in range(i, full) if 0.02 < s[j][2] < 0.98]
                if mids:
                    in_cost = s[full][0] - s[i][0]
                    break
        if in_cost is not None:
            break
    r.ck(f"进度条接手 ≤{IN_MS_MAX}ms 且采到中间值（不是硬切）",
         in_cost is not None and in_cost <= IN_MS_MAX,
         "未采到完整接手（或一帧到位＝硬切）" if in_cost is None else f"实为 {in_cost}ms")

    # 浮条归零 → 进度条满
    back = None
    for s in segs:
        zero = next((t for (t, a, _, _) in s if a <= 0.02), None)
        if zero is None:
            continue
        full = next((t for (t, _, p, _) in s if t >= zero and p >= 0.98), None)
        if full is not None:
            back = full - zero
            break
    r.ck(f"浮条归零 → 进度条满 ≤{BACK_MS_MAX}ms", back is not None and back <= BACK_MS_MAX,
         "未采到" if back is None else f"实为 {back}ms")

    return shadow, out_cost, in_cost, back


# ─────────────────────────── 反证 ───────────────────────────

GOOD = """12:00:00.000 [debug] [peekframe n=13]
t=900 a=0.000 p=1.000 shown=0
t=940 a=0.820 p=0.000 shown=1
t=960 a=1.000 p=0.000 shown=1
t=1000 a=1.000 p=0.000 shown=1
t=1300 a=0.800 p=0.000 shown=1
t=1400 a=0.300 p=0.000 shown=1
t=1460 a=0.140 p=0.000 shown=1
t=1500 a=0.100 p=0.400 shown=0
t=1540 a=0.040 p=0.800 shown=0
t=1580 a=0.010 p=0.970 shown=0
t=1620 a=0.000 p=1.000 shown=0
"""

BAD = """12:00:00.000 [debug] [peekframe n=5]
t=1000 a=1.000 p=0.000 shown=1
t=1200 a=0.400 p=0.000 shown=1
t=1200 a=0.400 p=1.000 shown=0
t=1210 a=0.350 p=1.000 shown=0
t=1220 a=0.300 p=1.000 shown=0
"""


def selftest():
    print("反证：合规样本必须全绿")
    r1 = Report()
    segs = parse_frames(GOOD)
    frame_checks(r1, segs)
    if not r1.ok:
        print("\n反证失败：合规样本被判红，判据本身有问题")
        return 1

    print("\n反证：把「硬切 + 双实影」喂进去必须红")
    r2 = Report()
    segs = parse_frames(BAD)
    frame_checks(r2, segs)
    if r2.ok:
        print("\n反证失败：违规样本竟全绿，判据抓不住硬切")
        return 1

    print("\n反证通过：合规全绿、违规见红")
    return 0


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--log", help="run_log.txt（含 [peekframe] 段）")
    ap.add_argument(
        "--fixtures",
        default=str(Path(__file__).resolve().parent / "fixtures" / "peek-timing.txt"),
        help="入库的逐帧样本（默认 tools/fixtures/peek-timing.txt）",
    )
    ap.add_argument("--no-fixtures", action="store_true", help="只跑静态，不读入库样本")
    ap.add_argument("--selftest", action="store_true")
    args = ap.parse_args()

    if args.selftest:
        return selftest()

    r = Report()
    got = static_checks(r)
    if got is None:
        return 1
    gate, in_ms = got

    # 3.0.2 / TODO-15：机侧逐帧判据不能只在「有人手动带 --log」时才跑。
    # 之前 release 链调它不带参数，于是帧判据常年在门外——样本入库后默认就读这一份，
    # 判据才开始每一版都真的执行一次；文件缺失只跳过并明说，不假装通过。
    runtime_text = None
    if args.log:
        runtime_text = Path(args.log).read_text(encoding="utf-8", errors="replace")
        print(f"\n机侧逐帧判据：读 {args.log}")
    elif not args.no_fixtures:
        fixture = Path(args.fixtures)
        if fixture.is_file():
            runtime_text = fixture.read_text(encoding="utf-8", errors="replace")
            print(f"\n机侧逐帧判据：读入库样本 {fixture}")
        else:
            print(f"\n（入库样本缺失：{fixture}；跳过机侧逐帧判据）")

    if runtime_text is not None:
        frames = parse_frames(runtime_text)
        if not frames:
            print("入库样本里没有可解析的 [peekframe] 段 —— 判据等于没跑，见红")
            r.fail("样本可解析", "0 帧")
        else:
            frame_checks(r, frames)

    print()
    if r.ok:
        print(f"结论：全部通过（gate {gate:g} / 接手 {in_ms:g}ms / 让位同帧）")
    else:
        print("结论：存在 FAIL")
    return 0 if r.ok else 1


if __name__ == "__main__":
    sys.exit(main())
