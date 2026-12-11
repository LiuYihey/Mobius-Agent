plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("com.google.devtools.ksp")
    id("com.google.dagger.hilt.android")
}

android {
    namespace = "com.mobius.agent"
    compileSdk = 35

    defaultConfig {
        // 对外品牌是 Mobius Agent；applicationId 是安装/数据兼容标识，不能随改名更换。
        applicationId = "com.deepfocus.app"
        minSdk = 26
        targetSdk = 35
        // Mobius v1.0.0 - 独立新应用（基于 FocusCat 1.5.0 逻辑重写）
        // v1.0.0：
        //   1. 蓝色大肥鱼陪伴：专注时大肥鱼陪读、投喂大白饭提升好感度
        //   2. 统计页改为 AI 对话页：大肥鱼可感知应用使用与专注时长
        //   3. 人格卡可自定义 + 用户自填 OpenAI 兼容 API 长期存储
        //   4. 主动性引擎：按概率掷骰触发大肥鱼主动行为
        //
        // 版本号规则（见 .trae/rules/project_rules.md「版本号与 Release」）：
        // **小幅改动一律不改版本号**，保持 1.0.0。
        // 需要改版本号时，必须是用户明确说「改版本号」。
        versionCode = 100
        versionName = "1.0.0"

        testInstrumentationRunner = "com.mobius.agent.HiltTestRunner"
        vectorDrawables {
            useSupportLibrary = true
        }

        // ABI 拆分：仅保留 arm64-v8a（现代 64 位 ARM 设备，覆盖 99%+ 真机）
        // 排除 x86/x86_64（模拟器架构）和 armeabi-v7a（老旧 32 位），显著减小原生库体积
        ndk {
            abiFilters += "arm64-v8a"
        }
    }

    // 签名配置：优先从环境变量读取（CI/CD 友好），fallback 到 gradle.properties
    // P0-1：避免在项目内 gradle.properties 长期保存明文密码，
    // 推荐通过环境变量或 ~/.gradle/gradle.properties（用户级，不入项目仓库）注入
    signingConfigs {
        create("release") {
            // 优先级：MOBIUS_* > 旧 DEEPFOCUS_* 环境变量 / Gradle 属性。
            // 旧键名仅为本机签名兼容保留，不是对外品牌。
            val storeFilePath = (System.getenv("MOBIUS_STORE_FILE")
                ?: project.findProperty("MOBIUS_STORE_FILE") as String?
                ?: System.getenv("DEEPFOCUS_STORE_FILE")
                ?: project.findProperty("DEEPFOCUS_STORE_FILE") as String?)
            val storePasswordVal = (System.getenv("MOBIUS_STORE_PASSWORD")
                ?: project.findProperty("MOBIUS_STORE_PASSWORD") as String?
                ?: System.getenv("DEEPFOCUS_STORE_PASSWORD")
                ?: project.findProperty("DEEPFOCUS_STORE_PASSWORD") as String?)
            val keyAliasVal = (System.getenv("MOBIUS_KEY_ALIAS")
                ?: project.findProperty("MOBIUS_KEY_ALIAS") as String?
                ?: System.getenv("DEEPFOCUS_KEY_ALIAS")
                ?: project.findProperty("DEEPFOCUS_KEY_ALIAS") as String?)
            val keyPasswordVal = (System.getenv("MOBIUS_KEY_PASSWORD")
                ?: project.findProperty("MOBIUS_KEY_PASSWORD") as String?
                ?: System.getenv("DEEPFOCUS_KEY_PASSWORD")
                ?: project.findProperty("DEEPFOCUS_KEY_PASSWORD") as String?)

            if (storeFilePath != null && storePasswordVal != null &&
                keyAliasVal != null && keyPasswordVal != null
            ) {
                storeFile = file(storeFilePath)
                storePassword = storePasswordVal
                keyAlias = keyAliasVal
                keyPassword = keyPasswordVal
            }
        }
    }

    buildTypes {
        release {
            // 启用代码混淆和压缩，减小 APK 体积
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            // 应用签名配置（若已配置）
            // P1-5：未配置签名密钥时输出明确警告，避免用户拿到未签名 APK 后困惑无法安装
            val storeFilePath = (System.getenv("MOBIUS_STORE_FILE")
                ?: project.findProperty("MOBIUS_STORE_FILE") as String?
                ?: System.getenv("DEEPFOCUS_STORE_FILE")
                ?: project.findProperty("DEEPFOCUS_STORE_FILE") as String?)
            if (storeFilePath != null) {
                signingConfig = signingConfigs.getByName("release")
            } else {
                logger.warn("Mobius Agent release: 未配置签名密钥（MOBIUS_STORE_FILE 等属性缺失），" +
                    "生成的 APK 将无法在真机安装。请在 ~/.gradle/gradle.properties 或项目根 gradle.properties 配置签名信息。")
            }
        }
        debug {
            // debug 也开代码压缩：这个 App 带了 109 个动画 + 58 张表情包，
            // 不压缩的话 classes.dex 能到 40MB，整个 APK 近 100MB。
            // 关掉 minify 不影响调试（断点、logcat 都在），
            // 只是没有完整的行号信息。
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            versionNameSuffix = "-debug"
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
        compose = true
        buildConfig = true
    }

    testOptions {
        // 纯逻辑单测里会走到 android.util.Log 之类的桩，默认不 mock 会直接抛异常
        unitTests.isReturnDefaultValues = true
    }

    composeOptions {
        // 1.5.15 匹配 Compose 1.7.x（1.5.8 仅支持 Compose 1.6.x）
        kotlinCompilerExtensionVersion = "1.5.15"
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

// P1-4：Room schema 导出目录，编译期生成 JSON schema 用于追踪数据库版本变化
ksp {
    arg("room.schemaLocation", "${projectDir}/schemas")
}

dependencies {
    // AndroidX 核心
    implementation("androidx.core:core-ktx:1.12.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.activity:activity-compose:1.9.3")

    // Compose
    // 2024.09.03 → Compose 1.7.3：提供 LineBreak.Paragraph（等价 CSS text-wrap: pretty，
    // 避免正文末行孤字），以及 SharedTransition 等新动画 API
    implementation(platform("androidx.compose:compose-bom:2024.09.03"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.navigation:navigation-compose:2.7.7")

    // Room 数据库
    implementation("androidx.room:room-runtime:2.6.1")
    implementation("androidx.room:room-ktx:2.6.1")
    ksp("androidx.room:room-compiler:2.6.1")

    // Hilt 依赖注入
    implementation("com.google.dagger:hilt-android:2.51")
    ksp("com.google.dagger:hilt-compiler:2.51")
    implementation("androidx.hilt:hilt-navigation-compose:1.2.0")

    // WorkManager —— 主动 agent 的后台唤醒
    // 2026-11-18：进程内协程调度器在 App 被杀后就停了，
    // 用户不在 App 里就收不到大肥鱼主动发的消息。
    // WorkManager 由系统调度，进程死了也能跑起来。
    implementation("androidx.work:work-runtime-ktx:2.9.1")
    implementation("androidx.hilt:hilt-work:1.2.0")
    ksp("androidx.hilt:hilt-compiler:1.2.0")

    // DataStore
    implementation("androidx.datastore:datastore-preferences:1.0.0")

    // Coroutines
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.7.3")

    // Lottie 动画 - 用于复杂庆祝/进食动画
    implementation("com.airbnb.android:lottie-compose:6.4.0")
    // 与当前 Compose 1.7 对齐的背景模糊；低版本自动使用半透明 tint。
    implementation("dev.chrisbanes.haze:haze:1.1.1")

    // Media3 ExoPlayer - 用于猫咪进食/活动视频播放
    implementation("androidx.media3:media3-exoplayer:1.2.1")
    implementation("androidx.media3:media3-ui:1.2.1")
    implementation("androidx.media3:media3-common:1.2.1")

    // 调试工具
    debugImplementation("androidx.compose.ui:ui-tooling")
    debugImplementation("androidx.compose.ui:ui-test-manifest")

    // 单元测试 —— 锁住产品模型的不变量（食物只有大白饭 / 无 mood / FEED 只留白饭类）
    testImplementation("junit:junit:4.13.2")
    // Android SDK 的 org.json 在本地 JVM 测试中是 stub；仅测试使用完整实现。
    testImplementation("org.json:json:20240303")

    // 仪器测试 —— 在设备上真跑「草稿 → 测试 → 推送」这条闭环（不需要模型）
    androidTestImplementation("androidx.test.ext:junit:1.1.5")
    androidTestImplementation("androidx.test:runner:1.5.2")
    androidTestImplementation("com.google.dagger:hilt-android-testing:2.51")
    kspAndroidTest("com.google.dagger:hilt-compiler:2.51")
}

// 仪器测试 APK 自己过一遍 R8，规则单独给
androidComponents {
    onVariants { variant ->
        variant.androidTest?.proguardFiles?.add(layout.projectDirectory.file("androidTest-proguard.pro"))
    }
}
