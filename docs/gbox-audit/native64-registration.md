# GBox ARM64 native registration boundary

Library: `.analysis/apktool/lib/arm64-v8a/libvlitecore64.so`, SHA256 `7b8bd3b2061fc9d6ed86df4f330e5e203fa7003bb2ca18d69861fdcc3cff2b14`.

ELF64 AArch64; dependencies liblog, libm, libdl, libc. JNI_OnLoad is at0x17f84 with ELF symbol size1524 bytes, so its exclusive end is0x18578. LLVM symbol-only disassembly extended into adjacent anonymous functions in this stripped binary; use explicit start/stop addresses for reliable boundaries. The entry contains flattened control flow/opaque arithmetic; no full deobfuscation claim.

At0x18458..0x18470 the JavaVM table slot at byte0x30 is invoked with version0x10006 and an output JNIEnv pointer (GetEnv). At0x18474..0x18488 the resulting JNIEnv table slot at byte0x30 receives address0xdb380 (FindClass). At0x18190..0x181ac JNIEnv slot byte0x6b8 (index215, RegisterNatives) receives class reference, method table0xdb108 and count0x1a (26). This identifies a static registration call site, not successful execution on a device. Return/status path remains to decode.

`native64-registration.json` records 26 JNINativeMethod triples recovered from R_AARCH64_RELATIVE relocations. Reproduce with `tools/audit/Get-GBoxNativeRegistration.ps1`; it rejects a changed library hash or missing relocation. Names/signatures are currently addresses only: visible string extraction did not resolve relevant JNI names. Function addresses are entry candidates, not complete boundaries or verified Java-method mappings. Initializers (INIT_ARRAY400 bytes), name decoding, registration success path and function implementations still require review.

Do not infer kernel UID spoofing, Houdini compatibility, native bridge handling or app-specific patches from this boundary. No runtime code was changed by this analysis; binary inventory remains unreviewed because full functions have not been audited.

## Name decoding and first entry checks

All26 table names now match Java native declarations byte-for-byte under a per-string single-byte XOR key, including the encoded terminator. The reproducible extractor verifies exactly one declaration match at each name pointer; it does not execute ELF initializers. Encoded content can contain zero bytes, so scanning to the first raw zero is invalid. Signatures remain unresolved addresses pending exact-length decoding/initializer validation.

Entry0(start_fp) at0x18578 and entry1(start_fp_with_arr) at0x18590 rearrange JNI arguments and tail branch to0x1e61c; the first supplies null x5 while the second forwards x6 into x5. This establishes a common implementation boundary, not its hook semantics. Entry6(dont_allow_access) is a single RET instruction at0x19010 in the on-disk image. It therefore has no body side effects unless code is modified at load/runtime; initializer/self-modification analysis remains outstanding. Entries7(start_iobox) and8(start_iobox_with_error) share0x19014. Do not infer differing implementations from their Java return types.

Java declares30 native methods;26 appear in this registration table. The four absent here are mark, registerAudioTrackCallback, removeBlockedInetAddress and removeBlockedInet6Address. This table alone does not prove they are unavailable: search for further registration or runtime patching remains necessary. Do not transplant assumed behavior for these names.

## Signature validation and short entry bodies

The extractor now derives JNI descriptors from all Java native declarations (void/boolean/int/long/String/String[] supported), verifies every registered descriptor including its XOR-encoded terminator, and verifies class string at0xdb380 as com/vlite/sdk/jni/Native. All26 descriptors matched. This supersedes the earlier unresolved-signature status; load-time decoder execution is still not audited.

Additional on-disk entry checks: ishk at0x19bcc is RET. s_state at0x19bd0 moves w2 to w0 and tail branches0x24730. setHookProcMaps at0x1a1ec loads a global pointer through GOT0xdaf08, masks its boolean argument to8 bits and stores a32-bit value there, then returns at0x1a1fc. Its callers/readers, GOT relocation target and actual maps filtering remain to audit. setAEnable at0x1aa58 checks an initialization guard and, in the initialized branch, normalizes boolean argument into a byte at0xe2340; alternate initialization branch unreviewed. None proves kernel UID or emulator compatibility. Empty on-disk bodies remain subject to initializer/self-modification verification.

