# Vendored: klead 0.0.1-alpha12

源码自 https://repo1.maven.org/maven2/com/prof18/klead/0.0.1-alpha12/klead-0.0.1-alpha12-sources.jar 原样 vendor 进仓（Apache License 2.0，版权 Marco Gomiero / prof18）。

原因：klead 全系版本（1.0.x 用 Kotlin 2.4 编译、0.0.1-alpha 全系 android 子构件 klead-android 在 Maven Central 404 残缺）都无法作为普通依赖被本项目（Kotlin 2.2.21）消费。vendor 源码用项目自身编译器编译，绕开 metadata 版本与发布残缺两个问题。

若项目未来升 Kotlin ≥2.3，可删本目录换回 Maven 依赖 com.prof18:klead。
