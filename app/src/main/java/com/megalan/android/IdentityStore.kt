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
            val blob = file.readBytes()
            check(blob.size > 17 && blob.copyOf(5).contentEquals(MAGIC)) { "Identity file is damaged" }
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, blob, 5, 12))
            return Identity(cipher.doFinal(blob, 17, blob.size - 17))
        }
        val identity = Identity.create()
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val temp = File(context.filesDir, "identity.tmp")
        temp.writeBytes(MAGIC + cipher.iv + cipher.doFinal(identity.secret))
        check(temp.renameTo(file)) { "Could not save identity" }
        return identity
    }
}
