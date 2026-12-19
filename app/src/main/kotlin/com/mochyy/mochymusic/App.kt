// App.kt

package com.mochyy.mochymusic

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import androidx.datastore.preferences.core.edit
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.disk.directory
import coil3.memory.MemoryCache
import coil3.svg.SvgDecoder
import coil3.request.CachePolicy
import coil3.request.allowHardware
import coil3.request.allowRgb565
import coil3.request.crossfade
import com.mochyy.mochymusic.constants.*
import com.mochyy.mochymusic.di.ApplicationScope
import com.mochyy.mochymusic.i18n.AppLanguage
import com.mochyy.mochymusic.ui.theme.AppFonts
import com.mochyy.mochymusic.utils.CrashHandler
import com.mochyy.mochymusic.utils.PreferencesCache
import com.mochyy.mochymusic.utils.dataStore
import com.mochyy.mochymusic.utils.isMainProcess
import com.mochyy.mochymusic.utils.reportException
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import timber.log.Timber
import javax.inject.Inject
import com.mochyy.mochymusic.utils.isLowRamDevice
import com.mochyy.mochymusic.utils.isTelevision

// one character from each system fallback font titles commonly reach for: japanese, chinese, korean, emoji
private const val FallbackFontWarmup = "あ漢한😀"

@HiltAndroidApp
class App : Application(), SingletonImageLoader.Factory {

    @Inject
    @ApplicationScope
    lateinit var applicationScope: CoroutineScope

    @Inject
    lateinit var musicDatabase: dagger.Lazy<com.mochyy.mochymusic.db.MusicDatabase>

