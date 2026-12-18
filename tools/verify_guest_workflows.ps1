# Verify one local build end to end. Only count successful instrumentations.
# Existing scripts create and remove their own temporary copies and signed APKs.
[CmdletBinding()]
param(
    [string]$Serial = "127.0.0.1:5555",
    [switch]$IncludeInstalledApps,
    [switch]$IncludeLocalAudit
)
$ErrorActionPreference = "Stop"
$workspace = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot "..")).Path
$pkg = "com.tony.opengbox"

function Invoke-WorkflowAdb {
    $result = & adb -s $Serial @args
    if ($LASTEXITCODE) { throw "ADB failed for selected device" }
    $result
}

function Get-WorkflowState {
    $rev = & git -c core.commitGraph=false rev-parse HEAD
    if ($LASTEXITCODE) { throw "No source revision" }
    $status = & git -c core.commitGraph=false status --porcelain -- OpenGBox-app tools
    if ($LASTEXITCODE) { throw "Cannot inspect source tree" }
    [ordered]@{ revision = "$rev"; modified = [bool]$status }
}

function Get-WorkflowDigest([string]$File, [string]$Package) {
    $hash = (Get-FileHash -Algorithm SHA256 -LiteralPath $File).Hash.ToLowerInvariant()
    if ($Package -eq "$pkg.probe") {
        $installed = Invoke-WorkflowAdb shell run-as $pkg sha256sum "files/container/users/0/apps/$Package/base.apk"
    } else {
        $base = @((Invoke-WorkflowAdb shell pm path $Package) | Where-Object { $_ -match '^package:/data/app/[^\s]+/base\.apk$' })
        if ($base.Count -ne 1) { throw "Could not identify installed base of $Package" }
        $installed = Invoke-WorkflowAdb shell sha256sum $base[0].Substring(8)
    }
    if (-not "$installed".StartsWith("$hash ")) { throw "$Package changed during verification" }
    $hash
}

function Invoke-WorkflowSuite([string]$File, [int]$Runs = 1) {
    $lines = @(& "$PSScriptRoot/$File" -Serial $Serial | ForEach-Object {
        Write-Host $_
        "$_"
    })
    $success = @($lines | Where-Object { $_ -match '^OK \([1-9]\d* tests?\)\s*$' })
    if ($success.Count -ne $Runs -or $lines -match '^(FAILURES!!!|INSTRUMENTATION_FAILED|INSTRUMENTATION_ABORTED)') {
        throw "Incomplete result from $File"
    }
    $count = 0
    foreach ($line in $success) { $count += [int]([regex]::Match($line, '\d+').Value) }
    $count
}

function Get-WorkflowUnitTests {
    $tests = 0
    $files = Get-ChildItem -LiteralPath "OpenGBox-app/core/build/test-results/testDebugUnitTest" -Filter "TEST-*.xml"
    foreach ($file in $files) {
        $result = [xml](Get-Content -LiteralPath $file.FullName -Encoding UTF8 -Raw)
        $suite = $result.testsuite
        if ([int]$suite.errors -or [int]$suite.failures -or [int]$suite.skipped) {
            throw "Failed or skipped JVM tests in $($file.Name)"
        }
        $tests += [int]$suite.tests
    }
    if ($tests -le 0) { throw "No unit test reports" }
    $tests
}

function Get-WorkflowFixtures {
    $hostPaths = & adb -s $Serial shell pm list packages $pkg
    if ($LASTEXITCODE) { throw "Cannot inventory test packages" }
    $hostPaths | Where-Object { $_ -match '^package:com\.tony\.opengbox\.testset\.[fp][a-f0-9]{32}$' }
    if ($hostPaths -contains "package:$pkg") {
        $names = & adb -s $Serial shell run-as $pkg ls files/container/users/0/apps
        if ($LASTEXITCODE -eq 0) {
            $names | Where-Object { $_ -match '^com\.tony\.opengbox\.(probe#\d+|testset\.[fp][a-f0-9]{32})$' }
        }
        Invoke-WorkflowAdb shell run-as $pkg ls cache | Where-Object {
            $_ -match '^(peer-|split-test-|opengbox-probe-)[a-f0-9]{32}(\.apk)?$'
        }
    }
}

function Invoke-WorkflowAudit {
    $commands = @(
        'py tools/audit/index_apks.py --check',
        'node tools/audit/index_binder_contracts.cjs --check',
        'node tools/audit/index_app_sources.cjs --check',
        'node tools/audit/index_jadx_gaps.cjs --check --recovered',
        'node tools/audit/index_jadx_gaps.cjs --app --check --recovered'
    )
    foreach ($line in $commands) {
        $program, $items = $line.Split(" ")
        & $program @items | ForEach-Object { Write-Host $_ }
        if ($LASTEXITCODE) { throw "Failed audit: $line" }
    }
    $commands.Count
}

Push-Location $workspace
try {
    if ($Serial -match '^[\w.-]+:\d+$') { & adb connect $Serial }
    if ((Invoke-WorkflowAdb get-state) -ne "device") { throw "Device unavailable" }
    $start = [DateTime]::UtcNow
    $source = Get-WorkflowState
    $initial = @(Get-WorkflowFixtures)
    $device = [ordered]@{
        android = (Invoke-WorkflowAdb shell getprop ro.build.version.release).Trim()
        api = [int](Invoke-WorkflowAdb shell getprop ro.build.version.sdk)
        abi = (Invoke-WorkflowAdb shell getprop ro.product.cpu.abi).Trim()
    }
    $callbacks = Invoke-WorkflowSuite "verify_guest_callbacks.ps1"
    $unit = Get-WorkflowUnitTests
    $peers = Invoke-WorkflowSuite "verify_guest_peers.ps1"
    $splits = Invoke-WorkflowSuite "verify_split_installs.ps1"
    $applications = if ($IncludeInstalledApps) { Invoke-WorkflowSuite "verify_guest_apps.ps1" 3 } else { 0 }
    $audit = if ($IncludeLocalAudit) { Invoke-WorkflowAudit } else { 0 }
    $after = @(Get-WorkflowFixtures)
    if (@($after | Where-Object { $_ -notin $initial }).Count -gt 0) { throw "Temporary test packages or cache remain" }
    $current = Get-WorkflowState
    if ($current.revision -ne $source.revision -or $current.modified -ne $source.modified) {
        throw "Source revision or modification status changed during verification"
    }
    $digests = [ordered]@{
        debug = Get-WorkflowDigest "OpenGBox-app/app/build/outputs/apk/debug/app-debug.apk" $pkg
        instrumentation = Get-WorkflowDigest "OpenGBox-app/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk" "$pkg.test"
        probe = Get-WorkflowDigest "OpenGBox-app/probe-guest/build/outputs/apk/debug/probe-guest-debug.apk" "$pkg.probe"
    }
    $summary = [ordered]@{
        source = $source
        startedUtc = $start.ToString("o")
        finishedUtc = [DateTime]::UtcNow.ToString("o")
        device = $device
        sha256 = $digests
        jvm = $unit
        deviceTests = [ordered]@{
            callbacks = $callbacks
            peers = $peers
            splits = $splits
            installedApplications = $applications
            total = $callbacks + $peers + $splits + $applications
        }
        localAudits = $audit
        extraTemporaryFixtures = 0
    }
    $json = $summary | ConvertTo-Json -Depth 5
    $null = New-Item -ItemType Directory -Force -Path ".verify"
    [IO.File]::WriteAllText("$workspace/.verify/verified-build.json", $json + [Environment]::NewLine,
        [Text.UTF8Encoding]::new($false))
    Write-Output $json
} finally { Pop-Location }
