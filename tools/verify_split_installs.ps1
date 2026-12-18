# Run after verify_guest_callbacks.ps1. The APKs have no code, permissions or user data.
[CmdletBinding()]
param(
    [string]$Serial = "127.0.0.1:5555",
    [string]$Sdk = $env:ANDROID_HOME
)
$ErrorActionPreference = "Stop"
function Invoke-SplitTestAdb {
    $output = & adb -s $Serial @args
    if ($LASTEXITCODE -ne 0) { throw "adb failed ($LASTEXITCODE) $output" }
    $output
}
$workspace = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot "..")).Path
if (-not $Sdk) {
    $property = Get-Content -LiteralPath "$workspace/OpenGBox-app/local.properties" |
        Where-Object { $_.StartsWith("sdk.dir=") } | Select-Object -First 1
    $Sdk = $property.Substring(8).Replace('\:',':').Replace('\\','\')
}
$tools = Get-ChildItem -Directory -LiteralPath "$Sdk/build-tools" |
    Where-Object { $_.Name -match '^\d+\.\d+\.\d+$' } |
    Sort-Object { [version]$_.Name } -Descending | Select-Object -First 1
$platform = Get-ChildItem -Directory -LiteralPath "$Sdk/platforms" |
    Where-Object { $_.Name -match '^android-\d+(\.\d+)?$' } |
    Sort-Object { [double]$_.Name.Substring(8) } -Descending | Select-Object -First 1
$jar = Join-Path $platform.FullName "android.jar"
$previousJava = $env:JAVA_HOME
if (-not $env:JAVA_HOME) { $env:JAVA_HOME = "$workspace/.tools/jdk-17.0.21.1+2" }
$token = [guid]::NewGuid().ToString("N")
$hostApp = "com.tony.opengbox"
$fixture = "$hostApp.testset.f$token"
$name = "split-test-$token"
$dir = "$workspace\.verify\$name"
$installed = $false
$staged = $false
$payloads = @("maps", "maps2", "camera", "wrong", "wrongbase", "newversion", "texts")
function New-TestApk([string]$File, [string]$Split, [int]$Version, [string]$SigningKey) {
    $attrs = if ($Split -eq "texts") { 'split="config.texts" configForSplit="maps"' }
        elseif ($Split) { 'split="' + $Split + '" android:isFeatureSplit="true"' } else { "" }
    $activity = if (-not $Split) {
        '<activity android:name="android.app.Activity" android:exported="true"><intent-filter><action android:name="android.intent.action.MAIN"/><category android:name="android.intent.category.LAUNCHER"/></intent-filter></activity>'
    } elseif ($Split -eq "maps") {
        $entry = if ($File -eq "maps2") { "ReplacementEntry" } else { "MapsEntry" }
        @"
        <activity android:name=".$entry" android:exported="true"><intent-filter android:label="@android:string/ok" android:icon="@android:drawable/ic_menu_mapmode"><action android:name="fixture.MAPS"/><category android:name="android.intent.category.DEFAULT"/></intent-filter></activity>
        <service android:name=".MapsService" android:exported="false" android:process=":maps"><intent-filter><action android:name="fixture.SERVICE"/></intent-filter></service>
        <receiver android:name=".MapsReceiver" android:exported="false" android:process=":maps"><intent-filter><action android:name="fixture.RECEIVER"/></intent-filter></receiver>
        <provider android:name=".MapsProvider" android:authorities="$fixture.maps" android:process=":maps" android:exported="false">
            <intent-filter android:label="Fixture $entry" android:priority="17">
                <action android:name="fixture.PROVIDER"/>
                <category android:name="android.intent.category.DEFAULT"/>
            </intent-filter>
        </provider>
"@
    } elseif ($Split -eq "camera") {
        '<activity android:name=".CameraEntry" android:exported="false"/><provider android:name=".CameraProvider" android:authorities="' + $fixture + '.camera" android:exported="false"/>'
    } else { "" }
    $manifest = @"
<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="$fixture" android:versionCode="$Version" android:versionName="$Version" $attrs>
    <uses-sdk android:minSdkVersion="26" android:targetSdkVersion="35"/>
    <application android:hasCode="false" android:label="Split test $File">$activity</application>
</manifest>
"@
    [IO.File]::WriteAllText("$dir\AndroidManifest.xml", $manifest)
    & "$($tools.FullName)\aapt2.exe" link -I $jar --manifest "$dir\AndroidManifest.xml" -o "$dir\$File.apk"
    if ($LASTEXITCODE -ne 0) { throw "Could not link $File" }
    & "$env:JAVA_HOME\bin\java.exe" -jar "$($tools.FullName)\lib\apksigner.jar" sign --ks "$dir\$SigningKey.p12" --ks-pass pass:disposable --v4-signing-enabled false "$dir\$File.apk"
    if ($LASTEXITCODE -ne 0) { throw "Could not sign $File" }
}
try {
    if ($Serial -match '^[\w.-]+:\d+$') { & adb connect $Serial }
    if ((Invoke-SplitTestAdb get-state) -ne "device") { throw "Device not online" }
    if ((Invoke-SplitTestAdb shell run-as $hostApp pwd).Trim() -notin @("/data/user/0/$hostApp", "/data/data/$hostApp")) {
        throw "Expected a debuggable OpenGBox on Android user 0"
    }
    New-Item -ItemType Directory -Path $dir | Out-Null
    foreach ($key in @("first","other")) {
        & "$env:JAVA_HOME\bin\keytool.exe" -genkeypair -alias test -keyalg RSA -keysize 2048 -validity 2 -dname "CN=OpenGBox Test" -keystore "$dir\$key.p12" -storepass disposable -storetype PKCS12
        if ($LASTEXITCODE -ne 0) { throw "Fixture signing setup failed" }
    }
    New-TestApk "base" "" 7 "first"
    New-TestApk "maps" "maps" 7 "first"
    New-TestApk "maps2" "maps" 7 "first"
    New-TestApk "camera" "camera" 7 "first"
    New-TestApk "texts" "texts" 7 "first"
    New-TestApk "wrong" "audio" 7 "other"
    New-TestApk "wrongbase" "" 7 "other"
    New-TestApk "newversion" "newmodule" 8 "first"
    if (Invoke-SplitTestAdb shell pm list packages $fixture) { throw "Fixture name already exists" }
    Invoke-SplitTestAdb install-multiple -R --user 0 "$dir\base.apk" "$dir\maps.apk"
    $installed = $true
    Invoke-SplitTestAdb shell run-as $hostApp mkdir "cache/$name"
    $staged = $true
    foreach ($part in $payloads) {
        $remote = "/data/local/tmp/$name-$part.apk"
        try {
            Invoke-SplitTestAdb push "$dir\$part.apk" $remote
            Invoke-SplitTestAdb shell run-as $hostApp cp $remote "cache/$name/$part.apk"
        } finally { Invoke-SplitTestAdb shell rm -f $remote }
    }
    $result = Invoke-SplitTestAdb shell am instrument -w -e splitTest $token -e class "$hostApp.SplitInstallTest" "$hostApp.test/androidx.test.runner.AndroidJUnitRunner"
    $result
    if (-not ($result -match '^OK \(\d+ tests?\)')) { throw "Split tests failed or incomplete" }
} finally {
    $env:JAVA_HOME = $previousJava
    try {
        if ($staged) {
            foreach ($part in $payloads) { Invoke-SplitTestAdb shell run-as $hostApp rm -f "cache/$name/$part.apk" }
            Invoke-SplitTestAdb shell run-as $hostApp rmdir "cache/$name"
        }
    } finally {
        if ($installed -and $fixture -match '^com\.tony\.opengbox\.testset\.f[0-9a-f]{32}$') {
            Invoke-SplitTestAdb uninstall --user 0 $fixture
        }
        if (Test-Path -LiteralPath $dir) {
            $absolute = (Resolve-Path -LiteralPath $dir).Path
            if ($absolute -eq "$workspace\.verify\split-test-$token" -and $token -match '^[0-9a-f]{32}$') {
                Remove-Item -LiteralPath $absolute -Recurse -Force
            }
        }
    }
}
