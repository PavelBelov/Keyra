package app.keyra.core

import app.keemobile.kotpass.cryptography.EncryptedValue
import app.keemobile.kotpass.models.Entry
import app.keemobile.kotpass.models.EntryValue
import java.util.Base64
import java.security.KeyFactory
import java.security.PrivateKey
import java.security.spec.PKCS8EncodedKeySpec

/** KeePassXC's portable passkey fields. Never include secret material in toString/logs. */
class Passkey private constructor(
    val username: String,
    val rpId: String,
    val credentialId: String,
    val userHandle: String,
    val backupEligible: Boolean,
    val backedUp: Boolean,
    private val pem: EntryValue
) {
    fun privateKey(): PrivateKey {
        val text = pem.content
        val der = Base64.getMimeDecoder().decode(text.removePrefix(BEGIN).substringBefore(END))
        try {
            for (algorithm in listOf("EC", "RSA", "Ed25519")) {
                val key = runCatching { KeyFactory.getInstance(algorithm).generatePrivate(PKCS8EncodedKeySpec(der)) }.getOrNull()
                if (key != null) return key
            }
            error("Unsupported passkey private key")
        } finally { der.fill(0) }
    }

    companion object {
        const val PREFIX = "KPEX_PASSKEY_"
        const val USERNAME = "${PREFIX}USERNAME"
        const val RP = "${PREFIX}RELYING_PARTY"
        const val ID = "${PREFIX}CREDENTIAL_ID"
        const val USER = "${PREFIX}USER_HANDLE"
        const val KEY = "${PREFIX}PRIVATE_KEY_PEM"
        const val BE = "${PREFIX}FLAG_BE"
        const val BS = "${PREFIX}FLAG_BS"
        const val BEGIN = "-----BEGIN PRIVATE KEY-----"
        const val END = "-----END PRIVATE KEY-----"
        fun isField(name: String) = name.startsWith(PREFIX) || name.startsWith("KPXC_PASSKEY_")
        fun encode(bytes: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        fun decode(text: String): ByteArray = Base64.getUrlDecoder().decode(text)
        fun from(entry: Entry): Passkey? = from(entry.fields)
        fun from(fields: Map<String, EntryValue>): Passkey? = runCatching {
            fun value(name: String) = fields[name]?.content.orEmpty()
            val rp = value(RP)
            require(rp.isNotBlank() && rp.length <= 253 && !rp.contains('/') && !rp.contains(':'))
            val id = value("${PREFIX}GENERATED_USER_ID").ifEmpty { value(ID) }
            val handle = value(USER)
            require(decode(id).size in 1..1024 && decode(handle).size in 1..64)
            val key = requireNotNull(fields[KEY])
            require(key.content.length in 60..65536 && key.content.startsWith(BEGIN) && key.content.trimEnd().endsWith(END))
            fun flag(name: String): Boolean = when (value(name).lowercase()) {
                "", "1", "true" -> true
                "0", "false" -> false
                else -> error("Invalid passkey flag")
            }
            val be = flag(BE); val bs = flag(BS)
            require(be || !bs)
            Passkey(value("KPXC_PASSKEY_USERNAME").ifEmpty { value(USERNAME) }, rp, encode(decode(id)),
                encode(decode(handle)), be, bs, key)
        }.getOrNull()

        fun fields(username: String, rpId: String, credentialId: ByteArray, userHandle: ByteArray, key: PrivateKey): Map<String, EntryValue> {
            fun secret(text: String) = EntryValue.Encrypted(EncryptedValue.fromString(text))
            val encoded = key.encoded ?: error("Passkey must be exportable to KDBX")
            val pem = try { "$BEGIN\n${Base64.getMimeEncoder(64, byteArrayOf(10)).encodeToString(encoded)}\n$END\n" }
                finally { encoded.fill(0) }
            return linkedMapOf(USERNAME to EntryValue.Plain(username), RP to EntryValue.Plain(rpId),
                ID to secret(encode(credentialId)), USER to secret(encode(userHandle)), KEY to secret(pem),
                BE to EntryValue.Plain("1"), BS to EntryValue.Plain("1"))
        }
    }
}
