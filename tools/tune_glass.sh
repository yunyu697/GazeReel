#!/usr/bin/env bash
# 真机定档：改玻璃的四个观感变量，app 0.7 秒内自己变 —— 不用重装、不用摘盒。
#
# 为什么值得有它：面板透光率、浮层透光率、整面提亮、模糊步长这四项只能在真机 PPD
# 下由人眼定，模拟器（SwiftShader、x86 软件光栅）上定出来的值换个屏幕就变味。
# 没有这条通道，每调一格要「改常量 → 编译 1.5 分钟 → 装 → 戴盒 → 摘盒」，一轮两分钟起。
#
# 只有 debug 包认这四个键（按 debuggable 判断），release 包恒用代码里的定稿值。
#
# 用法：
#   bash tools/tune_glass.sh                       # 看当前值（覆盖值 + 定稿值）
#   bash tools/tune_glass.sh veil C0202025         # 面板 veil，8 位十六进制 ARGB
#   bash tools/tune_glass.sh float E8              # 浮层不透明度，2 位十六进制（00–FF）
#   bash tools/tune_glass.sh lift 10FFFFFF         # 整面提亮，8 位十六进制 ARGB
#   bash tools/tune_glass.sh step 0.45             # 模糊步长，采样窗口的倍数（0.02–0.60）
#   bash tools/tune_glass.sh reset                 # 四项全部恢复定稿值
#
# 环境变量：ADB / SERIAL
#
# ⚠️ 覆盖值存在系统的 settings 库里，**重启 app 也还在**。定完档必须 reset 一次，
#    否则下次装了新包还带着旧值，会看不出自己改的常量到底有没有生效。
#
# 定档顺序：先把 step 拉到 0.45–0.50 直到背后结构消失，再用 veil 在 C0/D4 之间配平，
# 最后单独调 float —— 浮层压在视线正中，永远要比面板更实（定稿 E8 = 13% 透光，
# 面板 C0 = 25%）。
#
# 常用几组（面板 80x46dp，alpha 越高越不透）：
#   veil B0202025   → 透光 31%，模糊够硬时也只是「更亮一点」，先动 step 别动这个
#   veil C0202025   → 透光 25%，当前定稿（配 step 0.45）
#   veil D4202025   → 透光 16%，暗场景里最稳，但玻璃感只剩一圈边
#   float F5        → 透光 4%，等于没接背板（旧值，别用）
#   float E8        → 透光 13%，当前定稿
#   float DC       → 透光 16%，画面特别亮时保白字用
set -uo pipefail

cd "$(dirname "$0")/.." || exit 1

PKG=com.gazereel.vr
ADB=${ADB:-adb}
SERIAL=${SERIAL:-}

# 与代码里的定稿值一一对应（render/VrTheme.kt、render/VisionShape.kt、render/GlassBackdrop.kt）
DEFAULT_VEIL=C0202025
DEFAULT_FLOAT=E8
DEFAULT_LIFT=10FFFFFF
DEFAULT_STEP=0.45

key_of() {
  case "$1" in
    veil) echo gazereel_glass_veil ;;
    float) echo gazereel_glass_float ;;
    lift) echo gazereel_glass_lift ;;
    step) echo gazereel_glass_step ;;
    *) return 1 ;;
  esac
}

adb_() {
  if [ -n "$SERIAL" ]; then "$ADB" -s "$SERIAL" "$@"; else "$ADB" "$@"; fi
}

show_one() {
  local name=$1 key=$2 def=$3
  local v
  v=$(adb_ shell settings get global "$key" 2>/dev/null | tr -d '\r')
  case "$v" in
    "" | "null") printf '  %-5s %s  （定稿值）\n' "$name" "$def" ;;
    *) printf '  %-5s %s  ← 覆盖中，定稿值 %s\n' "$name" "$v" "$def" ;;
  esac
}

if ! adb_ get-state >/dev/null 2>&1; then
  echo "没有设备（adb get-state 失败）。接上真机、授权 USB 调试再跑。" >&2
  exit 1
fi

cmd=${1:-show}
case "$cmd" in
  show | "")
    echo "玻璃定档（$PKG）："
    show_one veil gazereel_glass_veil "$DEFAULT_VEIL"
    show_one float gazereel_glass_float "$DEFAULT_FLOAT"
    show_one lift gazereel_glass_lift "$DEFAULT_LIFT"
    show_one step gazereel_glass_step "$DEFAULT_STEP"
    echo
    echo "改法：bash tools/tune_glass.sh veil C0202025 / float E8 / step 0.45   （定完档记得 reset）"
    ;;
  reset)
    for n in veil float lift step; do adb_ shell settings delete global "$(key_of "$n")" >/dev/null; done
    echo "已恢复定稿值：veil=$DEFAULT_VEIL float=$DEFAULT_FLOAT lift=$DEFAULT_LIFT step=$DEFAULT_STEP"
    echo "app 会在 0.7 秒内自己变（若没变，确认前台是 debug 包、且在看播放页）。"
    ;;
  veil | float | lift | step)
    val=${2:-}
    if [ -z "$val" ]; then
      echo "用法：bash tools/tune_glass.sh $cmd <值>" >&2
      exit 2
    fi
    if [ "$cmd" = step ]; then
      # 只做最粗的范围检查，真正的合法性由 app 侧 GlassTune 判（非法值回落定稿值）
      awk -v v="$val" 'BEGIN{ if (v+0 < 0.02 || v+0 > 0.60) exit 1 }' || {
        echo "step 要在 0.02–0.60 之间（采样窗口的倍数），收到：$val" >&2
        exit 2
      }
    elif [ "$cmd" = float ]; then
      val=$(echo "$val" | tr -d ' #' | sed 's/^0[xX]//' | tr '[:lower:]' '[:upper:]')
      case "$val" in
        [0-9A-F] | [0-9A-F][0-9A-F]) ;;
        *)
          echo "float 要 2 位十六进制不透明度（如 E8），收到：$val" >&2
          exit 2
          ;;
      esac
    else
      val=$(echo "$val" | tr -d ' #' | sed 's/^0[xX]//' | tr '[:lower:]' '[:upper:]')
      case "$val" in
        [0-9A-F][0-9A-F][0-9A-F][0-9A-F][0-9A-F][0-9A-F][0-9A-F][0-9A-F]) ;;
        *)
          echo "$cmd 要 8 位十六进制 ARGB（如 C0202025），收到：$val" >&2
          exit 2
          ;;
      esac
    fi
    adb_ shell settings put global "$(key_of "$cmd")" "$val" >/dev/null
    echo "$cmd = $val   （约 0.7 秒后生效；reset 可恢复）"
    ;;
  -h | --help | help)
    sed -n '2,34p' "$0" | sed 's/^# \{0,1\}//'
    ;;
  *)
    echo "不认识的命令：$cmd" >&2
    echo "可用：show | veil <ARGB> | float <AA> | lift <ARGB> | step <倍数> | reset" >&2
    exit 2
    ;;
esac
