package com.megalan.android.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.fail
import org.junit.Test

class BackupCryptoTest {
    @Test fun roundTripWithTheRightPassword() {
        val data = ByteArray(5000) { (it * 7).toByte() }
        val blob = BackupCrypto.encrypt(data, "correct horse")
        assertFalse(blob.copyOfRange(0, 5).contentEquals(data.copyOfRange(0, 5)))
        assertArrayEquals(data, BackupCrypto.decrypt(blob, "correct horse"))
    }

    @Test fun aWrongPasswordIsRefused() {
        val blob = BackupCrypto.encrypt("secret".toByteArray(), "one")
        try { BackupCrypto.decrypt(blob, "two"); fail("should not open") } catch (e: BackupError) { }
    }

    @Test fun aDamagedFileIsRefused() {
        val blob = BackupCrypto.encrypt("secret".toByteArray(), "one")
        blob[blob.size - 3] = (blob[blob.size - 3].toInt() xor 1).toByte()
        try { BackupCrypto.decrypt(blob, "one"); fail("should not open") } catch (e: BackupError) { }
    }

    @Test fun somethingElseIsNotABackup() {
        try { BackupCrypto.decrypt(ByteArray(100), "x"); fail("should not open") } catch (e: BackupError) { }
    }
}
