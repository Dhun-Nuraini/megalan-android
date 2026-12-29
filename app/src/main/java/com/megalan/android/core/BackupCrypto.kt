package com.megalan.android.core

import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

class BackupError(message: String) : Exception(message)

/** Password protection for backup files: PBKDF2-HMAC-SHA256 into AES-256-GCM. Layout: "MLBK1" salt(16) iv(12) ciphertext. */
object BackupCrypto {
    private val MAGIC = "MLBK1".toByteArray()
    private const val ITERATIONS = 150_000

    private fun key(password: String, salt: ByteArray): SecretKeySpec {
        val raw = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(PBEKeySpec(password.toCharArray(), salt, ITERATIONS, 256)).encoded
        return SecretKeySpec(raw, "AES")
    }

    fun encrypt(plain: ByteArray, password: String): ByteArray {
        val random = SecureRandom()
        val salt = ByteArray(16).also { random.nextBytes(it) }
        val iv = ByteArray(12).also { random.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key(password, salt), GCMParameterSpec(128, iv))
        cipher.updateAAD(MAGIC)
        return MAGIC + salt + iv + cipher.doFinal(plain)
    }

    fun decrypt(blob: ByteArray, password: String): ByteArray {
        if (blob.size < MAGIC.size + 16 + 12 + 16 || !blob.copyOf(MAGIC.size).contentEquals(MAGIC)) throw BackupError("This is not a MegaLAN backup file")
        val salt = blob.copyOfRange(MAGIC.size, MAGIC.size + 16)
        val iv = blob.copyOfRange(MAGIC.size + 16, MAGIC.size + 28)
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(password, salt), GCMParameterSpec(128, iv))
            cipher.updateAAD(MAGIC)
            cipher.doFinal(blob, MAGIC.size + 28, blob.size - MAGIC.size - 28)
        } catch (e: javax.crypto.AEADBadTagException) {
            throw BackupError("Wrong password, or the file is damaged")
        }
    }
}
