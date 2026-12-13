plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.library)
    alias(libs.plugins.compose.multiplatform)
    alias(libs.plugins.compose.compiler)
}

kotlin {
    // Explicit so the extra jvmShared source set below can hang off it (PLAN.md §12a).
    applyDefaultHierarchyTemplate()

    androidTarget()
    // macOS/desktop app (PLAN.md §12a) -- Compose Desktop on the JVM.
    jvm("desktop")
    iosX64()
    iosArm64()
    iosSimulatorArm64()

    sourceSets {
        // Plain-JVM code used by both Android and desktop (java.util.zip, java.time, ...).
        val jvmSharedMain by creating { dependsOn(commonMain.get()) }
        androidMain.get().dependsOn(jvmSharedMain)
        getByName("desktopMain").dependsOn(jvmSharedMain)

        commonMain.dependencies {
            implementation(project(":core:domain"))
            implementation(project(":core:source"))
            implementation(compose.runtime)
            implementation(compose.ui)
            implementation(libs.kotlinx.coroutines.core)
        }
        commonTest.dependencies {
            implementation(libs.kotlin.test)
        }
        getByName("desktopMain").dependencies {
            // PDF chapters on desktop (PLAN.md §12a) -- pure Java, renders via AWT.
            implementation(libs.pdfbox)
        }
        androidMain.dependencies {
            // PDF chapters (PLAN.md §16) — Android-only Pdfium binding; the iOS actual of
            // pageProviderFor will use PDFKit or Pdfium-via-cinterop at bring-up instead.
            implementation(libs.pdfiumandroid)
        }
    }
}

android {
    namespace = "com.oliverheyme.yomidojo.core.reader"
    compileSdk = libs.versions.android.compileSdk.get().toInt()
    defaultConfig { minSdk = libs.versions.android.minSdk.get().toInt() }
}
