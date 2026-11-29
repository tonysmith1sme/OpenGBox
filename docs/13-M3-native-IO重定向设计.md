# 13 M3 native IO 重定向设计（待接入 NDK）

> 状态：**Java 层已完成，native 层待构建**。
> 本文把 M3 的 native 部分写成可直接施工的规格，避免“知道要做但不知道怎么做”。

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

## 3. 施工步骤（有 NDK 的机器上）

1. `sdkmanager "ndk;27.2.12479018" "cmake;3.22.1"`
2. 把 ByteHook 以 submodule 或源码方式放入 `third_party/bhook`；
3. `core/build.gradle.kts` 增加：
   ```kotlin
   android { externalNativeBuild { cmake { path = file("src/main/cpp/CMakeLists.txt") } } }
   ```
4. `io_redirect.cpp` 里用 `bytehook_hook_all("libc.so", "open", (void*) proxy_open, nullptr, &orig_open)`；
5. `JNI_OnLoad` 里初始化 bhook，并注册规则；
6. 在 `GuestActivityHost.start()` 里调用 `NativeIo.applyRules(...)`（已留好位置）；
7. 验收：guest 写 `/data/data/<pkg>/x` → 落到容器目录；`stat` 能读到；`/sdcard/Android/data/<pkg>` 同理。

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
