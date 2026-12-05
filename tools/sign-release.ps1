# Sign a release APK locally (Windows PowerShell).
#
# Why this exists: the release signing key lives ONLY on the maintainer's machine.
# CI (and this repo) never sees it -- CI builds `app-release-unsigned.apk`, the
# maintainer signs it here and uploads the signed APK to a GitHub Release.
#
# Usage:
#   powershell -NoProfile -ExecutionPolicy Bypass -File tools\sign-release.ps1 `
#       -Apk OpenGBox-app\app\build\outputs\apk\release\app-release-unsigned.apk `
#       -Keystore C:\keys\opengbox-release.jks -Alias opengbox
#
# Passwords are prompted for (SecureString) when not supplied. You can also pass
# -StorePassword / -KeyPassword explicitly, but that leaves them in shell history.
#
# Output:
#   <OutDir>\OpenGBox-<version>-release-signed.apk
#   <OutDir>\SHA256SUMS.txt          (upload both to the GitHub Release)
#
# NOTE: keep this file ASCII-only: Windows PowerShell 5.1 reads BOM-less files as ANSI.

param(
    [Parameter(Mandatory = $true)][string]$Apk,
    [Parameter(Mandatory = $true)][string]$Keystore,
    [Parameter(Mandatory = $true)][string]$Alias,
    [string]$StorePassword,
    [string]$KeyPassword,
    [string]$OutDir,
    [string]$SdkRoot = $env:ANDROID_SDK_ROOT
)

$ErrorActionPreference = 'Stop'

function Fail($message) {
    Write-Host "ERROR: $message" -ForegroundColor Red
    exit 1
}

# ---------------------------------------------------------------- inputs

if (-not (Test-Path -LiteralPath $Apk)) { Fail "APK not found: $Apk" }
if (-not (Test-Path -LiteralPath $Keystore)) { Fail "keystore not found: $Keystore" }

$Apk = (Resolve-Path -LiteralPath $Apk).Path
$Keystore = (Resolve-Path -LiteralPath $Keystore).Path
if (-not $OutDir) {
    $OutDir = Join-Path (Split-Path -Parent $Apk) 'signed'
}
New-Item -ItemType Directory -Force -Path $OutDir | Out-Null

# ---------------------------------------------------------------- tools

if (-not $SdkRoot) {
    foreach ($candidate in @("$env:LOCALAPPDATA\Android\Sdk", "D:\Android\Sdk", "C:\Android\Sdk")) {
        if (Test-Path -LiteralPath $candidate) { $SdkRoot = $candidate; break }
    }
}
if (-not $SdkRoot) { Fail "Android SDK not found; pass -SdkRoot or set ANDROID_SDK_ROOT" }

$buildTools = Get-ChildItem -Path (Join-Path $SdkRoot 'build-tools') -Directory -ErrorAction SilentlyContinue |
    Sort-Object { [version]($_.Name -replace '[^0-9.]', '') } -Descending |
    Select-Object -First 1
if (-not $buildTools) { Fail "no build-tools under $SdkRoot" }

$apksigner = Join-Path $buildTools.FullName 'apksigner.bat'
if (-not (Test-Path -LiteralPath $apksigner)) { $apksigner = Join-Path $buildTools.FullName 'apksigner' }
if (-not (Test-Path -LiteralPath $apksigner)) { Fail "apksigner not found in $($buildTools.FullName)" }

# apksigner is a Java tool: it needs a JDK. Find one if JAVA_HOME is unset.
if (-not $env:JAVA_HOME) {
    foreach ($candidate in @(
            (Join-Path $env:LOCALAPPDATA 'Programs\Android Studio\jbr'),
            'C:\Program Files\Android\Android Studio\jbr',
            'C:\Program Files\Java\jdk-17')) {
        if (Test-Path -LiteralPath (Join-Path $candidate 'bin\java.exe')) {
            $env:JAVA_HOME = $candidate
            break
        }
    }
    if (-not $env:JAVA_HOME) {
        $java = Get-Command java -ErrorAction SilentlyContinue
        if ($java) { $env:JAVA_HOME = Split-Path -Parent (Split-Path -Parent $java.Source) }
    }
}
if (-not $env:JAVA_HOME) {
    Fail "JAVA_HOME is not set and no JDK was found; install JDK 17 or set JAVA_HOME"
}

Write-Host "apksigner : $apksigner"
Write-Host "input APK : $Apk"
Write-Host "keystore  : $Keystore"

# ---------------------------------------------------------------- passwords

function Read-Secret([string]$prompt) {
    $secure = Read-Host -AsSecureString $prompt
    $bstr = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($secure)
    try { return [Runtime.InteropServices.Marshal]::PtrToStringBSTR($bstr) }
    finally { [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($bstr) }
}

if (-not $StorePassword) { $StorePassword = Read-Secret "Keystore password" }
if (-not $KeyPassword) {
    $KeyPassword = $StorePassword
}

# ---------------------------------------------------------------- sign

$baseName = [IO.Path]::GetFileNameWithoutExtension($Apk) -replace '-unsigned$', ''
$signed = Join-Path $OutDir "$baseName-signed.apk"

if (Test-Path -LiteralPath $signed) { Remove-Item -LiteralPath $signed -Force }

# Passwords go through temporary files, NOT the command line: process arguments
# are visible to other users via the process list.
$storePassFile = [IO.Path]::GetTempFileName()
$keyPassFile = [IO.Path]::GetTempFileName()
try {
    [IO.File]::WriteAllText($storePassFile, $StorePassword)
    [IO.File]::WriteAllText($keyPassFile, $KeyPassword)

    & $apksigner sign `
        --ks $Keystore `
        --ks-key-alias $Alias `
        --ks-pass "file:$storePassFile" `
        --key-pass "file:$keyPassFile" `
        --out $signed `
        $Apk
    if ($LASTEXITCODE -ne 0) { Fail "apksigner sign failed (exit $LASTEXITCODE)" }
}
finally {
    Remove-Item -LiteralPath $storePassFile, $keyPassFile -Force -ErrorAction SilentlyContinue
}

# ---------------------------------------------------------------- verify + checksum

Write-Host ""
Write-Host "verifying signature ..."
& $apksigner verify --print-certs $signed
if ($LASTEXITCODE -ne 0) { Fail "apksigner verify failed (exit $LASTEXITCODE)" }

$hash = (Get-FileHash -LiteralPath $signed -Algorithm SHA256).Hash.ToLowerInvariant()
$sizeMb = [math]::Round((Get-Item -LiteralPath $signed).Length / 1MB, 1)
$sumsPath = Join-Path $OutDir 'SHA256SUMS.txt'
"$hash  $([IO.Path]::GetFileName($signed))" | Out-File -LiteralPath $sumsPath -Encoding ascii

Write-Host ""
Write-Host "signed APK : $signed ($sizeMb MB)"
Write-Host "sha256     : $hash"
Write-Host "checksums  : $sumsPath"
Write-Host ""
Write-Host "upload to GitHub Release:"
Write-Host "  gh release upload <tag> `"$signed`" `"$sumsPath`" --clobber"
Write-Host ""
Write-Host "reminder: keep the keystore and its password backed up offline."
