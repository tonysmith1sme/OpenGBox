# OpenGBox 真机验收脚本（一条命令跑完）
#
# 用法：
#   powershell -NoProfile -ExecutionPolicy Bypass -File tools\device_verify.ps1
#   powershell -NoProfile -ExecutionPolicy Bypass -File tools\device_verify.ps1 -Apk app\build\outputs\apk\debug\app-debug.apk -Pkg com.example.guest
#
# 输出：.verify\<时间戳>\ 下的 logcat.txt / report.txt / dumpsys.txt
#
# 判定依据是**日志标记**（引擎里真实打的），不是“看起来没崩”：
#   - "system taps:"                 → 系统服务观察层挂载结果
#   - "观察层已挂载：<service>"      → 每个服务的挂载
#   - "slot service bound:"          → 槽位进程被 binder 叫起
#   - "instrumentation.newActivity:" → ActivityThread 托管（开关打开时）
#   - "provider 初始化："            → guest Provider 接管结果
#   - "<service> ← code="            → 观察层计数（有真实调用）

param(
    [string]$Apk = "OpenGBox-app\app\build\outputs\apk\debug\app-debug.apk",
    [string]$Pkg = "",                      # 可选：要启动的 guest 包名
    [string]$Tag = "OpenGBoxTrace",
    [int]$WaitSeconds = 12
)

$ErrorActionPreference = "Stop"
$root = Split-Path -Parent (Split-Path -Parent $MyInvocation.MyCommand.Path)
Set-Location $root

function Step($msg) { Write-Host "==> $msg" -ForegroundColor Cyan }

Step "检查设备"
$devices = (& adb devices) -split "`r?`n" | Where-Object { $_ -match "\sdevice$" }
if (-not $devices) { Write-Host "没有连接的设备（adb devices 为空）。插上手机并打开 USB 调试后重跑。" -ForegroundColor Red; exit 2 }
Write-Host ($devices -join "`n")

$stamp = Get-Date -Format "yyyyMMdd-HHmmss"
$out = Join-Path $root ".verify\$stamp"
New-Item -ItemType Directory -Force -Path $out | Out-Null
Write-Host "输出目录：$out"

Step "安装 APK"
if (-not (Test-Path $Apk)) { Write-Host "找不到 APK：$Apk（先跑 gradlew :app:assembleDebug）" -ForegroundColor Red; exit 3 }
& adb install -r $Apk | Tee-Object -FilePath (Join-Path $out "install.txt")

Step "清空日志并启动"
& adb logcat -c
$launch = if ($Pkg) { "am start -n $Pkg/com.tony.opengbox.ui.MainActivity" } else { "monkey -p com.tony.opengbox -c android.intent.category.LAUNCHER 1" }
& adb shell $launch | Tee-Object -FilePath (Join-Path $out "launch.txt")
Start-Sleep -Seconds $WaitSeconds

Step "收集日志"
& adb logcat -d | Select-String $Tag | Tee-Object -FilePath (Join-Path $out "logcat.txt") | Out-Null
& adb shell dumpsys activity processes | Select-String "opengbox" | Tee-Object -FilePath (Join-Path $out "dumpsys.txt") | Out-Null

Step "生成报告"
$log = Get-Content (Join-Path $out "logcat.txt") -Raw -ErrorAction SilentlyContinue
function Check($name, $pattern) {
    $hit = ($log -match $pattern)
    return [pscustomobject]@{ 项 = $name; 结果 = if ($hit) { "PASS" } else { "MISS" }; 命中 = if ($hit) { ($log | Select-String $pattern | Select-Object -First 1).Line.Trim() } else { "" } }
}

$rows = @()
$rows += Check "系统服务观察层安装" "system taps:"
$rows += Check "package 观察层挂载" "观察层已挂载：package"
$rows += Check "user 观察层挂载" "观察层已挂载：user"
$rows += Check "location 观察层挂载" "观察层已挂载：location"
$rows += Check "telephony 观察层挂载" "观察层已挂载：telephony"
$rows += Check "槽位进程被叫起" "slot service bound:"
$rows += Check "ActivityThread 托管替换" "instrumentation\.newActivity:"
$rows += Check "guest Provider 接管" "provider 初始化："
$rows += Check "观察层收到真实调用" "← code="
$rows += Check "结果回传链路" "onActivityResult："
$rows += Check "onNewIntent 复用" "onNewIntent："
$rows | Format-Table -AutoSize | Out-String | Tee-Object -FilePath (Join-Path $out "report.txt")
$rows | Format-Table -AutoSize

$fail = ($rows | Where-Object { $_.结果 -eq "MISS" }).Count
Write-Host ""
Write-Host "报告：$out\report.txt（MISS $fail 项）" -ForegroundColor $(if ($fail -eq 0) { "Green" } else { "Yellow" })
Write-Host "提示：ActivityThread 托管需要先在设置里打开开关，否则该项必然 MISS。"
