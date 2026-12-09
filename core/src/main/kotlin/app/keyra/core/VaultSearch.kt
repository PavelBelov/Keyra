package app.keyra.core

import app.keemobile.kotpass.database.KeePassDatabase
import app.keemobile.kotpass.database.findEntries
import app.keemobile.kotpass.models.Entry
import app.keemobile.kotpass.models.EntryValue
import app.keemobile.kotpass.models.Group

private val searchWordSeparator = Regex("\\s+")

/** Match every query word across unprotected field values and native KeePass tags. */
fun KeePassDatabase.searchUnprotected(query: String): List<Pair<Group, List<Entry>>> {
    val words = query.split(searchWordSeparator).filter(String::isNotEmpty).distinct()
    return findEntries { entry ->
        words.all { word ->
            entry.tags.any { it.contains(word, ignoreCase = true) } ||
                entry.fields.values.any { value -> value is EntryValue.Plain && value.content.contains(word, ignoreCase = true) }
        }
    }
}
