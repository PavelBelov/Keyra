package app.keyra.passkeys

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.CancellationSignal
import android.os.OutcomeReceiver
import androidx.annotation.RequiresApi
import androidx.credentials.exceptions.*
import androidx.credentials.provider.*
import app.keyra.KeyraApp
import app.keyra.R
import app.keemobile.kotpass.database.KeePassDatabase
import java.time.Instant
import app.keyra.core.Passkey
import app.keemobile.kotpass.models.Entry
import app.keemobile.kotpass.models.Group
import kotlinx.coroutines.*
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** Only opaque, short-lived selection tokens cross PendingIntent boundaries. */
internal object PasskeySelections {
    data class Selection(val entry: UUID?, val begin: BeginGetCredentialRequest?, val expires: Long)
    private val selections = ConcurrentHashMap<String, Selection>()
    fun intent(context: Context, entry: UUID? = null, begin: BeginGetCredentialRequest? = null): PendingIntent {
        selections.entries.removeIf { it.value.expires < android.os.SystemClock.elapsedRealtime() }
        val id = UUID.randomUUID().toString()
        selections[id] = Selection(entry, begin, android.os.SystemClock.elapsedRealtime() + 120000)
        val intent = Intent(context, PasskeyProviderActivity::class.java).setAction(id).putExtra("selection", id)
        return PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_ONE_SHOT)
    }
    fun take(id: String?): Selection? = id?.let { selections.remove(it) }
        ?.takeIf { it.expires > android.os.SystemClock.elapsedRealtime() }
    fun clear() = selections.clear()
}

@RequiresApi(34)
class PasskeyProviderService : CredentialProviderService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    override fun onDestroy() { scope.cancel(); super.onDestroy() }
    override fun onClearCredentialStateRequest(request: ProviderClearCredentialStateRequest, cancellationSignal: CancellationSignal,
        callback: OutcomeReceiver<Void?, ClearCredentialException>) {
        PasskeySelections.clear()
        if (!cancellationSignal.isCanceled) callback.onResult(null)
    }
    override fun onBeginCreateCredentialRequest(request: BeginCreateCredentialRequest, cancellationSignal: CancellationSignal,
        callback: OutcomeReceiver<BeginCreateCredentialResponse, CreateCredentialException>) {
        if (cancellationSignal.isCanceled) return
        val repo = (application as KeyraApp).repository
        if (request !is BeginCreatePublicKeyCredentialRequest || !repo.store.local.exists()) {
            callback.onError(CreateCredentialUnknownException()); return
        }
        callback.onResult(BeginCreateCredentialResponse(listOf(CreateEntry(getString(R.string.app_name),
            PasskeySelections.intent(this), description = getString(R.string.passkey_save_in_vault)))))
    }
    override fun onBeginGetCredentialRequest(request: BeginGetCredentialRequest, cancellationSignal: CancellationSignal,
        callback: OutcomeReceiver<BeginGetCredentialResponse, GetCredentialException>) {
        val diagnostic = PasskeyDiagnostics { event ->
            PasskeyJournal.log((application as KeyraApp).repository.store, event)
        }.apply { start(PasskeyDiagnostics.Operation.QUERY) }
        val job = scope.launch {
            try {
                val response = entries(this@PasskeyProviderService, request, diagnostic)
                if (!cancellationSignal.isCanceled) { diagnostic.success(); callback.onResult(response) }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                diagnostic.failure(error)
                if (!cancellationSignal.isCanceled) callback.onResult(BeginGetCredentialResponse())
            }
        }
        cancellationSignal.setOnCancelListener { job.cancel() }
    }
    companion object {
        internal fun liveEntries(db: KeePassDatabase): List<Entry> {
            val now = Instant.now()
            return buildList {
                fun visit(group: Group) {
                    if (group.uuid == db.content.meta.recycleBinUuid) return
                    addAll(group.entries.filter { it.times?.expires != true || it.times?.expiryTime?.isAfter(now) == true })
                    group.groups.forEach(::visit)
                }
                visit(db.content.group)
            }
        }
        internal suspend fun entries(context: Context, request: BeginGetCredentialRequest, diagnostic: PasskeyDiagnostics? = null): BeginGetCredentialResponse {
            diagnostic?.stage(PasskeyDiagnostics.Stage.QUERY)
            val repo = (context.applicationContext as KeyraApp).repository
            if (!repo.store.local.exists() || request.beginGetCredentialOptions.none { it is BeginGetPublicKeyCredentialOption }) return BeginGetCredentialResponse()
            val snapshot = repo.database.value ?: return BeginGetCredentialResponse(authenticationActions = listOf(
                AuthenticationAction(context.getString(R.string.passkey_unlock), PasskeySelections.intent(context, begin = request))))
            val info = request.callingAppInfo ?: return BeginGetCredentialResponse()
            val entries = mutableListOf<CredentialEntry>()
            val trust = PasskeyTrust(context, diagnostic)
            val trustedDomains = hashSetOf<String>()
            val credentials by lazy {
                liveEntries(snapshot).mapNotNull { entry ->
                    Passkey.from(entry)?.let { entry to it }
                }.groupBy { (_, key) -> key.rpId }
            }
            for (option in request.beginGetCredentialOptions.filterIsInstance<BeginGetPublicKeyCredentialOption>()) {
                diagnostic?.stage(PasskeyDiagnostics.Stage.REQUEST)
                val json = PasskeyRequests.json(option.requestJson)
                val rp = PasskeyRequests.rp(json.getString("rpId"))
                if (trustedDomains.add(rp)) trust.origin(info, rp)
                diagnostic?.stage(PasskeyDiagnostics.Stage.QUERY)
                val ids = PasskeyRequests.allowed(json, "allowCredentials")
                withContext(Dispatchers.Default) { credentials[rp].orEmpty() }.forEach { (entry, passkey) ->
                    if (ids.isEmpty() || passkey.credentialId in ids) {
                        entries += PublicKeyCredentialEntry(context, passkey.username.ifBlank { entry.fields.title?.content.orEmpty().ifBlank { rp } },
                            PasskeySelections.intent(context, entry.uuid), option, displayName = rp)
                    }
                }
            }
            return if (repo.database.value === snapshot) BeginGetCredentialResponse(credentialEntries = entries) else BeginGetCredentialResponse()
        }
    }
}
