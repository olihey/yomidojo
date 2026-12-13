plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.library)
}

kotlin {
    androidTarget()
    // macOS/desktop app (PLAN.md §12a) -- Compose Desktop on the JVM.
    jvm("desktop")
    iosX64()
    iosArm64()
    iosSimulatorArm64()

    sourceSets {
        commonMain.dependencies {
            // okio.Source and domain SourceCapability appear in MangaSource's public API,
            // so expose them with `api` — consumers implementing MangaSource need them.
            api(project(":core:domain"))
            api(libs.okio)
            implementation(libs.kotlinx.coroutines.core)
        }
        commonTest.dependencies {
            implementation(libs.kotlin.test)
        }
    }
}

android {
    namespace = "com.oliverheyme.yomidojo.core.source"
    compileSdk = libs.versions.android.compileSdk.get().toInt()
    defaultConfig { minSdk = libs.versions.android.minSdk.get().toInt() }
}
