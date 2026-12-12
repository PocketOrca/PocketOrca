import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    kotlin("multiplatform")
    kotlin("plugin.serialization")
    id("com.android.library")
}

kotlin {
    androidTarget {
        compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
    }
    jvm {
        compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
    }

    sourceSets {
        commonMain.dependencies {
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
            implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")
            implementation("org.jetbrains.kotlinx:kotlinx-datetime:0.6.2")
        }
        jvmMain.dependencies {
            implementation("org.xerial:sqlite-jdbc:3.46.0.0")
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
        }
        jvmTest.dependencies {
            implementation("org.xerial:sqlite-jdbc:3.46.0.0")
        }
    }
}

// jvmTest 必须钉 locale/TZ：sun.jnu.encoding 跟随 LC_ALL，C locale 下中文文件名（设定.md/记忆.md）
// 会被映射成同一个 "??.md" 互相覆盖 → 文件层 golden 全废（BC-2b/BC-3b 各踩一次）。
tasks.withType<Test>().configureEach {
    environment("LC_ALL", "C.UTF-8")
    environment("TZ", "Asia/Shanghai")
    jvmArgs("-Dfile.encoding=UTF-8")
}

android {
    namespace = "com.pocketorca.bot.core"
    compileSdk = 36

    defaultConfig {
        minSdk = 29
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
