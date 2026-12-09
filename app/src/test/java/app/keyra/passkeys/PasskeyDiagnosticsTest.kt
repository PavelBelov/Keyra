package app.keyra.passkeys

import org.junit.Assert.*
import org.junit.Test

class PasskeyDiagnosticsTest {
    @Test fun errorIncludesStageCauseAndLocationWithoutAnyExceptionPayload() {
        val events = mutableListOf<String>()
        val diagnostic = PasskeyDiagnostics(events::add)
        diagnostic.start(PasskeyDiagnostics.Operation.CREATE)
        diagnostic.stage(PasskeyDiagnostics.Stage.SAVE)
        val cause = IllegalArgumentException("https://private.example/account?secret=PRIVATE_KEY")
        cause.stackTrace = arrayOf(StackTraceElement("app.keyra.VaultRepository", "mutate", "VaultRepository.kt", 151))
        val error = IllegalStateException("otpauth://secret FIDO:/12345 password user@example.org", cause)
        diagnostic.failure(error)
        assertTrue(events.any { it.contains("CREATE SAVE FAIL EXCEPTION") })
        assertTrue(events.any { it.contains("CAUSE 1 JAVA.LANG.ILLEGALARGUMENTEXCEPTION") })
        assertTrue(events.any { it.contains("APP.KEYRA.VAULTREPOSITORY.MUTATE:151") })
        assertTrue(events.all { it.matches(Regex("[A-Z0-9_ :.-]{1,160}")) })
        for (secret in listOf("PRIVATE", "SECRET", "PASSWORD", "EXAMPLE", "FIDO", "OTPAUTH")) {
            assertFalse(events.joinToString().contains(secret))
        }
        assertTrue(events.all { it.startsWith("PASSKEY ${diagnostic.id} ") })
    }

    @Test fun journalFailureDoesNotInterruptProviderAndCyclicCausesAreBounded() {
        val diagnostic = PasskeyDiagnostics { error("disk unavailable") }
        diagnostic.start(PasskeyDiagnostics.Operation.GET)
        diagnostic.success()
        diagnostic.failure(IllegalStateException("private error"))
        val events = mutableListOf<String>()
        val a = Exception("a"); val b = Exception("b", a); a.initCause(b)
        PasskeyDiagnostics(events::add).failure(a)
        assertEquals(2, events.count { it.contains(" CAUSE ") })
        assertTrue(events.size <= 11)
    }

    @Test fun systemResultAndCancellationAreDistinguishableAndRejectFreeFormMetadata() {
        val events = mutableListOf<String>()
        val diagnostic = PasskeyDiagnostics(events::add)
        diagnostic.start(PasskeyDiagnostics.Operation.CREATE)
        diagnostic.stage(PasskeyDiagnostics.Stage.RESPONSE)
        diagnostic.number("HASH_BYTES", 32)
        diagnostic.success()
        diagnostic.failure(reason = "STOPPED")
        assertTrue(events.any { it.endsWith("RESPONSE HASH_BYTES 32") })
        assertTrue(events.any { it.endsWith("RESPONSE OK") })
        assertTrue(events.any { it.endsWith("RESPONSE FAIL STOPPED") })
        assertThrows(IllegalArgumentException::class.java) { diagnostic.number("private account", 1) }
        assertThrows(IllegalArgumentException::class.java) { diagnostic.failure(reason = "secret") }
    }
}
