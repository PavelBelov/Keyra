package app.keyra.passkeys

import java.util.Locale
import java.util.UUID

/** Fixed vocabulary and code locations only. Never log exception messages or request data. */
internal class PasskeyDiagnostics(private val write: (String) -> Unit) {
    enum class Stage {
        OPEN, UNLOCK, CONFIRM, QUERY, REQUEST, ORIGIN, CALLER_ORIGIN, WEB_ORIGIN,
        ASSET_LINKS, VALIDATE, ALGORITHM, GENERATE, CLIENT_DATA, ATTESTATION,
        SAVE, VERIFY_SAVE, SIGN, RESPONSE
    }
    enum class Operation { CREATE, GET, QUERY }
    val id: String = UUID.randomUUID().toString().take(8).uppercase(Locale.ROOT)
    private var operation = Operation.GET
    private var current = Stage.OPEN

    fun start(value: Operation) { operation = value; stage(Stage.OPEN) }
    fun stage(value: Stage) { current = value; emit("START") }
    fun number(name: String, value: Int) {
        require(name in setOf("ALGORITHM", "HASH_BYTES", "AUTH_ERROR", "API", "CONFLICT", "UV_REQUIRED", "UV_PERFORMED"))
        emit("$name $value")
    }
    fun success() = emit("OK")
    fun failure(error: Throwable? = null, reason: String = "EXCEPTION") {
        require(reason in setOf("EXCEPTION", "STOPPED", "LOCKED", "SELECTION_EXPIRED", "AUTH_REJECTED", "INVALID_REQUEST"))
        emit("FAIL $reason")
        val seen = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Throwable, Boolean>())
        var cause = error
        repeat(4) { depth ->
            val item = cause ?: return
            if (!seen.add(item)) return
            emit("CAUSE $depth ${token(item.javaClass.name)}")
            item.stackTrace.take(4).forEach { frame ->
                emit("FRAME ${token(frame.className + "." + frame.methodName)}:${frame.lineNumber}")
            }
            cause = item.cause
        }
    }
    private fun token(value: String) = value.uppercase(Locale.ROOT).replace(Regex("[^A-Z0-9_.]"), "_").take(100)
    private fun emit(detail: String) {
        // A failed journal write must never change a Credential Provider result.
        runCatching { write("PASSKEY $id $operation $current $detail".take(160)) }
    }
}
