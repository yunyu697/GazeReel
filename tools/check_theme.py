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
    "gr_chip_fill", "gr_chip_edge", "gr_divider",
]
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

for style in ["Theme.GazeReel", "Theme.GazeReel.Amber", "Theme.GazeReel.Indigo"]:
    ok(f'name="{style}"' in themes, f"themes.xml 缺样式 {style}")

# 每套主题块里都要有全部令牌
blocks = {}
for name in ["Theme.GazeReel", "Theme.GazeReel.Amber", "Theme.GazeReel.Indigo"]:
    m = re.search(
        r'<style name="' + re.escape(name) + r'"[^>]*>(.*?)</style>', themes, re.S
    )
    blocks[name] = m.group(1) if m else ""
for name, body in blocks.items():
    for token in TOKENS:
        ok(f'name="{token}"' in body, f"{name} 未给 {token} 赋值")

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
ok("recreate()" in setup, "SetupActivity 换主题后没有重建")
ok("ThemeStore.apply(this)" in text(LOG), "LogActivity 未套主题")
ok("recreate()" not in text(LOG), "LogActivity 不应自己重建")
store = text(STORE)
for tid in ["CYAN", "AMBER", "INDIGO"]:
    ok(f'const val {tid}' in store, f"ThemeStore 缺 {tid}")
ok("Theme_GazeReel_Amber" in store and "Theme_GazeReel_Indigo" in store, "ThemeStore 样式映射不全")
ok("resolveAttribute" in store, "grColor 未走主题解析")

# 设置对话框控件
dialog = text(DIALOG)
for view_id in [
    "themeCyan", "themeAmber", "themeIndigo",
    "gestureShake", "gestureNod", "gestureConfirm",
    "brightnessMinus", "brightnessPlus", "volumeMinus", "volumePlus",
    "playSubtitles", "playAutoNext", "playAutoFade", "playCursor",
    "playWakeZone", "playLockView",
]:
    ok(f'@+id/{view_id}"' in dialog, f"dialog_settings 缺 {view_id}")
for s in [
    "settings_theme_title", "settings_theme_cyan", "settings_theme_amber",
    "settings_theme_indigo", "settings_gesture_shake", "settings_gesture_nod",
    "settings_gesture_confirm", "settings_play_title",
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
ok("2 -> settingsGesturePage(state)" in ui, "VrUiLayer 缺设置第 3 页")
# 2.5.2-alpha18：点头播放/暂停、点头确认建议格式两张卡已并入第 1 页开关组（用户要求做减法），
# 卡片文案随之消失；它们作为设置键仍在 VrCoordinator 里有分支，判据改在后面按 key 认。
for card in ['"界面大小"', '"快退 / 快进步长"', '"重定倒计时"', '"摇头翻页"']:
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
