plugins {
    id("com.android.application")
}

android {
    namespace = "com.taqi.hawall"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.taqi.hawall"
        // Android 8+: WebViewClient.onRenderProcessGone (renderer-crash recovery) needs API 26.
        minSdk = 26
        // Kept at 33 on purpose (sideloaded, never on a store). Targeting 35/36 would bring:
        //  - Android 15: 6-hour daily cap on dataSync foreground services (SensorService runs 24/7)
        //    and no dataSync/camera foreground service start from BOOT_COMPLETED;
        //  - Android 15: forced edge-to-edge; Android 16: orientation/resize locks ignored on tablets.
        // None of that helps a wall kiosk. Android 16 still installs targetSdk >= 24 without fuss.
        targetSdk = 33
        versionCode = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()
        versionName = "1.0.${System.getenv("GITHUB_RUN_NUMBER") ?: "0"}"

    }

    // No native code any more (the browser engine is the system WebView), so one APK fits every ABI.

    signingConfigs {
        create("release") {
            val ks = System.getenv("KEYSTORE_FILE")
            if (ks != null && file(ks).exists()) {
                storeFile = file(ks)
                storePassword = System.getenv("KEYSTORE_PASSWORD")
                keyAlias = System.getenv("KEY_ALIAS")?.takeIf { it.isNotBlank() } ?: "hawall"
                keyPassword = System.getenv("KEY_PASSWORD")?.takeIf { it.isNotBlank() }
                    ?: System.getenv("KEYSTORE_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            val rel = signingConfigs.getByName("release")
            signingConfig = if (rel.storeFile != null) rel else signingConfigs.getByName("debug")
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

dependencies {
    implementation("com.squareup.okhttp3:okhttp:4.12.0")   // websocket for HA commands
}
