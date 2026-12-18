# Run after verify_guest_callbacks.ps1. The peer APK is only installed inside OpenGBox.
[CmdletBinding()]
param(
    [string]$Serial = "127.0.0.1:5555",
    [string]$Sdk = $env:ANDROID_HOME,
    [ValidatePattern('^[A-Za-z][A-Za-z0-9]*$')][string]$Method
)
$ErrorActionPreference = "Stop"
function Invoke-PeerAdb {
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
$fixture = "$hostApp.testset.p$token"
$source = "$workspace\tools\fixtures\peer"
$name = "peer-$token.apk"
$remote = "/data/local/tmp/$name"
$dir = "$workspace\.verify\peer-$token"
$java = "$env:JAVA_HOME\bin"
$build = $tools.FullName
$staged = $false
try {
    if ($Serial -match '^[\w.-]+:\d+$') { & adb connect $Serial }
    if ((Invoke-PeerAdb get-state) -ne "device") { throw "Device not online" }
    if ((Invoke-PeerAdb shell run-as $hostApp pwd).Trim() -notin @("/data/user/0/$hostApp", "/data/data/$hostApp")) {
        throw "Expected a debuggable host on user 0"
    }
    if (Invoke-PeerAdb shell pm list packages $fixture) { throw "Fixture name already exists" }
    New-Item -ItemType Directory -Path $dir | Out-Null
    New-Item -ItemType Directory -Path "$dir\classes" | Out-Null
    $template = Get-Content -LiteralPath "$source\AndroidManifest.xml" -Raw -Encoding UTF8
    [IO.File]::WriteAllText("$dir\AndroidManifest.xml", $template.Replace("$hostApp.testset.peer", $fixture))
    & "$java\javac.exe" --release 11 -classpath $jar -d "$dir\classes" "$source\Peer.java"
    if ($LASTEXITCODE) { throw "Java compilation failed" }
    & "$java\jar.exe" cf "$dir\peer.jar" -C "$dir\classes" .
    if ($LASTEXITCODE) { throw "Java packaging failed" }
    & "$java\java.exe" -cp "$build\lib\d8.jar" com.android.tools.r8.D8 --min-api 26 --lib $jar --output $dir "$dir\peer.jar"
    if ($LASTEXITCODE) { throw "Dex compilation failed" }
    & "$build\aapt2.exe" compile --dir "$source\res" -o "$dir\resources.zip"
    if ($LASTEXITCODE) { throw "Resource compilation failed" }
    & "$build\aapt2.exe" link -I $jar --manifest "$dir\AndroidManifest.xml" -o "$dir\peer.apk" "$dir\resources.zip"
    if ($LASTEXITCODE) { throw "Manifest packaging failed" }
    & "$java\jar.exe" uf "$dir\peer.apk" -C $dir classes.dex
    if ($LASTEXITCODE) { throw "Could not add peer code" }
    & "$java\keytool.exe" -genkeypair -alias peer -keyalg RSA -keysize 2048 -validity 2 -dname "CN=OpenGBox Peer Test" -keystore "$dir\peer.p12" -storepass disposable -storetype PKCS12
    if ($LASTEXITCODE) { throw "Test key generation failed" }
    & "$java\java.exe" -jar "$build\lib\apksigner.jar" sign --ks "$dir\peer.p12" --ks-pass pass:disposable --v4-signing-enabled false "$dir\peer.apk"
    if ($LASTEXITCODE) { throw "Peer signing failed" }
    $hash = (Get-FileHash -LiteralPath "$dir\peer.apk" -Algorithm SHA256).Hash.ToLowerInvariant()
    $staged = $true
    Invoke-PeerAdb push "$dir\peer.apk" $remote
    Invoke-PeerAdb shell run-as $hostApp cp $remote "cache/$name"
    $suite = "$hostApp.GuestPeerTest"
    if ($Method) { $suite += "#$Method" }
    $result = Invoke-PeerAdb shell am instrument -w -e peerToken $token -e peerSha $hash -e class $suite "$hostApp.test/androidx.test.runner.AndroidJUnitRunner"
    $result
    if (-not ($result -match '^OK \(\d+ tests?\)')) { throw "Peer tests failed or incomplete" }
    if ((Invoke-PeerAdb shell run-as $hostApp ls files/container/users/0/apps) -contains $fixture) {
        throw "Peer package still present"
    }
} finally {
    $env:JAVA_HOME = $previousJava
    try {
        if ($staged) {
            Invoke-PeerAdb shell run-as $hostApp rm -f "cache/$name"
            Invoke-PeerAdb shell rm -f $remote
        }
    } finally {
        if (Test-Path -LiteralPath $dir) {
            $absolute = (Resolve-Path -LiteralPath $dir).Path
            if ($absolute -eq "$workspace\.verify\peer-$token" -and $token -match '^[0-9a-f]{32}$') {
                Remove-Item -LiteralPath $absolute -Recurse -Force
            }
        }
    }
}
