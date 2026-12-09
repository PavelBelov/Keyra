package app.keyra.passkeys

import android.os.SystemClock
import app.keyra.EntryDraft
import app.keyra.VaultRepository
import java.util.UUID
import app.keemobile.kotpass.database.getEntry

/** Local QR editor context. Only the pinned handler that we launch can claim it. */
internal object PasskeyEditorRequests {
    data class Destination(val draft: EntryDraft? = null, val folder: UUID? = null)
    private class Pending(
        val repo: VaultRepository, val vault: UUID, var draft: EntryDraft?, val id: UUID?,
        val folder: UUID?, val caller: String, val expires: Long
    )
    private var pending: Pending? = null
    @Synchronized fun arm(repo: VaultRepository, draft: EntryDraft?, caller: String, folder: UUID? = null) {
        pending = repo.database.value?.let {
            Pending(repo, it.content.group.uuid, draft, draft?.id, folder, caller, SystemClock.elapsedRealtime() + 120000)
        }
    }
    @Synchronized fun take(repo: VaultRepository, caller: String): Destination? {
        val item = pending ?: return null
        if (item.expires < SystemClock.elapsedRealtime()) { pending = null; return null }
        if (item.repo !== repo || item.caller != caller || item.vault != repo.database.value?.content?.group?.uuid) return null
        pending = null
        if (item.id == null) return Destination(folder = item.folder)
        val draft = item.draft?.takeIf { it.values.isNotEmpty() } ?: run {
            val saved = repo.database.value?.getEntry { it.uuid == item.id } ?: error("EDITOR_DRAFT_EXPIRED")
            EntryDraft(saved.second, saved.first.uuid)
        }
        return Destination(draft = draft)
    }
    /** Retain only the opaque destination ID when vault secrets must be cleared. */
    @Synchronized fun onLock() { pending?.draft = null }
    @Synchronized fun cancel(repo: VaultRepository, caller: String) {
        if (pending?.repo === repo && pending?.caller == caller) pending = null
    }
    @Synchronized fun clear() { pending = null }
}

/** Navigation uses in-process state, never externally supplied entry IDs. */
internal object PasskeySavedEntry {
    class Result(val vault: UUID, val entry: UUID)
    private var result: Result? = null
    @Synchronized fun publish(vault: UUID, entry: UUID) { result = Result(vault, entry) }
    @Synchronized fun take(vault: UUID): Result? = result?.also { result = null }?.takeIf { it.vault == vault }
    @Synchronized fun clear() { result = null }
}
