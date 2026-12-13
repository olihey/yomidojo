package com.oliverheyme.yomidojo

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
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
import kotlinx.coroutines.flow.MutableStateFlow
import okio.Path.Companion.toOkioPath
import java.awt.FileDialog
import java.awt.Frame
import java.io.File
import java.util.prefs.Preferences
import javax.swing.JFileChooser

/**
 * Desktop (macOS) entry point (PLAN.md §12a): the desktop twin of MainActivity's wiring. Local
 * folders only for now; SMB, OneDrive, Google Drive, PDF and Google sync are null/stubbed seams
 * here and arrive in later steps.
 */
fun main() {
    val dirs = AppDirs.resolve()

    val localSource = LocalFileMangaSource()
    val source = ConfigurableMangaSource(localSource)
    val database = createMangaDatabase(DatabaseDriverFactory(File(dirs.data, "manga.db")).create())
    val repository = LibraryRepository(database)
    val coversDir = File(dirs.data, "covers").absolutePath
    val pdfCacheDir = File(dirs.cache, "pdf").absolutePath

    val imageLoader = ImageLoader.Builder(PlatformContext.INSTANCE)
        .components {
            add(Keyer<MangaCover> { cover, _: Options -> cover.cacheKey })
            add(DesktopCoverFetcher.Factory(source, repository, coversDir))
            add(
                Keyer<MangaPage> { page, _: Options ->
                    if (page.sliceCount > 1) "${page.model}#${page.index}@${page.slice}/${page.sliceCount}" else "${page.model}#${page.index}"
                },
            )
            add(DesktopPageFetcher.Factory(source))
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
    val viewModel = LibraryViewModel(
        repository, LibraryScanner(source), source, localSource,
        smbSourceFactory = null, oneDriveSourceFactory = null, googleDriveSourceFactory = null,
        prefs = prefs, enricher = enricher, appPreferences = appPrefs, coversDir = coversDir,
        clearImageCache = { imageLoader.diskCache?.clear(); imageLoader.memoryCache?.clear() },
        statusRefresher = StatusRefresher(repository, metadataProviders::byName, appPrefs),
    )
    // Google Drive sync needs a desktop OAuth flow (loopback redirect) first -- signed out for now.
    val syncState = MutableStateFlow<SyncState>(SyncState.SignedOut)
    val graph = AppGraph(
        repository, source, viewModel, readerPrefs, appPrefs,
        metadataProviders, enricher, coverClient, coversDir, pdfCacheDir, syncState,
        exportJsonFile = { fileName, content ->
            chooseFile("Export", fileName, FileDialog.SAVE)?.writeText(content)
        },
        pickJsonFile = {
            chooseFile("Import", null, FileDialog.LOAD)?.let { runCatching { it.readText() }.getOrNull() }
        },
    )

    application {
        Window(
            onCloseRequest = ::exitApplication,
            title = "YomiDojo",
            state = rememberWindowState(width = 1100.dp, height = 800.dp),
            // Keyboard paging in the reader. Arrow keys are physical sides (Right = what the
            // Android volume-down key does, so RTL still reads right to left); Space and
            // Page Down always mean "next page in reading order".
            onPreviewKeyEvent = { event ->
                if (event.type != KeyEventType.KeyDown) return@Window false
                when (event.key) {
                    Key.DirectionRight -> VolumeKeyBus.onVolumeKey?.invoke(true) == true
                    Key.DirectionLeft -> VolumeKeyBus.onVolumeKey?.invoke(false) == true
                    Key.PageDown, Key.Spacebar, Key.DirectionDown -> VolumeKeyBus.onPageKey?.invoke(true) == true
                    Key.PageUp, Key.DirectionUp -> VolumeKeyBus.onPageKey?.invoke(false) == true
                    else -> false
                }
            },
        ) {
            App(
                graph,
                onPickFolder = {
                    chooseFolder()?.let { folder -> viewModel.onFolderPicked(folder.absolutePath, folder.name) }
                },
                onSignIn = { syncState.value = SyncState.Error("Google sync isn't available in the Mac app yet") },
            )
        }
    }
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
