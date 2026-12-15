plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.hvacvoice.reports"
    compileSdk = 36

    defaultConfig {
        // NOTE: applicationId can be changed before Play Store launch.
        // After publishing it can never change (changing it = a brand-new app).
        applicationId = "com.hvacvoice.reports"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "1.0"
    }

    // Permanent signing (same pattern as the font app): when the workflow
    // provides the keystore via env vars (GitHub Secrets), sign with that
    // one key so updates install over the old app. Without env vars, fall
    // back to the default debug key so the test build never breaks.
    // Debug-signed builds from different runs may need uninstall/reinstall.
    val keystorePath = System.getenv("KEYSTORE_PATH")
    val hasPermanentKey = !keystorePath.isNullOrEmpty() &&
        file(keystorePath).exists()
    signingConfigs {
        if (hasPermanentKey) {
            create("permanent") {
                storeFile = file(keystorePath)
                storePassword = System.getenv("KEYSTORE_PASSWORD")
                keyAlias = System.getenv("KEY_ALIAS")
                keyPassword = System.getenv("KEY_PASSWORD")
                storeType = "PKCS12"
            }
        }
    }

    buildTypes {
        debug {
            if (hasPermanentKey) {
                signingConfig = signingConfigs.getByName("permanent")
            }
        }
        release {
            if (hasPermanentKey) {
                signingConfig = signingConfigs.getByName("permanent")
            }
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

// No third-party dependencies on purpose: framework widgets only,
// so there is almost nothing that can break the first build.
dependencies {
}
