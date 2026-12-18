plugins {
    alias(libs.plugins.android.library)
}

/** 与 :app 一致：CI 可用 `-Popengbox.compileSdk=36` 降级（公共仓库没有 platform 37 时）。 */
val compileSdkOverride = (findProperty("opengbox.compileSdk") as String?)?.toIntOrNull()

android {
    namespace = "com.tony.opengbox.core"
    compileSdk {
        version = release(compileSdkOverride ?: 37)
    }

    // 本机工具链优先（Windows 开发机把 NDK 放在仓库外），CI 上不存在这个目录，
    // 就交给 AGP 按 ndkVersion 从 SDK 里找 —— 否则仓库里的绝对路径会让 CI 直接失败。
    val localNdk = file("E:/OpenGBox/.tools/ndk/android-ndk-r28b")
    if (localNdk.isDirectory) {
        ndkPath = localNdk.absolutePath
    }
    ndkVersion = "28.1.13356709"

    defaultConfig {
        minSdk = 26
        consumerProguardFiles("consumer-rules.pro")

        ndk {
            // arm64 为主，arm32 兼容老设备（ShadowHook 两种 ABI 都支持，走完整 hook 后端）。
            // x86_64 只为**模拟器验证**：该 ABI 上没有 inline hook 后端，
            // 库仍然编译并导出全部 JNI 方法（规则表/属性表可用），只是不接管 libc。
            abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64")
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }

    androidResources {
        // 内置预置包（microG APK）本身已是压缩格式：不再二次压缩，
        // 这样运行时解包是一次裸拷贝，避免每次安装都去 inflate 95 MB。
        noCompress += listOf("apk")
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    implementation(libs.apksig)
    implementation(libs.androidx.core.ktx)
    implementation("androidx.activity:activity-ktx:1.9.3")
    testImplementation(libs.junit)
    // 单测需要真实的 org.json（android.jar 里的是桩，optString 会 NPE）
    testImplementation(libs.org.json)
}
