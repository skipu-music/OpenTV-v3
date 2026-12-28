package com.opentv.app.data

import android.content.Context
import coil.imageLoader
import coil.request.CachePolicy
import coil.request.ImageRequest

/**
 * Offline logos, only for channels the user has actually played.
 *
 * The app-wide image loader (see OpenTvApplication) owns a persistent disk cache. Two rules decide what goes in:
 *  - lists, rows and tiles load logos with [listRequest]: they READ the disk cache (so a played channel's
 *    logo shows with no internet) but never WRITE to it, so scrolling through a list stores nothing;
 *  - when a channel starts playing, [pin] downloads its logo and writes it to the disk cache.
 */
object LogoCache {

    /** Request for a logo shown in a list: served from the pinned copy when there is one, never saved. */
    fun listRequest(context: Context, url: String): ImageRequest =
        ImageRequest.Builder(context)
            .data(url)
            .diskCachePolicy(CachePolicy.READ_ONLY)
            .crossfade(180) // a logo fades in instead of popping up
            .build()

    /** Fetch [url] into the disk cache in the background (no-op if it is already there or not a web URL). */
    fun pin(context: Context, url: String?) {
        if (url.isNullOrBlank() || !url.startsWith("http")) return
        val app = context.applicationContext
        app.imageLoader.enqueue(
            ImageRequest.Builder(app)
                .data(url)
                .size(PIN_DECODE_SIZE) // we only want the bytes on disk; keep decoding cheap
                .memoryCachePolicy(CachePolicy.DISABLED)
                .diskCachePolicy(CachePolicy.ENABLED)
                .build()
        )
    }

    private const val PIN_DECODE_SIZE = 96
}
