package app.keyra

import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import app.keyra.core.Kdbx
import app.keemobile.kotpass.database.KeePassDatabase
import app.keyra.databinding.ActivityMainBinding
import app.keemobile.kotpass.models.Entry
import app.keemobile.kotpass.models.Group
import java.time.Instant
import kotlinx.coroutines.*
import java.util.UUID

/** Uses the main screen's actual layout, rows, icons, search implementation and floating + button. */
internal class VaultEntryPicker(
    private val activity: AppCompatActivity,
    private val repo: VaultRepository,
    initialQuery: String,
    caption: String,
    initialGroup: UUID? = null,
    private val eligibleEntries: (KeePassDatabase) -> List<Entry>,
    private val disabledReason: (Entry) -> String? = { null },
    private val select: (Entry) -> Unit,
    add: () -> Unit,
    cancel: () -> Unit
) {
    private val binding = ActivityMainBinding.inflate(activity.layoutInflater)
    private var searchJob: Job? = null
    private var group = initialGroup
    private val search = EntrySearchView(activity, { row ->
        if (row.folder) { group = row.id; refresh() }
        else repo.database.value?.let { db ->
            eligibleEntries(db).firstOrNull { it.uuid == row.id && disabledReason(it) == null }?.let(select)
        }
    })
    init {
        binding.root.setBackgroundColor(activity.getColor(R.color.settings_background))
        binding.root.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        binding.root.isSaveFromParentEnabled = false
        binding.root.isSaveEnabled = false
        EntrySearchView.applyWindowInsets(binding.root)
        binding.header.visibility = View.GONE
        binding.headerSearch.visibility = View.VISIBLE
        binding.closeSearch.visibility = View.VISIBLE
        binding.clearSearch.visibility = View.VISIBLE
        binding.addButton.visibility = View.VISIBLE
        binding.addButton.contentDescription = activity.getString(R.string.passkey_new_entry)
        binding.addButton.setOnClickListener { add() }
        binding.content.addView(TextView(activity).apply {
            text = caption
            textSize = 14f; setTextColor(activity.getColor(R.color.settings_secondary))
            setPadding(activity.dp(8), activity.dp(12), activity.dp(8), activity.dp(12))
        })
        binding.content.addView(search, LinearLayout.LayoutParams(-1, 0, 1f))
        binding.headerSearch.setText(initialQuery)
        EntrySearchView.bindSearchControls(binding, close = cancel) { refresh() }
        activity.setContentView(binding.root)
        refresh()
    }
    fun dispose() { searchJob?.cancel() }

    private fun refresh() {
        searchJob?.cancel()
        val db = repo.database.value ?: return
        val query = binding.headerSearch.text.toString()
        searchJob = activity.lifecycleScope.launch {
            delay(120)
            val rows = withContext(Dispatchers.Default) {
                val live = eligibleEntries(db).mapTo(hashSetOf()) { it.uuid }
                val current = Kdbx.group(db, group ?: db.content.group.uuid) ?: db.content.group
                search.rows(db, current, query, VaultIcons(db.content.meta.customIcons),
                    allowedEntries = live, excludedGroup = db.content.meta.recycleBinUuid) { row, entry ->
                    disabledReason(entry)?.let { row.copy(subtitle = it, enabled = false) } ?: row
                }
            }
            if (repo.database.value !== db) { refresh(); return@launch }
            search.show(rows, query)
        }
    }
}

internal fun selectableVaultEntries(db: KeePassDatabase, includeExpired: Boolean = false): List<Entry> {
    val now = Instant.now()
    return buildList {
        fun visit(group: Group) {
            if (group.uuid == db.content.meta.recycleBinUuid) return
            addAll(group.entries.filter {
                includeExpired || it.times?.expires != true || it.times?.expiryTime?.isAfter(now) == true
            })
            group.groups.forEach(::visit)
        }
        visit(db.content.group)
    }
}

internal fun isSelectableVaultFolder(db: KeePassDatabase, id: UUID): Boolean {
    fun contains(group: Group): Boolean = group.uuid != db.content.meta.recycleBinUuid &&
        (group.uuid == id || group.groups.any(::contains))
    return contains(db.content.group)
}
