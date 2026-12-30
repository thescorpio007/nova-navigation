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
        manifestPlaceholders["appLabel"] = "Nova Navigation"
        buildConfigField("boolean", "A5", "false")
        minSdk = 26
        targetSdk = 34
        versionCode = (buildNumber.toIntOrNull() ?: 0) + 1
        versionName = buildNumber
    }

    // Two apps from one code base: "full" draws the map with the OpenGL map engine; "lite" (for car boxes with old chips
    // that have no OpenGL ES 3.0) draws the map itself on a normal canvas. Same package, same signature, same features.
    flavorDimensions += "chip"
    productFlavors {
        create("full") { dimension = "chip" }
        create("lite") { dimension = "chip" }
        // build 216: third app for Android 5 (test only): own package and name, the Lite map, runs from Android 5 (API 21)
        create("a5") {
            dimension = "chip"
            applicationIdSuffix = ".a5"
            minSdk = 21
            manifestPlaceholders["appLabel"] = "Nova A5"
            buildConfigField("boolean", "A5", "true")
        }
    }
    sourceSets { getByName("a5") { java.srcDir("src/lite/java") } }
    buildFeatures { buildConfig = true }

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
        isCoreLibraryDesugaringEnabled = true
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    "fullImplementation"("com.mapbox.maps:android:11.10.2")
    "liteImplementation"("com.mapbox.mapboxsdk:mapbox-sdk-geojson:6.9.0")
    "liteImplementation"("com.google.code.gson:gson:2.10.1")
    "a5Implementation"("com.mapbox.mapboxsdk:mapbox-sdk-geojson:6.9.0")
    "a5Implementation"("com.google.code.gson:gson:2.10.1")
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.0.4")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("androidx.security:security-crypto:1.1.0-alpha06")
    implementation("com.google.android.gms:play-services-code-scanner:16.1.0")
    implementation("com.google.zxing:core:3.5.3")
}
