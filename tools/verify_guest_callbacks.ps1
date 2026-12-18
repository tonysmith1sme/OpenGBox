# Rebuild and update the host, Android tests and the project's own container fixture.
# Tests can create and remove temporary copies of the probe. Existing guest
# data is preserved. The selected device is used for every command.
[CmdletBinding()]
param(
    [string]$Serial = "127.0.0.1:5555",
    [switch]$SkipBuild
)
$ErrorActionPreference = "Stop"
function Invoke-GuestAdb {
    $output = & adb -s $Serial @args
    if ($LASTEXITCODE -ne 0) { throw "adb failed ($LASTEXITCODE) $output" }
    $output
}

Push-Location (Join-Path $PSScriptRoot "../OpenGBox-app")
$priorJava = $env:JAVA_HOME
try {
    if ($Serial -match '^[\w.-]+:\d+$') { & adb connect $Serial }
    if ((Invoke-GuestAdb get-state) -ne "device") { throw "ADB device not online: $Serial" }
    if (-not $SkipBuild) {
        $localJdk = Join-Path $PSScriptRoot "../.tools/jdk-17.0.21.1+2"
        if (-not $env:JAVA_HOME -and (Test-Path -LiteralPath "$localJdk/bin/java.exe")) {
            $env:JAVA_HOME = (Resolve-Path -LiteralPath $localJdk).Path
        }
        & .\gradlew.bat --max-workers=2 --console=plain :core:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest :probe-guest:assembleDebug
        if ($LASTEXITCODE -ne 0) { throw "Gradle failed" }
    }
    $pkg = "com.tony.opengbox"
    Invoke-GuestAdb install -r app/build/outputs/apk/debug/app-debug.apk
    Invoke-GuestAdb install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
    $file = "probe-guest/build/outputs/apk/debug/probe-guest-debug.apk"
    $hash = (Get-FileHash -Algorithm SHA256 $file).Hash.ToLowerInvariant()
    $name = "opengbox-probe-$([guid]::NewGuid().ToString('N')).apk"
    $path = "/data/local/tmp/$name"
    $base = "files/container/users/0/apps/$pkg.probe/base.apk"
    $root = (Invoke-GuestAdb shell run-as $pkg pwd).Trim()
    if ($root -notin @("/data/user/0/$pkg", "/data/data/$pkg")) { throw "Expected Android user 0 and a debuggable host" }
    $current = & adb -s $Serial shell run-as $pkg sha256sum $base 2>$null
    if ($LASTEXITCODE -eq 0 -and "$current".StartsWith($hash)) {
        Write-Output "Current fixture SHA-256 verified"
    } else {
      try {
        Invoke-GuestAdb push $file $path
        Invoke-GuestAdb shell run-as $pkg cp $path "cache/$name"
        Invoke-GuestAdb shell am start -W -n "$pkg/.ProbeActivity" --es probe.import "$root/cache/$name"
        $verified = $false
        for ($attempt = 0; $attempt -lt 40; $attempt++) {
            Start-Sleep -Milliseconds 400
            $record = & adb -s $Serial shell run-as $pkg sha256sum $base 2>$null
            if ($LASTEXITCODE -eq 0 -and "$record".StartsWith($hash)) {
                $top = Invoke-GuestAdb shell dumpsys activity activities
                if (-not ($top -match 'topResumedActivity=.*com\.tony\.opengbox/\.ProbeActivity')) {
                    $verified = $true
                    break
                }
            }
        }
        if (-not $verified) { throw "Container fixture APK hash mismatch" }
      } finally {
        Invoke-GuestAdb shell run-as $pkg rm -f "cache/$name"
        Invoke-GuestAdb shell rm -f $path
      }
    }
    $classes = @(
        "PendingIntentIdentityTest", "GuestIntentEnvelopeTest", "GuestReceiverContractTest",
        "CrossProcIntentContractTest", "PendingGuestDeliveryTest", "GuestServiceBindingTest",
        "ProcessSlotPersistenceTest", "JobCallbackContractTest", "GuestJobExecutionTest",
        "GuestPackageContextTest", "GuestStorageContractTest", "GuestPreferencesTest",
        "GuestComponentFactoryContractTest", "GuestProviderRegistryContractTest", "GuestContentObserverTest",
        "GuestManifestQueryTest", "GuestNotificationTest", "GuestWebViewTest", "GuestShareRouteTest", "ShareGrantTest",
        "VirtualInstallerTest#onlyAnUnlockedInterruptedSessionIsReconciled",
        "VirtualInstallerTest#interruptedPayloadCannotBeCommittedOrResumedFromUnknownBytes",
        "VirtualInstallerTest#rejectsOpenWritersAndSealsBeforeAsyncCommit",
        "VirtualInstallerTest#abandoningAnOpenWriterDoesNotRestoreTheSession",
        "VirtualInstallerTest#sessionViewsRespectInstallerAndVirtualUser",
        "VirtualInstallerTest#callbacksFollowCreationAndAbandonWithinVirtualUser",
        "VirtualInstallerTest#abandonedIdsAreNotReusedByAnotherFacade",
        "VirtualInstallerTest#createsAndAbandonsOnlyPrivateSession"
    ) | ForEach-Object { "$pkg.$_" }
    $result = Invoke-GuestAdb shell am instrument -w -e requireGuest true -e class ($classes -join ",") "$pkg.test/androidx.test.runner.AndroidJUnitRunner"
    $result
    if (-not ($result -match '^OK \(\d+ tests?\)')) { throw "Android tests failed or incomplete" }
} finally {
    $env:JAVA_HOME = $priorJava
    Pop-Location
}
