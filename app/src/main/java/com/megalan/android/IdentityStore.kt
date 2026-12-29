package com.megalan.android

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.megalan.android.core.Identity
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Identity encrypted by an Android Keystore key. An unreadable file is never silently replaced. */
object IdentityStore {
    private const val ALIAS = "megalan-identity"
    private val MAGIC = "MLID1".toByteArray()

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as SecretKey?)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build())
            generateKey()
        }
    }

    @Synchronized fun loadOrCreate(context: Context): Identity {
        val file = File(context.filesDir, "identity.bin")
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        if (file.exists()) {
            var last: Exception? = null
            repeat(3) { attempt ->   // the keystore can be briefly busy right after boot: try again before giving up
                try {
                    val blob = file.readBytes()
                    check(blob.size > 17 && blob.copyOf(5).contentEquals(MAGIC)) { "Identity file is damaged" }
                    cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, blob, 5, 12))
                    return Identity(cipher.doFinal(blob, 17, blob.size - 17))
                } catch (e: Exception) { last = e; Thread.sleep(300L * (attempt + 1)) }
            }
            // Still unreadable (the keystore lost its key, or the file is damaged). Keep the old file aside and make a new
            // identity, which is what clearing the app's data did by hand. Contacts have to add this phone again.
            android.util.Log.e("MegaLAN", "Identity unreadable, creating a new one", last)
            runCatching { File(context.filesDir, "identity.bin.unreadable").delete(); file.renameTo(File(context.filesDir, "identity.bin.unreadable")) }
            runCatching { KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(ALIAS) }
        }
        return Identity.create().also { save(context, it) }
    }

    /** Writes the identity encrypted with this phone's keystore key (used for a new identity and when restoring a backup). */
    @Synchronized fun save(context: Context, identity: Identity) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val temp = File(context.filesDir, "identity.tmp")
        temp.writeBytes(MAGIC + cipher.iv + cipher.doFinal(identity.secret))
        val file = File(context.filesDir, "identity.bin")
        file.delete()
        check(temp.renameTo(file)) { "Could not save identity" }
    }

    /** Encrypts a small secret (the backup password) with the keystore key: iv(12) + ciphertext. Unreadable after an uninstall. */
    fun seal(data: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        return cipher.iv + cipher.doFinal(data)
    }

    fun unseal(blob: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, blob, 0, 12))
        return cipher.doFinal(blob, 12, blob.size - 12)
    }
}
