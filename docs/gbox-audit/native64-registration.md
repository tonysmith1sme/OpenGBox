# GBox ARM64 native registration boundary

Library: `.analysis/apktool/lib/arm64-v8a/libvlitecore64.so`, SHA256 `7b8bd3b2061fc9d6ed86df4f330e5e203fa7003bb2ca18d69861fdcc3cff2b14`.

ELF64 AArch64; dependencies liblog, libm, libdl, libc. JNI_OnLoad is at0x17f84 with ELF symbol size1524 bytes, so its exclusive end is0x18578. LLVM symbol-only disassembly extended into adjacent anonymous functions in this stripped binary; use explicit start/stop addresses for reliable boundaries. The entry contains flattened control flow/opaque arithmetic; no full deobfuscation claim.

At0x18458..0x18470 the JavaVM table slot at byte0x30 is invoked with version0x10006 and an output JNIEnv pointer (GetEnv). At0x18474..0x18488 the resulting JNIEnv table slot at byte0x30 receives address0xdb380 (FindClass). At0x18190..0x181ac JNIEnv slot byte0x6b8 (index215, RegisterNatives) receives class reference, method table0xdb108 and count0x1a (26). This identifies a static registration call site, not successful execution on a device. Return/status path remains to decode.

`native64-registration.json` records 26 JNINativeMethod triples recovered from R_AARCH64_RELATIVE relocations. Reproduce with `tools/audit/Get-GBoxNativeRegistration.ps1`; it rejects a changed library hash or missing relocation. Names/signatures are currently addresses only: visible string extraction did not resolve relevant JNI names. Function addresses are entry candidates, not complete boundaries or verified Java-method mappings. Initializers (INIT_ARRAY400 bytes), name decoding, registration success path and function implementations still require review.

Do not infer kernel UID spoofing, Houdini compatibility, native bridge handling or app-specific patches from this boundary. No runtime code was changed by this analysis; binary inventory remains unreviewed because full functions have not been audited.
