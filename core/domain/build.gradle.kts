plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.library)
}

kotlin {
    // Explicit so the extra jvmShared source set below can hang off it (PLAN.md §12a).
    applyDefaultHierarchyTemplate()

    androidTarget()
    // macOS/desktop app (PLAN.md §12a) -- Compose Desktop on the JVM.
    jvm("desktop")
    // iOS targets stay declared so shared code keeps compiling-on-paper (PLAN.md §12).
    iosX64()
    iosArm64()
    iosSimulatorArm64()

    sourceSets {
        // Plain-JVM code used by both Android and desktop (java.util.zip, java.time, ...).
        val jvmSharedMain by creating { dependsOn(commonMain.get()) }
        androidMain.get().dependsOn(jvmSharedMain)
        getByName("desktopMain").dependsOn(jvmSharedMain)

        commonMain.dependencies {
            implementation(libs.kotlinx.coroutines.core)
            implementation(libs.okio)
        }
        commonTest.dependencies {
            implementation(libs.kotlin.test)
            implementation(libs.kotlinx.coroutines.test)
        }
        androidMain.dependencies {
            implementation(libs.kotlinx.coroutines.android)
        }
    }
}

android {
    namespace = "com.oliverheyme.yomidojo.core.domain"
    compileSdk = libs.versions.android.compileSdk.get().toInt()
    defaultConfig {
        minSdk = libs.versions.android.minSdk.get().toInt()
    }
}
