# Third-party notices

PocketOrca is Apache-2.0 licensed. It builds on these open-source components:

## Vendored source

- **klead 0.0.1-alpha12** (Apache License 2.0, © Marco Gomiero / prof18) — vendored verbatim from the
  published sources jar into `core/src/commonMain/kotlin/com/prof18/klead/` because no published
  variant is consumable by this project's Kotlin version. See `core/src/commonMain/kotlin/com/prof18/klead/VENDORED-NOTICE.md`.
  Remove the vendored directory and restore the Maven dependency `com.prof18:klead` when the project upgrades past Kotlin 2.2.

## Dependencies

| Artifact | License |
|---|---|
| org.jetbrains.kotlinx: kotlinx-coroutines / serialization-json / datetime / atomicfu | Apache-2.0 |
| androidx.activity: activity-compose | Apache-2.0 |
| io.ktor: ktor-client-core / ktor-client-okhttp | Apache-2.0 |
| com.fleeksoft.ksoup: ksoup | Apache-2.0 |
| org.xerial: sqlite-jdbc | Apache-2.0 |
| com.mikepenz: multiplatform-markdown-renderer-m3 | Apache-2.0 |
| AndroidX / Compose Multiplatform | Apache-2.0 |

All first-party code lives under the `com.pocketorca` package; vendored third-party code is kept
under its original package (`com.prof18`) with provenance documented in-place.
