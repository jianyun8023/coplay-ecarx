plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "run.jianyun.coplay.maphost"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "run.jianyun.coplay.maphost"
        minSdk = 30
        targetSdk = 37
        versionCode = 1
        versionName = "1.0"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}
