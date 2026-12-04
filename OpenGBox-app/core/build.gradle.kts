plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "com.tony.opengbox.core"
    compileSdk {
        version = release(37)
    }

    ndkPath = "E:/OpenGBox/.tools/ndk/android-ndk-r28b"
    ndkVersion = "28.1.13356709"

    defaultConfig {
        minSdk = 26
        consumerProguardFiles("consumer-rules.pro")

        ndk {
            // arm64 为主，arm32 兼容老设备（ShadowHook 两种 ABI 都支持）
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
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
    implementation(libs.androidx.core.ktx)
    implementation("androidx.activity:activity-ktx:1.9.3")
    testImplementation(libs.junit)
    // 单测需要真实的 org.json（android.jar 里的是桩，optString 会 NPE）
    testImplementation(libs.org.json)
}
