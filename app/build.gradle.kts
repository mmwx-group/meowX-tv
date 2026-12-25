import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val local = Properties().apply {
    rootProject.file("local.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
}

// 内核：缺省是子模块 core/，本机联调用 local.properties 的 core.dir 指到别的工作树
val coreAar = rootProject.file(local.getProperty("core.dir") ?: "core").resolve("build/MeowRustTunnel-multi.aar")

android {
    namespace = "net.meowx.tv"
    compileSdk = 36
    ndkVersion = "28.2.13676358"

    defaultConfig {
        applicationId = "net.meowx.tv"
        minSdk = 23
        targetSdk = 36
        versionCode = (findProperty("tvCode") as String?)?.toInt() ?: 2
        versionName = (findProperty("tvVersion") as String?) ?: "0.1.0"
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

dependencies {
    // 除内核外不引第三方库（连 AndroidX 也不用）：它们的新版默认最低安卓 7
    require(coreAar.isFile) { "找不到内核：$coreAar。先在内核目录跑 MEOWX_ANDROID_API=23 MEOWX_ANDROID_ABIS=\"armeabi-v7a arm64-v8a\" bash build.sh" }
    implementation(files(coreAar))
}
