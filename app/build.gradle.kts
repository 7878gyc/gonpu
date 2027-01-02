import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.gonpu.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.gonpu.app"
        minSdk = 29
        targetSdk = 35
        versionCode = 10
        versionName = "0.9.0-m1"

        ndk {
            // 引擎只有 arm64-v8a 产物
            abiFilters += "arm64-v8a"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlin {
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_17)
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        dex {
            // 压缩 classes.dex（默认 0% 存储，APK 约 28MB；压缩后约 12MB，便于分发/上传）
            useLegacyPackaging = true
        }
        jniLibs {
            // libkatago.so 实际是 PIE 可执行文件：必须解压落盘才能被 ProcessBuilder 执行
            useLegacyPackaging = true
            // 它是预编译产物，不能被 strip（保留原始字节）
            keepDebugSymbols += "**/libkatago*.so"
        }
    }
}

dependencies {
    implementation(project(":engine"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.documentfile)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui.tooling.preview)
    debugImplementation(libs.androidx.compose.ui.tooling)
}
