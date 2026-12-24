package com.example.skydive.data

import android.content.Context
import com.example.skydive.live.SavedReply
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import java.io.File
import java.util.concurrent.Executors

/**
 * Stores the latest 30 explicit text replies locally in noBackupFilesDir.
 * Progress notes, audio, screenshots, and diagnostics are never stored here.
 */
class ReplyInbox(context: Context) {
    private val file = File(context.noBackupFilesDir, "replies/history.json")
    private val io = Executors.newSingleThreadExecutor()

    private val _items = MutableStateFlow<List<SavedReply>>(emptyList())
    val items: StateFlow<List<SavedReply>> = _items.asStateFlow()

    private val _storageError = MutableStateFlow(false)
    val storageError: StateFlow<Boolean> = _storageError.asStateFlow()

    init {
        load()
    }

    private fun load() {
        io.execute {
            try {
                if (!file.exists()) {
                    _items.value = emptyList()
                    _storageError.value = false
                    return@execute
                }
                val arr = JSONArray(file.readText())
                val loaded = buildList {
                    for (i in 0 until arr.length()) {
                        arr.optJSONObject(i)?.let { SavedReply.fromJson(it) }?.let(::add)
                    }
                }
                _items.value = loaded.take(MAX_REPLIES)
                _storageError.value = false
            } catch (_: Exception) {
                _storageError.value = true
            }
        }
    }

    fun receive(entry: SavedReply) {
        val current = _items.value
        if (current.any { it.id == entry.id }) return
        val updated = (listOf(entry) + current).take(MAX_REPLIES)
        _items.value = updated
        persistAsync(updated)
    }

    fun remove(id: String) {
        val updated = _items.value.filterNot { it.id == id }
        _items.value = updated
        persistAsync(updated)
    }

    fun clear() {
        _items.value = emptyList()
        io.execute {
            try {
                if (file.exists()) file.delete()
                _storageError.value = false
            } catch (_: Exception) {
                _storageError.value = true
            }
        }
    }

    private fun persistAsync(snapshot: List<SavedReply>) {
        io.execute {
            try {
                file.parentFile?.mkdirs()
                val arr = JSONArray()
                snapshot.forEach { arr.put(it.toJson()) }
                val tmp = File(file.parentFile, "${file.name}.tmp")
                tmp.writeText(arr.toString())
                if (!tmp.renameTo(file)) {
                    tmp.copyTo(file, overwrite = true)
                    tmp.delete()
                }
                _storageError.value = false
            } catch (_: Exception) {
                _storageError.value = true
            }
        }
    }

    private companion object {
        const val MAX_REPLIES = 30
    }
}
