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
            abiFilters += listOf("arm64-v8a")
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

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    testImplementation(libs.junit)
}
