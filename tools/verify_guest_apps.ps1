# Read-only checks on the current container registrations, after verify_guest_callbacks.ps1.
# Starting Android instrumentation restarts the debug host. No target activity is launched.
[CmdletBinding()]
param(
    [string]$Serial = "127.0.0.1:5555",
    [ValidateSet("com.xingin.xhs", "kajfosz.antimatterdimensions", "com.android.vending")]
    [string[]]$Packages = @("com.xingin.xhs", "kajfosz.antimatterdimensions", "com.android.vending")
)
$ErrorActionPreference = "Stop"
function Invoke-GuestCheckAdb {
    $result = & adb -s $Serial @args
    if ($LASTEXITCODE) { throw "adb failed for $Serial" }
    $result
}
if ((Invoke-GuestCheckAdb get-state) -ne "device") { throw "Device unavailable" }
$pkg = "com.tony.opengbox"
$total = 0
foreach ($guest in $Packages) {
    $test = "$pkg.GuestComponentQueryTest"
    if ($guest -eq "com.android.vending") {
        $test += "#selectedInstallationIsConsistentWithItsRegisteredSigner,$pkg.GuestPlayManifestTest"
    }
    $test += ",$pkg.GuestAppHandlerTest"
    $start = (Invoke-GuestCheckAdb shell date +%s).Trim() + ".000"
    Write-Output "Testing $guest"
    $output = Invoke-GuestCheckAdb shell am instrument -w -e guestPackage $guest -e requireGuest true -e class $test "$pkg.test/androidx.test.runner.AndroidJUnitRunner"
    $output
    $summary = $output -match '^OK \(\d+ tests?\)'
    if (-not $summary) { throw "Failed or incomplete component checks for $guest" }
    $total += [int]([regex]::Match(($summary -join ""), '\d+').Value)
    Invoke-GuestCheckAdb logcat -d -T $start -v raw -s OpenGBoxHandlers:I |
        Where-Object { $_.StartsWith("$guest ") } | Select-Object -Last 1
}
Write-Output "Passed $total read-only application checks."
