package app.keyra.passkeys

import app.keyra.EntryDraft
import app.keyra.core.Kdbx
import app.keyra.core.Passkey
import app.keyra.core.WebAuthn
import app.keemobile.kotpass.models.Entry
import app.keemobile.kotpass.models.EntryFields
import app.keemobile.kotpass.models.EntryValue
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class PasskeyEntryTargetTest {
    private val fields get() = Passkey.fields("passkey-user", "example.org", ByteArray(32) { 1 }, byteArrayOf(2), WebAuthn.generate(-7).private)
    private fun entry() = Entry(UUID.randomUUID(), fields = EntryFields.of("Title" to EntryValue.Plain("Original"),
        "URL" to EntryValue.Plain("https://example.org/login"), "UserName" to EntryValue.Plain("existing-login"),
        "Custom" to EntryValue.Plain("keep-me")), tags = listOf("existing-tag"))

    @Test fun editorChangesAndPasskeyAreSavedToSameEntryWithHistoryAndOtherFields() {
        val initial = Kdbx.create(Kdbx.credentials("fixture"))
        val original = entry()
        val db = Kdbx.putEntry(initial, initial.content.group.uuid, original)
        val draft = EntryDraft(original, db.content.group.uuid)
        draft.update("Title", "Unsaved title")
        draft.update("Password", "unsaved-secret")
        val target = PasskeyEntryTarget(draft)
        val (updated, saved) = target.attach(db, fields)
        assertEquals(original.uuid, saved.uuid)
        assertEquals(1, Kdbx.entries(updated).size)
        assertEquals("Unsaved title", saved.fields.title!!.content)
        assertEquals("unsaved-secret", saved.fields.password!!.content)
        assertTrue(saved.fields.password is EntryValue.Encrypted)
        assertEquals("existing-login", saved.fields["UserName"]!!.content)
        assertEquals("keep-me", saved.fields["Custom"]!!.content)
        assertEquals(original.tags, saved.tags)
        assertEquals(original.fields, saved.history.single().fields)
        assertEquals("passkey-user", Passkey.from(saved)!!.username)
    }

    @Test fun newEditorDraftKeepsItsIdAndParentAndExternalNewEntryGetsSiteDefaults() {
        val db = Kdbx.create(Kdbx.credentials("fixture"))
        val draft = EntryDraft(null, db.content.group.uuid)
        draft.update("Title", "My new draft")
        val target = PasskeyEntryTarget(draft)
        val (_, saved) = target.attach(db, fields)
        assertEquals(draft.id, saved.uuid)
        assertTrue(target.isNew)
        assertTrue(saved.history.isEmpty())
        val external = PasskeyEntryTarget.fresh(db.content.group.uuid, "Example", "alice", "example.org")
        val (_, fresh) = external.attach(db, fields)
        assertEquals("https://example.org", fresh.fields["URL"]!!.content)
        assertEquals("alice", fresh.fields["UserName"]!!.content)
        assertEquals(listOf("Passkey"), fresh.tags)
    }

    @Test fun refusesToReplaceExistingPasskeyOrConcurrentEditsOrDeletedEntry() {
        val initial = Kdbx.create(Kdbx.credentials("fixture"))
        val original = entry()
        val db = Kdbx.putEntry(initial, initial.content.group.uuid, original)
        val target = PasskeyEntryTarget.existing(original, initial.content.group.uuid)
        val (_, saved) = target.attach(db, fields)
        assertThrows(IllegalArgumentException::class.java) { PasskeyEntryTarget.existing(saved, initial.content.group.uuid) }
        val changed = Kdbx.putEntry(db, initial.content.group.uuid, Kdbx.edit(original, original.fields + ("Custom" to EntryValue.Plain("remote edit"))))
        assertThrows(IllegalStateException::class.java) { target.attach(changed, fields) }
        assertThrows(IllegalStateException::class.java) { target.attach(initial, fields) }
    }
}
