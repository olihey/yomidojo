package com.oliverheyme.yomidojo

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.key.Keyer
import coil3.request.Options
import com.oliverheyme.yomidojo.core.data.DatabaseDriverFactory
import com.oliverheyme.yomidojo.core.data.LibraryRepository
import com.oliverheyme.yomidojo.core.data.createMangaDatabase
import com.oliverheyme.yomidojo.core.metadata.AniListMetadataProvider
import com.oliverheyme.yomidojo.core.metadata.KitsuMetadataProvider
import com.oliverheyme.yomidojo.core.scanner.LibraryScanner
import com.russhwolf.settings.PreferencesSettings
import io.ktor.client.HttpClient
import androidx.compose.runtime.LaunchedEffect
import com.oliverheyme.yomidojo.core.sync.DesktopGoogleAuthManager
import com.oliverheyme.yomidojo.core.sync.DesktopMicrosoftAuthManager
import com.oliverheyme.yomidojo.core.sync.GoogleDriveSyncBackend
import com.oliverheyme.yomidojo.core.sync.NoOpFavoritesBackend
import com.oliverheyme.yomidojo.core.sync.NoOpMetadataAliasBackend
import com.oliverheyme.yomidojo.core.sync.OAuthTokenProvider
import com.oliverheyme.yomidojo.core.sync.SecretStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import okio.Path.Companion.toOkioPath
import java.awt.FileDialog
import java.awt.Frame
import java.io.File
import java.util.prefs.Preferences
import javax.swing.JFileChooser

/**
 * Desktop (macOS) entry point (PLAN.md §12a): the desktop twin of MainActivity's wiring. Same
 * sources (local folders, SMB, OneDrive, Google Drive), PDF, and Google Drive sync; sign-in goes
 * through the system browser and tokens/passwords live in the macOS Keychain. No periodic
 * background scans or syncs (Oli, 2026-12-13): sync runs on launch, on window focus, and after
 * progress changes, like the Android app's foreground triggers.
 */
