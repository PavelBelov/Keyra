package app.keyra.autofill

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.service.autofill.Dataset
import android.service.autofill.FillResponse
import android.view.autofill.AutofillValue
import android.view.autofill.AutofillManager
import android.view.View
import android.widget.RemoteViews
import androidx.core.net.toUri
import app.keemobile.kotpass.database.KeePassDatabase
import app.keemobile.kotpass.database.findEntries
import app.keemobile.kotpass.models.Entry
import app.keyra.L10n
import app.keyra.MainActivity
import app.keyra.R
import app.keyra.VaultIcon
import app.keyra.VaultIcons
import app.keyra.core.Passkey
import app.keyra.core.Totp

internal object AutofillResponses {
    fun websiteUrl(target: FillTarget): String? = runCatching {
        val domain = target.domain ?: return null
        if (target.webScheme !in setOf("http", "https")) return null
        java.net.URI(target.webScheme, null, domain, -1, null, null, null)
            .takeIf { it.host != null }?.toASCIIString()
    }.getOrNull()

    fun trustedBrowser(preferences: SharedPreferences, target: FillTarget): Boolean =
        target.domain != null && preferences.getString("browser.${target.packageName}", null) == target.certificate

    fun supports(target: FillTarget, entry: Entry): Boolean {
        if (target.otp.isEmpty()) return true
        val settings = Totp.parse(entry.fields[Totp.FIELD]?.content.orEmpty()) ?: return false
        return target.otp.size == 1 || target.otp.size == settings.digits
    }

    fun matches(entry: Entry, target: FillTarget, requireTrusted: Boolean = true): Boolean =
        if (!supports(target, entry)) false
        else if (target.otp.isEmpty() && Passkey.from(entry) != null && entry.fields.password?.content.isNullOrEmpty()) false
        else if (target.domain != null) runCatching {
            val uri = entry.fields.url?.content.orEmpty().toUri()
            uri.scheme?.lowercase(java.util.Locale.ROOT) in setOf("http", "https") &&
                uri.host?.equals(target.domain, true) == true
        }.getOrDefault(false)
        else if (requireTrusted) ApplicationBinding.trusted(entry, target.packageName, target.certificate)
        else ApplicationBinding.matches(entry, target.packageName)

    fun candidates(database: KeePassDatabase, target: FillTarget, requireTrusted: Boolean = true): List<Entry> =
        database.findEntries { matches(it, target, requireTrusted) }.flatMap { it.second }

    private fun presentation(context: Context, title: String, icon: VaultIcon? = null, username: String = "") =
        RemoteViews(context.packageName, R.layout.autofill_entry).apply {
            setTextViewText(R.id.autofillEntryTitle, title)
            setTextViewText(R.id.autofillEntryUsername, username)
            setViewVisibility(R.id.autofillEntryUsername, if (username.isBlank()) View.GONE else View.VISIBLE)
            if (icon == null) setViewVisibility(R.id.autofillEntryIcon, View.GONE)
            else {
                val bitmap = icon.bitmap
                if (bitmap == null) setImageViewResource(R.id.autofillEntryIcon, icon.resourceId)
                else {
                    // Bound the total bitmap payload of a response sent through Binder.
                    val longest = maxOf(bitmap.width, bitmap.height)
                    val thumbnail = if (longest <= 64) bitmap else Bitmap.createScaledBitmap(bitmap,
                        (bitmap.width * 64 / longest).coerceAtLeast(1),
                        (bitmap.height * 64 / longest).coerceAtLeast(1), true)
                    setImageViewBitmap(R.id.autofillEntryIcon, thumbnail)
                }
            }
        }

    @Suppress("DEPRECATION")
    fun dataset(context: Context, target: FillTarget, entry: Entry, icons: VaultIcons = VaultIcons(emptyMap()), timeMillis: Long = System.currentTimeMillis()): Dataset {
        require(supports(target, entry)) { "INVALID_TOTP" }
        val title = entry.fields.title?.content?.takeIf { it.isNotBlank() } ?: context.getString(R.string.app_name)
        val builder = Dataset.Builder(presentation(context, title, icons.resolve(entry), entry.fields.userName?.content.orEmpty()))
        target.user?.let { builder.setValue(it, AutofillValue.forText(entry.fields.userName?.content.orEmpty())) }
        target.password?.let { builder.setValue(it, AutofillValue.forText(entry.fields.password?.content.orEmpty())) }
        if (target.otp.isNotEmpty()) {
            val code = requireNotNull(Totp.parse(entry.fields[Totp.FIELD]?.content.orEmpty())).codeAt(timeMillis).value
            target.otp.forEachIndexed { index, id ->
                builder.setValue(id, AutofillValue.forText(if (target.otp.size == 1) code else code[index].toString()))
            }
        }
        return builder.build()
    }

    @Suppress("DEPRECATION")
    private fun pendingTotpDataset(context: Context, target: FillTarget, entry: Entry, icons: VaultIcons): Dataset {
        val title = entry.fields.title?.content?.takeIf { it.isNotBlank() } ?: context.getString(R.string.app_name)
        val builder = Dataset.Builder(presentation(context, "$title · ${context.getString(R.string.totp_label)}",
            icons.resolve(entry), entry.fields.userName?.content.orEmpty()))
        target.ids.forEach { builder.setValue(it, null) }
        // Generate after selection, never cache a code while the suggestion is on screen.
        builder.setAuthentication(authentication(context, target.copy(chooseInApp = true, entryId = entry.uuid)))
        return builder.build()
    }

    fun keyraPresentation(context: Context, title: String) =
        RemoteViews(context.packageName, R.layout.autofill_entry).apply {
            setTextViewText(R.id.autofillEntryTitle, title)
            setImageViewResource(R.id.autofillEntryIcon, R.mipmap.ic_launcher)
        }

    fun authentication(context: Context, target: FillTarget): android.content.IntentSender {
        val token = FillRequests.put(target)
        val intent = Intent(context, MainActivity::class.java).putExtra("fillToken", token)
        val mutable = if (android.os.Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
        return PendingIntent.getActivity(context, token.hashCode(), intent,
            PendingIntent.FLAG_CANCEL_CURRENT or mutable).intentSender
    }

    fun authenticationResult(target: FillTarget, dataset: Dataset): Intent {
        val response: android.os.Parcelable = if (target.chooseInApp) dataset
            else FillResponse.Builder().addDataset(dataset).build()
        return Intent().putExtra(AutofillManager.EXTRA_AUTHENTICATION_RESULT, response).apply {
            if (target.otp.isNotEmpty() && target.chooseInApp && android.os.Build.VERSION.SDK_INT >= 31) {
                putExtra(AutofillManager.EXTRA_AUTHENTICATION_RESULT_EPHEMERAL_DATASET, true)
            }
        }
    }

    @Suppress("DEPRECATION")
    fun entries(context: Context, target: FillTarget, entries: List<Entry>, icons: VaultIcons = VaultIcons(emptyMap())): FillResponse {
        val response = FillResponse.Builder()
        // Keep the response small enough for Binder; preserve access to every match.
        val visible = entries.filter { supports(target, it) }.take(19)
        visible.forEach { response.addDataset(if (target.otp.isEmpty()) dataset(context, target, it, icons)
            else pendingTotpDataset(context, target, it, icons)) }
        val search = Dataset.Builder(keyraPresentation(context, L10n.text(context, R.string.search)))
        target.ids.forEach { search.setValue(it, null) }
        search.setAuthentication(authentication(context, target.copy(chooseInApp = true)))
        response.addDataset(search.build())
        return response.build()
    }
}
