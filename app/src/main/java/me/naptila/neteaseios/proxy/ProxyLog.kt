package me.naptila.neteaseios.proxy

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale

internal object ProxyLog {
    private const val MAX_LINES = 150
    private val lines = ArrayDeque<String>(MAX_LINES + 4)
    private val _entries = MutableStateFlow<List<String>>(emptyList())
    val entries: StateFlow<List<String>> = _entries.asStateFlow()

    @Synchronized
    fun add(message: String) {
        val ts = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        if (lines.size >= MAX_LINES) {
            lines.removeFirst()
        }
        lines.addLast("[$ts] $message")
        _entries.value = lines.toList()
    }

    @Synchronized
    fun clear() {
        lines.clear()
        _entries.value = emptyList()
    }
}
