plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.seltran.kaleidobox"
    compileSdk = 34

    defaultConfig {
        minSdk = 26
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions { jvmTarget = "17" }

    buildFeatures { compose = true }

    composeOptions { kotlinCompilerExtensionVersion = "1.5.14" }

    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
}

/**
 * 插件编译期 API jar 的重建任务（手动跑，不挂进构建图）。
 *
 * 端侧 `kaleido` 工具的 write 动作会用 assets/libs/kaleido/kaleidobox_api.jar 作为 ecj 的 classpath，
 * 插件源码 import 的 KaleidoToolkit / KValue / ToolkitHost / InvokeContext 都必须在这个 jar 里。
 * 一旦改动 core 里的插件 API 签名，必须重新生成，否则设备上编译出来的 dex 会链接到旧签名。
 *
 *   ./gradlew :kaleidobox:compileDebugKotlin :kaleidobox:kaleidoApiJar
 *
 * 顺便把 PluginCompiler.API_JAR_V 的版本串加一，强制设备重新解包。
 */
val kaleidoApiJar by tasks.registering(Jar::class) {
    group = "kaleido"
    description = "把 core 插件 API 类打成 assets/libs/kaleido/kaleidobox_api.jar"
    dependsOn("compileDebugKotlin")
    archiveFileName.set("kaleidobox_api.jar")
    destinationDirectory.set(layout.projectDirectory.dir("src/main/assets/libs/kaleido"))
    from(layout.buildDirectory.dir("tmp/kotlin-classes/debug")) {
        include("com/seltran/kaleidobox/core/**")
    }
    // 只留类，不携带本机绝对路径等信息
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.05.00")
    implementation(composeBom)

    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.annotation:annotation:1.7.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.7.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.7.0")
    implementation("androidx.activity:activity-compose:1.9.0")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.8.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
}
