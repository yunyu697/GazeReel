# 性能基线与回归门禁（2.10.7 起）

「CPU 100%」这条报了很久，但从 2.6.0-rc4 起 `VrRenderer` 就每 5 秒往 RunLog 写一行
`fps=… 帧均=…ms`，一直没人采过、也没人比对过 —— 改完哪一版变慢，只能靠感觉。
这份文档 + `tools/perf/probe_perf.py` + `tools/check_perf_baseline.py` 就是把它变成读数。

产物：`docs/perf-baseline.json`（本次）、`docs/perf-baseline.prev.json`（上一份）、本文件（口径与读数）。

## 一、四态口径

四态覆盖「不进 VR」「进 VR 什么都不做」「进 VR 唤出控制台」「进 VR 开整面浮层」四种负载。

| 态 | 怎么进 | 采什么 |
| --- | --- | --- |
| `vr-idle` | `am start -n com.gazereel.vr/.ui.VrActivity`，停在片库 | fps / 帧均 / CPU% |
| `vr-console` | 同上，进 VR 后 `input keyevent 66` 唤出控制台 | fps / 帧均 / CPU% |
| `vr-settings` | `--es gazereel.debug.overlay settings:1` 直达设置页 | fps / 帧均 / CPU% |
| `phone-home` | `am start -n …/.ui.SetupActivity`，不进 VR | CPU% |

每态流程：`force-stop` → 启动 → **预热 8s**（装首帧 / 编译 shader 那段读数差一个量级，混进中位数就白采）
→ 记住当前已有 `[perf]` 行数 → 计时 `--seconds`（默认 24，本次 25）→ 只取计时窗内**最后** `--samples`
（默认 3，本次 3）条取中位数。

两处刻意选择：

- **CPU% 用 `top -b -n 2 -d 1` 的第二次采样，不用 `dumpsys cpuinfo`。**
  这台模拟器上 `dumpsys cpuinfo` 对本进程恒为 `+0% … 0% user + 0% kernel`，而同一时刻
  `top` 读到 39.6% —— 拿 dumpsys 当读数，等于永远采不到用户报的那个现象。
  `top -n 1` 给的是进程启动以来的均值，`-n 2` 的第二次才是瞬时值。
- **每态都采 CPU%，不只 `phone-home`。** 用户报的「CPU 100%」发生在 VR 播放里，
  只测手机首页等于测了个不相干的地方。

## 二、2.10.6 读数（模拟器 sdk_gphone64_x86_64 · emulator-swiftshader，headless）

| 态 | fps | 帧均 | CPU% |
| --- | --- | --- | --- |
| `vr-idle` | 3.1 | 317.7ms | 109% |
| `vr-console` | 2.4 | 414.3ms | 111% |
| `vr-settings` | 3.2 | 311.1ms | 110% |
| `phone-home` | — | — | 0.0% |

**这组绝对值不代表真机**：headless swiftshader 是软件光栅，帧率被宿主机 CPU 直接决定。

## 三、模拟器上 fps 判不了（实测，不是推断）

同一台模拟器、同一版本、同一态连采三次：

| 态 | 第一次 | 第二次 | 第三次 |
| --- | --- | --- | --- |
| `vr-idle` | 0.5 fps / 2236.8ms | 3.1 / 320.4 | 3.1 / 317.7 |
| `vr-console` | 2.1 / 480.0 | 0.8 / 1203.4 | 2.4 / 414.3 |
| `vr-settings` | 1.8 / 580.1 | 0.3 / 2902.0 | 3.2 / 311.1 |

同态重复差 6~10 倍，涨跌两个方向都出现 —— 在它上面按 20%（甚至按「掉一半」）判红，
就是每天一条假红，然后大家学会无视这支门禁。所以门禁分两档：

| env | fps / 帧均 | CPU% |
| --- | --- | --- |
| `device`（真机） | 掉幅 >20% 或帧均涨 >20% → 红 | 涨 >20% 且绝对涨 ≥1 点 → 红 |
| `emulator-swiftshader` | **不判红**，读数照记，输出里显式标「参考」 | 涨 >50% 且绝对涨 ≥20 点 → 红 |

模拟器那档把 fps 那条显式写成 `参考 …（模拟器 fps 噪声过大，不判红）`、状态 `OK` 且明细打真实读数 ——
不是静默跳过，看门禁的人能一眼看出「这档判了什么、没判什么」。CPU% 之所以在模拟器上敢判：
三次采集里各态的 CPU 是 109/111/110、111/104/132，比 fps 稳得多，而且它才是用户报的那个量。

跨设备、跨 env 一律不比较（`sdk_gphone` 与真机差一个量级，混起来必然天天红）。

## 四、门禁查什么

`python tools/check_perf_baseline.py`（已在 `tools/check_*.py` 通配里，发版前自动跑）：

1. **读数出口还在**：`VrRenderer` 仍每 5 秒写 `RunLog.append("perf", …)` 且带 `fps=` / `帧均=`，
   周期常量还是 `perfSinceMs >= 5_000L`。
2. **基线四态齐全**：三帧态各有 fps+frameMs 且样本 ≥3；`phone-home` 有 cpuPercent；文件带 `env` 标签。
3. **相对上一份没退化**：同设备同 env 才比，阈值见上表。

反证（本轮真跑过，两条都当场红、复原后回绿）：

- 把 `vr-idle.cpuPercent` 从 111 改成 330 → `回归 vr-idle：CPU%` FAIL，结果 1 红。
- 把 `perfSinceMs >= 5_000L` 改成 `9_000L` → `渲染器仍每 5 秒上报…` FAIL，结果 1 红。

## 五、真机基线怎么补

模拟器基线只是回归参考线，**出货判断要真机的那一份**。机器上装同版本 debug 包后跑：

```
python tools/perf/probe_perf.py --no-install --device <机型名>
```

采完 `docs/perf-baseline.json` 的 `env` 变成 `device`，下一次采集就有 `prev` 可比，
门禁对真机自动启用 20% 阈值（不需要改脚本）。真机那份采完请一并提进仓库 ——
否则发版门禁一直在「模拟器档」，fps 那一半等于没守。