## Registration string load-time decoder located

INIT_ARRAY relocation at0xd73b0 resolves to0x1b080 (.ddvmpdc11032679777497766038), ELF symbol size3668, exclusive end0x1bed4. Bounded full disassembly contains917 instructions, ending RET0x1bed0, with no BL/BLR/conditional branches in that range. It performs scalar/vector byte XOR and writes to data buffers: class at0xdb380 with key0xc8, start_fp name at0xdb3a0 with key0x9d, its signature at0xdb3b0 with key0x58, start_fp_with_arr name at0xdb3e0 with key0x19 and signature at0xdb400 with key0x46 are directly visible examples. This gives actual initializer instruction evidence supporting the earlier bytewise matching; full per-store symbolic execution is still outstanding. First initializer0x17d10 is RET; adjacent code after0x17d14 is not part of that empty initializer body.

Other48 INIT_ARRAY entries remain unreviewed. Do not conclude that all code self-modification is absent merely because this decoder has no calls/branches. On-disk RET observations remain limited to static image until whole initialization/runtime writes are checked. No runtime code integration follows from string decoding itself.

## Proc maps state consumers and export correction

R_AARCH64_RELATIVE relocation at GOT0xdaf08 resolves to0x1450f8, the state written by setHookProcMaps. Full static disassembly identifies direct page+offset reads at0x59f3c/0x59f40,0x5b188/0x5b190 and0x5edf8/0x5edfc. Last read feeds cmp w8,0 at0x5ee0c. First follows strncmp(length6) at0x59f38. Encoded compared string and surrounding flattened flow remain unresolved; these reads prove consumption but not precise proc path matching or filtering semantics.

Correction to early informal claim: JNI_OnLoad is not the only exported symbol in this core library. ELF dynamic symbols also expose startIOHook at0x44ff8,size4720 and numerous bytehook/bh_* functions (e.g. bytehook_hook_all0x38dec). These symbols are concrete analysis entry points; export presence does not prove guest hook installation or working x86/Houdini behavior. Entire binary remains partially audited.

## startIOHook syscall-filter installation boundary

Bounded symbol0x44ff8,size4720 (exclusive end0x46268). At0x461d4..0x461f4 calls prctl(38,1,0,0,0), matching NDK linux/prctl.h PR_SET_NO_NEW_PRIVS. At0x46208..0x46218 calls syscall(277,1,1,sp+0x28): AArch64 asm-generic __NR_seccomp277, SECCOMP_SET_MODE_FILTER1 and SECCOMP_FILTER_FLAG_TSYNC1 verified against bundled NDK headers. Stack0x28 is populated with16-bit length and pointer at0x30, consistent sock_fprog. Return path selects0 for syscall success, otherwise negative errno. This proves a static installation attempt on that path, not successful installation or exact trapped syscalls. Earlier code builds obfuscated filter instructions and mmap region; full filter/handler analysis remains outstanding.

The project IO backend currently uses inline/PLT interception and has no own seccomp/SIGSYS implementation in its cpp files (third-party comments are not implementation). Therefore native parity cannot be inferred from matching libc hook symbol lists. Need decode BPF operations, architecture checks, instruction-pointer exclusions, signal handlers and failure behavior before design/integration; x86/Houdini syscall numbering and translation must be independently validated. No seccomp filter installed in user's device by this audit.

## Alternate-stack trampoline boundary

Bounded set_freesyscall0x17c3c,size96 stores incoming x0 at0xe2280 and x1 at0xe2288, returns w0=0 through flattened control flow. Names alone do not establish values as syscall range/address allowlist; caller/value analysis outstanding.

Export jmp_syscall_handler_with_stack0xb0b44 saves x29/x30 on original stack, sets frame pointer to saved stack, switches sp to incoming x2 at0xb0b4c, BL0x6ddec, restores sp from x29 and saved frame at0xb0b54..0xb0b5c. This is direct alternate-stack call evidence; full callee ABI, callers, signal registration and SIGSYS identity remain unproven. No sigaction/sigaltstack import appeared in inspected dynamic symbol output, which does not exclude direct syscall or dynamically resolved registration. Do not infer absence of signal handling. Full handler/filter reconstruction still required before runtime integration.
