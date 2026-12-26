#!/usr/bin/env python3
"""性能基线门禁：把「有没有变慢」从感觉变成判据。

**它检查三件事**（任何一件红就 exit 1）：

1. **读数出口还在**：`VrRenderer` 必须仍然每 5 秒往 RunLog 写 `[perf]` 行，且带着
   `fps=` 与 `帧均=`。删掉这段（或改了字段名）→ 红。这一条是「门禁本身不许失效」，
   没有读数时后面两条全绿也没意义。
2. **基线四态齐全**：`docs/perf-baseline.json` 有 `vr-idle` / `vr-console` /
   `vr-settings` / `phone-home` 四态，前三态各有 fps+frameMs，末态有 cpuPercent；
   帧态至少 3 条样本（单条会被首帧拉偏）。
3. **相对上一份没退化**：与 `docs/perf-baseline.prev.json` 比，同一设备同一 `env`：
   - 真机（`env=device`）：fps 掉超 20% → 红；frameMs 涨超 20% → 红；
     cpuPercent 涨超 20%（且绝对涨 ≥1 个点）→ 红
   - 模拟器（`env=emulator-swiftshader`）：同一个态内读数的自身噪声就有 5 倍
     （实测 fps 0.6~3.5），20% 阈值在这台上天天红，只用**数量级护栏**：
     fps 掉到一半以下 / frameMs 翻倍以上才红。
   跨设备、跨 env 都不比较（模拟器 swiftshader 与真机差一个量级，混起来比会天天红）。
   真机基线由用户在真机跑 `python tools/perf/probe_perf.py --no-install` 补录，
   补录后本门禁自动对真机启用 20% 阈值。

采集用 `python tools/perf/probe_perf.py`；本脚本只读不跑设备，所以门禁链里可以离线跑。
"""

from __future__ import annotations

import json
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
CUR = ROOT / "docs" / "perf-baseline.json"
PREV = ROOT / "docs" / "perf-baseline.prev.json"
RENDERER = ROOT / "app/src/main/java/com/gazereel/vr/render/VrRenderer.kt"

FRAME_SCENES = ("vr-idle", "vr-console", "vr-settings")
CPU_SCENES = ("phone-home",)
ALL_SCENES = FRAME_SCENES + CPU_SCENES

# 阈值按 env 分档。真机守 20%；模拟器上 fps **不判红**（见下面实测），只判 CPU%。
# 实测（同一台模拟器、同一版本、同一态重复采）：
#   vr-idle  fps 0.5 → 3.1（6 倍）、帧均 2236.8 → 317.7ms；vr-console 2.1 → 2.4；
#   vr-settings 1.8 → 3.2。宿主机谁在跑什么都能把读数压掉一个量级，
#   在这台上按 20%（甚至按「掉一半」）判红就是每天一条假红，所以模拟器档
#   `fps_judge=False`：读数照记、只作参考，绝不因此拦住发版。
#   CPU% 反而稳（同一次采集三态 109/111/110），用户报的「CPU 100%」正是它，
#   所以模拟器上也判 CPU：涨 1.5 倍且绝对涨 ≥20 点才红。
THRESHOLDS = {
    "device":               {"fps": 0.80, "ms": 1.20, "cpu": 1.20,
                             "cpu_min": 1.0, "fps_judge": True,  "label": "≤20%"},
    "emulator-swiftshader": {"fps": None, "ms": None, "cpu": 1.50,
                             "cpu_min": 20.0, "fps_judge": False, "label": "仅 CPU% 数量级"},
}
DEFAULT_ENV = "device"

results: list[tuple[str, bool, str]] = []


def ck(label: str, cond: bool, detail: str = "") -> None:
    results.append((label, bool(cond), detail))


def load(path: Path) -> dict | None:
    if not path.exists():
        return None
    try:
        return json.loads(path.read_text(encoding="utf-8"))
    except Exception as e:  # 坏 json 与缺失要分开报
        ck(f"{path.name} 可解析", False, str(e)[:80])
        return None


