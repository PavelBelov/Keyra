package app.keyra.passkeys

import app.keyra.EntryDraft
import app.keyra.sameEntryFields
import app.keyra.core.EntryFieldClocks
import app.keyra.core.Kdbx
import app.keyra.core.Passkey
import app.keemobile.kotpass.database.KeePassDatabase
import app.keemobile.kotpass.database.getEntry
import app.keemobile.kotpass.models.Entry
import app.keemobile.kotpass.models.EntryFields
import app.keemobile.kotpass.models.EntryValue
import app.keemobile.kotpass.models.Group
import java.util.UUID

/** A frozen destination, including unsaved editor values. Never serialized or logged. */
internal class PasskeyEntryTarget(draft: EntryDraft) {
    val id = draft.id
    val parent = draft.parent
    private val original = draft.original
    private val fields = draft.snapshot()
    private val tags = draft.tags.toList()
    val isNew = original == null
    val title: String get() = fields.title?.content.orEmpty()

    init { require(!containsPasskey(fields)) }

    fun attach(db: KeePassDatabase, passkey: Map<String, EntryValue>): Pair<KeePassDatabase, Entry> {
        require(Passkey.from(passkey) != null)
        val location = db.getEntry { it.uuid == id }
        fun liveGroup(group: Group, id: UUID): Boolean = group.uuid != db.content.meta.recycleBinUuid &&
            (group.uuid == id || group.groups.any { liveGroup(it, id) })
        val saved: Entry
        val group: UUID
        if (original == null) {
            check(location == null && liveGroup(db.content.group, parent)) { "PARENT_GROUP_MISSING" }
            saved = EntryFieldClocks.trackCreation(Entry(id, fields = EntryFields(fields + passkey), tags = tags))
            group = parent
        } else {
            val current = checkNotNull(location) { "ENTRY_NO_LONGER_EXISTS" }
            check(liveGroup(db.content.group, current.first.uuid)) { "ENTRY_NO_LONGER_EXISTS" }
            check(sameEntryFields(current.second.fields, original.fields) && current.second.tags == original.tags) { "ENTRY_CHANGED_DURING_EDIT" }
            check(!containsPasskey(current.second.fields))
            saved = Kdbx.edit(current.second, fields + passkey, tags)
            group = current.first.uuid
        }
        return Kdbx.putEntry(db, group, saved) to saved
    }

    companion object {
        fun containsPasskey(fields: Map<String, EntryValue>) = fields.any { Passkey.isField(it.key) && it.value.content.isNotEmpty() }
        fun existing(entry: Entry, parent: UUID) = PasskeyEntryTarget(EntryDraft(entry, parent))
        fun fresh(parent: UUID, title: String, username: String, rp: String) = EntryDraft(null, parent).let {
            it.update("Title", title); it.update("UserName", username); it.update("URL", "https://$rp")
            it.updateTagInput("Passkey"); it.addPendingTags()
            PasskeyEntryTarget(it)
        }
    }
}
