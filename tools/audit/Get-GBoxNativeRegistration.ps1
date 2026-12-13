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
# JNI_OnLoad 0x18190..0x181ac passes table 0xdb108, count26 to JNIEnv slot215.
# These are relocated pointers, NOT decoded names/signatures or proven function semantics.
0..25 | ForEach-Object {
    $entry = 0xdb108 + $_ * 24
    foreach ($offset in @(0,8,16)) {
        if (-not $rows.ContainsKey([long]($entry+$offset))) { throw "Missing table relocation $entry+$offset" }
    }
    [pscustomobject]@{
        index = $_
        entry = '0x{0:x}' -f $entry
        nameAddress = '0x{0:x}' -f $rows[[long]$entry]
        signatureAddress = '0x{0:x}' -f $rows[[long]($entry+8)]
        functionAddress = '0x{0:x}' -f $rows[[long]($entry+16)]
    }
} | ConvertTo-Json
