package app.keyra.autofill

import android.content.Context
import android.service.autofill.Dataset
import android.service.autofill.FillResponse
import android.view.autofill.AutofillId
import android.view.autofill.AutofillValue
import android.view.autofill.AutofillManager
import android.widget.EditText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.keemobile.kotpass.models.Entry
import app.keemobile.kotpass.cryptography.EncryptedValue
import app.keemobile.kotpass.models.EntryFields
import app.keemobile.kotpass.models.EntryValue
import app.keyra.core.Kdbx
import app.keyra.core.Totp
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class AutofillResponsesTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private fun id(): AutofillId {
        lateinit var result: AutofillId
        instrumentation.runOnMainSync { result = EditText(context).autofillId }
        return result
    }
    private fun target(user: AutofillId? = id(), password: AutofillId? = id(), domain: String? = "example.com") =
        FillTarget(user, password, context.packageName, domain, "synthetic-certificate", System.currentTimeMillis() + 120_000)
    private fun entry(title: String = "Synthetic account", url: String = "https://example.com/login") =
        Entry(UUID.randomUUID(), fields = EntryFields.of("Title" to EntryValue.Plain(title),
            "URL" to EntryValue.Plain(url), "UserName" to EntryValue.Plain("synthetic-user"),
            "Password" to EntryValue.Plain("synthetic-password")))
    private val otpUri = "otpauth://totp/Example?secret=GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ&digits=6"
    private fun withTotp(base: Entry = entry(), value: String = otpUri) =
        base.copy(fields = base.fields + (Totp.FIELD to EntryValue.Encrypted(EncryptedValue.fromString(value))))

    @Test fun separateStepsBuildValidResponses() {
        for (target in listOf(target(password = null), target(user = null))) {
            assertNotNull(AutofillResponses.entries(context, target, listOf(entry())))
        }
    }
    @Test fun matchingRequiresExactHostAndNativeBindingRequiresCertificate() {
        val target = target()
        var db = Kdbx.create(Kdbx.credentials("synthetic"))
        val matching = entry(url = "https://EXAMPLE.com/path")
        for (entry in listOf(matching, entry(url = "https://example.com.evil.org"), entry(url = "https://sub.example.com"))) {
            db = Kdbx.putEntry(db, db.content.group.uuid, entry)
        }
        assertEquals(listOf(matching.uuid), AutofillResponses.candidates(db, target).map { it.uuid })
        val bound = entry().let { it.copy(fields = it.fields + mapOf("AndroidApp" to EntryValue.Plain(target.packageName),
            "AndroidApp Signature" to EntryValue.Plain(target.certificate))) }
        db = Kdbx.putEntry(db, db.content.group.uuid, bound)
        assertEquals(listOf(bound.uuid), AutofillResponses.candidates(db, target.copy(domain = null)).map { it.uuid })
        assertTrue(AutofillResponses.candidates(db, target.copy(domain = null, certificate = "changed")).isEmpty())
    }
    @Test fun browserTrustDoesNotSurviveCertificateChange() {
        val prefs = context.getSharedPreferences("test-autofill-${UUID.randomUUID()}", Context.MODE_PRIVATE)
        val target = target()
        try {
            assertFalse(AutofillResponses.trustedBrowser(prefs, target))
            prefs.edit().putString("browser.${target.packageName}", target.certificate).commit()
            assertTrue(AutofillResponses.trustedBrowser(prefs, target))
            assertFalse(AutofillResponses.trustedBrowser(prefs, target.copy(certificate = "changed")))
            assertFalse(AutofillResponses.trustedBrowser(prefs, target.copy(domain = null)))
        } finally { prefs.edit().clear().commit() }
    }
    @Test fun androidUrlsAreAppCandidatesAndNeverWebsiteCandidates() {
        val target = target(domain = null)
        val unsigned = entry(url = "androidapp://${target.packageName}")
        val signed = unsigned.copy(uuid = UUID.randomUUID(), fields = unsigned.fields +
            mapOf("AndroidApp Signature" to EntryValue.Plain(target.certificate)))
        val explicit = entry().let { it.copy(fields = it.fields + mapOf(
            "AndroidApp" to EntryValue.Plain(target.packageName),
            "AndroidApp Signature" to EntryValue.Plain(target.certificate))) }
        var db = Kdbx.create(Kdbx.credentials("synthetic"))
        for (entry in listOf(unsigned, signed, explicit)) db = Kdbx.putEntry(db, db.content.group.uuid, entry)
        assertEquals(setOf(signed.uuid, explicit.uuid), AutofillResponses.candidates(db, target).map { it.uuid }.toSet())
        assertEquals(setOf(unsigned.uuid, signed.uuid, explicit.uuid),
            AutofillResponses.candidates(db, target, requireTrusted = false).map { it.uuid }.toSet())
        assertTrue(AutofillResponses.candidates(db, target.copy(certificate = "changed")).isEmpty())
        assertTrue(AutofillResponses.candidates(db, target.copy(domain = target.packageName)).isEmpty())
    }
    // Framework test getters are omitted from SDK stubs and require the instrumentation-only
    // --no-hidden-api-checks flag. scripts/test-qa.ps1 supplies it without changing device policy.
    @Suppress("UNCHECKED_CAST")
    private fun datasets(response: FillResponse): List<Dataset> =
        FillResponse::class.java.getDeclaredMethod("getDatasets").invoke(response) as List<Dataset>
    private fun authentication(dataset: Dataset) =
        Dataset::class.java.getDeclaredMethod("getAuthentication").invoke(dataset)

    @Suppress("UNCHECKED_CAST")
    private fun values(dataset: Dataset): List<AutofillValue?> =
        Dataset::class.java.getDeclaredMethod("getFieldValues").invoke(dataset) as List<AutofillValue?>

    @Suppress("UNCHECKED_CAST")
    private fun ids(dataset: Dataset): List<AutofillId> =
        Dataset::class.java.getDeclaredMethod("getFieldIds").invoke(dataset) as List<AutofillId>

    @Test fun searchIsAlwaysPresentAndOverflowRemainsBounded() {
        val target = target()
        val empty = requireNotNull(AutofillResponses.entries(context, target, emptyList()))
        assertEquals(1, datasets(empty).size)
        assertNotNull(authentication(datasets(empty).last()))
        val single = requireNotNull(AutofillResponses.entries(context, target, listOf(entry())))
        assertEquals(2, datasets(single).size)
        assertNotNull(authentication(datasets(single).last()))
        val many = requireNotNull(AutofillResponses.entries(context, target, (1..21).map { entry("Account $it") }))
        assertEquals(20, datasets(many).size)
        assertNotNull(authentication(datasets(many).last()))
    }

    @Test fun totpSuggestionsContainNoCodeAndRequireFreshGenerationAfterSelection() {
        val target = target(user = null, password = null).copy(otp = listOf(id()))
        val valid = withTotp()
        val response = AutofillResponses.entries(context, target, listOf(entry(), withTotp(value = "invalid"), valid))
        val datasets = datasets(response)
        assertEquals(2, datasets.size) // Valid TOTP entry and manual search.
        for (dataset in datasets) {
            assertNotNull(authentication(dataset))
            assertEquals(target.otp, ids(dataset))
            assertTrue(values(dataset).all { it == null })
        }
        val first = AutofillResponses.dataset(context, target, valid, timeMillis = 59_000)
        val later = AutofillResponses.dataset(context, target, valid, timeMillis = 1_111_111_109_000)
        assertNull(authentication(first))
        assertEquals(listOf("287082"), values(first).map { it!!.textValue.toString() })
        assertEquals(listOf("081804"), values(later).map { it!!.textValue.toString() })
    }

    @Test fun splitTotpFillsOneCharacterPerFieldAndRejectsMismatchedCodeLengths() {
        val target = target(user = null, password = null).copy(otp = List(6) { id() })
        val valid = withTotp()
        val dataset = AutofillResponses.dataset(context, target, valid, timeMillis = 59_000)
        assertEquals(target.otp, ids(dataset))
        assertEquals(listOf("2", "8", "7", "0", "8", "2"), values(dataset).map { it!!.textValue.toString() })
        val short = target.copy(otp = target.otp.take(5))
        assertFalse(AutofillResponses.supports(short, valid))
        assertEquals(1, datasets(AutofillResponses.entries(context, short, listOf(valid))).size)
    }

    @Test fun totpCandidatesNeedValidSettingsExactDomainAndSignedApplicationBinding() {
        val target = target(user = null, password = null).copy(otp = listOf(id()))
        val valid = withTotp()
        val wrongHost = withTotp(entry(url = "https://example.com.evil.org"))
        var db = Kdbx.create(Kdbx.credentials("synthetic"))
        for (entry in listOf(valid, entry(), wrongHost, withTotp(value = "invalid"))) {
            db = Kdbx.putEntry(db, db.content.group.uuid, entry)
        }
        assertEquals(listOf(valid.uuid), AutofillResponses.candidates(db, target).map { it.uuid })
        val bound = valid.copy(fields = valid.fields + mapOf("AndroidApp" to EntryValue.Plain(target.packageName),
            "AndroidApp Signature" to EntryValue.Plain(target.certificate)))
        db = Kdbx.putEntry(db, db.content.group.uuid, bound)
        assertEquals(listOf(valid.uuid), AutofillResponses.candidates(db, target.copy(domain = null)).map { it.uuid })
        assertTrue(AutofillResponses.candidates(db, target.copy(domain = null, certificate = "changed")).isEmpty())
    }

    @Suppress("DEPRECATION")
    @Test fun totpAuthenticationReturnsAnEphemeralDatasetAndUnlockReturnsAResponse() {
        val target = target(user = null, password = null).copy(otp = listOf(id()), chooseInApp = true)
        val dataset = AutofillResponses.dataset(context, target, withTotp(), timeMillis = 59_000)
        val selected = AutofillResponses.authenticationResult(target, dataset)
        assertNotNull(selected.getParcelableExtra<Dataset>(AutofillManager.EXTRA_AUTHENTICATION_RESULT))
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            assertTrue(selected.getBooleanExtra(AutofillManager.EXTRA_AUTHENTICATION_RESULT_EPHEMERAL_DATASET, false))
        }
        val unlocked = AutofillResponses.authenticationResult(target.copy(chooseInApp = false), dataset)
        assertNotNull(unlocked.getParcelableExtra<FillResponse>(AutofillManager.EXTRA_AUTHENTICATION_RESULT))
    }
}
