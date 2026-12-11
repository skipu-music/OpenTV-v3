@file:OptIn(UnstableApi::class)

package com.opentv.app.player

import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import java.util.concurrent.atomic.AtomicLong

/**
 * Counts the bytes the player downloads from the network (video, audio, playlists, keys).
 * Plugged into the data-source factory, so it sees everything ExoPlayer loads, on its loader threads.
 */
class DataCounter : TransferListener {
    private val total = AtomicLong(0L)

    val bytes: Long get() = total.get()

    fun reset() = total.set(0L)

    override fun onTransferInitializing(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit

    override fun onTransferStart(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit

    override fun onBytesTransferred(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean, bytesTransferred: Int) {
        if (isNetwork) total.addAndGet(bytesTransferred.toLong())
    }

    override fun onTransferEnd(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit
}
