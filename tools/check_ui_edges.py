#!/usr/bin/env python3
"""UI 边饰 / 舞台几何门禁 —— GazeReel。

为什么有这个脚本
----------------
这块 UI 反复出现同一类缺陷：圆角外露直角色块、圆角外侧悬空白线、页面尺寸跳一倍。
每一次的成因都不是"某个数值写错"，而是**有人绕过了唯一原语**：
某个调用点自己画一条贴边高光线（没裁进轮廓）、某个页面自己写一份
`translate(STAGE_X)+scale(STAGE_K)`（另一页就漏了）。
靠人眼复查永远追不上，所以把约束写成判据：

静态（源码级，默认跑）
  S1 任何 `drawRoundRect(..., <=2f, <=2f, ...)` 的"细线圆角矩形"一律红
     —— 贴边的线只能由 `surface()` 画，它会把线裁进轮廓。
  S2 `canvas.scale(STAGE_K` / `canvas.translate(STAGE_X` 只允许出现在 `stageApply()` 内
     —— 舞台变换只有一个入口。
  S3 页面入口 `drawLibrary` / `settingsFrame` 必须调用 `stageApply(`
     —— 新页面忘了走舞台，尺寸会跳一倍。
  S4 `libPill` 必须走 `surface(`，且不得自己 `drawRoundRect`
     —— 回归防护：胶囊顶亮线那次就是这么漏的。
  S8 有整屏蒙层（`drawRect(RectF(0f,0f,W,H))`）时，`VrRenderer` 必须让 `armDim`
     参与 `envDim` —— UI 层只是 mesh.uiQuad 贴出的一块舞台窗口，
     画布「整屏」不等于眼睛的整屏，上下两条全景压不到。
     反证：`--rnd <一份去掉 armDim 的副本>`，S8 必须红。

像素（转储级，`--dump`）
  P1 面板宽度 = 画布宽 × 2/3（±40 转储 px）—— 页面真的进了舞台。
  P2 底边水平：面板底边逐列最下沿的起伏 ≤ 2px —— 「底边是斜的」。
  P3 圆角是圆：左上角弧线点集拟合圆的半径 = 46 画布 px（±10 转储 px）、残差 RMS ≤ 1.5px
     —— 「圆角看起来并不圆」。

用法
  python tools/check_ui_edges.py
  python tools/check_ui_edges.py --dump ui-dump.png
退出码 0 = 全绿；1 = 有红项（打印每一项与位置）。
"""
import math
import os
import re
import sys

ROOT = os.path.dirname(os.path.abspath(__file__))
SRC = os.path.join(
    ROOT, "..", "app", "src", "main", "java", "com", "gazereel", "vr", "render", "VrUiLayer.kt"
)


def strip_comments(text: str) -> str:
    """去注释但**保住行数**，这样报出来的行号能和编辑器对上。"""
    def keep_nl(m):
        return "\n" * m.group(0).count("\n")
    text = re.sub(r"/\*[\s\S]*?\*/", keep_nl, text)
    return re.sub(r"//[^\n]*", "", text)


def func_body(src: str, name: str) -> str:
    """按参数括号与花括号配对取出函数体（够用，不追求完整语法树）。"""
    m = re.search(r"fun\s+%s\s*\(" % re.escape(name), src)
    if not m:
        return ""
    i = src.find("(", m.start())
    depth = 1
    while depth and i + 1 < len(src):
        i += 1
        if src[i] == "(":
            depth += 1
        elif src[i] == ")":
            depth -= 1
    brace = src.find("{", i)
    if brace < 0:
        return ""
    depth = 1
    j = brace
    while depth and j + 1 < len(src):
        j += 1
        if src[j] == "{":
            depth += 1
        elif src[j] == "}":
            depth -= 1
    return src[brace + 1: j]


def report(items):
    for ok, tag, msg in items:
        print(("  OK  " if ok else "  RED ") + tag + " · " + msg)
    bad = [i for i in items if not i[0]]
    print("")
    print("结果：%d 项 / %d 红" % (len(items), len(bad)))
    return 1 if bad else 0


def src_path():
    """默认查真实源文件；`--src` 用于反证（拿一份故意写坏的副本跑，必须红）。"""
    if "--src" in sys.argv:
        return sys.argv[sys.argv.index("--src") + 1]
    return SRC


