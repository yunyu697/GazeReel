#!/usr/bin/env python3
"""GazeReel 性能四态采集（模拟器 / 真机同一套）。

**为什么要这个脚本**：`VrRenderer` 从 2.6.0-rc4 起就每 5 秒往 RunLog 写一行
`fps=… 帧均=…ms`（见该类 `perfFrames` 的注释），但三年里没有任何一份基线 ——
用户报「CPU 100%」时只能靠感觉，改完哪一版变慢也说不出来。

**口径**（写死在这里，别在别处另立一份）：

1. 帧读数只认 `RunLog` 里 `[perf]` 那行：`fps=<浮点> 帧均=<浮点>ms`。
2. 每态采 `--seconds` 秒（默认 24s，至少覆盖 4 个 5 秒窗口），取该态内**最后**
   `--samples` 条（默认 3）的中位数 —— 单条会被首帧、UI 重绘那一帧拉偏。
3. `phone-home`（手机首页）不跑 VR 渲染，没有帧读数，改采 `dumpsys cpuinfo`
   里本进程的 CPU% —— 这一态存在的意义是「不进 VR 时 App 也别自己烧 CPU」。
4. 模拟器（swiftshader 软件光栅）的绝对值**不代表真机**，只作回归参考线；
   真机读数由用户实机跑同一条命令补录，两者都进同一份基线文件，按 `device` + `env` 两个字段区分。
   实测这台模拟器上 fps 在 0.6~3.5 之间跳（同一态内 5 倍噪声），所以 `env` 是
   `emulator-swiftshader` 时门禁只用数量级护栏（掉一半 / 翻倍），20% 阈值只对真机生效。
5. 每态先预热 `PREWARM` 秒再开始计时：启动后头几秒在装首帧、编译 shader、建片库索引，
   读数会比稳态差一个量级，混进中位数就白采了。

用法：

    python tools/perf/probe_perf.py                     # 采四态并落基线（会覆盖本次）
    python tools/perf/probe_perf.py --scenes vr-idle,vr-console
    python tools/perf/probe_perf.py --seconds 30 --samples 4
    python tools/perf/probe_perf.py --no-install        # 已装同版本 debug 包

落盘：`docs/perf-baseline.json`（本次）+ `docs/perf-baseline.prev.json`（上一份，供回归比对）。
"""
from __future__ import annotations

import argparse
import json
import re
import shutil
import statistics
import subprocess
import sys
import time
from datetime import datetime, timezone
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent.parent
OUT = ROOT / "docs" / "perf-baseline.json"
PREV = ROOT / "docs" / "perf-baseline.prev.json"

PKG = "com.gazereel.vr"
VR_ACT = f"{PKG}/.ui.VrActivity"
HOME_ACT = f"{PKG}/.ui.SetupActivity"
RUN_LOG = "files/run_log.txt"

# 预热秒数：启动后头几秒在装首帧/编译 shader，读数比稳态差一个量级
PREWARM = 8

# fps=52.1 帧均=19.2ms 重绘12次/画3.4ms/传1.8ms 准星48/52帧
PERF_RE = re.compile(r"fps=([\d.]+)\s+帧均=([\d.]+)ms")

SCENES = {
    # name: (说明, 启动方式)
    "vr-idle": "进 VR 停在片库 / 待命（不唤出控制台，不开浮层）",
    "vr-console": "进 VR 后唤出控制台（进度条与按键常驻）",
    "vr-settings": "进 VR 后直达设置页（整面浮层 + 左栏导航）",
    "phone-home": "手机首页（不进 VR；采本进程 CPU%）",
}


def adb_path() -> str:
    p = shutil.which("adb")
    if p:
        return p
    for cand in (
        Path.home() / "AppData/Local/Android/Sdk/platform-tools/adb.exe",
        Path("/usr/local/bin/adb"),
        Path("/opt/android-sdk/platform-tools/adb"),
    ):
        if cand.exists():
            return str(cand)
    raise SystemExit("找不到 adb：请把 platform-tools 加进 PATH")


def run(adb: str, *args: str, timeout: int = 120) -> str:
    r = subprocess.run([adb, *args], capture_output=True, text=True, timeout=timeout,
                       encoding="utf-8", errors="replace")
    return (r.stdout or "") + (r.stderr or "")


def need_device(adb: str) -> None:
    out = run(adb, "devices")
    if "device" not in out.replace("List of devices attached", ""):
        raise SystemExit("没有在线设备：先起模拟器或插上真机")


def run_log(adb: str) -> str:
    # debug 包（assemblDebug）才能 run-as；正式包读不到，直接报错而不是给空读数。
    return run(adb, "shell", "run-as", PKG, "cat", RUN_LOG)


def perf_samples(adb: str) -> list[tuple[float, float]]:
    txt = run_log(adb)
    if "Permission denied" in txt or not txt.strip():
        raise SystemExit("读不到 run_log：需要 debug 包（run-as 才能进 files/）")
    return [(float(m.group(1)), float(m.group(2))) for m in PERF_RE.finditer(txt)]


