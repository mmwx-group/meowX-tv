import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val local = Properties().apply {
    rootProject.file("local.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
}

// 内核：缺省是子模块 core/，本机联调用 local.properties 的 core.dir 指到别的工作树
val coreDir = rootProject.file(local.getProperty("core.dir") ?: "core")
val coreAar = coreDir.resolve("build/MeowRustTunnel-multi.aar")

android {
    namespace = "net.meowx.tv"
    compileSdk = 36
    ndkVersion = "28.2.13676358"

    defaultConfig {
        applicationId = "net.meowx.tv"
        minSdk = 23
        targetSdk = 36
        versionCode = (findProperty("tvCode") as String?)?.toInt() ?: 201
        versionName = (findProperty("tvVersion") as String?) ?: "0.2.1"
        ndk.abiFilters += listOf("armeabi-v7a", "arm64-v8a")
        // 老盒子断电后时钟会归零：比安装包还早的时间一定是错的
        buildConfigField("long", "BUILD_TIME", "${System.currentTimeMillis()}L")
        // 联调时可以用 -PupdateUrl=http://… 指到自己的清单
        buildConfigField("String", "UPDATE_URL", "\"${findProperty("updateUrl") ?: "https://dl.miaomiaowux.com/meowx/latest.json"}\"")
    }

    buildFeatures {
        aidl = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }

    signingConfigs {
        // 发布签名：app/keystore.jks 加 local.properties 里的三项，都不进仓库；Actions 从 secret 写出来
        create("release") {
            storeFile = file("keystore.jks")
            storePassword = local.getProperty("storePassword")
            keyAlias = local.getProperty("keyAlias")
            keyPassword = local.getProperty("keyPassword")
        }
        configureEach {
            enableV1Signing = true   // 安卓 6 只认 v1
            enableV2Signing = true
        }
    }

    buildTypes {
        release {
            // 本机没有发布签名时用调试签名，只能自己测：和发布包互相覆盖不了
            signingConfig = signingConfigs.getByName(if (file("keystore.jks").exists()) "release" else "debug")
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    // 库解压到磁盘再加载：老系统直接从安装包里加载有兼容问题，下载包也小一半
    packaging { jniLibs.useLegacyPackaging = true }
}

// 许可声明随安装包走（assets/licenses）：本仓库的 LICENSE 与 NOTICE，加内核的 NOTICE 和第三方许可全文
val licenses = tasks.register<Sync>("licenses") {
    from(rootProject.file("LICENSE"), rootProject.file("NOTICE.md"))
    from(coreDir) {
        include("NOTICE.md", "THIRD_PARTY_LICENSES.txt")
        rename { "core-$it" }
    }
    // 本地联调包可以随 AAR 提供源码说明；正常子模块构建按 tag 取源码。
    if (local.getProperty("core.dir") != null) {
        from(coreDir.resolve("build/core-SOURCE.txt"))
    }
    from(coreDir.resolve("chromium-net")) {
        include("LICENSE", "licenses/*.txt")
        into("chromium-net")
    }
    into(layout.buildDirectory.dir("licenses/licenses"))
}
android.sourceSets["main"].assets.srcDir(layout.buildDirectory.dir("licenses"))
tasks.named("preBuild") { dependsOn(licenses) }

dependencies {
    // 除内核外不引第三方库（连 AndroidX 也不用）：它们的新版默认最低安卓 7
    require(coreAar.isFile) { "找不到内核：$coreAar。先在内核目录跑 MEOWX_ANDROID_API=23 MEOWX_ANDROID_ABIS=\"armeabi-v7a arm64-v8a\" bash build.sh" }
    implementation(files(coreAar))

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20180813")
}
