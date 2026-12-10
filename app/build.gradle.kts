plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "org.phoenicx.stickermaker"
    compileSdk = 35

    defaultConfig {
        applicationId = "org.phoenicx.stickermaker"
        minSdk = 28
        targetSdk = 34
        versionCode = 1
        versionName = "1.0.0"
    }

    signingConfigs {
        create("phoenicx") {
            storeFile = file("phoenicx.jks")
            storePassword = "phoenicx"
            keyAlias = "phoenicx"
            keyPassword = "phoenicx"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("phoenicx")
        }
        debug {
            signingConfig = signingConfigs.getByName("phoenicx")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}
