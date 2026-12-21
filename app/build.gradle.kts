plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val buildNumber: String = System.getenv("NOVA_BUILD_NUMBER") ?: "0"

android {
    namespace = "com.nova.navigation"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.nova.navigation"
        minSdk = 26
        targetSdk = 34
        versionCode = (buildNumber.toIntOrNull() ?: 0) + 1
        versionName = buildNumber
    }

    signingConfigs {
        // Fixed key so every build can update the previous one. No secrets inside.
        create("nova") {
            storeFile = file("nova-debug.jks")
            storePassword = "novadebug"
            keyAlias = "novadebug"
            keyPassword = "novadebug"
        }
    }

    buildTypes {
        getByName("release") {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("nova")
        }
        getByName("debug") {
            signingConfig = signingConfigs.getByName("nova")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.mapbox.maps:android:11.10.2")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("androidx.security:security-crypto:1.1.0-alpha06")
    implementation("com.google.android.gms:play-services-code-scanner:16.1.0")
    implementation("com.google.zxing:core:3.5.3")
}
