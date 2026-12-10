plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.androidemucs.stemtest"
    compileSdk = 35
    ndkVersion = "27.2.12479018"

    defaultConfig {
        applicationId = "com.androidemucs.stemtest"
        minSdk = 29
        targetSdk = 34
        versionCode = 1
        versionName = "0.1"
        ndk { abiFilters += "arm64-v8a" }
        externalNativeBuild {
            cmake { arguments("-DANDROID_STL=c++_shared") }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    // A fixed key kept in the repo. CI makes a new debug key on every run,
    // so each APK had a different signature and Android refused to update
    // ("package conflicts with an existing package"). With one fixed key,
    // every new APK installs over the previous one.
    // Test app only: anyone with this repo can sign with this key.
    signingConfigs {
        create("stemtest") {
            storeFile = file("stemtest.keystore")
            storeType = "pkcs12"
            storePassword = "stemtest"
            keyAlias = "stemtest"
            keyPassword = "stemtest"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("stemtest")
        }
        debug {
            signingConfig = signingConfigs.getByName("stemtest")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }

    lint { checkReleaseBuilds = false }
}
