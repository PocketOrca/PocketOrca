import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.util.Properties

plugins {
    kotlin("multiplatform")
    kotlin("plugin.compose")
    kotlin("plugin.serialization")
    id("org.jetbrains.compose")
    id("com.android.application")
}

kotlin {
    androidTarget {
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_17)
        }
    }

    sourceSets {
        commonMain.dependencies {
            implementation(compose.runtime)
            implementation(compose.foundation)
            implementation(compose.animation)
            implementation(compose.material3)
            implementation(compose.ui)
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
            implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")
            // markdown 渲染锁 0.38.1（Kotlin 2.2.21/Compose 1.9 代）；0.40.x+ 与 runtime
            // Compose 1.9.3 方法签名不匹配（vc8 真机 NoSuchMethodError 实锤），禁升。
            implementation("com.mikepenz:multiplatform-markdown-renderer-m3:0.38.1")
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")
        }
        androidMain.dependencies {
            implementation(project(":core"))
            implementation("androidx.activity:activity-compose:1.10.1")
            implementation("io.ktor:ktor-client-core:3.2.3")
            implementation("io.ktor:ktor-client-okhttp:3.2.3")
        }
    }
}

android {
    namespace = "com.pocketorca.bot"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.pocketorca.bot"
        minSdk = 29
        targetSdk = 36
        versionCode = 80
        versionName = "0.1.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // v0.1.0 正式签名（用户 1224 拍板换正式 keystore）：密码在 ~/keystores/pocketorca-sign.properties（chmod 600，不入库）
            signingConfig = if (File(System.getProperty("user.home") + "/keystores/pocketorca-sign.properties").exists())
                signingConfigs.create("release") {
                    val p = Properties()
                    File(System.getProperty("user.home") + "/keystores/pocketorca-sign.properties").inputStream().use { p.load(it) }
                    storeFile = File(p.getProperty("storeFile"))
                    storePassword = p.getProperty("storePassword")
                    keyAlias = p.getProperty("keyAlias")
                    keyPassword = p.getProperty("keyPassword")
                }
            else signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true // vc70：设置页显性显示 versionName 用（Brand.android.kt 读 BuildConfig.VERSION_NAME）
    }

    // lint-vital 在本机 AGP 上崩溃（"For input string: 37.2"，工具链 bug，非代码问题），
    // release 出包不依赖它；R8 已单独跑通。
    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }

    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }
}
