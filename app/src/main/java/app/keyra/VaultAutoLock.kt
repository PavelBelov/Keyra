package app.keyra

/** Monotonic inactivity deadline shared by every window that uses the open vault. */
internal class VaultAutoLock(
    private val timeoutMillis: () -> Long,
    private val now: () -> Long,
    private val schedule: (Long) -> Unit,
    private val cancel: () -> Unit,
    private val lock: () -> Unit
) {
    private val activities = mutableSetOf<Any>()
    private var unlocked = false
    private var lastInteraction = 0L

    fun vaultOpened() {
        if (unlocked) return
        unlocked = true
        lastInteraction = now()
        scheduleNext()
    }

    fun vaultLocked() {
        unlocked = false
        cancel()
    }

    fun activityStarted(activity: Any) {
        val returning = activities.isEmpty()
        activities += activity
        val timeout = timeoutMillis().coerceAtLeast(0L)
        if (unlocked && returning && timeout > 0L && now() - lastInteraction >= timeout) {
            onTimeout()
            return
        }
        userInteraction()
    }

    fun activityStopped(activity: Any, changingConfigurations: Boolean) {
        activities -= activity
        if (!changingConfigurations) scheduleNext()
    }

    fun userInteraction() {
        if (!unlocked || activities.isEmpty()) return
        lastInteraction = now()
        scheduleNext()
    }

    fun timeoutChanged() = scheduleNext()

    fun onTimeout() {
        if (!unlocked) return
        val timeout = timeoutMillis().coerceAtLeast(0L)
        if (timeout == 0L && activities.isNotEmpty()) { cancel(); return }
        val remaining = timeout - (now() - lastInteraction).coerceAtLeast(0L)
        if (remaining > 0L) schedule(remaining)
        else { vaultLocked(); lock() }
    }

    private fun scheduleNext() {
        cancel()
        if (!unlocked) return
        val timeout = timeoutMillis().coerceAtLeast(0L)
        // Zero retains the existing "immediately after leaving" option.
        if (timeout == 0L && activities.isNotEmpty()) return
        schedule((timeout - (now() - lastInteraction).coerceAtLeast(0L)).coerceAtLeast(0L))
    }
}
