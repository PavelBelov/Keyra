package app.keyra.passkeys

import app.keyra.core.Passkey
import app.keyra.core.WebAuthn
import org.json.JSONObject
import java.net.IDN
import java.security.PublicKey

internal object PasskeyRequests {
    fun json(text: String): JSONObject {
        require(text.length in 2..131072)
        return JSONObject(text)
    }
    fun rp(value: String): String {
        require(value.isNotEmpty() && value.length <= 253 && value == value.trim())
        val ascii = IDN.toASCII(value, IDN.USE_STD3_ASCII_RULES).lowercase()
        require(ascii == value.lowercase() && ascii.contains('.') && !ascii.endsWith('.') &&
            ascii.split('.').all { it.isNotEmpty() && it.length <= 63 } && !ascii.all { it.isDigit() || it == '.' })
        return ascii
    }
    fun challenge(json: JSONObject): String = json.getString("challenge").also {
        require(Passkey.decode(it).size in 16..1024)
    }
    fun allowed(json: JSONObject, field: String): Set<String> {
        val values = json.optJSONArray(field) ?: return emptySet()
        require(values.length() <= 1024)
        return (0 until values.length()).mapTo(linkedSetOf()) { index ->
            val item = values.getJSONObject(index)
            require(item.getString("type") == "public-key")
            Passkey.encode(Passkey.decode(item.getString("id")))
        }
    }
    fun algorithm(json: JSONObject): Int {
        val params = json.getJSONArray("pubKeyCredParams")
        require(params.length() in 1..128)
        return (0 until params.length()).map { params.getJSONObject(it) }
            .firstOrNull { it.optString("type") == "public-key" && it.optInt("alg") in WebAuthn.algorithms }
            ?.getInt("alg") ?: error("Unsupported passkey algorithm")
    }
    fun clientData(type: String, challenge: String, origin: String): ByteArray = JSONObject()
        .put("type", type).put("challenge", challenge).put("origin", origin).put("crossOrigin", false)
        .toString().toByteArray(Charsets.UTF_8)
    fun registrationResponse(id: ByteArray, clientData: ByteArray, authData: ByteArray, algorithm: Int, publicKey: PublicKey): String =
        response(Passkey.encode(id), JSONObject()
            .put("clientDataJSON", Passkey.encode(clientData))
            .put("attestationObject", Passkey.encode(WebAuthn.attestation(authData)))
            // Chromium checks these against the attestation, even though Android accepts opaque JSON.
            .put("authenticatorData", Passkey.encode(authData))
            .put("publicKeyAlgorithm", algorithm)
            .put("publicKey", Passkey.encode(publicKey.encoded))
            .put("transports", org.json.JSONArray().put("internal").put("hybrid"))).toString()
    fun response(id: String, response: JSONObject): JSONObject = JSONObject()
        .put("id", id).put("rawId", id).put("type", "public-key").put("authenticatorAttachment", "platform")
        .put("response", response).put("clientExtensionResults", JSONObject())
}
