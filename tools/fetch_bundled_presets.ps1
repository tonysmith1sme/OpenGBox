# Fetch bundled presets (microG) into the core module's assets.
#
# Why: the final APK must SHIP microG itself, so it can be used on devices where
# installing external APKs is blocked (e.g. HarmonyOS NEXT running Android apps
# through Zhuoyitong).
#
# Usage:
#   powershell -NoProfile -ExecutionPolicy Bypass -File tools\fetch_bundled_presets.ps1
#   powershell -NoProfile -ExecutionPolicy Bypass -File tools\fetch_bundled_presets.ps1 -Force
#
# Outputs:
#   OpenGBox-app\core\src\main\assets\preset\<assetName>.apk   (gitignored)
#   OpenGBox-app\core\src\main\assets\preset\index.json        (read at runtime)
#
# NOTE: keep this file ASCII-only: Windows PowerShell 5.1 reads BOM-less files as ANSI.

param(
    [switch]$Force
)

$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'

$root = Split-Path -Parent $PSScriptRoot
$lockPath = Join-Path $PSScriptRoot 'preset.lock.json'
$assetDir = Join-Path $root 'OpenGBox-app\core\src\main\assets\preset'
$cacheDir = Join-Path $root 'vendor\microg'

New-Item -ItemType Directory -Force -Path $assetDir | Out-Null
New-Item -ItemType Directory -Force -Path $cacheDir | Out-Null

$lock = Get-Content $lockPath -Raw -Encoding utf8 | ConvertFrom-Json
Write-Host ("lock: {0}  entries={1}" -f $lock.releaseTag, $lock.entries.Count)

foreach ($e in $lock.entries) {
    $target = Join-Path $assetDir $e.assetName
    $cacheFile = Join-Path $cacheDir $e.assetName

    $needsCopy = $Force -or -not (Test-Path $target)
    if ($needsCopy) {
        if ($Force -or -not (Test-Path $cacheFile)) {
            Write-Host ("download {0} ..." -f $e.assetName)
            Invoke-WebRequest -UseBasicParsing -Uri $e.downloadUrl -Headers @{ 'User-Agent' = 'OpenGBox' } -OutFile $cacheFile -TimeoutSec 900
        }
        else {
            Write-Host ("reuse cache {0}" -f $e.assetName)
        }

        $hash = (Get-FileHash $cacheFile -Algorithm SHA256).Hash.ToLower()
        if ($hash -ne $e.sha256) {
            Remove-Item $cacheFile -Force
            throw ("sha256 mismatch: {0}`n  expected {1}`n  actual   {2}" -f $e.assetName, $e.sha256, $hash)
        }
        $len = (Get-Item $cacheFile).Length
        if ($e.size -gt 0 -and $len -ne $e.size) {
            throw ("size mismatch: {0} {1} != {2}" -f $e.assetName, $len, $e.size)
        }
        Copy-Item $cacheFile $target -Force
        Write-Host ("  OK -> assets ({0} MB)" -f [math]::Round($len / 1MB, 1))
    }
    else {
        $hash = (Get-FileHash $target -Algorithm SHA256).Hash.ToLower()
        if ($hash -ne $e.sha256) {
            throw ("asset checksum failed: {0} (use -Force)" -f $e.assetName)
        }
        Write-Host ("  = present, checksum ok: {0}" -f $e.assetName)
    }
}

$entries = @()
foreach ($e in $lock.entries) {
    $entries += [ordered]@{
        id          = $e.id
        packageName = $e.packageName
        displayName = $e.displayName
        description = $e.description
        fileName    = $e.assetName
        versionName = $e.versionName
        versionCode = $e.versionCode
        sha256      = $e.sha256
        size        = $e.size
        required    = $e.required
    }
}

$index = [ordered]@{
    schema      = 1
    releaseTag  = $lock.releaseTag
    generatedAt = (Get-Date).ToString('yyyy-MM-ddTHH:mm:ssK')
    entries     = $entries
}

$indexPath = Join-Path $assetDir 'index.json'
$json = $index | ConvertTo-Json -Depth 6
[System.IO.File]::WriteAllText($indexPath, $json, (New-Object System.Text.UTF8Encoding($false)))
Write-Host ("wrote {0}" -f $indexPath)

$total = (Get-ChildItem $assetDir -Filter *.apk | Measure-Object -Sum Length).Sum
Write-Host ("assets total {0} MB" -f [math]::Round($total / 1MB, 1))
