plugins {
    id("com.android.application")
}

android {
    namespace = "com.qianxiao1234.miuiisland"
    compileSdk = 35
    buildToolsVersion = "35.0.0"

    defaultConfig {
        applicationId = "com.qianxiao1234.miuiisland"
        minSdk = 28
        targetSdk = 33
        versionCode = 1
        versionName = "1.0.0"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    packaging {
        resources {
            merges += "META-INF/xposed/*"
            excludes += "META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    compileOnly("io.github.libxposed:api:102.0.0")
    // SuperLyric 歌词 API（本地 AAR，避免 JitPack 网络依赖）
    implementation(group = "", name = "SuperLyricApi", version = "4.0", ext = "aar")
    implementation("org.jetbrains.kotlin:kotlin-stdlib:2.0.20")
}
