plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.serialization")
}

android {
    namespace = "com.seltranbox.app"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.seltranbox"
        minSdk = 26          // dispatchGesture(24+) / MediaProjection(21+)，取 26
        targetSdk = 34
        versionCode = 1
        versionName = "1.1.0"
    }
    buildTypes {
        debug { isDebuggable = true }
        release { isMinifyEnabled = true; proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro") }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { viewBinding = true }
}

dependencies {
    implementation(project(":core:model"))
    implementation(project(":core:bridge"))
    implementation(project(":runtime"))
    implementation(project(":runtime:rhino"))
    implementation(project(":channel"))
    implementation(project(":api"))
    implementation(project(":packager"))
    implementation(project(":host"))
    implementation(project(":inrt"))
    implementation(project(":debug-bridge"))

    implementation("org.mozilla:rhino:1.7.16")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.lifecycle:lifecycle-service:2.8.4")
    implementation("androidx.work:work-runtime-ktx:2.9.1")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.jsoup:jsoup:1.18.1")          // 爬虫 HTML 解析 / CSS 选择器
    implementation("dev.rikka.shizuku:api:13.1.5")   // 可选 Shizuku 通道
}