    // keeps the library in step with the music on the phone: scans at start and whenever the media library changes
    @Inject
    lateinit var localLibraryScanner: dagger.Lazy<com.mochyy.mochymusic.importer.LocalLibraryScanner>

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        // a profile switch moves the data folders, so it happens before any content provider or preference opens a file
        com.mochyy.mochymusic.profiles.ProfileSwap.applyPending(this)
    }

    override fun onCreate() {
        // the pack sandbox is a locked process with no files, so none of mochy's start-up can run in it
        if (com.mochyy.mochymusic.modules.pack.sandbox.PackSandbox.isSandboxProcess()) return
        // init random-key vault first so settings can use it right away
        com.mochyy.mochymusic.utils.SecretVault.init(this)
        // the folders a move to another drive left behind, cleared once nothing has them open
        com.mochyy.mochymusic.playback.StoragePlaces.cleanUpLeftovers(this)
        super.onCreate()

        AppLanguage.initialize(this)
        CrashHandler.install(this)

        if (BuildConfig.DEBUG || BuildConfig.BUILD_TYPE == "fast") {
            Timber.plant(Timber.DebugTree())
        }

        PreferencesCache.start(this, applicationScope)
        com.mochyy.mochymusic.profiles.ProfileIdentity.start(this, applicationScope)
        if (!isTelevision() && isMainProcess(this)) AppFonts.start(this, applicationScope)
        // tokens saved before the vault existed are sealed on the first start after the update
        applicationScope.launch(kotlinx.coroutines.Dispatchers.IO) { (dataStore as? com.mochyy.mochymusic.utils.SecretPreferences)?.sealLeftovers() }
        com.mochyy.mochymusic.utils.NotRecommended.init(this)
        com.mochyy.mochymusic.utils.AiMusicFilter.init(this)

        // defer one-time db cleanup and migrations until after launch intro so frame 1 skips sqlite contention
        applicationScope.launch(Dispatchers.IO) {
            com.mochyy.mochymusic.ui.launch.LaunchGate.awaitIntro()
            try {
                musicDatabase.get().query { purgeTimestampArtists() }
            } catch (e: Exception) {
                reportException(e)
            }
            try {
                val prefs = dataStore.data.first()
                if (prefs[CrossmixDefaultMovedKey] != true) {
                    dataStore.edit { p ->
                        if (p[CrossmixModeKey] == CrossmixMode.AUTO_CROSSFADE.name) p[CrossmixModeKey] = CrossmixMode.CROSSMIX.name
                        p[CrossmixDefaultMovedKey] = true
                    }
                }
                if ((prefs[LyricsCacheWipeKey] ?: 0) < LyricsCacheWipeGeneration) {
                    musicDatabase.get().clearFetchedLyrics(
                        keepProviders = listOf(
                            com.mochyy.mochymusic.viewmodels.LyricsMenuViewModel.USER_EDITED,
                            "Manual",
                        ),
                    )
                    dataStore.edit { it[LyricsCacheWipeKey] = LyricsCacheWipeGeneration }
                }
            } catch (e: Exception) {
                reportException(e)
            }
        }

        initializeStaticHooks()

        applicationScope.launch(Dispatchers.Main) {
            // after the intro so the first frames have the disk to themselves; the scan itself runs in the background
            com.mochyy.mochymusic.ui.launch.LaunchGate.awaitIntro()
            if (isMainProcess(this@App)) localLibraryScanner.get().start()
        }

        applicationScope.launch(Dispatchers.IO) {
            // local songs whose cover file was cleared away get it back from the song's own file, after the intro so it doesn't share the disk with the first frames
            com.mochyy.mochymusic.ui.launch.LaunchGate.awaitIntro()
            runCatching { com.mochyy.mochymusic.importer.LocalArtwork.repair(this@App, musicDatabase.get()) }
                .onFailure { Timber.w(it, "Repairing local covers failed") }
            // once: the cover every song of an album saved for itself becomes one shared file, and huge ones shrink
            runCatching { com.mochyy.mochymusic.importer.LocalArtwork.compact(this@App) }
                .onFailure { Timber.w(it, "Sharing out local covers failed") }
        }

        applicationScope.launch(Dispatchers.Default) {
            // the first japanese, korean or emoji title loaded its system font inside a scroll frame (6 ms on the avd); here it loads once, off the main thread
            com.mochyy.mochymusic.ui.launch.LaunchGate.awaitIntro()
            runCatching { android.graphics.Paint().measureText(FallbackFontWarmup) }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        AppLanguage.refreshApplicationResources(this)
    }

    private fun initializeStaticHooks() {
        com.mochyy.mochymusic.utils.DataSaver.attach(this)
    }

    // frees ui-only caches, webviews, kuromoji and sqlite pages when hidden or short on ram while leaving playback and dac untouched
    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (!isMainProcess(this) || !::applicationScope.isInitialized) return
        com.mochyy.mochymusic.utils.AppMemory.onTrimMemory(this, level, applicationScope)
    }

    override fun newImageLoader(context: PlatformContext): ImageLoader {
        val tv = isTelevision()
        val lowRam = tv || isLowRamDevice()
        val defaultDiskCacheMb = if (tv) 128 else 512
        return ImageLoader.Builder(this).apply {
            components {
                add(SvgDecoder.Factory())
                add(com.mochyy.mochymusic.utils.ImageRetry)
            }
            crossfade(300)
            allowHardware(Build.VERSION.SDK_INT >= Build.VERSION_CODES.P)
            allowRgb565(true)

            memoryCache {
                val am = getSystemService(android.app.ActivityManager::class.java)
                val percent = when {
                    lowRam -> 0.08
                    (am?.memoryClass ?: 256) <= 256 -> 0.12
                    else -> 0.15
                }
                MemoryCache.Builder()
                    .maxSizePercent(context, percent)
                    .build()
            }
            // build disk cache lazily off the first ui image bind so folder checks never stall the main thread
            diskCache {
                val cacheSize = com.mochyy.mochymusic.utils.PreferencesCache.current(dataStore)[MaxImageCacheSizeKey] ?: defaultDiskCacheMb
                if (cacheSize == 0) {
                    null
                } else {
                    val coverDir = noBackupFilesDir.resolve("coil")
                    cacheDir.resolve("coil").let { old -> if (old.exists() && !coverDir.exists()) old.renameTo(coverDir) }
                    DiskCache.Builder()
                        .directory(coverDir)
                        .maxSizeBytes(cacheSize * 1024 * 1024L)
                        .build()
                }
            }
        }.build()
    }
}
