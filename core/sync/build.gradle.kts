plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.serialization)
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
        // Plain-JVM code shared by Android and desktop (the Drive sync backend).
        val jvmSharedMain by creating { dependsOn(commonMain.get()) }
        androidMain.get().dependsOn(jvmSharedMain)
        getByName("desktopMain").dependsOn(jvmSharedMain)

        commonMain.dependencies {
            implementation(project(":core:domain"))
            implementation(libs.kotlinx.coroutines.core)
            implementation(libs.kotlinx.serialization.json)
            implementation(libs.ktor.client.core)
            implementation(libs.ktor.client.contentnegotiation)
            implementation(libs.ktor.serialization.json)
        }
        androidMain.dependencies {
            implementation(libs.ktor.client.okhttp)
            // AppAuth (OAuth2/PKCE) is Android-only; the Drive backend it authenticates for
            // lives in this module's androidMain accordingly (PLAN.md §10).
            implementation(libs.appauth)
            // Persists AppAuth's AuthState the same way SmbCredentialStore (composeApp)
            // persists the SMB password: EncryptedSharedPreferences, AES256-GCM via Keystore.
            implementation(libs.androidx.security.crypto)
        }
        getByName("desktopMain").dependencies {
            implementation(libs.ktor.client.okhttp)
            // Tokens in the macOS Keychain (PLAN.md §12a).
            implementation(libs.java.keyring)
        }
        commonTest.dependencies { implementation(libs.kotlin.test) }
        getByName("desktopTest").dependencies { implementation(libs.ktor.client.mock) }
    }
}

android {
    namespace = "com.oliverheyme.yomidojo.core.sync"
    compileSdk = libs.versions.android.compileSdk.get().toInt()
    defaultConfig { minSdk = libs.versions.android.minSdk.get().toInt() }
}
