plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "com.tony.opengbox.probe"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "com.tony.opengbox.probe"
        minSdk = 26
        targetSdk = 34
        versionCode = 1
        versionName = "1.0"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

dependencies {
    implementation("com.google.android.play:integrity:1.6.0")
}
