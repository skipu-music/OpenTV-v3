package com.opentv.app

import android.app.Application
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache

/**
 * Channel logos live on remote servers. This image loader keeps every logo it has ever
 * fetched in a persistent on-disk cache, so logos keep showing with no internet.
 *  - stored in filesDir (not cacheDir), so Android does not purge it when storage is low
 *  - respectCacheHeaders(false): many logo hosts send "no-cache", which would otherwise
 *    make Coil re-download (and fail offline); we always trust what is on disk
 */
class OpenTvApplication : Application(), ImageLoaderFactory {
    override fun newImageLoader(): ImageLoader = ImageLoader.Builder(this)
        .memoryCache { MemoryCache.Builder(this).maxSizePercent(0.20).build() }
        .diskCache {
            DiskCache.Builder()
                .directory(filesDir.resolve("logo_cache"))
                .maxSizeBytes(LOGO_CACHE_BYTES)
                .build()
        }
        .respectCacheHeaders(false)
        .crossfade(true)
        .build()

    private companion object {
        const val LOGO_CACHE_BYTES = 200L * 1024 * 1024
    }
}
