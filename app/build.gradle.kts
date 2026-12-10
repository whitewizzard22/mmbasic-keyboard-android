plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.mmbasic.keyboard"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.mmbasic.keyboard"
        minSdk = 26
        targetSdk = 34
        versionCode = 39
        versionName = "3.18"
    }

    // A fixed key, so each new build installs over the previous one
    // (your settings are kept). It's a personal app, so the password is not secret.
    signingConfigs {
        create("mmbasic") {
            storeFile = file("mmbasic.keystore")
            storePassword = "mmbasic123"
            keyAlias = "mmbasic"
            keyPassword = "mmbasic123"
        }
    }

    buildTypes {
        getByName("debug") {
            signingConfig = signingConfigs.getByName("mmbasic")
        }
        getByName("release") {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("mmbasic")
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
