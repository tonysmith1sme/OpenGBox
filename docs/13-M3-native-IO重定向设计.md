# 13 M3 native IO 重定向（已实现，arm64-v8a）

> 状态：**已实现并打包**（`lib/arm64-v8a/libopengbox-io.so`）。
> Hook 基座用 **ShadowHook**（ByteHook 同团队后继项目，MIT），而不是原计划的 ByteHook——
> 原因：`bytedance/android-inline-hook` 仓库已迁移到 ShadowHook，API 更稳定。
> 待办：真机验证（本机无可用虚拟化，无法跑模拟器）。

---

## 1. 为什么必须在 native 做

guest 应用里大量代码写死绝对路径：

```java
new File("/data/data/com.example.app/shared_prefs/x.xml")
new FileOutputStream("/sdcard/Android/data/com.example.app/files/a.bin")
```

这些最终都走 libc 的 `open/openat/fopen/stat/access`，Java 层无法拦截。GBox 的做法（见 `docs/03 §5`）：

- 用 **ByteHook** 内联 Hook libc；
- `Native.start_iobox(...)` 建规则表，`Native.b(stubId)` 一次性下发；
- 同时 Hook `__system_property_get` 做属性伪装。

---

## 2. 本项目的设计

### 2.1 组件划分

```
core/
├── runtime/NativeIo.kt          # JNI 桥（已实现，缺失 so 时降级）
└── src/main/cpp/
    ├── CMakeLists.txt
    ├── io_redirect.cpp          # open/openat/fopen/stat/access/readlink 拦截
    ├── prop_redirect.cpp        # __system_property_get 拦截
    └── third_party/bhook/       # ByteHook（MIT）
```

### 2.2 规则模型

```c
typedef struct {
  const char* guest_pkg;      // com.example.app
  const char* guest_data;     // /data/data/com.example.app
  const char* guest_user0;    // /data/user/0/com.example.app
  const char* guest_ext;      // /storage/emulated/0/Android/data/com.example.app
  const char* host_data;      // /data/user/0/com.tony.opengbox/files/container/users/0/data/com.example.app
  const char* host_ext;       // .../external
} redirect_rule_t;
```

匹配顺序：**最长前缀优先**（与 GBox 的 `Native.addFilterPath/addNeedRevertPath` 等价）。

### 2.3 需要 Hook 的函数（最小集）

| 函数 | 用途 |
|---|---|
| `open`, `open64`, `__open_2`, `openat`, `openat64` | 文件打开 |
| `fopen`, `fopen64` | 流式打开 |
| `stat`, `lstat`, `fstatat`, `__statx` | 路径存在性判断（很多应用靠它判断“是否首次运行”） |
| `access`, `faccessat` | 权限探测 |
| `readlink`, `readlinkat` | `/proc/self/exe`、`/sdcard` 软链 |
| `mkdir`, `mkdirat`, `rename`, `unlink`, `unlinkat` | 写路径 |
| `__system_property_get` | `ro.product.model` 等属性伪装 |

反方向（`/proc/self/maps` 等）**不做**——那属于反检测，见 `docs/10 §3`。

### 2.4 与 Java 的接口（已定）

```kotlin
NativeIo.ensureLoaded(): Status
NativeIo.applyRules(app, guestDataDir, guestExternalDir, hostDataDir, hostExternalDir): Boolean
NativeIo.setEnabled(enabled: Boolean): Boolean
```

JNI 签名：

```cpp
extern "C" JNIEXPORT jboolean JNICALL
Java_com_tony_opengbox_core_runtime_NativeIo_nativeSetRules(
    JNIEnv*, jobject, jstring pkg, jstring guestDataDir, jstring guestExternalDir,
    jstring hostDataDir, jstring hostExternalDir);
```

---

## 3. 施工步骤（已完成）

1. 下载 NDK r28b（`28.1.13356709`）与 CMake 3.22.1，写入 `local.properties` 的 `cmake.dir`；
2. 在 `core/build.gradle.kts` 设置 `ndkPath` / `ndkVersion` / `abiFilters("arm64-v8a")` 与 `externalNativeBuild.cmake`；
3. ShadowHook 以源码 vendored 到 `core/src/main/cpp/third_party/bhook`（MIT，见其 `VENDORED.md`），
   由我们的 `CMakeLists.txt` 直接编译其 `.c/.S`，避免其 `cmake_minimum_required(4.0)` 与 AGP 冲突；
4. `io_redirect.cpp` 在 `JNI_OnLoad` 里 `shadowhook_init` 并安装 hook；
5. 产物：`core/src/main/cpp` → `libopengbox-io.so`，随 APK 打包（已验证 APK 内含该 so）；
6. 验收：guest 写 `/data/data/<pkg>/x` → 落到容器目录；`stat` 能读到；`/sdcard/Android/data/<pkg>` 同理（真机待验）。

---

## 4. 风险与降级

| 风险 | 降级 |
|---|---|
| so 未打包 / 加载失败 | `NativeIo.status == UNAVAILABLE`，仅 Java 层隔离生效，不崩溃 |
| 某些 ROM 上 inline hook 失败 | 同上；日志记录失败原因 |
| 64 位/32 位 ABI 差异 | 两套 so（`arm64-v8a`/`armeabi-v7a`），与 GBox 一致 |
| Google Play 上架政策 | 本项目不上架 Play，见 docs/10 §5 |

---

## 5. 与 GBox 的能力对照（M3 范围）

| GBox | OpenGBox |
|---|---|
| `start_iobox` + 规则下发 | `NativeIo.applyRules`（接口已就绪） |
| `addFilterPath/dont_redirect` | 规则表里支持 `exclude` |
| `addNativeProp`（属性伪造） | `prop_redirect.cpp`（待实现） |
| `mapPidSelfFile`（/proc 伪造） | **不实现**（反检测红线） |
