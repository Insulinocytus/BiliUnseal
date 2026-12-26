plugins {
    id("com.android.application")
}

// -Pprobe：探测版，记录经过 hook 的每个请求；版本名带 -probe 后缀，避免被当成正式版发布
val probe = providers.gradleProperty("probe").isPresent

android {
    namespace = "me.forever17.biliunseal"
    compileSdk = 36

    defaultConfig {
        applicationId = "me.forever17.biliunseal"
        minSdk = 32
        targetSdk = 36
        versionCode = 4
        versionName = "6.11.0.2"
        if (probe) versionNameSuffix = "-probe"
        buildConfigField("boolean", "PROBE", probe.toString())
        // 宿主 6.10.0 在目标机上只带 arm64-v8a 的 native 库（config.arm64_v8a split，primaryCpuAbi=arm64-v8a），其余 ABI 的 DexKit 库用不上
        ndk { abiFilters += "arm64-v8a" }
    }

    buildFeatures { buildConfig = true }

    signingConfigs {
        // 跨项目共用的发布密钥，备份在 Bitwarden 条目「Android release keystore」；密码由 fnox 注入
        create("release") {
            storeFile = file("${System.getProperty("user.home")}/.config/android/release.p12")
            storePassword = System.getenv("ANDROID_KEYSTORE_PASSWORD")
            keyAlias = "release"
            keyPassword = System.getenv("ANDROID_KEYSTORE_PASSWORD")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    compileOnly("io.github.libxposed:api:102.0.0")
    implementation("org.luckypray:dexkit:2.3.1")
    testImplementation("junit:junit:4.13.2")
}