def cpu_percent(adb: str) -> float | None:
    """本进程 CPU%。

    别用 `dumpsys cpuinfo`：在这台模拟器上它对本进程恒返回 0%
    （`+0% <pid>/com.gazereel.vr: 0% user + 0% kernel`），实测 top 同时是 39.6%，
    拿它当读数就是永远采集不到「CPU 100%」这个用户报过的现象。
    `top -b -n 2 -d 1` 的**第二次**采样才是瞬时值（-n 1 给的是进程启动以来的均值）。
    列序：PID USER PR NI VIRT RES SHR S %CPU %MEM TIME+ ARGS
    """
    out = run(adb, "shell", "top", "-b", "-n", "2", "-d", "1")
    lines = [ln for ln in out.splitlines() if PKG in ln and not ln.rstrip().endswith(("top", "grep"))]
    m = re.search(r"\s(\d+)\s+\d+/\d+\s+" + re.escape(PKG), out)  # dumpsys 兜底格式
    if not lines:
        if m:
            return float(m.group(1))
        return None
    parts = lines[-1].split()
    # 找 %CPU 列：从 TIME+ 前推一格；稳妥做法是按列名不好对，取「S 之后第一个浮点」
    for i, tok in enumerate(parts):
        if tok in ("S", "R", "D", "Z", "T"):  # 状态列之后紧跟 %CPU
            try:
                return float(parts[i + 1])
            except (IndexError, ValueError):
                break
    return None


def detect_env(adb: str) -> str:
    """区分模拟器 / 真机：两者的绝对值差一个量级，混着比必然误报。"""
    qemu = run(adb, "shell", "getprop", "ro.kernel.qemu").strip()
    model = run(adb, "shell", "getprop", "ro.product.model").strip().lower()
    if qemu == "1" or "sdk_gphone" in model or "emulator" in model:
        return "emulator-swiftshader"
    return "device"


def start_scene(adb: str, name: str) -> None:
    run(adb, "shell", "am", "force-stop", PKG)
    time.sleep(2)
    if name == "phone-home":
        run(adb, "shell", "am", "start", "-n", HOME_ACT)
        return
    if name == "vr-settings":
        run(adb, "shell", "am", "start", "-n", VR_ACT,
            "--es", "gazereel.debug.overlay", "settings:1")
        return
    run(adb, "shell", "am", "start", "-n", VR_ACT)
    if name == "vr-console":
        time.sleep(6)  # 等首帧与 boot 完成，否则 66 会被丢掉
        run(adb, "shell", "input", "keyevent", "66")


def median_pair(items: list[tuple[float, float]]) -> tuple[float, float]:
    return (statistics.median(x for x, _ in items), statistics.median(y for _, y in items))


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--scenes", default=",".join(SCENES))
    ap.add_argument("--seconds", type=int, default=24)
    ap.add_argument("--samples", type=int, default=3)
    ap.add_argument("--install", default="",
                    help="debug APK 路径；留空则取 app/build/outputs/apk/debug/*.apk（版本改名了，别写死）")
    ap.add_argument("--no-install", action="store_true")
    ap.add_argument("--device", default="", help="写进基线的机型标签，默认取 ro.product.model")
    args = ap.parse_args()

    adb = adb_path()
    need_device(adb)

    if not args.no_install:
        apk = Path(args.install) if args.install else None
        if apk is None:
            found = sorted((ROOT / "app/build/outputs/apk/debug").glob("*.apk"),
                           key=lambda p: p.stat().st_mtime)
            apk = found[-1] if found else None
        if apk is None or not apk.exists():
            raise SystemExit("没有 debug 包：先 bash tools/gradlew-direct.sh :app:assembleDebug")
        print(f"安装 {apk.name} …")
        out = run(adb, "install", "-r", "-g", str(apk), timeout=300)
        if "Success" not in out:
            raise SystemExit(f"安装失败：{out.strip()[:400]}")

    model = args.device or run(adb, "shell", "getprop", "ro.product.model").strip() or "unknown"
    scenes = [s.strip() for s in args.scenes.split(",") if s.strip()]

    ver = re.search(r"^version\s*=\s*(.+)$",
                    (ROOT / "version.properties").read_text(encoding="utf-8"), re.M)
    result: dict = {
        "version": ver.group(1).strip() if ver else "",
        "device": model,
        "env": detect_env(adb),
        "captured_at": datetime.now(timezone.utc).astimezone().isoformat(timespec="seconds"),
        "seconds": args.seconds,
        "samples": args.samples,
        "scenes": {},
    }
    print(f"设备 {model} · env={result['env']} · 每态预热 {PREWARM}s + 计时 {args.seconds}s")

    for name in scenes:
        print(f"[{name}] {SCENES[name]}")
        start_scene(adb, name)
        time.sleep(PREWARM)          # 预热：丢掉装首帧那段
        base_n = len(perf_samples(adb))  # 已产生的读数行数：计时窗只认这之后的新行
        time.sleep(args.seconds)
        cpu = cpu_percent(adb)       # 每态都采 CPU%：用户报的「CPU 100%」只能靠它守
        if name == "phone-home":
            if cpu is None:
                print("  ! 没读到 CPU%，跳过该态")
                continue
            result["scenes"][name] = {"cpuPercent": cpu}
            print(f"  cpu={cpu}%")
        else:
            items = perf_samples(adb)[base_n:][-args.samples:]
            if not items:
                print("  ! 计时窗内没读到新的 perf 行，跳过该态")
                continue
            fps, frame = median_pair(items)
            result["scenes"][name] = {
                "fps": round(fps, 1),
                "frameMs": round(frame, 1),
                "cpuPercent": cpu,
                "raw": [[round(a, 1), round(b, 1)] for a, b in items],
            }
            print(f"  fps={fps:.1f} 帧均={frame:.1f}ms cpu={cpu}%（{len(items)} 条中位数）")

    run(adb, "shell", "am", "force-stop", PKG)

    if OUT.exists():
        PREV.write_text(OUT.read_text(encoding="utf-8"), encoding="utf-8")
        print(f"上一份基线 → {PREV.relative_to(ROOT)}")
    OUT.write_text(json.dumps(result, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(f"本次基线 → {OUT.relative_to(ROOT)}")
    print("下一步：python tools/check_perf_baseline.py（回归比对）")
    return 0


if __name__ == "__main__":
    sys.exit(main())
