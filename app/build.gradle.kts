plugins {
    id("com.android.application")
}

android {
    namespace = "me.forever17.biliunseal"
    compileSdk = 36

    defaultConfig {
        applicationId = "me.forever17.biliunseal"
        minSdk = 32
        targetSdk = 36
        versionCode = 2
        versionName = "6.11.0"
        // 宿主 6.10.0 在目标机上只带 arm64-v8a 的 native 库（config.arm64_v8a split，primaryCpuAbi=arm64-v8a），其余 ABI 的 DexKit 库用不上
        ndk { abiFilters += "arm64-v8a" }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // 仅本地 adb 安装，暂不做发布签名
            signingConfig = signingConfigs.getByName("debug")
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
