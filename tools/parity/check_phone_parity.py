"""稿 R 对账：机侧 dump × 稿 CSS 常量，逐项算 Δ。

判据出处全部是 `docs/design/phone-ui.html` 的行号，注释里带着。阈值 0.5dp：
低于它的一律算「像素取整噪声」，不再当残差报；超过就红。

用法：python output\\shots\\check_R.py output\\shots\\s_log.xml
"""
import io
import re
import sys

DUMP = sys.argv[1] if len(sys.argv) > 1 else r"output\shots\s_log.xml"
D = 2.625          # 420dpi
SW = 1080 / D      # 屏宽 dp = 411.43
TOL = 0.5

s = io.open(DUMP, encoding="utf-8").read()
nodes = []
for n in re.findall(r"<node[^>]*/?>", s):
    def g(k):
        m = re.search(k + r'="([^"]*)"', n)
        return m.group(1) if m else ""
    m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", g("bounds"))
    if not m:
        continue
    x1, y1, x2, y2 = (int(v) / D for v in m.groups())
    nodes.append(
        dict(cls=g("class").split(".")[-1], txt=g("text"), desc=g("content-desc"),
             x1=x1, y1=y1, x2=x2, y2=y2, w=x2 - x1, h=y2 - y1)
    )


def find(pred):
    for nd in nodes:
        if pred(nd):
            return nd
    return None


nav = find(lambda n: n["cls"] == "LinearLayout" and abs(n["h"] - 64) < 2 and n["w"] > 400)
title = find(lambda n: n["txt"] == "运行日志")
clear = find(lambda n: n["txt"] == "清空")
back = find(lambda n: n["desc"] == "返回")
row1 = find(lambda n: n["cls"] == "LinearLayout" and abs(n["h"] - 56) < 1.5 and abs(n["w"] - 372) < 3)
# 三个容器按 y 排：卡（约 113）、性能框（约 64）、全部日志框（吃掉余高）。
# 不能用框题文字节点当容器 —— 那是文字盒，不是框，会把 padding 漏掉（本轮就吃过这个假红）。
boxes = sorted(
    # 行高 56 的 .r 也是 LinearLayout，不算容器：用 h > 58 把它们排掉。
    [n for n in nodes if n["cls"] == "LinearLayout" and abs(n["w"] - 371) < 3 and n["h"] > 58],
    key=lambda n: n["y1"],
)
card, perf, allb = (boxes + [None, None, None])[:3]
copy = find(lambda n: n["txt"] == "复制")
snap = find(lambda n: n["txt"] == "界面快照")
foot = find(lambda n: n["cls"] == "LinearLayout" and abs(n["h"] - 90) < 2 and n["w"] > 400)

rows = []
rows.append(("顶栏高", 64, nav["h"] if nav else None, "L60 .nav{height:64px}"))
rows.append(("顶栏左内距（返回键左边）", 20, back["x1"] if back else None, "L60 padding:0 20px"))
rows.append(("清空右沿", SW - 20, clear["x2"] if clear else None, "L60 padding + L62 .act{padding:0 6px}"))
if nav and card:
    # 稿 L73 `.hr` 是 1px 高的实线，会把下面的内容整体推低 1；机侧 `dividerLine()` 用
    # 3px 线 + `topMargin = -3px` 叠压在两块交界处，既不占高也不占间距。所以这两项
    # 的机侧口径要从稿值里把那 1px 折掉（2026-12-24 之前按稿原文比，长期挂着 -1.0~-1.3
    # 的假红，谁也没去接线）。
    rows.append(("卡上距（nav 底→卡顶：10 内距 + 4 margin）", 14, card["y1"] - nav["y2"], "L73 .hr 叠压不加高 + L75 pad 10 + L941 margin-top:4"))
if card:
    rows.append(("卡左沿", 20, card["x1"], "L74 .body{padding:0 20px}"))
    rows.append(("卡宽", SW - 40, card["w"], "L74 .body{padding:0 20px}"))
    rows.append(("卡高（两行 56×2，行间线叠压不加高）", 112, card["h"], "L137 .r{min-height:56px}"))
if row1:
    rows.append(("行高", 56, row1["h"], "L137 .r{min-height:56px}"))
if card and perf:
    rows.append(("性能框上距", 12, perf["y1"] - card["y2"] - 0, "L203 .logbox{margin-top:12px}"))
if perf and allb:
    rows.append(("全部日志框上距", 10, allb["y1"] - perf["y2"] - 0, "L954 style=margin-top:10px"))
if foot:
    rows.append(("底栏高（12+56+22）", 90, foot["h"], "L107 .foot{padding:12px 20px 22px}"))
if copy and snap:
    rows.append(("按钮间隙", 10, snap["x1"] - copy["x2"], "L968 gap:10px"))
    rows.append(("按钮行居中", (copy["x1"] + snap["x2"]) / 2, SW / 2, "L289 justify-content:center"))
    rows.append(("按钮高（两枚一致）", 56, copy["h"], "L108 .btn{height:56px}"))
if snap:
    rows.append(("主按钮宽（内容宽+padding 34×2）", 133, snap["w"], "L290 padding:0 34px  ※字体差异，容差 2"))
if copy:
    rows.append(("ghost 宽（min-width 104，描边含在内）", 104, copy["w"], "L292 min-width:104px  稿面实测 104.0"))

red = 0
print(f"{'项':44s} {'稿':>8s} {'机侧':>8s} {'Δ':>7s}  判据")
for name, exp, got, src in rows:
    if got is None:
        print(f"{name:44s} {exp:8.1f} {'缺失':>8s} {'--':>7s}   {src}")
        red += 1
        continue
    d = got - exp
    tol = 2 if "字体" in src else TOL
    ok = abs(d) <= tol
    red += 0 if ok else 1
    print(f"{name:44s} {exp:8.1f} {got:8.1f} {d:+7.1f}   {'OK ' if ok else '红'} {src}")
print(f"\n结果：{len(rows)} 项 / {red} 红（阈值 {TOL}dp，字体类 2dp）")
sys.exit(1 if red else 0)
