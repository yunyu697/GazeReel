# parity_shot.ps1 —— 一次构建、一次装机、一整套同视角对比原图。
#
# 为什么要有这个脚本：
#   2026-12-11 之前每次对比都是「手工打包 → 手工 adb → 手工找参数 → 手工上传」，
#   于是出现过：截了一个圆角当证据、用暗背景判 1px 边、复用别屏坐标、
#   拿上一次的旧包截图当本次证据。所有这些都不是"看错"，是**取证流程不可复用**。
#   把流程钉死成一条命令之后，每轮都必须出同样一组图，做不到就没法交付。
#
# 用法：
#   .\tools\parity_shot.ps1                      # 全页（lib + 设置四页）
#   .\tools\parity_shot.ps1 -Pages 1,2           # 只拍设置第 1、2 页
#   .\tools\parity_shot.ps1 -NoBuild             # 用现成 APK 重拍（改的是取证，不是代码）
#
# 产出：
#   output\parity\<版本>\lib.png, set0.png..set3.png
#   同名 *.dump.png（ui-dump，2048×1152，给 check_shell_edges.py 用）
#
# 口径（写死，不许在命令行临时改）：
#   · 原生分辨率整屏截图（2400×1080 双目），**必须能看到圆角外侧**
#   · 背景固定 env:3（用户自选全景）+ pano:0（起居厅，亮墙）—— 暗背景判不了 1~2px 边
#   · 每次 launch 后等 9s 再按**一次** ENTER（按两次会选准星下的海报开片）

param(
    [int[]]$Pages = @(0, 1, 2, 3),
    [switch]$NoBuild,
    [string]$Serial = "emulator-5554"
)

$ErrorActionPreference = "Stop"
$repo = Split-Path -Parent $PSScriptRoot
$adb = "C:\Users\Tyler Zhang\AppData\Local\Android\Sdk\platform-tools\adb.exe"
$env:JAVA_HOME = "C:\Program Files\Android\openjdk\jdk-21.0.8"

$version = (Select-String -Path (Join-Path $repo "version.properties") -Pattern "^version=").Line -replace "^version=", ""
$apk = Join-Path $repo "app\build\outputs\apk\debug\GazeReel-$version.apk"
$out = Join-Path $repo "output\parity\$version"
New-Item -ItemType Directory -Force -Path $out | Out-Null

if (-not $NoBuild) {
    Push-Location $repo
    & .\gradlew.bat :app:assembleDebug --console=plain -q
    Pop-Location
}
if (-not (Test-Path $apk)) { throw "APK 不存在：$apk" }

& $adb -s $Serial install -r $apk | Out-Null
Write-Output "已装 $version"

function Shot([string]$name) {
    & $adb -s $Serial shell "screencap -p /sdcard/$name.png"
    & $adb -s $Serial pull "/sdcard/$name.png" (Join-Path $out "$name.png") | Out-Null
    Write-Output "  $name.png"
}

function LaunchPage([string]$overlay) {
    & $adb -s $Serial shell "am force-stop com.gazereel.vr"
    & $adb -s $Serial shell "am start --user 0 -n com.gazereel.vr/com.gazereel.vr.ui.VrActivity --es gazereel.debug.overlay '$overlay'" | Out-Null
    Start-Sleep -Seconds 9
    & $adb -s $Serial shell "input keyevent 66"
    Start-Sleep -Seconds 4
}

LaunchPage "env:3,pano:0,lib:grid"
Shot "lib"

foreach ($p in $Pages) {
    LaunchPage "env:3,pano:0,settings:$p"
    Shot "set$p"
}

Write-Output "产出目录：$out"
Write-Output "四角判据：python tools/check_shell_edges.py <dump.png>"
