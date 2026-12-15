package com.opentv.app.record

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.net.URI

/**
 * Where the video bytes of a recording live. A "location" is a text address: "file:/..." for a file in a folder
 * the app owns, "content://..." for an item in the phone's shared Movies folder (see PhoneStorage.kt).
 * Pure interface (no Android classes) so [RecordingStore] can be unit-tested with plain files.
 */
interface MediaBackend {
    /** Makes an empty item called [baseName].[extension] (a number is added if that name is taken); returns its location. */
    @Throws(IOException::class)
    fun create(baseName: String, extension: String): String

    /** Opens the item for writing. [append] keeps what is already there (resuming a download). */
    @Throws(IOException::class)
    fun openOutput(location: String, append: Boolean): OutputStream

    /** Size in bytes, or -1 when the item does not exist (any more). */
    fun size(location: String): Long

    /** True when the item is gone afterwards. */
    fun delete(location: String): Boolean

    /** The item is complete, or will not grow any more: other apps (gallery, file manager) may show it now. */
    fun publish(location: String)

    /** Free space where new items are created. */
    fun freeBytes(): Long

    /** Whether [location] was made by this kind of backend. */
    fun owns(location: String): Boolean
}

/** Plain files in one folder. Used below Android 10, for recordings made by older versions, and in tests. */
class FileBackend(private val dir: File) : MediaBackend {
    override fun create(baseName: String, extension: String): String {
        dir.mkdirs()
        var n = 1
        while (true) {
            val file = File(dir, if (n == 1) "$baseName.$extension" else "$baseName-$n.$extension")
            if (file.createNewFile()) return file.toURI().toString()
            if (++n > MAX_TRIES) throw IOException("Could not create a file for the recording")
        }
    }

    override fun openOutput(location: String, append: Boolean): OutputStream {
        val file = fileOf(location) ?: throw IOException("Unknown recording location")
        return FileOutputStream(file, append)
    }

    override fun size(location: String): Long = fileOf(location)?.takeIf { it.isFile }?.length() ?: -1L

    override fun delete(location: String): Boolean {
        val file = fileOf(location) ?: return true
        return file.delete() || !file.exists()
    }

    override fun publish(location: String) = Unit

    override fun freeBytes(): Long {
        dir.mkdirs()
        return dir.usableSpace
    }

    override fun owns(location: String): Boolean = location.startsWith("file:")

    private fun fileOf(location: String): File? = try {
        File(URI(location))
    } catch (e: Exception) {
        null // not a file address
    }

    private companion object {
        const val MAX_TRIES = 1000
    }
}

/** Sends each call to the backend that owns the location; new items go to [primary]. */
class RoutingBackend(private val primary: MediaBackend, private val others: List<MediaBackend> = emptyList()) : MediaBackend {
    private fun pick(location: String): MediaBackend =
        if (primary.owns(location)) primary else others.firstOrNull { it.owns(location) } ?: primary

    override fun create(baseName: String, extension: String): String = primary.create(baseName, extension)
    override fun openOutput(location: String, append: Boolean): OutputStream = pick(location).openOutput(location, append)
    override fun size(location: String): Long = pick(location).size(location)
    override fun delete(location: String): Boolean = pick(location).delete(location)
    override fun publish(location: String) = pick(location).publish(location)
    override fun freeBytes(): Long = primary.freeBytes()
    override fun owns(location: String): Boolean = true
}
