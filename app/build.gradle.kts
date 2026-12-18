plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val luxinKeystorePath = System.getenv("LUXIN_KEYSTORE_PATH")?.takeIf { it.isNotBlank() }
val luxinKeystorePassword = System.getenv("LUXIN_KEYSTORE_PASSWORD")?.takeIf { it.isNotBlank() }
val luxinKeyAlias = System.getenv("LUXIN_KEY_ALIAS")?.takeIf { it.isNotBlank() }
val luxinKeyPassword = System.getenv("LUXIN_KEY_PASSWORD")?.takeIf { it.isNotBlank() }
val hasUnifiedSigning = luxinKeystorePath != null &&
    file(luxinKeystorePath).isFile &&
    luxinKeystorePassword != null &&
    luxinKeyAlias != null &&
    luxinKeyPassword != null
val moduleVersionCode = System.getenv("LUXIN_VERSION_CODE")?.toIntOrNull()?.takeIf { it >= 2 } ?: 2

android {
    namespace = "com.appsample.export"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.appsample.export"
        minSdk = 26
        targetSdk = 35
        versionCode = moduleVersionCode
        versionName = "1.1.0-luxin"
    }

    signingConfigs {
        if (hasUnifiedSigning) {
            create("luxin") {
                storeFile = file(luxinKeystorePath!!)
                storePassword = luxinKeystorePassword
                keyAlias = luxinKeyAlias
                keyPassword = luxinKeyPassword
                enableV1Signing = true
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        debug {
            if (hasUnifiedSigning) {
                signingConfig = signingConfigs.getByName("luxin")
            }
        }
        release {
            if (hasUnifiedSigning) {
                signingConfig = signingConfigs.getByName("luxin")
            }
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        viewBinding = true
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.constraintlayout:constraintlayout:2.2.0")
    implementation("androidx.activity:activity-ktx:1.9.3")

    testImplementation("junit:junit:4.13.2")
}