fun main() {
    val dirs = AppDirs.resolve()
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    val secrets = SecretStore(File(dirs.data, "secrets"))

    // OAuth client ids come from local.properties via the launcher's -D flags (build.gradle.kts).
    val googleAuth = DesktopGoogleAuthManager(
        clientId = System.getProperty("yomidojo.google.clientId").orEmpty(),
        clientSecret = System.getProperty("yomidojo.google.clientSecret")?.ifBlank { null },
        store = secrets,
    )
    val microsoftAuth = DesktopMicrosoftAuthManager(
        clientId = System.getProperty("yomidojo.microsoft.clientId").orEmpty(),
        store = secrets,
    )

    val localSource = LocalFileMangaSource()
    val source = ConfigurableMangaSource(localSource)
    val database = createMangaDatabase(DatabaseDriverFactory(File(dirs.data, "manga.db")).create())
    val repository = LibraryRepository(database)
    val coversDir = File(dirs.data, "covers").absolutePath
    val pdfCacheDir = File(dirs.cache, "pdf").absolutePath

    val imageLoader = ImageLoader.Builder(PlatformContext.INSTANCE)
        .components {
            add(Keyer<MangaCover> { cover, _: Options -> cover.cacheKey })
            add(DesktopCoverFetcher.Factory(source, repository, coversDir, pdfCacheDir))
            add(
                Keyer<MangaPage> { page, _: Options ->
                    if (page.sliceCount > 1) "${page.model}#${page.index}@${page.slice}/${page.sliceCount}" else "${page.model}#${page.index}"
                },
            )
            add(DesktopPageFetcher.Factory(source, pdfCacheDir))
        }
        .diskCache {
            DiskCache.Builder()
                .directory(File(dirs.cache, "image_cache").toOkioPath())
                .maxSizeBytes(512L * 1024 * 1024)
                .build()
        }
        .build()
    SingletonImageLoader.setSafe { imageLoader }

    // java.util.prefs: ~/Library/Preferences/com.oliverheyme.yomidojo.plist on macOS.
    val settings = PreferencesSettings(Preferences.userRoot().node("com/oliverheyme/yomidojo"))
    val prefs = LibraryPreferences(settings)
    val appPrefs = AppPreferences(settings)
    val readerPrefs = ReaderPreferences(settings)
    val metadataProviders = MetadataProviders(AniListMetadataProvider(), KitsuMetadataProvider())
    val coverClient = HttpClient()
    val enricher = MetadataEnricher(
        repository, { metadataProviders.get(appPrefs.metadataProvider.value) }, metadataProviders::byName, coverClient, coversDir,
    )

    val syncState = MutableStateFlow<SyncState>(if (googleAuth.isSignedIn()) SyncState.SignedIn else SyncState.SignedOut)
    val oneDriveAuthState = MutableStateFlow<OneDriveAuthState>(
        if (microsoftAuth.isSignedIn()) OneDriveAuthState.SignedIn else OneDriveAuthState.SignedOut,
    )
    val runSync: suspend () -> Unit = { runSyncIfEnabled(appPrefs, googleAuth, repository) }
    val syncScheduler = ProgressSyncScheduler(appScope) { runSync() }
    val drive = { GoogleDriveSyncBackend(googleAuth) }

    val viewModel = LibraryViewModel(
        repository, LibraryScanner(source), source, localSource,
        smbSourceFactory = DesktopSmbSourceFactory(secrets),
        oneDriveSourceFactory = DesktopOneDriveSourceFactory(microsoftAuth),
        googleDriveSourceFactory = DesktopGoogleDriveSourceFactory(googleAuth),
        prefs = prefs, enricher = enricher, appPreferences = appPrefs, coversDir = coversDir,
        clearImageCache = { imageLoader.diskCache?.clear(); imageLoader.memoryCache?.clear() },
        requestSync = syncScheduler::requestSync,
        statusRefresher = StatusRefresher(repository, metadataProviders::byName, appPrefs),
    )
    val graph = AppGraph(
        repository, source, viewModel, readerPrefs, appPrefs,
        metadataProviders, enricher, coverClient, coversDir, pdfCacheDir, syncState,
        requestSync = syncScheduler::requestSync,
        syncNow = runSync,
        // No periodic background sync on desktop; the toggle just records the preference.
        onBackgroundSyncEnabledChanged = { enabled -> appPrefs.setBackgroundSyncEnabled(enabled) },
        fetchProgressJson = { if (googleAuth.isSignedIn()) drive().fetchRawProgressJson() else null },
        fetchMetadataAliasesJson = { if (googleAuth.isSignedIn()) drive().fetchRawMetadataAliasesJson() else null },
        fetchFavoritesJson = { if (googleAuth.isSignedIn()) drive().fetchRawFavoritesJson() else null },
        clearProgressJson = { if (googleAuth.isSignedIn()) drive().clearProgress() },
        clearMetadataAliasesJson = { if (googleAuth.isSignedIn()) drive().clearMetadataAliases() },
        clearFavoritesJson = { if (googleAuth.isSignedIn()) drive().clearFavorites() },
        exportJsonFile = { fileName, content ->
            chooseFile("Export", fileName, FileDialog.SAVE)?.writeText(content)
        },
        pickJsonFile = {
            chooseFile("Import", null, FileDialog.LOAD)?.let { runCatching { it.readText() }.getOrNull() }
        },
        importProgressJson = { json -> if (googleAuth.isSignedIn()) drive().pushRawProgressJson(json) },
        importMetadataAliasesJson = { json -> if (googleAuth.isSignedIn()) drive().pushRawMetadataAliasesJson(json) },
        importFavoritesJson = { json -> if (googleAuth.isSignedIn()) drive().pushRawFavoritesJson(json) },
        // Was never passed on desktop, so the Debug section (JSON view/export/import) never showed.
        isDebugBuild = System.getProperty("yomidojo.debugTools") == "true",
    )

    application {
        val windowState = rememberWindowState(width = 1100.dp, height = 800.dp)
        Window(
            onCloseRequest = ::exitApplication,
            title = "YomiDojo",
            icon = appIcon,
            state = windowState,
            // Reader keyboard shortcuts (PLAN.md §12a). Arrow keys are physical sides (Right = what
            // the Android volume-down key does, so RTL still reads right to left); Down and Page
            // Down always mean "next page in reading order". All of these only act while a chapter
            // is open (their handlers are null otherwise), so typing elsewhere is unaffected.
            onPreviewKeyEvent = { event ->
                if (event.type != KeyEventType.KeyDown) return@Window false
                val fullscreen = windowState.placement == WindowPlacement.Fullscreen
                fun toggleFullscreen(): Boolean {
                    windowState.placement = if (fullscreen) WindowPlacement.Floating else WindowPlacement.Fullscreen
                    return true
                }
                // macOS's own full-screen shortcut, anywhere in the app.
                if (event.key == Key.F && event.isMetaPressed && event.isCtrlPressed) return@Window toggleFullscreen()
                if (event.isMetaPressed || event.isCtrlPressed || event.isAltPressed) return@Window false
                val reader = VolumeKeyBus.onReaderCommand ?: return@Window false
                when (event.key) {
                    Key.DirectionRight -> VolumeKeyBus.onVolumeKey?.invoke(true) == true
                    Key.DirectionLeft -> VolumeKeyBus.onVolumeKey?.invoke(false) == true
                    Key.PageDown, Key.DirectionDown -> VolumeKeyBus.onPageKey?.invoke(true) == true
                    Key.PageUp, Key.DirectionUp -> VolumeKeyBus.onPageKey?.invoke(false) == true
                    Key.Spacebar -> reader(ReaderCommand.TOGGLE_OVERLAY)
                    Key.MoveHome -> reader(ReaderCommand.FIRST_PAGE)
                    Key.MoveEnd -> reader(ReaderCommand.LAST_PAGE)
                    Key.F -> toggleFullscreen()
                    // Leave full screen first, then hide the overlay, then close the chapter.
                    Key.Escape -> if (fullscreen) toggleFullscreen() else reader(ReaderCommand.CLOSE)
                    else -> false
                }
            },
        ) {
            // Foreground sync: on launch and whenever the window regains focus (Android's onStart).
            LaunchedEffect(window) {
                appScope.launch { runSync() }
                window.addWindowFocusListener(object : WindowAdapter() {
                    override fun windowGainedFocus(e: WindowEvent?) { appScope.launch { runSync() } }
                })
            }
            App(
                graph,
                onPickFolder = {
                    chooseFolder()?.let { folder -> viewModel.onFolderPicked(folder.absolutePath, folder.name) }
                },
                onSignIn = {
                    if (!googleAuth.isConfigured) {
                        syncState.value = SyncState.Error("Google sync isn't set up yet — see local.properties")
                    } else {
                        syncState.value = SyncState.SigningIn
                        appScope.launch {
                            val outcome = googleAuth.signIn()
                            syncState.value = outcome.fold(
                                onSuccess = { appPrefs.setSyncEnabled(true); SyncState.SignedIn },
                                onFailure = { SyncState.Error(it.message ?: "Sign-in failed") },
                            )
                            if (outcome.isSuccess) runSync()
                        }
                    }
                },
                onSignOut = { googleAuth.signOut(); appPrefs.setSyncEnabled(false); syncState.value = SyncState.SignedOut },
                oneDriveAuthState = oneDriveAuthState,
                onOneDriveSignIn = {
                    if (!microsoftAuth.isConfigured) {
                        oneDriveAuthState.value = OneDriveAuthState.Error("OneDrive isn't set up yet — see local.properties")
                    } else {
                        oneDriveAuthState.value = OneDriveAuthState.SigningIn
                        appScope.launch {
                            oneDriveAuthState.value = microsoftAuth.signIn().fold(
                                onSuccess = { OneDriveAuthState.SignedIn },
                                onFailure = { OneDriveAuthState.Error(it.message ?: "Sign-in failed") },
                            )
                        }
                    }
                },
                googleDriveSourceFactory = DesktopGoogleDriveSourceFactory(googleAuth),
            )
        }
    }
}

