package app.keyra.passkeys

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.keyra.core.Passkey
import app.keyra.core.WebAuthn
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.math.BigInteger
import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.PublicKey
import java.security.Signature
import java.security.spec.*

@RunWith(AndroidJUnit4::class)
class BrowserRegistrationTest {
    @Test fun registrationCanBeConsumedByBrowserForEverySupportedAlgorithm() {
        for (algorithm in WebAuthn.algorithms) {
            val pair = WebAuthn.generate(algorithm)
            val id = ByteArray(32) { it.toByte() }
            val auth = WebAuthn.authenticatorData("example.org", true, true, id, WebAuthn.cosePublicKey(pair, algorithm))
            for (client in listOf("{}".toByteArray(), PasskeyRequests.clientData("webauthn.create", Passkey.encode(id), "https://example.org"))) {
                val json = PasskeyRequests.registrationResponse(id, client, auth, algorithm, pair.public)
                val key = assertBrowserRegistration(json)
                val assertion = WebAuthn.authenticatorData("example.org", true, true)
                val hash = WebAuthn.sha256(client)
                val signature = WebAuthn.sign(pair.private, assertion, hash)
                val name = when (algorithm) { -7 -> "SHA256withECDSA"; -257 -> "SHA256withRSA"; else -> "Ed25519" }
                assertTrue(Signature.getInstance(name).run {
                    initVerify(key); update(assertion); update(hash); verify(signature)
                })
                // Reproduce the old payload: Android accepts it, Chromium's consumer cannot.
                for (field in listOf("publicKeyAlgorithm", "authenticatorData", "publicKey")) {
                    val missing = JSONObject(json).apply { getJSONObject("response").remove(field) }
                    assertTrue("Missing $field must be rejected", runCatching { assertBrowserRegistration(missing.toString()) }.isFailure)
                }
            }
        }
    }
}

/** Chromium MakeCredentialResponseFromValue checks redundant JSON fields against the CBOR attestation. */
internal fun assertBrowserRegistration(json: String): PublicKey {
    val credential = JSONObject(json)
    assertEquals("public-key", credential.getString("type"))
    assertEquals(credential.getString("id"), credential.getString("rawId"))
    assertEquals("platform", credential.getString("authenticatorAttachment"))
    val response = credential.getJSONObject("response")
    val attestation = RegistrationCbor(Passkey.decode(response.getString("attestationObject"))).read() as Map<*, *>
    assertEquals("none", attestation["fmt"])
    assertEquals(emptyMap<Any, Any>(), attestation["attStmt"])
    val auth = attestation["authData"] as ByteArray
    assertArrayEquals(auth, Passkey.decode(response.getString("authenticatorData")))
    val length = ((auth[53].toInt() and 255) shl 8) or (auth[54].toInt() and 255)
    assertArrayEquals(Passkey.decode(credential.getString("rawId")), auth.copyOfRange(55, 55 + length))
    val cose = RegistrationCbor(auth.copyOfRange(55 + length, auth.size)).read() as Map<*, *>
    val algorithm = response.getInt("publicKeyAlgorithm")
    assertEquals(cose[3], algorithm)
    val name = when (algorithm) { -7 -> "EC"; -257 -> "RSA"; -8 -> "Ed25519"; else -> error("Unsupported algorithm") }
    val factory = KeyFactory.getInstance(name)
    val key = factory.generatePublic(X509EncodedKeySpec(Passkey.decode(response.getString("publicKey"))))
    val expected = when (algorithm) {
        -7 -> {
            assertEquals(2, cose[1]); assertEquals(1, cose[-1])
            val params = AlgorithmParameters.getInstance("EC").apply { init(ECGenParameterSpec("secp256r1")) }
                .getParameterSpec(ECParameterSpec::class.java)
            factory.generatePublic(ECPublicKeySpec(ECPoint(BigInteger(1, cose[-2] as ByteArray), BigInteger(1, cose[-3] as ByteArray)), params)).encoded
        }
        -257 -> {
            assertEquals(3, cose[1])
            factory.generatePublic(RSAPublicKeySpec(BigInteger(1, cose[-1] as ByteArray), BigInteger(1, cose[-2] as ByteArray))).encoded
        }
        else -> {
            assertEquals(1, cose[1]); assertEquals(6, cose[-1])
            // RFC 8410 SubjectPublicKeyInfo header for Ed25519; key bytes come from COSE.
            byteArrayOf(0x30, 0x2a, 0x30, 0x05, 0x06, 0x03, 0x2b, 0x65, 0x70, 0x03, 0x21, 0x00) + (cose[-2] as ByteArray)
        }
    }
    assertArrayEquals(expected, key.encoded)
    Passkey.decode(response.getString("clientDataJSON"))
    val transports = response.getJSONArray("transports")
    assertTrue((0 until transports.length()).any { transports.getString(it) == "internal" })
    credential.getJSONObject("clientExtensionResults")
    return key
}

private class RegistrationCbor(private val bytes: ByteArray) {
    private var position = 0
    fun read(): Any {
        val initial = bytes[position++].toInt() and 255
        val type = initial ushr 5
        val additional = initial and 31
        var size = if (additional < 24) additional else 0
        if (additional >= 24) repeat(when (additional) { 24 -> 1; 25 -> 2; 26 -> 4; else -> error("Unsupported CBOR") }) {
            size = (size shl 8) or (bytes[position++].toInt() and 255)
        }
        return when (type) {
            0 -> size
            1 -> -1 - size
            2, 3 -> bytes.copyOfRange(position, position + size).also { position += size }
                .let { if (type == 3) it.toString(Charsets.UTF_8) else it }
            5 -> linkedMapOf<Any, Any>().apply { repeat(size) { put(read(), read()) } }
            else -> error("Unsupported CBOR")
        }
    }
}
