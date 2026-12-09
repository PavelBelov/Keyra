package app.keyra.passkeys

import android.util.Log
import app.keyra.LocalStore
import java.util.concurrent.Executors

/** Preserve diagnostic order without performing journal file reads/fsync on the UI thread. */
internal object PasskeyJournal {
    private val writer = Executors.newSingleThreadExecutor { task ->
        Thread(task, "passkey-journal").apply { isDaemon = true }
    }
    fun log(store: LocalStore, event: String) {
        Log.i("KeyraPasskey", event)
        writer.execute { runCatching { store.log(event) } }
    }
}
