package app.keyra.core

import app.keemobile.kotpass.database.KeePassDatabase
import app.keemobile.kotpass.database.header.KdfParameters
import app.keemobile.kotpass.models.Entry
import app.keemobile.kotpass.models.EntryFields
import app.keemobile.kotpass.models.EntryValue
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.security.Signature
import java.util.UUID
import kotlin.test.*

class PasskeyTest {
    @Test fun userVerificationFlagReflectsActualVerificationWithoutLosingPresenceOrAttestation() {
        for (verified in listOf(false, true)) {
            val auth = WebAuthn.authenticatorData("example.org", true, true, byteArrayOf(1), byteArrayOf(0), userVerified = verified)
            val flags = auth[32].toInt() and 255
            assertEquals(if (verified) 4 else 0, flags and 4)
            assertEquals(1, flags and 1)
            assertEquals(0x40, flags and 0x40)
            assertEquals(0x18, flags and 0x18)
        }
    }
    @get:Rule val temp = TemporaryFolder()
    @Test fun allAlgorithmsRoundtripPkcs8AndSignWebauthnData() {
        for (algorithm in WebAuthn.algorithms) {
            val pair = WebAuthn.generate(algorithm)
            val fields = Passkey.fields("alice", "example.org", ByteArray(32) { it.toByte() }, byteArrayOf(1, 2), pair.private)
            val passkey = assertNotNull(Passkey.from(fields))
            assertEquals("alice", passkey.username)
            assertEquals("example.org", passkey.rpId)
            listOf(Passkey.KEY, Passkey.ID, Passkey.USER).forEach { assertTrue(fields[it] is EntryValue.Encrypted) }
            val hash = WebAuthn.sha256("clientDataJSON".toByteArray())
            val auth = WebAuthn.authenticatorData(passkey.rpId, true, true)
            assertEquals(37, auth.size)
            assertEquals(0x1d, auth[32].toInt())
            assertContentEquals(ByteArray(4), auth.copyOfRange(33, 37))
            val signature = WebAuthn.sign(passkey.privateKey(), auth, hash)
            val name = when (algorithm) { -7 -> "SHA256withECDSA"; -257 -> "SHA256withRSA"; else -> "Ed25519" }
            assertTrue(Signature.getInstance(name).run { initVerify(pair.public); update(auth); update(hash); verify(signature) })
            assertFalse(Signature.getInstance(name).run { initVerify(pair.public); update(auth); update(ByteArray(32)); verify(signature) })
            val cose = WebAuthn.cosePublicKey(pair, algorithm)
            val registered = WebAuthn.authenticatorData(passkey.rpId, true, true, ByteArray(32), cose)
            assertEquals(0x5d, registered[32].toInt())
            assertContentEquals(ByteArray(16), registered.copyOfRange(37, 53))
            assertEquals(32, registered[54].toInt())
            assertTrue(WebAuthn.attestation(registered).isNotEmpty())
        }
    }
    @Test fun fieldsSurviveKdbxAndOneSidedMerge() {
        val original = Kdbx.create(Kdbx.credentials("test")) as KeePassDatabase.Ver4x
        val db = original.copy(header = original.header.copy(kdfParameters = KdfParameters.Aes(2UL, original.header.masterSeed)))
        val entry = Entry(UUID.randomUUID(), fields = EntryFields(Passkey.fields("alice", "example.org", byteArrayOf(1), byteArrayOf(2), WebAuthn.generate(-7).private)))
        val file = temp.newFile()
        Kdbx.write(Kdbx.putEntry(db, db.content.group.uuid, entry), file)
        val restored = Kdbx.entries(Kdbx.read(file, db.credentials)).single { it.uuid == entry.uuid }
        entry.fields.forEach { (key, value) ->
            assertEquals(value.content, restored.fields[key]!!.content)
            assertEquals(value is EntryValue.Encrypted, restored.fields[key] is EntryValue.Encrypted)
        }
        val local = Kdbx.edit(entry, entry.fields + ("Notes" to EntryValue.Plain("local notes")))
        val remote = Kdbx.edit(entry, entry.fields + (Passkey.USERNAME to EntryValue.Plain("new name")))
        fun with(e: Entry) = Kdbx.putEntry(db, db.content.group.uuid, e)
        val merged = Merge.combine(with(local), with(remote), with(entry))
        assertFalse(merged.blocked)
        val result = Kdbx.entries(merged.database).single()
        assertEquals("local notes", result.fields["Notes"]?.content)
        assertEquals("new name", Passkey.from(result)?.username)
    }
    @Test fun concurrentPasskeyChangesRequireOneWholeCredentialChoice() {
        val db = Kdbx.create(Kdbx.credentials("test"))
        val fields = Passkey.fields("alice", "example.org", byteArrayOf(1), byteArrayOf(2), WebAuthn.generate(-7).private)
        val base = Entry(UUID.randomUUID(), fields = EntryFields(fields))
        val local = Kdbx.edit(base, base.fields + (Passkey.ID to EntryValue.Plain("Aw")))
        val remote = Kdbx.edit(base, base.fields + (Passkey.USER to EntryValue.Plain("BA")))
        fun with(e: Entry) = Kdbx.putEntry(db, db.content.group.uuid, e)
        val merged = Merge.combine(with(local), with(remote), with(base))
        assertTrue(merged.blocked)
        val issue = merged.issues.single { it.reason == "ENTRY_FIELD" }
        assertEquals(Passkey.KEY, issue.fieldName)
        for (external in listOf(false, true)) {
            val result = Merge.combine(with(local), with(remote), with(base), resolutions = mapOf(issue.key to external))
            assertFalse(result.blocked)
            val expected = if (external) remote else local
            val actual = Kdbx.entries(result.database).single()
            expected.fields.forEach { (key, value) -> assertEquals(value.content, actual.fields[key]?.content) }
        }
    }
    @Test fun malformedCredentialsAndBackupFlagsAreRejected() {
        val fields = Passkey.fields("alice", "example.org", byteArrayOf(1), byteArrayOf(2), WebAuthn.generate(-7).private)
        assertNull(Passkey.from(fields - Passkey.KEY))
        assertNull(Passkey.from(fields + (Passkey.ID to EntryValue.Plain("bad!"))))
        assertNull(Passkey.from(fields + (Passkey.BE to EntryValue.Plain("0"))))
        assertFailsWith<IllegalArgumentException> { WebAuthn.authenticatorData("example.org", false, true) }
    }
}
