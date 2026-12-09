package app.keyra.passkeys

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import java.util.UUID

/** A hybrid QR bootstraps Android's FIDO transport. It never contains an importable private key. */
object FidoQr {
    fun valid(text: String) = text.length <= 4102 && Regex("FIDO:/[0-9]{20,4096}", RegexOption.IGNORE_CASE).matches(text)
    fun launch(context: Context, value: String, draft: app.keyra.EntryDraft? = null, folder: UUID? = null): Boolean {
        if (!valid(value)) return false
        PasskeyEditorRequests.clear()
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("FIDO:/" + value.substringAfter('/')))
            .addCategory(Intent.CATEGORY_BROWSABLE)
        val policy = PrivilegedApps(context)
        @Suppress("DEPRECATION")
        val candidates = context.packageManager.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
        for (candidate in candidates) {
            val name = candidate.activityInfo.packageName
            @Suppress("DEPRECATION")
            val info = runCatching { context.packageManager.getPackageInfo(name, PackageManager.GET_SIGNING_CERTIFICATES) }.getOrNull() ?: continue
            val trusted = info.signingInfo?.let { policy.trusted(name, it) } == true
            if (trusted) return runCatching {
                if (draft != null || folder != null) {
                    PasskeyEditorRequests.arm((context.applicationContext as app.keyra.KeyraApp).repository, draft, name, folder)
                }
                context.startActivity(intent.setClassName(name, candidate.activityInfo.name)); true
            }.getOrElse { PasskeyEditorRequests.clear(); false }
        }
        return false
    }
}
