plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.serialization")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "io.github.nomadcxx.duck"
    compileSdk { version = release(37) { minorApiLevel = 1 } }
    buildToolsVersion = "37.0.0"
    defaultConfig {
        applicationId = "io.github.nomadcxx.duck"
        minSdk = 33
        targetSdk = 37
        versionCode = 5
        versionName = "0.4.1"
        // -PtestApp builds a second app beside the real one, for trying things on throwaway servers.
        if (project.hasProperty("testApp")) applicationIdSuffix = ".test"
    }
    signingConfigs {
        val ksPath = System.getenv("DUCK_KEYSTORE_PATH")
        if (!ksPath.isNullOrBlank()) {
            create("release") {
                storeFile = file(ksPath)
                storePassword = System.getenv("DUCK_STORE_PASSWORD")
                keyAlias = System.getenv("DUCK_KEY_ALIAS")
                keyPassword = System.getenv("DUCK_KEY_PASSWORD")
            }
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Prefer CI release keystore when provided; otherwise local debug key so updates install cleanly unless -PunsignedRelease is set.
            val envRelease = signingConfigs.findByName("release")
            if (envRelease != null) signingConfig = envRelease
            else if (!project.hasProperty("unsignedRelease")) signingConfig = signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { compose = true }
    lint { htmlReport = false; textReport = true }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.12.00"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.13.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.1")
    implementation("com.squareup.okhttp3:okhttp:5.5.1")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")
    implementation("io.coil-kt.coil3:coil-compose:3.7.0")
    implementation("io.coil-kt.coil3:coil-network-okhttp:3.7.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("com.squareup.okhttp3:mockwebserver3:5.5.1")
}
