plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

// 把 src/main/player 打包成随包内嵌的 .mscs，再并入 assets/players 与单测资源。
val packagePlayerPreset = tasks.register<Zip>("packagePlayerPreset") {
    from("src/main/player")
    archiveFileName.set("classic.mscs")
    destinationDirectory.set(layout.buildDirectory.dir("generated/player-assets/players"))
}

android {
    namespace = "com.musicone.sample.classicplayer"
    compileSdk = 37
    // 私有资源使用独立包 ID；保留宿主 0x7f 给共享 Compose/AndroidX 资源，兼容 API 23。
    androidResources { additionalParameters += listOf("--package-id", "0x79", "--allow-reserved-package-id") }
    defaultConfig {
        applicationId = "com.musicone.sample.classicplayer"
        minSdk = 23
        targetSdk = 37
        versionCode = 1
        versionName = "0.1"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { compose = true }
    sourceSets.getByName("main").assets.srcDir("build/generated/player-assets")
    // 单测直接从类路径读取音源清单、方案源文件与生成的 .mscs。
    sourceSets.getByName("test").resources.srcDir("src/main/assets")
    sourceSets.getByName("test").resources.srcDir("src/main/player")
    sourceSets.getByName("test").resources.srcDir("build/generated/player-assets")
    testOptions { unitTests.isReturnDefaultValues = true }
    signingConfigs.getByName("debug") {
        enableV1Signing = true
        enableV2Signing = true
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = false
            // 示例包仅用于本地验证，不参与正式分发，发布构建沿用调试签名。
            signingConfig = signingConfigs.getByName("debug")
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "source-rules.pro")
        }
    }
}

tasks.named("preBuild") { dependsOn(packagePlayerPreset) }
tasks.matching { it.name.startsWith("test") }.configureEach { dependsOn(packagePlayerPreset) }

dependencies {
    // 与宿主共享 Kotlin 标准库，外部包不得携带另一份运行时。
    compileOnly("org.jetbrains.kotlin:kotlin-stdlib:2.3.21")
    if (findProject(":source-sdk") != null) compileOnly(project(":source-sdk"))
    else compileOnly(files(providers.gradleProperty("sourceSdk").get()))
    compileOnly("androidx.compose.runtime:runtime:1.11.4")
    compileOnly("androidx.compose.ui:ui:1.11.4")
    compileOnly("androidx.compose.foundation:foundation:1.11.4")
    compileOnly("androidx.compose.material3:material3:1.4.0")
    compileOnly("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    testImplementation("org.jetbrains.kotlin:kotlin-stdlib:2.3.21")
    if (findProject(":source-sdk") != null) testImplementation(project(":source-sdk"))
    else testImplementation(files(providers.gradleProperty("sourceSdk").get()))
    testImplementation("androidx.compose.runtime:runtime:1.11.4")
    testImplementation("androidx.compose.ui:ui:1.11.4")
}

// 根工程不会读取子模块 gradle.properties，运行产物显式排除宿主共享的 Kotlin 运行时。
configurations.configureEach {
    if (name.endsWith("RuntimeClasspath") && !name.contains("UnitTest", ignoreCase = true)) {
        exclude(group = "org.jetbrains.kotlin", module = "kotlin-stdlib")
        exclude(group = "org.jetbrains.kotlin", module = "kotlin-stdlib-jdk7")
        exclude(group = "org.jetbrains.kotlin", module = "kotlin-stdlib-jdk8")
    }
}

tasks.register<Sync>("packageDebugSource") {
    dependsOn("assembleDebug")
    from(layout.buildDirectory.dir("outputs/apk/debug")) { include("*.apk") }
    into(layout.buildDirectory.dir("outputs/source-packs/debug"))
    rename { "classic-player-0.1.mscm" }
}

tasks.register<Sync>("packageReleaseSource") {
    dependsOn("assembleRelease")
    from(layout.buildDirectory.dir("outputs/apk/release")) { include("*.apk") }
    into(layout.buildDirectory.dir("outputs/source-packs/release"))
    rename { "classic-player-0.1.mscm" }
}