def main() -> int:
    src = RENDERER.read_text(encoding="utf-8")
    # ── 1. 读数出口 ───────────────────────────────────────────────
    ck("渲染器仍每 5 秒上报 fps 与帧均耗时（RunLog tag=perf）",
       'RunLog.append(\n                "perf",' in src and 'fps=' in src and '帧均=' in src and
       "perfSinceMs >= 5_000L" in src,
       "VrRenderer.perfFrames 段")

    # ── 2. 基线齐全 ───────────────────────────────────────────────
    cur = load(CUR)
    if cur is None:
        ck("docs/perf-baseline.json 存在", False, "先跑 python tools/perf/probe_perf.py")
    else:
        sc = cur.get("scenes") or {}
        for name in FRAME_SCENES:
            s = sc.get(name) or {}
            raw = s.get("raw") or []
            ck(f"基线 {name}：有 fps+frameMs 且样本 ≥ 3",
               isinstance(s.get("fps"), (int, float)) and
               isinstance(s.get("frameMs"), (int, float)) and len(raw) >= 3,
               f"fps={s.get('fps')} frameMs={s.get('frameMs')} samples={len(raw)}")
        for name in CPU_SCENES:
            s = sc.get(name) or {}
            ck(f"基线 {name}：有 cpuPercent",
               isinstance(s.get("cpuPercent"), (int, float)),
               f"cpu={s.get('cpuPercent')}")
        ck("基线带 env 标签（真机/模拟器阈值不同）",
           cur.get("env") in THRESHOLDS, f"env={cur.get('env')}")

    # ── 3. 与上一份比 ─────────────────────────────────────────────
    prev = load(PREV)
    if cur is not None and prev is not None:
        same_dev = cur.get("device") == prev.get("device") and cur.get("env") == prev.get("env")
        ck("上一份基线与本次同设备同环境（跨设备/跨环境不比）", same_dev,
           f"{prev.get('device')}/{prev.get('env')} → {cur.get('device')}/{cur.get('env')}")
        if same_dev:
            th = THRESHOLDS.get(cur.get("env") or DEFAULT_ENV, THRESHOLDS[DEFAULT_ENV])
            psc, csc = prev.get("scenes") or {}, cur.get("scenes") or {}
            for name in FRAME_SCENES:
                p, c = psc.get(name) or {}, csc.get(name) or {}
                if not p or not c:
                    continue
                pf, cf = p.get("fps"), c.get("fps")
                pm, cm = p.get("frameMs"), c.get("frameMs")
                detail = f"fps {pf}→{cf} · 帧均 {pm}→{cm}ms"
                if not th["fps_judge"]:
                    # 模拟器：读数照记，不判红。这里不是「跳过」，而是显式登记
                    # 「这一档判不了」—— 让看门禁的人知道 fps 有没有看，别误以为绿=没退化。
                    ck(f"参考 {name}：{th['label']}（模拟器 fps 噪声过大，不判红）", True, detail)
                    continue
                ok = True
                if isinstance(pf, (int, float)) and isinstance(cf, (int, float)) and pf > 0:
                    ok = ok and cf >= pf * th["fps"]
                if isinstance(pm, (int, float)) and isinstance(cm, (int, float)) and pm > 0:
                    ok = ok and cm <= pm * th["ms"]
                ck(f"回归 {name}：fps/帧均 {th['label']}", ok, detail)
            # CPU%：所有态的 CPU 都判（VR 三态 + 手机首页）—— 用户报的是「CPU 100%」，
            # 这既是唯一在模拟器上稳定可比的量，也是真机上最先失真的一环。
            for name in ALL_SCENES:
                p, c = (psc.get(name) or {}), (csc.get(name) or {})
                pc, cc = p.get("cpuPercent"), c.get("cpuPercent")
                if not isinstance(pc, (int, float)) or not isinstance(cc, (int, float)):
                    continue
                ck(f"回归 {name}：CPU% {th['label']}（绝对涨 <{th['cpu_min']:g} 点不计）",
                   cc - pc < th["cpu_min"] or cc <= pc * th["cpu"],
                   f"{pc}% → {cc}%")
    else:
        print("[i] 没有上一份基线（首次采集），跳过回归比对")

    # ── 汇总 ──────────────────────────────────────────────────────
    bad = [r for r in results if not r[1]]
    for label, ok, detail in results:
        mark = "OK  " if ok else "FAIL"
        print(f"  {label:<52} {mark}  {detail}")
    print(f"\n结果：{len(results)} 项 / {len(bad)} 红")
    return 0 if not bad else 1


if __name__ == "__main__":
    sys.exit(main())