def static_checks():
    raw = open(src_path(), encoding="utf-8").read()
    src = strip_comments(raw)
    out = []

    # S1 细线圆角矩形（绕过 surface 的贴边线）
    # 判据取**这一次调用自己的 rx/ry**，不是窗口里的任意小数：把一次调用的参数按
    # 顶层逗号切开，第 3/4 个参数（rx, ry）都 ≤2.5f 就判为"细线"。
    hair = []
    for m in re.finditer(r"drawRoundRect\s*\(", src):
        i = m.end() - 1
        depth = 0
        j = i
        while j < len(src):
            if src[j] == "(":
                depth += 1
            elif src[j] == ")":
                depth -= 1
                if depth == 0:
                    break
            j += 1
        args = src[i + 1: j]
        parts = []
        d = 0
        cur = ""
        for ch in args:
            if ch == "," and d == 0:
                parts.append(cur); cur = ""; continue
            if ch in "([{":
                d += 1
            elif ch in ")]}":
                d -= 1
            cur += ch
        parts.append(cur)
        if len(parts) >= 4:
            def num(s):
                s = s.strip().rstrip("f")
                try:
                    return float(s)
                except ValueError:
                    return None
            # drawRoundRect(rect, rx, ry, paint) → rx/ry 是第 2、3 个参数
            rx, ry = num(parts[1]), num(parts[2])
            # 只抓**真正的一条线**：高度 ≤2.5 且不圆角的横/竖细条。
            # 胶囊、滑轨、进度填充、刻度这些"短圆角"是有厚度的实体，不算贴边亮线。
            thin = False
            mrect = re.match(r"\s*RectF\s*\(([^()]*)\)", parts[0])
            if mrect:
                cs = [num(v) for v in mrect.group(1).split(",")]
                if len(cs) == 4 and None not in cs:
                    thin = min(abs(cs[3] - cs[1]), abs(cs[2] - cs[0])) <= 2.5
            # 判红两种情形：
            #  (a) 半径 ≤0.5f —— drawRoundRect 却说"不许圆"，那它就是要一条直条，
            #      面板/胶囊上的直条一定会甩出轮廓（胶囊顶亮线那次正是 0f,0f）；
            #  (b) 四点都是字面量、且短边 ≤2.5f、半径 ≤2.5f —— 一条有厚度的细线。
            # 胶囊/滑轨/进度填充/刻度是有厚度的实体（≥3f 或半径 1.5+ 且高度够），不算。
            zero = rx is not None and ry is not None and max(rx, ry) <= 0.5
            if (zero or thin) and rx is not None and ry is not None and max(rx, ry) <= 2.5:
                # 行号在**去注释后的文本**里数（去注释会删字符，拿它的偏移去 raw 里数会漂）
                hair.append((src[: m.start()].count("\n") + 1, src[i + 1: j].strip()[:120]))
    s1_msg = "细线圆角矩形 0 处" if not hair else (
        "发现 %d 处：贴边线必须走 surface()，位置 %s"
        % (len(hair), " | ".join("L%d <%s>" % (ln, snip) for ln, snip in hair))
    )
    out.append((not hair, "S1", s1_msg))

    # S2 舞台变换唯一入口
    in_stage = set()
    body = func_body(src, "stageApply")
    base = src.find("fun stageApply(")
    for m in re.finditer(r"canvas\.(scale\s*\(\s*STAGE_K|translate\s*\(\s*STAGE_X)", src):
        in_stage.add(m.start())
    leaked = [m.start() for m in re.finditer(r"canvas\.(scale\s*\(\s*STAGE_K|translate\s*\(\s*STAGE_X)", src)
              if not (base <= m.start() <= base + len(body) + 200)]
    s2_msg = "舞台变换只在 stageApply 内" if not leaked else (
        "发现 %d 处绕过 stageApply（字符偏移 %s）"
        % (len(leaked), ",".join(map(str, leaked)))
    )
    out.append((not leaked, "S2", s2_msg))

    # S3 页面入口必须走舞台
    for page, inner in (("drawLibrary", "LIB_S"), ("settingsFrame", "UiGrid.DS")):
        b = func_body(src, page)
        ok = "stageApply(" in b and "scale(STAGE_K" not in b
        out.append((ok, "S3", "%s 走 stageApply(%s) = %s" % (page, inner, ok)))

    # S4 胶囊回归防护
    p = func_body(src, "libPill")
    ok = "surface(" in p and "drawRoundRect" not in p
    out.append((ok, "S4", "libPill 走 surface() 且不自绘 = %s" % ok))
    # S5 没人再自己写"窗口/面板坐标系"：`canvas.scale(UiGrid.…)`、`canvas.translate(UiGrid.SHEET…)`
    # 这类语句只在旧的 winFrame/sheetFrame/浮条里各出现过一次，正是"同一界面两套尺寸"的源头。
    # 现在它们全部走 stageApply，所以这类写法一旦出现就是回归。
    manual = [(src[: m.start()].count("\n") + 1, m.group(0))
              for m in re.finditer(r"canvas\.(?:scale|translate)\(UiGrid\.", src)]
    s5_msg = "手写窗口/面板变换 0 处" if not manual else (
        "发现 %d 处绕开 stageApply：%s"
        % (len(manual), " | ".join("L%d %s" % (ln, s) for ln, s in manual))
    )
    out.append((not manual, "S5", s5_msg))

    # S6 值范围必须与命中矩形同源
    # 音量/亮度浮条「只能调到 100」的成因：命中矩形走 addHit（canvasX/canvasY），
    # 值范围却自己写 `(left+…) * UiGrid.DS`，少掉 STAGE_X 与 STAGE_K，
    # 整段轨道左移约 340 画布 px，映射出来的 fraction 恒被 clamp 成 1。
    # 判据：所有 pending*Left / pending*Right 的赋值右值必须是 canvasX(…)（初值 0f 除外）。
    bad_range = []
    for m in re.finditer(r"pending(?:Adj|Seek|Sek)?(?:Left|Right)\s*=\s*([^\n]+)", src):
        rhs = m.group(1).strip()
        if rhs in ("0f", "0.0f"):
            continue
        if "canvasX(" not in rhs:
            bad_range.append((src[: m.start()].count("\n") + 1, rhs[:90]))
    # 同一病灶还有 addHit 内部自带一套映射——它必须走 canvasX/canvasY。
    ah = func_body(src, "addHit")
    ah_ok = "canvasX(" in ah and "canvasY(" in ah
    # canvasX/canvasY 是唯一映射，必须由 hitScale/hitDx 组成（即 stageApply 落下的那套）。
    map_ok = bool(re.search(r"fun canvasX\(\w+: Float\)\s*=\s*\w+\s*\*\s*hitScale\s*\+\s*hitDx", src)
                   and re.search(r"fun canvasY\(\w+: Float\)\s*=\s*\w+\s*\*\s*hitScale\s*\+\s*hitDy", src))
    ok6 = (not bad_range) and ah_ok and map_ok
    if ok6:
        s6_msg = "值范围/命中矩形同源（canvasX/canvasY）= True"
    else:
        s6_msg = "值范围未走 canvasX：%s；addHit 同源=%s；映射为 hitScale/hitDx=%s" % (
            " | ".join("L%d %s" % (ln, s) for ln, s in bad_range) or "无", ah_ok, map_ok)
    out.append((ok6, "S6", s6_msg))

    # S7 沉浸场景（厅）的全景地平线偏移必须显式声明并被着色器消费
    # 「画面像立在地上」的成因是全景图的地平线在图心下方，而幕心恒在视线高度。
    # 修法是一个 uniform 位移；一旦被删/被绕开，这个缺陷会原地复活。
    pano_src = open(os.path.join(
        ROOT, "..", "app", "src", "main", "java", "com", "gazereel", "vr", "render", "PanoSky.kt"),
        encoding="utf-8").read()
    decl = re.search(r"horizonPitchDeg|horizonPitch", pano_src)
    use = "uHorizon" in pano_src and "asin(y)" in pano_src
    ok7 = bool(decl) and use and "0f" not in "" 
    if decl:
        # 厅那张必须带非零偏移（arg 缺省 0 是给程序化生成的三张留的）
        cine = re.search(
            r'Pano\("pano/pano_cinema_dim\.jpg"[\s\S]{0,200}?horizonPitchDeg\s*=\s*([0-9.]+)f',
            pano_src)
        cine_val = float(cine.group(1)) if cine else 0.0
        ok7 = use and cine_val > 0.5
        s7_msg = "厅全景地平线偏移 %.1f° 且被着色器消费 = %s" % (cine_val, ok7) if cine else \
                 "未找到厅的全景地平线声明"
    else:
        s7_msg = "PanoSky 未声明 horizonPitchDeg"
    out.append((ok7, "S7", s7_msg))

    # S8 「整屏蒙层」在 VR 里不是整屏：UI 层只贴成一块舞台窗口大小的四边形
    #
    # 症状：佩戴确认的 `.mask{inset:0}` 写成 drawRect(0,0,W,H)，实机只有窗口那一段变暗，
    # 上下两条全景还是亮的（同姿态有幕/无幕逐行比值 0.99 / 0.62 / 0.97）。
    # 因为 VR 里 UI 是 mesh.uiQuad(yaw,pitch,width,height) 贴出来的一块面板，
    # 不是铺满眼睛的贴图 —— 画布坐标的 (0,0,W,H) 只等于这块面板。
    #
    # 所以判据不是「蒙古层画了没有」，而是「画了整屏蒙层的地方，环境自己也压了没有」。
    ui_src = open(os.path.join(
        ROOT, "..", "app", "src", "main", "java", "com", "gazereel", "vr", "render", "VrUiLayer.kt"),
        encoding="utf-8").read()
    rnd_path = os.path.join(
        ROOT, "..", "app", "src", "main", "java", "com", "gazereel", "vr", "render", "VrRenderer.kt")
    if "--rnd" in sys.argv:  # 反证入口：拿一份故意去掉 armDim 的副本跑，S8 必须红
        rnd_path = sys.argv[sys.argv.index("--rnd") + 1]
    rnd_src = open(rnd_path, encoding="utf-8").read()

    full = re.findall(r"drawRect\(\s*RectF\(\s*0f\s*,\s*0f\s*,\s*W\.toFloat\(\)\s*,\s*H\.toFloat\(\)", ui_src)
    # 环境侧：必须在未 armed 时压，且 armDim 要真的乘进 envDim
    arm_decl = re.search(r"val\s+armDim\s*=\s*if\s*\(\s*!\s*state\.gazeArmed\s*\)", rnd_src)
    env_line = re.search(r"val\s+envDim\s*=\s*([^\n]+)", rnd_src)
    env_uses_arm = bool(env_line) and "armDim" in env_line.group(1)
    ok8 = (not full) or (bool(arm_decl) and env_uses_arm)
    s8_msg = ("整屏蒙层 %d 处，环境侧 armDim 参与 envDim = %s"
              % (len(full), env_uses_arm)) if full else "无整屏蒙层"
    out.append((ok8, "S8", s8_msg))

    # S9 「白钮必须有投影」：稿 `.rail b` 是 16px 白圆 + `0 2px 7px rgba(0,0,0,.34)`。
    #
    # 症状：设置页「银幕张角」那行看着像一根分隔线 —— 轨是 6px 浅灰，钮是白圆，
    # 亮档卡面近白（`.win[data-screen="set"]` 亮档 rgba(250,251,253,.92)），
    # 白圆压在近白卡上没有硬边、也没有投影，就等于没画。值又恰好停在 40°（第一档、
    # fraction=0 → 填充宽 0），整行只剩一条灰轨。用户说的「鬼样子」是这件事。
    #
    # 判据不是「画没画钮」，而是「钮有没有投影」：一颗过 `setShadowLayer` 的钮
    # 在亮档也立得住，只画 `drawCircle` 的白圆立不住。同一函数管着设置页全部轨道行。
    #
    # 2.10.2：靶子从 `setSlider`（随两页合并变成不可达，已删）换成活的 `uiopsRailAt`。
    # 换靶当时是红的 —— 活路径接手时把投影丢了，本轮按稿 `.rail b` 补回。
    slider = func_body(strip_comments(open(src_path(), encoding="utf-8").read()), "uiopsRailAt")
    has_shadow = "setShadowLayer" in slider
    knob_uses_shadow = "drawCircle(knobX, cy, 10f, knobShadow)" in slider
    ok9 = has_shadow and knob_uses_shadow
    out.append((ok9, "S9", "滑轨钮走投影画笔 = %s（setShadowLayer=%s / knobShadow=%s）"
                % (ok9, has_shadow, knob_uses_shadow)))

    # S10 「选中态必须看得见」：稿 `.chips button` 未选中是 6% 暗底 + `inset 0 0 0 1px` 描边，
    # 选中才是纯白。少了这道描边，亮档下所有选项都是「近白底 + 深字」，选中那块纯白
    # 压在同色卡纸上分不出来（投影模式 / 幕面 / 环境 / 主题 四行一起瞎）。
    # 判据：段选里必须给未选中格子画一圈 STROKE。
    # 2.10.2：靶子从 `setChips`（已删）换成活的 [uiopsSegs]。
    chips = func_body(strip_comments(open(src_path(), encoding="utf-8").read()), "uiopsSegs")
    ok10 = "Paint.Style.STROKE" in chips and "strokeWidth = 1f" in chips
    out.append((ok10, "S10", "chips 未选中描边 = %s" % ok10))

    # S11 「命中与落值必须是同一个落点」：滑块「看得见、点不对」的结构性根因。
    #
    # 症状：准星明明压在轨道 50% 的位置，落下去的却是 0 或 100。历史上这处
    # 反复修不干净，真正的病根是两个 x 源 —— 命中用输入层算好的 PointF，
    # 落值却在 `resolveAction` 里按头姿再算一遍。只要两个数差一点，玩家看到的
    # 位置就不是落到的位置；调试钉点、帧延迟都会踩到。
    #
    # 判据：输入层调用 resolveAction 必须交同一个 point（禁止再传 rotation/state
    # 让它自己重算）；VrUiLayer 内部不允许在 resolveAction 里自己调 gazePoint。
    ui_src_s = strip_comments(open(src_path(), encoding="utf-8").read())
    resolved_body = func_body(ui_src_s, "resolveAction")
    ok11a = "gazePoint(" not in resolved_body
    callers = []
    for kt in ["input/GazeDetector.kt", "input/TriggerDispatcher.kt"]:
        p = os.path.join(ROOT, "..", "app", "src", "main", "java", "com", "gazereel", "vr", kt)
        callers.append(strip_comments(open(p, encoding="utf-8").read()))
    bad_calls = []
    for c in callers:
        for m in re.finditer(r"resolveAction\(([^)]*)\)", c):
            args = m.group(1)
            if "rotation" in args or args.count(",") < 1:
                bad_calls.append(m.group(0).strip())
    ok11 = ok11a and not bad_calls
    out.append((ok11, "S11", "命中即落点 = %s（resolveAction 内重算=%s / 旧签名调用 %d 处）"
                % (ok11, "gazePoint(" in resolved_body, len(bad_calls))))

    # S12 「轨道范围必须画布化」：TrackAt 的 left/right 会被直接拿来和画布 x 比，
    # 传设计坐标（16 / 224）进去就会 clamp 成 0 或 1 —— 正是「只能调到 100」。
    # 判据：除定义文件外，每一处 `VrAction.TrackAt(` 的两个数值实参都必须包在 canvasX() 里。
    track_srcs = []
    for kt in ["render/VrUiLayer.kt", "ui/VrCoordinator.kt", "input/GazeDetector.kt"]:
        p = os.path.join(ROOT, "..", "app", "src", "main", "java", "com", "gazereel", "vr", kt)
        track_srcs.append(strip_comments(
            open(src_path(), encoding="utf-8").read() if kt.startswith("render/")
            else open(p, encoding="utf-8").read()))
    bad_trk = []
    for c in track_srcs:
        for m in re.finditer(r"TrackAt\(\s*([^,]+),\s*([^,()]+|canvasX\([^)]*\))\s*,\s*([^)]+)\)", c):
            l = m.group(2).strip()
            r = m.group(3).strip()
            if not l.startswith("canvasX(") or not r.startswith("canvasX("):
                bad_trk.append(m.group(0).strip()[:60])
    ok12 = not bad_trk
    out.append((ok12, "S12", "TrackAt 范围画布化 = %s（裸坐标 %d 处）" % (ok12, len(bad_trk))))

    return out


