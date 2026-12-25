#!/usr/bin/env python3
"""V2.5 主题 + 手势分开关校验。

判据（全部从源码/资源抓，不手写实现细节）：
  1) attrs.xml 定义 14 个 gr_* 颜色令牌
  2) 三套主题（青/琥珀/靛蓝）都给出全部令牌，一个不少
  3) 布局与 drawable 里不再直接引用 setup_ 前缀颜色（busy/err 是状态语义，放行）
  4) 手机端与日志页都在 setContentView 之前套主题，切换后 recreate
  5) 设置对话框有主题三选一 + 三个手势开关 + 播放参数入口
  6) 手势识别器分别读三个开关，工程里不再有 gesturesEnabled 总闸
  7) 设置仓库写三个 key，并保留旧 `gestures` 的迁移读取
  8) VR 设置第 3 页存在，且界面大小 / 步长 / 倒计时都有调节分支
"""

import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
RES = ROOT / "app/src/main/res"
JAVA = ROOT / "app/src/main/java/com/gazereel/vr"

ATTRS = RES / "values/attrs.xml"
THEMES = RES / "values/themes.xml"
STRINGS = RES / "values/strings.xml"
DIALOG = RES / "layout/dialog_settings.xml"
STORE = JAVA / "ui/ThemeStore.kt"
SETUP = JAVA / "ui/SetupActivity.kt"
LOG = JAVA / "ui/LogActivity.kt"
GESTURE = JAVA / "input/GestureRecognizer.kt"
REPO = JAVA / "input/SettingsRepository.kt"
UI = JAVA / "render/VrUiLayer.kt"
COORD = JAVA / "ui/VrCoordinator.kt"

TOKENS = [
    "gr_bg", "gr_card", "gr_field", "gr_deep", "gr_text", "gr_muted",
    "gr_border", "gr_accent", "gr_surface", "gr_icon_tile", "gr_icon_edge",
    "gr_chip_fill", "gr_chip_edge", "gr_divider", "gr_busy", "gr_err",
]
DARK_STYLES = ["Theme.GazeReel", "Theme.GazeReel.Amber", "Theme.GazeReel.Indigo"]
# 2.7.0：浅色皮肤跟随系统。只有一套（稿里 `.scr.light` 也只给一组令牌）。
LIGHT_STYLE = "Theme.GazeReel.Light"
STATUS_COLORS = {"setup_busy", "setup_err"}

checks = 0
fails = []


def ok(cond, message):
    global checks
    checks += 1
    if not cond:
        fails.append(message)


def text(path):
    return path.read_text(encoding="utf-8")


attrs = text(ATTRS)
themes = text(THEMES)
for token in TOKENS:
    ok(f'name="{token}"' in attrs, f"attrs.xml 缺 {token}")

for style in DARK_STYLES + [LIGHT_STYLE]:
    ok(f'name="{style}"' in themes, f"themes.xml 缺样式 {style}")

# 每套主题块里都要有全部令牌
blocks = {}
for name in DARK_STYLES + [LIGHT_STYLE]:
    m = re.search(
        r'<style name="' + re.escape(name) + r'"[^>]*>(.*?)</style>', themes, re.S
    )
    blocks[name] = m.group(1) if m else ""
for name, body in blocks.items():
    for token in TOKENS:
        ok(f'name="{token}"' in body, f"{name} 未给 {token} 赋值")

# 浅色不是暗色的复制：底色必须真的亮、文字必须真的暗，否则「跟随系统」只是换了个名字
def color_of(body, token):
    m = re.search(r'name="' + token + r'">#([0-9A-Fa-f]{8})<', body)
    return int(m.group(1)[2:], 16) if m else None


def luma(rgb):
    r, g, b = (rgb >> 16) & 255, (rgb >> 8) & 255, rgb & 255
    return 0.2126 * r + 0.7152 * g + 0.0722 * b


light = blocks.get(LIGHT_STYLE, "")
if light:
    lbg, ltext, laccent = (color_of(light, "gr_bg"), color_of(light, "gr_text"),
                           color_of(light, "gr_accent"))
    ok(lbg is not None and luma(lbg) > 200, "浅色底不够亮（稿是 #F4F6F9）")
    ok(ltext is not None and luma(ltext) < 60, "浅色文字不够暗（稿是 #101B28）")
    # 强调色要在白底上可读：稿把暗场那支青换成了 #0B7285
    ok(laccent is not None and luma(laccent) < 110, "浅色强调色太亮，白底上看不见")
    ok(color_of(light, "gr_deep") == 0xFFFFFF, "浅色 gr_deep 应为白（压在强调色上的文字）")

