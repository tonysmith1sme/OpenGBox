plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

/**
 * compileSdk 默认 37；CI 上如果公共 SDK 仓库还没有 platform 37，
 * 工作流会传 `-Popengbox.compileSdk=36` 降级构建（见 .github/workflows/ci.yml）。
 */
val compileSdkOverride = (findProperty("opengbox.compileSdk") as String?)?.toIntOrNull()

android {
    namespace = "com.tony.opengbox"
    compileSdk {
        version = release(compileSdkOverride ?: 37)
    }

    defaultConfig {
        applicationId = "com.tony.opengbox"
        minSdk = 26
        // 与 GBox 保持一致：targetSdk 28 以放宽 hidden API 访问（Activity.attach 等）
        targetSdk = 28
        versionCode = 1
        versionName = "0.1.0"

        // 只打包容器支持的 ABI（compose 自带的 x86 版 libandroidx.graphics.path.so 会被剔除）。
        // x86_64 是为了在模拟器上验证 JNI 绑定：该 ABI 的 libopengbox-io 走降级后端
        // （无 inline hook，规则表/属性表仍可用），体积极小，不影响真机分发。
        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64")
        }

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    lint {
        // 刻意保持 targetSdk 28（hidden API 放宽，与 GBox 一致），也不上架 Google Play，
        // 因此关闭 release 期的 targetSdk 过期检查
        checkReleaseBuilds = false
        disable += setOf("ExpiredTargetSdkVersion")
    }

    androidResources {
        // 内置预置包（microG APK）本身已是压缩格式：assets 合并到 app 后是否再压由这里决定。
        // 不压缩 = 运行时解包是一次裸拷贝（省 1~2 秒的 inflate）。
        noCompress += listOf("apk")
    }

    buildFeatures {
        compose = true
    }

    /**
     * 可选签名：CI 通过环境变量传入（见 .github/workflows/ci.yml）。
     *
     * 仓库里不放 keystore；没有这些变量时 `assembleRelease` 产出 `-unsigned.apk`，
     * 本地构建行为与以前完全一致。
     *
     * 注意：这段必须排在 `buildTypes` **之前** —— `signingConfigs.create` 是在
     * 执行到这里时才注册的，放后面 `findByName("ci")` 永远是 null。
     */
    signingConfigs {
        val storePath = System.getenv("OPENGBOX_KEYSTORE")
        val storePasswordEnv = System.getenv("OPENGBOX_KEYSTORE_PASSWORD")
        val aliasEnv = System.getenv("OPENGBOX_KEY_ALIAS")
        val keyPasswordEnv = System.getenv("OPENGBOX_KEY_PASSWORD")
        if (!storePath.isNullOrBlank() && !storePasswordEnv.isNullOrBlank() && !aliasEnv.isNullOrBlank()) {
            create("ci") {
                storeFile = file(storePath)
                storePassword = storePasswordEnv
                keyAlias = aliasEnv
                keyPassword = keyPasswordEnv ?: storePasswordEnv
            }
        }
    }

    buildTypes {
        debug {
            // 调试包保留完整符号，方便真机抓协议
            isMinifyEnabled = false
        }
        release {
            // R8 会把未引用的 material-icons-extended 图标整类删掉（约 9 MB）
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            // CI 里给了签名材料就签，没给就产出未签名的 APK（工作流会明确标注）
            signingConfig = signingConfigs.findByName("ci")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

dependencies {
    implementation(project(":core"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    debugImplementation(libs.androidx.compose.ui.tooling)

    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
}
