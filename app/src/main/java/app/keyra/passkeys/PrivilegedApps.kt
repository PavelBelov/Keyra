package app.keyra.passkeys

import android.content.Context
import android.content.pm.SigningInfo
import app.keyra.core.WebAuthn
import org.json.JSONArray
import org.json.JSONObject

/** Pinned package identities, including APK Signature Scheme v3 proof-of-rotation verified by Android. */
internal class PrivilegedApps(context: Context) {
    private val source = context.assets.open("passkey-privileged-apps.json").bufferedReader().use { it.readText() }
    private val apps = JSONObject(source).getJSONArray("apps")
    private fun hash(signature: android.content.pm.Signature) = WebAuthn.sha256(signature.toByteArray()).joinToString("") { "%02x".format(it) }
    fun trusted(packageName: String, signing: SigningInfo): Boolean {
        val pinned = (0 until apps.length()).map { apps.getJSONObject(it).getJSONObject("info") }
            .filter { it.getString("package_name") == packageName }.flatMap { item ->
                val signatures = item.getJSONArray("signatures")
                (0 until signatures.length()).map { signatures.getJSONObject(it).getString("cert_fingerprint_sha256").replace(":", "").lowercase() }
            }.toSet()
        if (pinned.isEmpty()) return false
        val current = signing.apkContentsSigners.orEmpty()
        if (current.isEmpty()) return false
        return if (signing.hasMultipleSigners()) current.all { hash(it) in pinned }
        else (signing.signingCertificateHistory ?: current).any { hash(it) in pinned }
    }
    fun originAllowlist(packageName: String, signing: SigningInfo): String {
        if (!trusted(packageName, signing)) return source
        // AndroidX 1.6 verifies signingCertificateHistory[0] for a single signer,
        // while other verifiers can use the current signer. Include both only after
        // validating a pinned anchor in Android's verified proof-of-rotation above.
        val verified = if (signing.hasMultipleSigners()) signing.apkContentsSigners.toList()
            else (signing.apkContentsSigners.toList() + signing.signingCertificateHistory.orEmpty()).distinctBy(::hash)
        val signatures = JSONArray()
        verified.forEach { signatures.put(JSONObject().put("build", "release")
            .put("cert_fingerprint_sha256", hash(it).chunked(2).joinToString(":").uppercase(java.util.Locale.ROOT))) }
        return JSONObject().put("apps", JSONArray().put(JSONObject().put("type", "android").put("info",
            JSONObject().put("package_name", packageName).put("signatures", signatures)))).toString()
    }
}