/** Same guard and backend wiring as MainActivity.runSyncIfEnabled (PLAN.md §10). */
private suspend fun runSyncIfEnabled(appPrefs: AppPreferences, auth: OAuthTokenProvider, repository: LibraryRepository) {
    if (!appPrefs.syncEnabled.value || !auth.isSignedIn()) return
    val driveBackend = GoogleDriveSyncBackend(auth)
    val aliasBackend = if (appPrefs.metadataAliasSyncEnabled.value) driveBackend else NoOpMetadataAliasBackend
    val onAliasSyncCompleted: () -> Unit = { if (appPrefs.metadataAliasSyncEnabled.value) appPrefs.recordMetadataAliasSyncCompleted() }
    val favoritesBackend = if (appPrefs.favoriteSyncEnabled.value) driveBackend else NoOpFavoritesBackend
    val onFavoriteSyncCompleted: () -> Unit = { if (appPrefs.favoriteSyncEnabled.value) appPrefs.recordFavoriteSyncCompleted() }
    runCatching {
        ProgressSyncCoordinator(
            repository, driveBackend, aliasBackend, appPrefs::recordSyncCompleted, onAliasSyncCompleted,
            favoritesBackend, onFavoriteSyncCompleted,
        ).sync()
    }.onFailure { t -> System.err.println("YomiDojo: foreground sync failed: $t") }
}

