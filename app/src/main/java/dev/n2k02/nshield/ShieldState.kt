package dev.n2k02.nshield
import kotlinx.coroutines.flow.MutableStateFlow
object ShieldState {
    val status = MutableStateFlow("Stopped")
    val allowed = MutableStateFlow(0L)
    val blocked = MutableStateFlow(0L)
    val failed = MutableStateFlow(0L)
    val logs = MutableStateFlow<List<String>>(emptyList())
    @Synchronized fun log(message: String) { logs.value = (listOf(message) + logs.value).take(100) }
}
object Rules {
    const val DEFAULT = "doubleclick.net\ngoogleadservices.com\nadservice.google.com"
    fun normalize(raw: String): String = raw.lineSequence().take(4096).map { it.trim().trimEnd('.').lowercase(java.util.Locale.ROOT) }
        .filter { it.length in 1..253 && it.split('.').all { part -> part.length in 1..63 && part.all { c -> c in 'a'..'z' || c in '0'..'9' || c == '-' || c == '_' } } }
        .distinct().joinToString("\n")
}
