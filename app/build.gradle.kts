plugins {
    id("com.android.application")
    kotlin("android")
    kotlin("plugin.compose")
}

// Optional: sign with your own key by setting these (see README). Without them the debug key is used.
val keystore = providers.environmentVariable("WALKITALL_KEYSTORE")

// Goes up with every build on GitHub, since Android only installs an update with a higher number.
val build = providers.environmentVariable("WALKITALL_BUILD").orNull?.toInt() ?: 1

android {
    namespace = "dev.walkitall.app"
    compileSdk = 36
    defaultConfig {
        applicationId = "dev.walkitall.app"
        minSdk = 29
        targetSdk = 36
        versionCode = build
        versionName = "1.0.$build"
        buildConfigField("boolean", "DIAGNOSTICS", providers.gradleProperty("walkitall.diagnostics").get())
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64") }
    }
    if (keystore.isPresent) {
        signingConfigs.create("own") {
            storeFile = file(keystore.get())
            storePassword = System.getenv("WALKITALL_KEYSTORE_PASSWORD")
            keyAlias = System.getenv("WALKITALL_KEY_ALIAS") ?: "walkitall"
            keyPassword = System.getenv("WALKITALL_KEYSTORE_PASSWORD")
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("own") ?: signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    testOptions.unitTests.isIncludeAndroidResources = true
}
kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

dependencies {
    implementation(project(":core"))
    implementation(platform("androidx.compose:compose-bom:2025.09.00"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.4")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.4")
    implementation("androidx.work:work-runtime-ktx:2.10.5")
    implementation("com.google.android.gms:play-services-location:21.3.0")
    implementation("com.google.android.gms:play-services-auth:21.4.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.10.2")
    implementation("org.maplibre.gl:android-sdk:11.13.5")

    testImplementation(kotlin("test-junit"))
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.16")
    testImplementation("androidx.test:core:1.7.0")
    testImplementation("androidx.work:work-testing:2.10.5")
    testImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
