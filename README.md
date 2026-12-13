# YomiDojo (KMP)

Cross-platform manga reader — Kotlin Multiplatform + Compose Multiplatform, SQLDelight,
AniList metadata. **Android now; iOS deferred** until a Mac is available (designed-for, not
dropped — see [`docs/PLAN.md`](docs/PLAN.md) §12).

- **Architecture & phased plan:** [`docs/PLAN.md`](docs/PLAN.md) (source of truth)
- **Pre-Phase-0 spikes:** [`docs/SPIKES.md`](docs/SPIKES.md)

## Modules

```
composeApp/        Compose MP UI + entry points (Android live; iOS stubbed)
core/domain        entities, frozen deterministic IDs, ioDispatcher
core/data          SQLDelight schema + driver (expect/actual)
core/source        MangaSource abstraction
core/scanner       filename parser (vol/chapter) + corpus
core/reader        PageProvider seam
core/metadata      AniList MetadataProvider
core/sync          SyncBackend (device-independent keys)
```

## Build (Android)

First time — generate the Gradle wrapper jar (not committed), then sync:

```
gradle wrapper --gradle-version 8.11.1
./gradlew :core:domain:testDebugUnitTest :core:scanner:testDebugUnitTest   # logic tests
./gradlew :composeApp:assembleDebug                                        # Android APK
```

## Build (macOS desktop)

Compose Desktop on the JVM (PLAN.md §12a). Local folders + CBZ/image chapters for now.

```
./gradlew :composeApp:run          # run the desktop app (any OS)
./gradlew :composeApp:packageDmg   # build YomiDojo.dmg (on a Mac)
```

Needs JDK 17+ and the Android SDK (`sdk.dir` in `local.properties`), since Gradle also configures
the Android modules. With Homebrew's JDK, packaging needs
`-Pcompose.desktop.packaging.checkJdkVendor=false` (Compose warns about Homebrew JDKs; it works).
The output is in `composeApp/build/compose/binaries/main/dmg/`.

Sign-in uses the same `local.properties` OAuth client ids as Android and opens your browser. For
OneDrive, add `http://localhost` as a redirect URI on the Azure app registration (platform
"Mobile and desktop applications") once.

> The version set in `gradle/libs.versions.toml` is the **pinned matrix** (PLAN.md §13).
> Verify it resolves on the first sync; bump versions one at a time. The `cmp-navigation`
> alpha in particular must be checked against the Compose Multiplatform version.

## Conventions

- All logic in `commonMain`; no `Dispatchers.IO` there — use `ioDispatcher` (owned by `core:domain`).
- Deterministic IDs + upsert scans — never duplicate the library. ID hash is **frozen**.
- Manga defaults to RTL; reading direction flows through the pager.
- iOS `actual`s are kept compiling-on-paper so bring-up later is wiring, not redesign.