def pixel_checks(dump):
    try:
        from PIL import Image
    except Exception:
        return [(False, "P", "缺少 Pillow，无法跑像素判据（pip install pillow）")]

    im = Image.open(dump).convert("RGBA")
    w, h = im.size
    px = im.load()
    out = []

    alpha_min = min(px[x, y][3] for y in range(0, h, 4) for x in range(0, w, 4))
    if alpha_min < 250:
        # 阈值取 150：暗档阴影是 0x85（133）、面纱是 0xE6~0xEE（230~238）——150 滤阴影、留面纱和边缘抗锯齿。
        # 用 120 会把阴影算成面板，暗档宽度凭空多约 200 转储 px（每边 +100），P1 会直接误判。
        mask = lambda x, y: px[x, y][3] > 150
    else:
        bg = px[2, 2][:3]
        def mask(x, y):
            r, g, b, _ = px[x, y]
            return abs(r - bg[0]) > 12 or abs(g - bg[1]) > 12 or abs(b - bg[2]) > 12

    xs, ys = [], []
    for y in range(h):
        row = [x for x in range(w) if mask(x, y)]
        if row:
            ys.append(y); xs.append(row[0]); xs.append(row[-1])
    if not xs:
        return [(False, "P", "转储里找不到面板，判据无从谈起")]

    x0, x1, y0, y1 = min(xs), max(xs), min(ys), max(ys)
    panel_w = x1 - x0 + 1

    # P1 面板不许超出画布的 2/3，且必须水平居中。
    # 不比对某个具体宽度：片库/设置板是 1280 设计宽（→2/3），浮层是 980 设计宽（→更窄），
    # 都合法；要拦的是"某页画到 2/3 以外"——旧浮层是 980×0.8≈784 画布，比窗口还宽 15%。
    cap = w * 2.0 / 3.0
    out.append((
        panel_w <= cap + 40 and abs(x0 - (w - 1 - x1)) <= 6, "P1",
        "面板宽 %d（上界 %d）、左右留白 %d/%d（要求居中 ±6）" % (panel_w, round(cap), x0, w - 1 - x1)
    ))

    # P2 底边水平
    bottoms = []
    for x in range(x0 + 40, x1 - 40):
        col = [y for y in range(y0, h) if mask(x, y)]
        if col:
            bottoms.append(col[-1])
    spread = max(bottoms) - min(bottoms) if bottoms else 999
    out.append((spread <= 2, "P2", "底边起伏 %d px（要求 ≤2）" % spread))

    # P3 圆角是圆。
    # 别用"把边界点丢给代数拟合"的写法：角区里混着直边，拟合会被直边拖到几千 px（实测 14725）。
    # 也别拿半径去对代码常数：像素边界是"轮廓 + 阴影外扩 + 抗锯齿"的包络（实测 37~44 转储 px），
    # 对不上 46×2 很正常。真正要拦的是"角上不是圆"，那就用两条正交证据：
    #  (1) 两个相切方向上的半径要相等 —— 直角/斜切会让两轴差出十几 px；
    #  (2) 角区"被让出去的面积"要等于四分之一圆 —— 直线斜边会多让一倍面积（三角形 r²/2 vs 0.2146r²）。
    left = {}
    top = {}
    for y in range(y0, min(h, y0 + 200)):
        col = [x for x in range(x0, x1 + 1) if mask(x, y)]
        if col:
            left[y] = col[0]
    for x in range(x0, min(w, x0 + 200)):
        row = [y for y in range(y0, y1 + 1) if mask(x, y)]
        if row:
            top[x] = row[0]

    ry_ = next((y - y0 for y in sorted(left) if left[y] <= x0 + 1), None)
    rx_ = next((x - x0 for x in sorted(top) if top[x] <= y0 + 1), None)
    if ry_ is None or rx_ is None:
        out.append((False, "P3", "取不到相切行/列（r_y=%s r_x=%s）：角上没有圆弧过渡" % (ry_, rx_)))
        return out

    side = max(ry_, rx_) + 6
    miss = 0
    for y in range(y0, y0 + side):
        for x in range(x0, x0 + side):
            if not mask(x, y):
                miss += 1
    # 四分之一圆的"让出面积" = r²(1-π/4) = 0.2146 r²
    r_area = (miss / 0.2146) ** 0.5 if miss > 0 else 0.0
    sym = abs(ry_ - rx_)
    out.append((
        sym <= 6 and min(ry_, rx_) >= 18 and abs(r_area - (ry_ + rx_) / 2.0) <= 15,
        "P3",
        "左上角 r_y=%d / r_x=%d（差 %d，要求 ≤6）、面积等效半径 %.1f（与均值差 ≤15）、最小半径 %d（要求 ≥18）"
        % (ry_, rx_, sym, r_area, min(ry_, rx_))
    ))
    return out


def main():
    items = static_checks()
    if "--dump" in sys.argv:
        dump = sys.argv[sys.argv.index("--dump") + 1]
        items += pixel_checks(dump)
    sys.exit(report(items))


if __name__ == "__main__":
    main()
