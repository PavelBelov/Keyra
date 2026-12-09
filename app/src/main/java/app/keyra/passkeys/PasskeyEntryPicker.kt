package app.keyra.passkeys

import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.RequiresApi
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import app.keyra.*
import app.keyra.databinding.ActivityMainBinding
import app.keemobile.kotpass.models.Entry
import kotlinx.coroutines.*
import java.util.UUID

/** Uses the main screen's actual layout, rows, icons, search implementation and floating + button. */
@RequiresApi(34)
internal class PasskeyEntryPicker(
    private val activity: AppCompatActivity,
    private val repo: VaultRepository,
    initialQuery: String,
    requestLabel: String,
    private val select: (Entry) -> Unit,
    add: () -> Unit,
    cancel: () -> Unit
) {
    private val binding = ActivityMainBinding.inflate(activity.layoutInflater)
    private var searchJob: Job? = null
    private var group: UUID? = repo.database.value?.content?.group?.uuid
    private fun dp(value: Int) = (value * activity.resources.displayMetrics.density).toInt()
    private val search = EntrySearchView(activity, { row ->
        if (row.folder) { group = row.id; refresh() }
        else repo.database.value?.let { db ->
            PasskeyProviderService.liveEntries(db).firstOrNull { it.uuid == row.id }?.let(select)
        }
    }, {})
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
            text = activity.getString(R.string.passkey_choose_entry) + "\n" + requestLabel
            textSize = 14f; setTextColor(activity.getColor(R.color.settings_secondary))
            setPadding(dp(8), dp(12), dp(8), dp(12))
        })
        binding.content.addView(search, LinearLayout.LayoutParams(-1, 0, 1f))
        binding.headerSearch.setText(initialQuery)
        EntrySearchView.bindSearchControls(binding, close = cancel) { refresh() }
        activity.setContentView(binding.root)
        refresh()
    }
    private fun refresh() {
        searchJob?.cancel()
        val db = repo.database.value ?: return
        val query = binding.headerSearch.text.toString()
        searchJob = activity.lifecycleScope.launch {
            delay(120)
            val rows = withContext(Dispatchers.Default) {
                val live = PasskeyProviderService.liveEntries(db).mapTo(hashSetOf()) { it.uuid }
                val current = app.keyra.core.Kdbx.group(db, group ?: db.content.group.uuid) ?: db.content.group
                search.rows(db, current, query, VaultIcons(db.content.meta.customIcons),
                    allowedEntries = live, excludedGroup = db.content.meta.recycleBinUuid) { row, entry ->
                    if (PasskeyEntryTarget.containsPasskey(entry.fields))
                        row.copy(subtitle = activity.getString(R.string.passkey_entry_occupied), enabled = false)
                    else row
                }
            }
            if (repo.database.value !== db) { refresh(); return@launch }
            search.show(rows, query)
        }
    }
}
