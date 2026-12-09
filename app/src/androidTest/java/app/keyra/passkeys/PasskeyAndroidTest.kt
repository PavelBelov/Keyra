package app.keyra.passkeys

import android.content.pm.PackageManager
import android.os.Build
import androidx.credentials.provider.CallingAppInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.keyra.core.Passkey
import app.keyra.core.WebAuthn
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.security.Signature

@RunWith(AndroidJUnit4::class)
class PasskeyAndroidTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun allKeePassXcAlgorithmsWorkWithAndroidCryptography() {
        assumeTrue(Build.VERSION.SDK_INT >= 34)
        for (algorithm in WebAuthn.algorithms) {
            val pair = WebAuthn.generate(algorithm)
            val key = Passkey.from(Passkey.fields("alice", "example.org", ByteArray(32), byteArrayOf(1), pair.private))!!
            val auth = WebAuthn.authenticatorData(key.rpId, true, true)
            val hash = WebAuthn.sha256("clientDataJSON".toByteArray())
            val signature = WebAuthn.sign(key.privateKey(), auth, hash)
            val name = when (algorithm) { -7 -> "SHA256withECDSA"; -257 -> "SHA256withRSA"; else -> "Ed25519" }
            assertTrue(Signature.getInstance(name).run { initVerify(pair.public); update(auth); update(hash); verify(signature) })
            assertTrue(WebAuthn.cosePublicKey(pair, algorithm).isNotEmpty())
        }
    }

    @Test fun onlyPinnedCallerCanSupplyWebOrigin() = runBlocking {
        assumeTrue(Build.VERSION.SDK_INT >= 34 && context.packageName.endsWith(".qa"))
        @Suppress("DEPRECATION")
        val signature = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo!!
        val trusted = CallingAppInfo(context.packageName, signature, "https://example.org")
        assertEquals("https://example.org", PasskeyTrust(context).origin(trusted, "example.org"))
        val untrusted = CallingAppInfo("app.untrusted.browser", signature, "https://example.org")
        var rejected = false
        try { PasskeyTrust(context).origin(untrusted, "example.org") } catch (_: Exception) { rejected = true }
        assertTrue(rejected)
    }

    @Test fun rotatedSystemTransportCanSupplyWebOriginOnlyForItsPinnedPackage() = runBlocking {
        assumeTrue(Build.VERSION.SDK_INT >= 34)
        val name = "com.google.android.gms"
        @Suppress("DEPRECATION")
        val signing = runCatching { context.packageManager.getPackageInfo(name, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo }.getOrNull()
        assumeTrue("No rotated Google Play Services installation", signing != null && signing.signingCertificateHistory.orEmpty().size > 1)
        assertTrue("System signing lineage must have a pinned anchor", PrivilegedApps(context).trusted(name, signing!!))
        assertEquals("https://example.org", PasskeyTrust(context).origin(CallingAppInfo(name, signing, "https://example.org"), "example.org"))
        val impostor = CallingAppInfo("app.untrusted.transport", signing, "https://example.org")
        var rejected = false
        try { PasskeyTrust(context).origin(impostor, "example.org") } catch (_: IllegalStateException) { rejected = true }
        assertTrue("A pinned certificate must not authorize another package", rejected)
    }

    @Test fun requestValidationAndQrDoNotAcceptTotpOrWebLinks() {
        assertFalse(FidoQr.valid("https://example.org"))
        assertFalse(FidoQr.valid("otpauth://totp/Example?secret=MY"))
        assertFalse(FidoQr.valid("FIDO:/"))
        assertTrue(FidoQr.valid("FIDO:/123456789012345678901234567890"))
        assertEquals("example.org", PasskeyRequests.rp("example.org"))
        for (rp in listOf("https://example.org", "example.org/path", "localhost", "127.0.0.1", "example.org.")) {
            var rejected = false
            try { PasskeyRequests.rp(rp) } catch (_: Exception) { rejected = true }
            assertTrue(rp, rejected)
        }
    }

    @Test fun fidoQrIsRoutedToPinnedSystemHandlerWithoutImportingIt() {
        var launched: android.content.Intent? = null
        val wrapper = object : android.content.ContextWrapper(context) {
            override fun startActivity(intent: android.content.Intent) { launched = intent }
        }
        val code = "FIDO:/123456789012345678901234567890"
        @Suppress("DEPRECATION")
        val handlers = context.packageManager.queryIntentActivities(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(code))
            .addCategory(android.content.Intent.CATEGORY_BROWSABLE), PackageManager.MATCH_DEFAULT_ONLY)
        val publicInfo = handlers.map { handler ->
            val name = handler.activityInfo.packageName
            @Suppress("DEPRECATION")
            val signatures = context.packageManager.getPackageInfo(name, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo!!.apkContentsSigners
            name + " " + signatures.joinToString { WebAuthn.sha256(it.toByteArray()).joinToString("") { byte -> "%02x".format(byte) } }
        }
        assumeTrue("No compatible FIDO system handler installed: $publicInfo", FidoQr.launch(wrapper, code))
        assertEquals(android.content.Intent.ACTION_VIEW, launched!!.action)
        assertEquals(code, launched!!.dataString)
        assertNotNull(launched!!.component)
        assertNotEquals(context.packageName, launched!!.component!!.packageName)
    }
}
