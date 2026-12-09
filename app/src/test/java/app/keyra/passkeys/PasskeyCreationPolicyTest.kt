package app.keyra.passkeys

import org.junit.Assert.*
import org.junit.Test

class PasskeyCreationPolicyTest {
    @Test fun editorOnlyReauthenticatesForRequiredVerificationAndExternalFlowsAlwaysVerify() {
        for (requirement in listOf("required", "preferred", "discouraged", "unknown")) {
            assertEquals(requirement == "required", PasskeyCreationPolicy.requiresVerification(true, requirement))
            assertTrue(PasskeyCreationPolicy.requiresVerification(false, requirement))
        }
    }
    @Test fun delegatedTransportRequiresVerificationEvenWhenEditorRequestSaysPreferred() {
        for (requirement in listOf("required", "preferred", "discouraged", "unknown")) {
            assertTrue(PasskeyCreationPolicy.requiresVerification(true, requirement, delegatedClientData = true))
        }
    }
}
