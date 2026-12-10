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
        versionCode = 2
        versionName = "2.0.0"
        ndk {
            abiFilters += listOf("arm64-v8a")
        }
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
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

dependencies {
    // yt-dlp for Android: downloads videos from YouTube, Instagram and many other sites
    implementation("io.github.junkfood02.youtubedl-android:library:0.17.4")
}
