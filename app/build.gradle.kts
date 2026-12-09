plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.serialization")
}

android {
    namespace = "com.seltran"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.seltran"
        minSdk = 26
        targetSdk = 34
        versionCode = 84
        versionName = "1.0.0"
        // 构建指纹：终端/自检里直接可见，杜绝"装的到底是不是新包"的版本错位问题。
        // 优先取构建命令注入的 -PBUILD_COMMIT=<远端HEAD>（发布包必须带，与 GitHub main 一一对应）；
        // 没注入时退回本地 git（开发期）。
        val _gitShort = (project.findProperty("BUILD_COMMIT") as String?)
            ?.takeIf { it.isNotBlank() }
            ?: try {
                val p = Runtime.getRuntime().exec(arrayOf("git", "-C", rootDir.absolutePath, "rev-parse", "--short", "HEAD"))
                p.inputStream.bufferedReader().readText().trim().ifEmpty { "unknown" }
            } catch (_: Exception) { "unknown" }
        val _ts = System.currentTimeMillis()
        buildConfigField("String", "BUILD_STAMP", "\"build-$_ts commit-$_gitShort\"")
        // 真 PTY（forkpty）：静态 busybox 直接挂在 PTY 上，不需要 proot。
        externalNativeBuild {
            cmake {
                cppFlags += ""
                arguments += "-DANDROID_STL=none"
            }
        }
        ndk { abiFilters += "arm64-v8a" }
    }

    signingConfigs {
        create("release") {
            storeFile = file("seltran-release.keystore")
            storePassword = "seltran2026"
            keyAlias = "seltran"
            keyPassword = "seltran2026"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("release")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    externalNativeBuild {
        cmake { path = file("src/main/cpp/CMakeLists.txt") }
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true; buildConfig = true }
    composeOptions { kotlinCompilerExtensionVersion = "1.5.14" }
    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
        // 与 manifest 的 extractNativeLibs=true 配套：so 压缩进 APK、安装时解到 lib 目录。
        // 换来的是「任何设备/任何安装器都能 dlopen」——体积大 ~1MB，值得。
        jniLibs.useLegacyPackaging = true
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.05.00")
    implementation(composeBom)

    // 后台虚拟屏：Seltran 的 Shower 客户端（app_process 服务 + AIDL + H.264 视频流）
    implementation(project(":showerclient"))
    implementation(project(":kaleidobox"))

    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.7.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.7.0")
    implementation("androidx.activity:activity-compose:1.9.0")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    // Seltran 虚拟屏悬浮窗原样引用了这套图标别名（TI），不加就整份编不过
    implementation("br.com.devsrsouza.compose.icons:tabler-icons-android:1.1.1")
    implementation("androidx.datastore:datastore-preferences:1.1.1")

    // Shizuku：真实集成（授权后用 shell 级 pm grant 授予被系统限制的权限）
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
    implementation("dev.rikka.shizuku:aidl:13.1.5")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.6.3")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.squareup.okhttp3:okhttp-sse:4.12.0")
    // SeltranBox 脚本匣引擎：Rhino 跑 .sbox 里的 JavaScript，Jsoup 做 CSS/结构化抽取。
    //
    // ⚠️ 版本不能随便往回调/往前跳，这里踩过坑（v1.9.73 修）：
    //   rhino 1.7.14 的 `JavaMembers` 在**类初始化阶段**直接引用
    //   `javax.lang.model.SourceVersion.latestSupported()`（Java SE 的 java.compiler 模块），
    //   Android Dex 里根本没有这个类 —— 常量池是直接 Methodref，不是 Class.forName，
    //   所以连 try/catch 都兜不住，一进 `Context.enter()` 就
    //   `NoClassDefFoundError: Failed resolution of: Ljavax/lang/model/SourceVersion`，
    //   紧接着 `JavaMembers` 一起挂。表现就是「连 console.log('hi') 都跑不起来」，
    //   而报错信息看起来又跟脚本毫无关系。
    //   实测三个版本（拆 jar 逐类扫描 + JVM 跑真实 prelude）：
    //     1.7.13 → 无 javax.lang.model，但**模板字符串不插值**（`${x}` 原样输出），ES6 残缺
    //     1.7.14 → 有 javax.lang.model 直接引用 ❌ Android 必崩
    //     1.7.15 → 已移除该引用 ✅，且保留模板字符串；唯一的 jdk11 分支只用
    //              Proxy/Method/InvocationTargetException，Android 全都支持
    //   所以锁 1.7.15：既修掉根因，又不牺牲 ES6。升级前务必先跑
    //   `SeltranBoxRuntime.engineProbe()` 自检，别再让 JDK-only API 混进来。
    implementation("org.mozilla:rhino:1.7.15")
    implementation("org.jsoup:jsoup:1.17.2")
    // 无线调试 ADB（TLS 导出密钥）+ 密钥/证书生成 + SAF 工作区
    implementation("org.conscrypt:conscrypt-android:2.5.2")
    implementation("org.bouncycastle:bcprov-jdk15on:1.70")
    implementation("org.bouncycastle:bcpkix-jdk15on:1.70")
    implementation("androidx.documentfile:documentfile:1.0.1")
    // 真正的文档能力：WebViewAssetLoader 渲染 docx/xlsx/pptx/pdf（内置 mammoth/xlsx/pdf.js）
    implementation("androidx.webkit:webkit:1.9.0")
    // AI 生成真正的 Office 文档（docx/xlsx）
    implementation("org.apache.poi:poi:5.2.5")
    implementation("org.apache.poi:poi-ooxml:5.2.5")
    implementation("stax:stax-api:1.0.1")

    debugImplementation("androidx.compose.ui:ui-tooling")
    testImplementation("junit:junit:4.13.2")
    // JVM 单测里 android.jar 的 org.json 是 stub（抛 "not mocked"），
    // UiCardParser 等用 org.json 的解析测试需要真实实现才能跑。
    testImplementation("org.json:json:20231013")
}

android {
    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }
}
