package app.keyra.passkeys

internal object PasskeyCreationPolicy {
    // A delegated browser/FIDO transport can require UV beyond the RP's JSON preference.
    // In particular, CTAP discoverable credential creation cannot use an unverified response.
    fun requiresVerification(fromEditor: Boolean, requirement: String, delegatedClientData: Boolean = false) =
        !fromEditor || requirement == "required" || delegatedClientData
}
