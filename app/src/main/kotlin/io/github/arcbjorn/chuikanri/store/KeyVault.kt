package io.github.arcbjorn.chuikanri.store

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.security.keystore.StrongBoxUnavailableException
import java.io.File
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Holds the random database key, wrapped by an AES-GCM key that never leaves the Android Keystore.
 *
 * The wrapping key works without a fresh unlock. Otherwise nothing could be captured while the phone is
 * locked. The files sit in credential-encrypted storage, so they are unreadable until the first unlock
 * after a restart. The biometric prompt protects what the app shows, not this key.
 */
class KeyVault(context: Context, private val alias: String = "chuikanri.database.v1") {
    private val file = File(context.noBackupFilesDir, "database.key")
    private val aad = "${context.packageName}|$alias|1".toByteArray()

    val exists: Boolean get() = file.exists()

    fun create(): ByteArray {
        check(!file.exists()) { "A database key already exists" }
        val raw = ByteArray(32).also(SecureRandom()::nextBytes)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, newWrappingKey())
        cipher.updateAAD(aad)
        val sealed = cipher.doFinal(raw)
        val temporary = File(file.path + ".tmp")
        temporary.writeBytes(byteArrayOf(cipher.iv.size.toByte()) + cipher.iv + sealed)
        check(temporary.renameTo(file)) { "Could not store the wrapped key" }
        return raw
    }

    /** @throws GeneralSecurityException when the wrapping key is gone, was invalidated or does not match. */
    fun open(): ByteArray {
        val bytes = file.readBytes()
        if (bytes.size < 30) throw GeneralSecurityException("Wrapped key is damaged")
        val size = bytes[0].toInt()
        val key = keyStore().getKey(alias, null) as? SecretKey ?: throw GeneralSecurityException("Wrapping key is missing")
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, bytes, 1, size))
        cipher.updateAAD(aad)
        return cipher.doFinal(bytes, 1 + size, bytes.size - 1 - size)
    }

    fun destroy() {
        runCatching { keyStore().deleteEntry(alias) }
        file.delete()
        File(file.path + ".tmp").delete()
    }

    private fun keyStore() = KeyStore.getInstance(PROVIDER).apply { load(null) }

    private fun newWrappingKey(): SecretKey {
        fun generate(strongBox: Boolean): SecretKey = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER).run {
            init(
                KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .setIsStrongBoxBacked(strongBox)
                    .build(),
            )
            generateKey()
        }
        return try {
            generate(strongBox = true)
        } catch (_: StrongBoxUnavailableException) {
            generate(strongBox = false)
        }
    }

    private companion object {
        const val PROVIDER = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}
