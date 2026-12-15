package com.opentv.app.record

import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.os.StatFs
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import java.io.FileNotFoundException
import java.io.IOException
import java.io.OutputStream
import java.util.Locale

/**
 * Recordings in the phone's own storage, in the shared "Movies/OpenTV" folder (radio recordings: "Music/OpenTV"),
 * not inside the app's data. That keeps the app small, the files can be opened by the gallery or a file manager,
 * and they survive an uninstall. Needs no permission on Android 10+ (the app only touches files it created).
 *
 * While a recording is being written Android hides it from other apps ("pending"); [publish] shows it.
 */
@RequiresApi(29)
class MediaStoreBackend(context: Context) : MediaBackend {
    private val resolver: ContentResolver = context.applicationContext.contentResolver

    override fun create(baseName: String, extension: String): String {
        val ext = extension.lowercase(Locale.US)
        val audio = ext in AUDIO
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "$baseName.$ext")
            put(MediaStore.MediaColumns.MIME_TYPE, mimeOf(ext))
            put(MediaStore.MediaColumns.RELATIVE_PATH, (if (audio) "Music/" else "Movies/") + FOLDER)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val collection = if (audio) MediaStore.Audio.Media.EXTERNAL_CONTENT_URI else MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        val uri = try {
            resolver.insert(collection, values)
        } catch (e: RuntimeException) {
            throw IOException("The phone's storage refused the new recording (${e.message})")
        } ?: throw IOException("The phone's storage refused the new recording")
        return uri.toString()
    }

    override fun openOutput(location: String, append: Boolean): OutputStream {
        val uri = Uri.parse(location)
        return try {
            resolver.openOutputStream(uri, if (append) "wa" else "w")
        } catch (e: FileNotFoundException) {
            throw IOException("The recording file is gone")
        } catch (e: SecurityException) {
            throw IOException("No access to the recording file")
        } ?: throw IOException("Could not open the recording file")
    }

    override fun size(location: String): Long = try {
        resolver.openFileDescriptor(Uri.parse(location), "r")?.use { it.statSize.coerceAtLeast(0L) } ?: -1L
    } catch (e: FileNotFoundException) {
        -1L
    } catch (e: SecurityException) {
        -1L
    } catch (e: IOException) {
        -1L
    } catch (e: IllegalArgumentException) {
        -1L
    }

    override fun delete(location: String): Boolean = try {
        resolver.delete(Uri.parse(location), null, null) > 0 || size(location) < 0L
    } catch (e: RuntimeException) {
        false // e.g. the file belongs to an earlier installation: it stays in the phone's gallery
    }

    override fun publish(location: String) {
        try {
            val values = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
            resolver.update(Uri.parse(location), values, null, null)
        } catch (e: RuntimeException) {
            // already visible, or not ours: nothing to do
        }
    }

    @Suppress("DEPRECATION")
    override fun freeBytes(): Long = try {
        StatFs(Environment.getExternalStorageDirectory().path).availableBytes
    } catch (e: RuntimeException) {
        Long.MAX_VALUE
    }

    override fun owns(location: String): Boolean = location.startsWith("content:")

    private fun mimeOf(ext: String): String = when (ext) {
        "mp4" -> "video/mp4"
        "mkv" -> "video/x-matroska"
        "webm" -> "video/webm"
        "flv" -> "video/x-flv"
        "aac" -> "audio/aac"
        "mp3" -> "audio/mpeg"
        "ogg" -> "audio/ogg"
        else -> "video/mp2ts" // transport stream, the usual live-TV format
    }

    private companion object {
        const val FOLDER = "OpenTV"
        val AUDIO = setOf("aac", "mp3", "ogg")
    }
}
