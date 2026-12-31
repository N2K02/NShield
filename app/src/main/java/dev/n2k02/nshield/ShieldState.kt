package dev.n2k02.nshield
import kotlinx.coroutines.flow.MutableStateFlow
object ShieldState {
    internal val frameworkAudit = MutableStateFlow(RoutingAuditResult.NOT_CHECKED)
    internal val routePlan = MutableStateFlow<RoutePlan?>(null)
    internal val linkActivity = MutableStateFlow(LinkActivity("Waiting for traffic",false))
    val nativeActive = MutableStateFlow(false)
    internal val nativeWifi = MutableStateFlow<InterfaceTraffic?>(null)
    internal val nativeMobile = MutableStateFlow<InterfaceTraffic?>(null)
    internal val forwarding = MutableStateFlow(ForwardMetrics())
    internal val wifiHealth = MutableStateFlow<LinkHealth?>(null)
    internal val mobileHealth = MutableStateFlow<LinkHealth?>(null)
    val forwardActive = MutableStateFlow(false)
    val wifiReady = MutableStateFlow(false)
    val mobileReady = MutableStateFlow(false)
    val internetHealth = MutableStateFlow("Not checked")
    val notice = MutableStateFlow("")
    val status = MutableStateFlow("Stopped")
    val allowed = MutableStateFlow(0L)
    val blocked = MutableStateFlow(0L)
    val forwardWifiBytes = MutableStateFlow(0L)
    val forwardMobileBytes = MutableStateFlow(0L)
    val forwardFlows = MutableStateFlow(0L)
    val links = MutableStateFlow("Secondary network off")
    val wifiQueries = MutableStateFlow(0L)
    val mobileQueries = MutableStateFlow(0L)
    val cached = MutableStateFlow(0L)
    val dropped = MutableStateFlow(0L)
    val failed = MutableStateFlow(0L)
    val logs = MutableStateFlow<List<String>>(emptyList())
    @Synchronized fun log(message: String) {
        // Only fixed lifecycle/diagnostic messages, never packet payloads or hostnames.
        val safe=message.take(240)
        logs.value = (listOf(safe) + logs.value).take(100)
        runCatching { android.util.Log.i("NShield",safe) }
        if(!safe.startsWith("System route audit:")&&!safe.startsWith("Route audit:")&&(safe.contains("failed",true)||safe.contains("unavailable",true)||safe.contains("before starting",true)||safe.contains("requires",true)||safe.contains("Select apps",true)||safe.contains("No validated",true)||safe.contains("exited",true))) notice.value=safe
    }
}
object Rules {
    const val DEFAULT = "doubleclick.net\ngoogleadservices.com\nadservice.google.com"
    fun normalize(raw: String): String = raw.lineSequence().take(4096).map { it.trim().trimEnd('.').lowercase(java.util.Locale.ROOT) }
        .filter { it.length in 1..253 && it.split('.').all { part -> part.length in 1..63 && part.all { c -> c in 'a'..'z' || c in '0'..'9' || c == '-' || c == '_' } } }
        .distinct().joinToString("\n")
}

enum class ProtectionMode { DNS, APP_BLOCK }
enum class Resolver(val title:String,val endpoint:String) {
    GOOGLE("Google","https://dns.google/dns-query"),
    CLOUDFLARE("Cloudflare","https://cloudflare-dns.com/dns-query"),
    QUAD9("Quad9","https://dns.quad9.net/dns-query"),
    ADGUARD("AdGuard","https://dns.adguard-dns.com/dns-query");
    companion object { fun parse(raw:String?):Resolver=entries.firstOrNull{it.name==raw}?:GOOGLE }
}
object AppSelection {
    fun sanitize(raw:Set<String>,self:String):Set<String> = raw.asSequence().filter { it!=self && it.length in 1..255 && it.matches(Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")) }.sorted().take(256).toSet()
}

/** Exclusion wins over blocking. No application is excluded by default.
 * Persist user choices (including an intentionally empty set). */
object Exclusions {
    val DEFAULT: Set<String> = emptySet()
    fun blocked(blocked:Set<String>,excluded:Set<String>,self:String):Set<String> =
        AppSelection.sanitize(blocked,self)-AppSelection.sanitize(excluded,self)
    fun excluded(raw:Set<String>,self:String):Set<String> = AppSelection.sanitize(raw,self)+self
}
