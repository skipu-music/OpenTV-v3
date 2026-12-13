package com.opentv.app

import android.app.Application
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache
import com.opentv.app.record.RecordingManager

/**
 * Channel logos live on remote servers. This image loader keeps the logos of channels the user has
 * played in a persistent on-disk cache (see data/LogoCache.kt for which images are written to it),
 * so those logos still show with no internet.
 *  - stored in filesDir (not cacheDir), so Android does not purge it when storage is low
 *  - respectCacheHeaders(false): many logo hosts send "no-cache", which would otherwise
 *    make Coil re-download (and fail offline); we always trust what is on disk
 */
class OpenTvApplication : Application(), ImageLoaderFactory {

    /**
     * Recording lives here, not in a screen or the view model: it must go on when the app is closed from the
     * recent-apps list, as long as its notification is shown.
     */
    val recorder: RecordingManager by lazy { RecordingManager(this) }

    override fun onCreate() {
        super.onCreate()
        // Earlier versions stored every logo that was ever shown, in "logo_cache". Now only played
        // channels are kept, in "logo_pinned": remove the old folder (in the background, it can be big).
        val old = filesDir.resolve(OLD_DIR)
        if (old.exists()) Thread { old.deleteRecursively() }.start()
    }

    override fun newImageLoader(): ImageLoader = ImageLoader.Builder(this)
        .memoryCache { MemoryCache.Builder(this).maxSizePercent(0.20).build() }
        .diskCache {
            DiskCache.Builder()
                .directory(filesDir.resolve(PINNED_DIR))
                .maxSizeBytes(LOGO_CACHE_BYTES)
                .build()
        }
        .respectCacheHeaders(false)
        .crossfade(true)
        .build()

    private companion object {
        const val OLD_DIR = "logo_cache"
        const val PINNED_DIR = "logo_pinned"
        const val LOGO_CACHE_BYTES = 100L * 1024 * 1024
    }
}