/** Where the app keeps its database, covers and caches, following each OS's convention. */
private data class AppDirs(val data: File, val cache: File) {
    companion object {
        fun resolve(): AppDirs {
            val home = File(System.getProperty("user.home"))
            return if (isMac) {
                AppDirs(
                    data = File(home, "Library/Application Support/YomiDojo"),
                    cache = File(home, "Library/Caches/YomiDojo"),
                )
            } else {
                AppDirs(data = File(home, ".yomidojo"), cache = File(home, ".yomidojo/cache"))
            }.also { it.data.mkdirs(); it.cache.mkdirs() }
        }
    }
}

private val isMac = System.getProperty("os.name").orEmpty().lowercase().startsWith("mac")

/** The native macOS folder picker (FileDialog in directory mode); Swing's chooser elsewhere. */
private fun chooseFolder(): File? {
    if (isMac) {
        System.setProperty("apple.awt.fileDialogForDirectories", "true")
        try {
            val dialog = FileDialog(null as Frame?, "Choose your manga folder", FileDialog.LOAD)
            dialog.isVisible = true
            val dir = dialog.directory ?: return null
            val file = dialog.file ?: return null
            return File(dir, file)
        } finally {
            System.setProperty("apple.awt.fileDialogForDirectories", "false")
        }
    }
    val chooser = JFileChooser().apply {
        dialogTitle = "Choose your manga folder"
        fileSelectionMode = JFileChooser.DIRECTORIES_ONLY
    }
    return if (chooser.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) chooser.selectedFile else null
}

private fun chooseFile(title: String, suggestedName: String?, mode: Int): File? {
    val dialog = FileDialog(null as Frame?, title, mode)
    if (suggestedName != null) dialog.file = suggestedName
    dialog.isVisible = true
    val dir = dialog.directory ?: return null
    val file = dialog.file ?: return null
    return File(dir, file)
}

/** Window/dock icon when run outside the packaged .app (e.g. `./gradlew run`); the .app itself
 * uses icons/YomiDojo.icns. Same artwork, from docs/app-icon-source.png. */
private val appIcon: BitmapPainter? by lazy {
    Thread.currentThread().contextClassLoader?.getResourceAsStream("yomidojo-icon.png")?.use { stream ->
        BitmapPainter(org.jetbrains.skia.Image.makeFromEncoded(stream.readBytes()).toComposeImageBitmap())
    }
}
