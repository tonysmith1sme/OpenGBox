param(
    [string]$Root = (Resolve-Path "$PSScriptRoot/../..").Path
)
$ErrorActionPreference = 'Stop'
$relative = '.analysis/apktool/lib/arm64-v8a/libvlitecore64.so'
$library = Join-Path $Root $relative
$expected = '7b8bd3b2061fc9d6ed86df4f330e5e203fa7003bb2ca18d69861fdcc3cff2b14'
if ((Get-FileHash -LiteralPath $library -Algorithm SHA256).Hash.ToLowerInvariant() -ne $expected) {
    throw 'Library changed: revalidate JNI_OnLoad address and table before analysis.'
}
$readelf = Join-Path $Root '.tools/ndk/android-ndk-r28b/toolchains/llvm/prebuilt/windows-x86_64/bin/llvm-readelf.exe'
$rows = @{}
& $readelf -r $library | ForEach-Object {
    if ($_ -match '^([0-9a-f]+)\s+\S+\s+R_AARCH64_RELATIVE\s+([0-9a-f]+)\s*$') {
        $rows[[Convert]::ToInt64($Matches[1],16)] = [Convert]::ToInt64($Matches[2],16)
    }
}
if ($LASTEXITCODE -ne 0) { throw 'readelf failed' }
$bytes = [IO.File]::ReadAllBytes($library)
$java = Join-Path $Root '.analysis/jadx/sources/com/vlite/sdk/jni/Native.java'
$names = @(Select-String -Path $java -Pattern 'native\s+\S+\s+(\w+)\(' | ForEach-Object { $_.Matches[0].Groups[1].Value })
function Resolve-MethodName([long]$address) {
    # .data VA exceeds its file offset by0x1000 in this hash-verified ELF.
    $offset = [int]($address - 0x1000)
    $hits = @(foreach ($name in $names) {
        $key = $bytes[$offset] -bxor [int][char]$name[0]
        $ok = $true
        for ($i=0; $i -lt $name.Length; $i++) {
            if (($bytes[$offset+$i] -bxor $key) -ne [int][char]$name[$i]) { $ok=$false; break }
        }
        if ($ok -and $bytes[$offset+$name.Length] -eq $key) { $name }
    })
    if ($hits.Count -ne 1) { throw "Ambiguous/unresolved method at $address" }
    return $hits[0]
}
function Get-JniType([string]$type) {
    switch ($type) {
        'void' { return 'V' }
        'boolean' { return 'Z' }
        'int' { return 'I' }
        'long' { return 'J' }
        'java.lang.String' { return 'Ljava/lang/String;' }
        'java.lang.String[]' { return '[Ljava/lang/String;' }
        default { throw "Unsupported declaration type: $type" }
    }
}
$signatures = @{}
Select-String -Path $java -Pattern 'native\s+(\S+)\s+(\w+)\(([^)]*)\)' | ForEach-Object {
    $match = $_.Matches[0]
    $arguments = @()
    if ($match.Groups[3].Value.Trim().Length -gt 0) {
        $arguments = @($match.Groups[3].Value.Split(',') | ForEach-Object {
            Get-JniType ($_.Trim().Split(' ')[0])
        })
    }
    $signatures[$match.Groups[2].Value] = '(' + ($arguments -join '') + ')' + (Get-JniType $match.Groups[1].Value)
}
function Confirm-EncodedString([long]$address, [string]$value) {
    $offset = [int]($address - 0x1000)
    $key = $bytes[$offset] -bxor [int][char]$value[0]
    for ($i=0; $i -lt $value.Length; $i++) {
        if (($bytes[$offset+$i] -bxor $key) -ne [int][char]$value[$i]) {
            throw "Encoded string mismatch at $address, byte $i"
        }
    }
    if ($bytes[$offset+$value.Length] -ne $key) { throw "Encoded terminator mismatch at $address" }
}
Confirm-EncodedString 0xdb380 'com/vlite/sdk/jni/Native'
# JNI_OnLoad 0x18190..0x181ac passes table 0xdb108, count26 to JNIEnv slot215.
# Names/signatures are validated against declarations; function semantics are not inferred.
0..25 | ForEach-Object {
    $entry = 0xdb108 + $_ * 24
    foreach ($offset in @(0,8,16)) {
        if (-not $rows.ContainsKey([long]($entry+$offset))) { throw "Missing table relocation $entry+$offset" }
    }
    $name = Resolve-MethodName $rows[[long]$entry]
    $signature = $signatures[$name]
    Confirm-EncodedString $rows[[long]($entry+8)] $signature
    [pscustomobject]@{
        index = $_
        name = $name
        signature = $signature
        entry = '0x{0:x}' -f $entry
        nameAddress = '0x{0:x}' -f $rows[[long]$entry]
        signatureAddress = '0x{0:x}' -f $rows[[long]($entry+8)]
        functionAddress = '0x{0:x}' -f $rows[[long]($entry+16)]
    }
} | ConvertTo-Json
