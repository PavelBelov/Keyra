package app.keyra

import android.content.Context
import android.os.Parcelable
import android.view.Gravity
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.widget.doAfterTextChanged
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.doOnAttach
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import app.keyra.core.searchUnprotected
import app.keyra.databinding.ActivityMainBinding
import app.keemobile.kotpass.database.KeePassDatabase
import app.keemobile.kotpass.models.Entry
import app.keemobile.kotpass.models.Group
import java.util.UUID

/** Shared search controls, results, folder navigation rows and empty state for vault entry pickers. */
class EntrySearchView(context: Context, click: (Row) -> Unit, longClick: (Row) -> Unit = {}) : FrameLayout(context) {
    val adapter = RowsAdapter(click, longClick)
    private val recycler = RecyclerView(context).apply {
        layoutManager = LinearLayoutManager(context); adapter = this@EntrySearchView.adapter
        setHasFixedSize(false); setPadding(0, dp(8), 0, dp(104)); clipToPadding = false
    }
    private var displayedQuery: String? = null
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
    private val emptyTitle = TextView(context).apply {
        textSize = 20f; gravity = Gravity.CENTER; setTextColor(context.getColor(R.color.settings_text))
    }
    private val emptyHint = TextView(context).apply {
        textSize = 15f; gravity = Gravity.CENTER; setTextColor(context.getColor(R.color.settings_secondary))
        setPadding(0, dp(12), 0, 0)
    }
    private val empty = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
        setPadding(dp(24), dp(24), dp(24), dp(104)); visibility = View.GONE
        addView(emptyTitle); addView(emptyHint)
    }
    init {
        addView(recycler, LayoutParams(-1, -1))
        addView(empty, LayoutParams(-1, -1))
    }

    fun rows(
        db: KeePassDatabase,
        group: Group,
        query: String,
        icons: VaultIcons,
        allowedEntries: Set<UUID>? = null,
        excludedGroup: UUID? = null,
        suggestions: List<Entry> = emptyList(),
        decorate: (Row, Entry) -> Row = { row, _ -> row }
    ): List<Row> {
        fun allowed(entry: Entry) = allowedEntries == null || entry.uuid in allowedEntries
        fun row(entry: Entry, folder: String? = null): Row = decorate(Row(entry.uuid,
            entry.fields.title?.content.orEmpty().ifBlank { L10n.text(context, R.string.untitled_entry) },
            listOfNotNull(folder, entry.fields.userName?.content).filter(String::isNotBlank).joinToString(" · "),
            false, icons.resolve(entry)), entry)
        return if (query.isBlank()) {
            (suggestions.filter(::allowed).map { row(it) } + group.groups.filter { it.uuid != excludedGroup }.map {
                Row(it.uuid, it.name, L10n.text(context, R.string.ui_folders_entries_59, it.groups.size, it.entries.size), true, icons.resolve(it))
            } + group.entries.filter(::allowed).map { row(it) }).distinctBy { it.id }
        } else db.searchUnprotected(query).flatMap { (folder, entries) -> entries.filter(::allowed).map { row(it, folder.name) } }
    }

    fun saveScrollState(query: String): Parcelable? =
        if (displayedQuery == query && adapter.currentList.isNotEmpty()) recycler.layoutManager?.onSaveInstanceState() else null

    fun show(rows: List<Row>, query: String, scrollState: Parcelable? = null) {
        adapter.submitList(rows) {
            displayedQuery = query
            // Restore only after the results have reached the adapter.
            if (scrollState != null) recycler.layoutManager?.onRestoreInstanceState(scrollState)
        }
        emptyTitle.text = L10n.text(context, if (query.isBlank()) R.string.vault_empty else R.string.search_empty)
        emptyHint.text = L10n.text(context, if (query.isBlank()) R.string.vault_empty_hint else R.string.search_empty_hint)
        empty.visibility = if (rows.isEmpty()) View.VISIBLE else View.GONE
    }

    companion object {
        /** Re-request insets when this screen replaces an already attached authentication form. */
        fun applyWindowInsets(root: View) {
            ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
                val safe = insets.getInsets(WindowInsetsCompat.Type.systemBars() or
                    WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime())
                view.setPadding(safe.left, safe.top, safe.right, safe.bottom)
                insets
            }
            root.doOnAttach { ViewCompat.requestApplyInsets(it) }
        }

        /** The header and floating + itself come from the same activity_main layout in both screens. */
        fun bindSearchControls(binding: ActivityMainBinding, close: () -> Unit, queryChanged: (String) -> Unit) {
            binding.closeSearch.setOnClickListener { close() }
            binding.clearSearch.setOnClickListener { binding.headerSearch.text.clear() }
            binding.headerSearch.doAfterTextChanged { queryChanged(it.toString()) }
            binding.headerSearch.setOnEditorActionListener { _, action, _ ->
                if (action == android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH) {
                    (binding.root.context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
                        .hideSoftInputFromWindow(binding.headerSearch.windowToken, 0)
                    true
                } else false
            }
        }
    }
}