# 布局 / drawable 不得再直接引用旧颜色
for path in sorted(list(RES.rglob("*.xml"))):
    if path.parent.name == "values":
        continue
    for color in re.findall(r"@color/(setup_\w+)", text(path)):
        ok(color in STATUS_COLORS, f"{path.name} 仍直接引用 @color/{color}")

# 主题应用顺序与切换重绘
setup = text(SETUP)
ok("ThemeStore.apply(this)" in setup, "SetupActivity 未套主题")
ok(
    setup.index("ThemeStore.apply(this)") < setup.index("setContentView(binding.root)"),
    "SetupActivity 主题晚于 setContentView",
)
# rc6：换主题不再重建 Activity（窗口不拆，只换内容）。
ok("recreate()" not in setup, "SetupActivity 又在重建 Activity 换主题")
ok("ThemeStore.apply(this)" in text(LOG), "LogActivity 未套主题")
ok("recreate()" not in text(LOG), "LogActivity 不应自己重建")

# 2.7.0：手机端明暗跟随系统（用户定的是跟随，不是再加一个开关）
store = text(STORE)
ok("UI_MODE_NIGHT_MASK" in store, "ThemeStore 没读系统深浅色，浅色皮肤永远不会生效")
ok("Theme_GazeReel_Light" in store, "ThemeStore 没把浅色样式接上")
ok("ThemeStore.dialogStyleOf(this)" in setup,
   "弹层没跟着明暗走：浅色卡上套暗色 Material 弹层会浮出浅灰线")
ok("R.style.SetupDialog" not in setup, "还有地方直接用暗色弹层样式")
# 状态色必须走令牌，写死 @color/setup_err 的话浅色下是白底浅粉，读不清
ok("gr_err" in setup and "gr_busy" in setup, "状态色没走 gr_err / gr_busy 令牌")
store = text(STORE)
for tid in ["CYAN", "AMBER", "INDIGO"]:
    ok(f'const val {tid}' in store, f"ThemeStore 缺 {tid}")
ok("Theme_GazeReel_Amber" in store and "Theme_GazeReel_Indigo" in store, "ThemeStore 样式映射不全")
ok("resolveAttribute" in store, "grColor 未走主题解析")

# 设置对话框控件
dialog = text(DIALOG)
# 2026-12-21：亮度/音量改连续档后「只留轨道、不配 ± 按钮」（稿 O，XML 里有同样一行注释），
# 判据原来钉的 brightnessMinus/Plus、volumeMinus/Plus 已不存在，改为要求轨道 + 数值两个控件。
# 2026-12-26（2.10.5）：手机页亮度整块删除（用户：「亮度设置可以直接删掉，因为没什么用」），
# 只剩音量一组；同时钉「亮度控件不许回来」，否则下一轮又会有人补一根只作用于对话框窗口的滑杆。
for view_id in [
    "gestureShake", "gestureNod", "gestureConfirm",
    "volumeSlider", "volumeValue",
    "playSubtitles", "playAutoNext", "playAutoFade", "playCursor",
    "playWakeZone", "playLockView",
]:
    ok(f'@+id/{view_id}"' in dialog, f"dialog_settings 缺 {view_id}")
ok("@+id/brightnessMinus" not in dialog and "@+id/volumeMinus" not in dialog,
   "dialog_settings 又把 ± 按钮加回来了（稿 O：连续值只留轨道）")
ok("@+id/brightnessSlider" not in dialog and "@+id/brightnessValue" not in dialog
   and "@+id/brightnessFollow" not in dialog,
   "dialog_settings 又把手机页亮度控件加回来了（2.10.5：手机页不设亮度）")

# 强调色卡 2.7.0-rc4 起由代码按 ThemeStore.ids 生成：布局只留容器，
# 不再钉三个 themeCyan/Amber/Indigo 的 id（钉 id 会把「几支强调色」写死在判据里）。
ok('@+id/themeCards"' in dialog, "dialog_settings 缺 themeCards 容器")
ok("themeCyan" not in dialog and "themeAmber" not in dialog,
   "dialog_settings 还留着旧的三选一固定 id")
ok("buildThemeSwatches" in setup, "SetupActivity 没有按主题表生成强调色标")
ok("ThemeStore.ids.forEach" in setup, "强调色标没有按 ThemeStore.ids 遍历（会漏掉中性）")
# 明暗三选（跟随系统 / 浅色 / 深色）：上一版把「手动切明暗」写成了只读一行，
# 于是判据也要认三档，否则这类回退不会被拦住。
for key in ["LOOK_SYSTEM", "phoneLooks", "ofPhoneLook", "setPhoneLook"]:
    ok(key in store, f"ThemeStore 缺手机端明暗档 {key}")
