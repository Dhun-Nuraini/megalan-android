package com.megalan.android.core

import org.bouncycastle.crypto.agreement.X25519Agreement
import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.generators.HKDFBytesGenerator
import org.bouncycastle.crypto.modes.ChaCha20Poly1305
import org.bouncycastle.crypto.params.AEADParameters
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters
import org.bouncycastle.crypto.params.HKDFParameters
import org.bouncycastle.crypto.params.KeyParameter
import org.bouncycastle.crypto.params.X25519PrivateKeyParameters
import org.bouncycastle.crypto.params.X25519PublicKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer
import java.math.BigInteger
import java.nio.ByteBuffer
import java.security.MessageDigest

fun sha256(vararg parts: ByteArray): ByteArray =
    MessageDigest.getInstance("SHA-256").run { parts.forEach { update(it) }; digest() }

fun ByteArray.hex() = joinToString("") { "%02x".format(it) }

fun peerIdOf(signPub: ByteArray) = sha256(signPub).hex().take(32)

/** 64 bytes: Ed25519 seed + X25519 private key, same layout as the Windows identity. */
class Identity(val secret: ByteArray) {
    init { require(secret.size == 64) }
    private val signing = Ed25519PrivateKeyParameters(secret, 0)
    val signPublic: ByteArray = signing.generatePublicKey().encoded
    val peerId = peerIdOf(signPublic)

    fun sign(data: ByteArray): ByteArray =
        Ed25519Signer().run { init(true, signing); update(data, 0, data.size); generateSignature() }

    companion object { fun create() = Identity(Protocol.randomBytes(64)) }
}

fun verifySignature(pub: ByteArray, sig: ByteArray, msg: ByteArray): Boolean = try {
    Ed25519Signer().run { init(false, Ed25519PublicKeyParameters(pub, 0)); update(msg, 0, msg.size); verifySignature(sig) }
} catch (e: IllegalArgumentException) { false }

fun x25519Public(priv: ByteArray): ByteArray = X25519PrivateKeyParameters(priv, 0).generatePublicKey().encoded

fun x25519Shared(priv: ByteArray, peerPub: ByteArray): ByteArray {
    val out = ByteArray(32)
    X25519Agreement().apply { init(X25519PrivateKeyParameters(priv, 0)) }
        .calculateAgreement(X25519PublicKeyParameters(peerPub, 0), out, 0)
    return out
}

fun hkdf(ikm: ByteArray, salt: ByteArray, info: String, length: Int): ByteArray {
    val out = ByteArray(length)
    HKDFBytesGenerator(SHA256Digest()).apply { init(HKDFParameters(ikm, salt, info.toByteArray())) }
        .generateBytes(out, 0, length)
    return out
}

/** Directional ChaCha20-Poly1305 with strictly increasing counters. */
class Session(private val sendKey: ByteArray, private val recvKey: ByteArray) {
    private var sent = 0L
    private var received = 0L

    private fun run(encrypt: Boolean, key: ByteArray, n: Long, data: ByteArray): ByteArray {
        val cipher = ChaCha20Poly1305()
        val nonce = ByteBuffer.allocate(12).putInt(0).putLong(n).array()
        cipher.init(encrypt, AEADParameters(KeyParameter(key), 128, nonce))
        val out = ByteArray(cipher.getOutputSize(data.size))
        val len = cipher.processBytes(data, 0, data.size, out, 0)
        cipher.doFinal(out, len)
        return out
    }

    fun encrypt(data: ByteArray): ByteArray {
        check(sent < (1L shl 40)) { "session exhausted" }
        return run(true, sendKey, sent, data).also { sent++ }
    }

    fun decrypt(data: ByteArray): ByteArray = run(false, recvKey, received, data).also { received++ }
}

fun safetyNumber(mine: ByteArray, theirs: ByteArray): String {
    val (a, b) = listOf(mine, theirs).sortedWith { x, y ->
        x.indices.firstOrNull { x[it] != y[it] }?.let { (x[it].toInt() and 0xFF) - (y[it].toInt() and 0xFF) } ?: 0
    }
    fun len(n: Int) = byteArrayOf((n shr 8).toByte(), n.toByte())
    val h = sha256("MegaLAN safety number v1".toByteArray(), len(a.size), a, len(b.size), b)
    val d = h + h
    val groups = (0 until 12).map {
        "%05d".format(BigInteger(1, d.copyOfRange(it * 5, it * 5 + 5)).mod(BigInteger.valueOf(100000)).toInt())
    }
    return groups.take(6).joinToString(" ") + "\n" + groups.drop(6).joinToString(" ")
}
