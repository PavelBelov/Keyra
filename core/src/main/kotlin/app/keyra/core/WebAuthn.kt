package app.keyra.core

import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.nio.ByteBuffer
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.interfaces.RSAPublicKey
import java.security.spec.ECGenParameterSpec

/** WebAuthn wire formats, using platform cryptography rather than implementing crypto primitives. */
object WebAuthn {
    val algorithms = listOf(-7, -257, -8)
    fun sha256(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)
    fun generate(algorithm: Int): KeyPair = when (algorithm) {
        -7 -> KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        -257 -> KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        -8 -> KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
        else -> error("Unsupported passkey algorithm")
    }
    fun sign(key: PrivateKey, authData: ByteArray, clientDataHash: ByteArray): ByteArray {
        require(clientDataHash.size == 32)
        val algorithm = when (key.algorithm.uppercase()) {
            "EC", "ECDSA" -> "SHA256withECDSA"
            "RSA" -> "SHA256withRSA"
            "EDDSA", "ED25519", "1.3.101.112" -> "Ed25519"
            else -> error("Unsupported passkey algorithm: ${key.algorithm}")
        }
        return Signature.getInstance(algorithm).run { initSign(key); update(authData); update(clientDataHash); sign() }
    }
    fun authenticatorData(rp: String, be: Boolean, bs: Boolean, credentialId: ByteArray? = null, coseKey: ByteArray? = null, userVerified: Boolean = true): ByteArray {
        require(be || !bs)
        val flags = 0x01 or (if (userVerified) 0x04 else 0) or (if (be) 0x08 else 0) or (if (bs) 0x10 else 0) or (if (credentialId != null) 0x40 else 0)
        val prefix = sha256(rp.toByteArray(Charsets.UTF_8)) + byteArrayOf(flags.toByte()) + ByteArray(4)
        if (credentialId == null) return prefix
        require(credentialId.size in 1..1024 && coseKey != null)
        // Zero AAGUID identifies a software authenticator without device attestation.
        return prefix + ByteArray(16) + ByteBuffer.allocate(2).putShort(credentialId.size.toShort()).array() + credentialId + coseKey
    }
    fun cosePublicKey(pair: KeyPair, algorithm: Int): ByteArray {
        fun unsigned(number: BigInteger, size: Int? = null): ByteArray {
            val bytes = number.toByteArray().let { if (it.size > 1 && it[0] == 0.toByte()) it.copyOfRange(1, it.size) else it }
            return if (size == null) bytes else ByteArray(size).also { bytes.copyInto(it, size - bytes.size) }
        }
        val map: Map<Int, Any> = when (algorithm) {
            -7 -> (pair.public as ECPublicKey).let { linkedMapOf(1 to 2, 3 to -7, -1 to 1, -2 to unsigned(it.w.affineX, 32), -3 to unsigned(it.w.affineY, 32)) }
            -257 -> (pair.public as RSAPublicKey).let { linkedMapOf(1 to 3, 3 to -257, -1 to unsigned(it.modulus), -2 to unsigned(it.publicExponent)) }
            -8 -> linkedMapOf(1 to 1, 3 to -8, -1 to 6, -2 to pair.public.encoded.takeLast(32).toByteArray())
            else -> error("Unsupported passkey algorithm")
        }
        return cbor(map)
    }
    fun attestation(authData: ByteArray) = cbor(linkedMapOf("fmt" to "none", "attStmt" to emptyMap<Any, Any>(), "authData" to authData))

    private fun cbor(value: Any): ByteArray = ByteArrayOutputStream().apply {
        fun header(type: Int, length: Int) {
            when {
                length < 24 -> write(type * 32 + length)
                length <= 255 -> { write(type * 32 + 24); write(length) }
                length <= 65535 -> { write(type * 32 + 25); write(length shr 8); write(length) }
                else -> { write(type * 32 + 26); write(ByteBuffer.allocate(4).putInt(length).array()) }
            }
        }
        when (value) {
            is Int -> header(if (value >= 0) 0 else 1, if (value >= 0) value else -1 - value)
            is String -> { val bytes = value.toByteArray(Charsets.UTF_8); header(3, bytes.size); write(bytes) }
            is ByteArray -> { header(2, value.size); write(value) }
            is Map<*, *> -> { header(5, value.size); value.forEach { (k, v) -> write(cbor(requireNotNull(k))); write(cbor(requireNotNull(v))) } }
            else -> error("Unsupported CBOR type")
        }
    }.toByteArray()
}