ok("ThemeStore.phoneLooks.forEach" in setup, "外观页没有按三档渲染明暗")
ok("swapTheme" in setup, "换主题没有走统一出口（会闪）")
# rc6：换主题不再拆窗口。判据是「窗口活着、只换内容」，回退到 recreate 必须变成红。
ok("reuse.setContentView" in setup, "换主题仍在拆设置窗口（必然闪一帧底页）")
ok("recreate()" not in setup, "换主题还在重建 Activity（会闪且泄漏 DecorView）")
ok("showSettings(page, reuse = dialog)" in setup, "换主题没有把同一窗口的内容换掉")
for tid in ["VISION", "CYAN", "AMBER", "INDIGO"]:
    ok(f"val {tid}" in store, f"ThemeStore.ids 缺 {tid}")
for s in [
    "settings_theme_title", "settings_theme_vision", "settings_theme_cyan",
    "settings_theme_amber", "settings_theme_indigo", "settings_gesture_shake",
    "settings_look", "settings_look_system", "settings_look_light", "settings_look_dark",
    "settings_gesture_nod", "settings_gesture_confirm", "settings_play_title",
]:
    ok(f'name="{s}"' in text(STRINGS), f"strings.xml 缺 {s}")

# 手势：三个开关，没有总闸
gesture = text(GESTURE)
ok("shakePage" in gesture and "nodPlay" in gesture and "nodConfirmFormat" in gesture, "手势识别未读三开关")
ok("gesturesEnabled" not in gesture, "手势识别仍读总闸")
repo = text(REPO)
for key in ["gesture_shake_page", "gesture_nod_play", "gesture_nod_confirm"]:
    ok(key in repo, f"SettingsRepository 缺 {key}")
ok('remove("gestures")' in repo, "旧总闸未清理")
ok("legacyGestures()" in repo, "旧总闸未参与迁移")

for path in list(JAVA.rglob("*.kt")):
    ok("gesturesEnabled" not in text(path), f"{path.name} 仍在用 gesturesEnabled")

# VR 第 3 页（2.5.2-alpha18 起设置改成「左侧栏分组 + settingsFrame」骨架，
# 页函数也随之改名 sheetXxxPage → settingsXxxPage，页码分派仍写在 drawSettings 的 when 里，
# 所以这里认「2 -> settingsGesturePage(state)」这条分派，不再认字面量比较）
ui = text(UI)
# 2026-12-25（2.9.3）重定基线：设置拆成四页 —— 值项（画面与环境 / 界面与操作）
# 与手势（手势与光标）分家，因为「单击 / 双击」的四枚候选在双栏 466 里放不下 28 号字，
# 只能降字号，用户点的「字号分配不合理、界面很挤」就是这条。
# 判据按当前分派核：四页都要在 when 里，且页码先 clamp（旧会话的 settingsPage 不至于落到 else）。
four_pages = all(s in ui for s in (
    "1 -> settingsScreenPage(state)",
    "2 -> settingsUiPage(state)",
    "3 -> settingsHandPage(state)",
    "else -> settingsHomePage(state)",
))
ok(four_pages, "VrUiLayer 设置分派不是四页（播放 / 画面 / 外观 / 手势）")
ok("state.settingsPage.coerceIn(0, 3)" in ui, "设置页码没有 clamp 到 0..3")
# 2.5.2-alpha18：点头播放/暂停、点头确认建议格式两张卡已并入第 1 页开关组（用户要求做减法），
# 卡片文案随之消失；它们作为设置键仍在 VrCoordinator 里有分支，判据改在后面按 key 认。
for card in ['"界面大小"', '"快退 / 快进步长"', '"复位倒计时"', '"摇头翻页"']:
    ok(card in ui, f"VR 第 3 页缺卡片 {card}")
for action in ['Adjust("uiScale"', 'Adjust("seekStep"', 'Adjust("alignCount"']:
    ok(action in ui, f"VR 第 3 页缺动作 {action}")
coord = text(COORD)
for key in ['"uiScale"', '"seekStep"', '"alignCount"', '"shakePage"', '"nodPlay"', '"nodConfirmFormat"']:
    ok(key in coord, f"VrCoordinator 缺 {key} 分支")
ok(coord.count("settingsPage = 0") >= 2, "打开/关闭设置没有把页码归零")

print(f"主题与手势断言：{checks - len(fails)} / {checks} 通过")
if fails:
    for f in fails:
        print("FAIL", f)
    sys.exit(1)
print("PASS 主题三套 / 手势三开关 / 双端设置一致")
