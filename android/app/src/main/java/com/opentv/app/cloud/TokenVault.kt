package com.opentv.app.cloud

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Keeps the viewer's Cloudflare token on the phone, encrypted with a key that cannot be taken out of the phone, in the
 * folder Android does not back up. It is needed again only to update or repair their server.
 */
class TokenVault(context: Context) {
    private val file = File(context.noBackupFilesDir, "cloud_token")

    fun save(token: String) {
        try {
            val cipher = Cipher.getInstance(FORM)
            cipher.init(Cipher.ENCRYPT_MODE, key())
            val sealed = cipher.doFinal(token.toByteArray(Charsets.UTF_8))
            file.writeBytes(byteArrayOf(cipher.iv.size.toByte()) + cipher.iv + sealed)
        } catch (e: Exception) {
            file.delete() // never in the clear: without the key the viewer just connects again when it is needed
        }
    }

    fun load(): String? = try {
        val data = file.readBytes()
        val iv = data.copyOfRange(1, 1 + data[0])
        val cipher = Cipher.getInstance(FORM)
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv))
        String(cipher.doFinal(data.copyOfRange(1 + iv.size, data.size)), Charsets.UTF_8)
    } catch (e: Exception) {
        null
    }

    fun clear() {
        file.delete()
    }

    private fun key(): SecretKey {
        val store = KeyStore.getInstance(STORE).apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, STORE)
        generator.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build(),
        )
        return generator.generateKey()
    }

    private companion object {
        const val STORE = "AndroidKeyStore"
        const val ALIAS = "opentv_cloud_token"
        const val FORM = "AES/GCM/NoPadding"
    }
}
