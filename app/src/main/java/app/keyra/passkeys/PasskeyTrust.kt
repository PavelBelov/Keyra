package app.keyra.passkeys

import android.content.Context
import android.content.pm.PackageManager
import androidx.annotation.RequiresApi
import androidx.credentials.provider.CallingAppInfo
import app.keyra.core.Passkey
import app.keyra.core.WebAuthn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

@RequiresApi(34)
internal class PasskeyTrust(private val context: Context, private val diagnostic: PasskeyDiagnostics? = null) {
    private val policy by lazy { PrivilegedApps(context) }
    private val client = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .callTimeout(10, TimeUnit.SECONDS).build()

    /** Browser/transport origins are accepted only from pinned package+certificate identities. */
    suspend fun origin(info: CallingAppInfo, rpId: String): String = withContext(Dispatchers.IO) {
        diagnostic?.stage(PasskeyDiagnostics.Stage.CALLER_ORIGIN)
        val privileged = info.getOrigin(policy.originAllowlist(info.packageName, info.signingInfo))
        if (privileged != null) {
            diagnostic?.stage(PasskeyDiagnostics.Stage.WEB_ORIGIN)
            val uri = java.net.URI(privileged)
            require(uri.scheme == "https" && !uri.host.isNullOrEmpty() && uri.userInfo == null)
            // Privileged browsers validate RP ID / Related Origin Requests themselves.
            return@withContext privileged
        }
        diagnostic?.stage(PasskeyDiagnostics.Stage.ASSET_LINKS)
        val signatures = info.signingInfo.apkContentsSigners.map { WebAuthn.sha256(it.toByteArray()) }
        require(signatures.isNotEmpty())
        val request = Request.Builder().url("https://$rpId/.well-known/assetlinks.json").build()
        val links = client.newCall(request).execute().use { response ->
            require(response.isSuccessful)
            val body = requireNotNull(response.body)
            require(body.contentLength() <= 262144)
            val bytes = body.byteStream().use { it.readNBytes(262145) }
            require(bytes.size <= 262144)
            JSONArray(bytes.toString(Charsets.UTF_8))
        }
        val valid = (0 until links.length()).any { index ->
            val item = links.optJSONObject(index) ?: return@any false
            val relations = item.optJSONArray("relation") ?: return@any false
            val target = item.optJSONObject("target") ?: return@any false
            val fingerprints = target.optJSONArray("sha256_cert_fingerprints") ?: return@any false
            target.optString("namespace") == "android_app" && target.optString("package_name") == info.packageName &&
                (0 until relations.length()).any { relations.optString(it) == "delegate_permission/common.get_login_creds" } &&
                signatures.all { signature -> (0 until fingerprints.length()).any {
                    fingerprints.optString(it).replace(":", "").equals(signature.joinToString("") { b -> "%02x".format(b) }, true)
                } }
        }
        require(valid)
        "android:apk-key-hash:${Passkey.encode(signatures.first())}"
    }
}
