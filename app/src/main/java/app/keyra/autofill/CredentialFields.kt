package app.keyra.autofill

import java.util.Locale

/** Metadata only: never retain the values entered into a form. */
internal data class CredentialField<T>(
    val id: T,
    val scope: Int,
    val hints: List<String> = emptyList(),
    val attributes: Map<String, String> = emptyMap(),
    val names: List<String> = emptyList(),
    val inputType: Int = 0,
    val focused: Boolean = false,
    val editable: Boolean = true,
    val maxLength: Int = 0
)

internal data class CredentialTargets<T>(val user: T?, val password: T?, val otp: List<T> = emptyList())

internal object CredentialFields {
    private enum class Kind { USER, PASSWORD, OTP, TEXT, IGNORE }
    private val otpHints = setOf("2faappotpcode", "smsotpcode", "otp", "totp", "onetimecode", "onetimepassword", "one-time-code")
    private val otpPositionHint = Regex("(?:2faappotpcode|smsotpcode)([1-9]|10)")
    private val otpNames = Regex("(^|[^\\p{L}\\p{N}])((?:otp|totp)(?:[_ -]?(?:code|digit))?[0-9]*|2fa|mfa|authenticator|one[-_ ]?time[-_ ]?(?:code|password)|(?:verification|authentication|auth)[-_ ]?code|код[ _-]+(?:подтверждения|аутентификации)|одноразовый[ _-]+код)([^\\p{L}\\p{N}]|$)")

    private fun <T> otpPosition(field: CredentialField<T>): Int? = field.hints.firstNotNullOfOrNull {
        otpPositionHint.matchEntire(it.lowercase(Locale.ROOT))?.groupValues?.get(1)?.toIntOrNull()
    }

    private fun <T> singleCharacter(field: CredentialField<T>) =
        field.maxLength == 1 || field.attributes.entries.any { it.key.equals("maxlength", true) && it.value == "1" } || otpPosition(field) != null
    private fun <T> kind(field: CredentialField<T>): Kind {
        if (!field.editable) return Kind.IGNORE
        val attributes = field.attributes.mapKeys { it.key.lowercase(Locale.ROOT) }
            .mapValues { it.value.lowercase(Locale.ROOT) }
        val type = attributes["type"].orEmpty()
        if (type in setOf("hidden", "button", "submit", "reset", "checkbox", "radio", "file")) return Kind.IGNORE
        val autocomplete = attributes["autocomplete"].orEmpty().split(Regex("\\s+"))
        val hints = field.hints.map { it.lowercase(Locale.ROOT) }
        if (autocomplete.any { it in setOf("new-password", "cc-number", "cc-csc") } ||
            hints.any { it.contains("newpassword") || it.contains("creditcard") || it == "emailotpcode" }) return Kind.IGNORE
        val names = field.names + field.attributes.filterKeys {
            it.lowercase(Locale.ROOT) in setOf("name", "id", "placeholder", "aria-label")
        }.values
        val words = names.joinToString(" ")
            .replace(Regex("([A-Z]+)([A-Z][a-z])"), "$1 $2")
            .replace(Regex("([a-z])([A-Z])"), "$1 $2").lowercase(Locale.ROOT)
        val explicitCredential = autocomplete.any { it in setOf("username", "email", "current-password") } ||
            hints.any { it in setOf("username", "emailaddress", "email") || it.contains("password") }
        if ("one-time-code" in autocomplete || hints.any { it in otpHints || otpPositionHint.matches(it) } ||
            (!explicitCredential && otpNames.containsMatchIn(words))) return Kind.OTP
        if (type == "password" || "current-password" in autocomplete || hints.any { it.contains("password") } ||
            field.inputType and 0xfff in setOf(0x81, 0x91, 0xe1, 0x12)) return Kind.PASSWORD
        if (type.isNotEmpty() && type !in setOf("text", "email")) return Kind.IGNORE
        if (autocomplete.any { it == "username" || it == "email" } || type == "email" ||
            hints.any { it == "username" || it == "emailaddress" || it == "email" } ||
            field.inputType and 0xfff in setOf(0x21, 0xd1)) return Kind.USER
        // Unicode escapes preserve recognition of Russian form labels in English-only source files.
        if (Regex("(^|[^\\p{L}\\p{N}])(username|user|login|email|e-mail|userid|identifier|\u043b\u043e\u0433\u0438\u043d|\u043f\u043e\u0447\u0442\u0430|\u044d\u043b\u0435\u043a\u0442\u0440\u043e\u043d\u043d\u0430\u044f \u043f\u043e\u0447\u0442\u0430)([^\\p{L}\\p{N}]|$)").containsMatchIn(words)) return Kind.USER
        return if (field.inputType and 0xf == 1 || (field.inputType == 0 && type in setOf("", "text"))) Kind.TEXT else Kind.IGNORE
    }

    fun <T> select(fields: List<CredentialField<T>>): CredentialTargets<T> {
        val classified = fields.map { it to kind(it) }
        val anchor = classified.firstOrNull { it.first.focused && it.second != Kind.IGNORE }
            ?: classified.firstOrNull { it.second == Kind.PASSWORD }
            ?: classified.firstOrNull { it.second == Kind.USER }
            ?: classified.firstOrNull { it.second == Kind.OTP }
            ?: return CredentialTargets(null, null)
        val form = classified.filter { it.first.scope == anchor.first.scope }
        if (anchor.second == Kind.OTP) {
            val focused = anchor.first
            val otp = if (!singleCharacter(focused)) listOf(focused) else {
                val characters = form.filter { it.second == Kind.OTP && singleCharacter(it.first) }.map { it.first }
                val positions = characters.map(::otpPosition)
                when {
                    characters.size !in 2..10 -> emptyList()
                    positions.all { it == null } -> characters
                    positions.all { it != null } && positions.filterNotNull().sorted() == (1..characters.size).toList() ->
                        characters.sortedBy { otpPosition(it) }
                    else -> emptyList()
                }
            }
            // Do not resend a password or login while filling the second authentication step.
            return CredentialTargets(null, null, otp.map { it.id })
        }
        val password = form.firstOrNull { it.first.focused && it.second == Kind.PASSWORD }
            ?: form.firstOrNull { it.second == Kind.PASSWORD }
        val explicitUser = form.firstOrNull { it.first.focused && it.second == Kind.USER }
            ?: form.firstOrNull { it.second == Kind.USER }
        // A plain text field is a fallback only before a password in the same form.
        val user = explicitUser ?: password?.let { pass ->
            form.takeWhile { it.first.id != pass.first.id }.lastOrNull { it.second == Kind.TEXT }
        }
        return CredentialTargets(user?.first?.id, password?.first?.id)
    }
}
