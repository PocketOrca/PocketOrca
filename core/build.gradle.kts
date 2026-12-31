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
            // D 组 HTTP：与 composeApp 同版本（3.2.3，本机 gradle 缓存已有，勿升级）
            implementation("io.ktor:ktor-client-core:3.2.3")
            // W3：klead 正文抽取——vendor alpha12 源码进 commonMain（见 com/prof18/klead/VENDORED-NOTICE.md），
            // 依赖只补 ksoup（HTML 解析，Kotlin 2.3.10 编译 metadata 可读）+ atomicfu
            implementation("com.fleeksoft.ksoup:ksoup:0.2.6")
            implementation("org.jetbrains.kotlinx:atomicfu:0.33.0")
        }
        jvmMain.dependencies {
            implementation("org.xerial:sqlite-jdbc:3.46.0.0")
            implementation("io.ktor:ktor-client-okhttp:3.2.3")
        }
        androidMain.dependencies {
            implementation("io.ktor:ktor-client-okhttp:3.2.3")
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")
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
    jvmArgs("-Dfile.encoding=UTF-8", "-Duser.timezone=Asia/Shanghai")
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
