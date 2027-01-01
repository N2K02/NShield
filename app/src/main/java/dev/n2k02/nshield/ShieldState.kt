package dev.n2k02.nshield
import kotlinx.coroutines.flow.MutableStateFlow
object ShieldState {
    internal val frameworkAudit = MutableStateFlow(RoutingAuditResult.NOT_CHECKED)
    internal val routePlan = MutableStateFlow<RoutePlan?>(null)
    internal val linkActivity = MutableStateFlow(LinkActivity("Waiting for traffic",false))
    internal val bondingLabTraffic = MutableStateFlow(BondingLabTraffic())
    val bondingLabActive = MutableStateFlow(false)
    val embeddedRelayActive=MutableStateFlow(false)
    internal val embeddedRelayStatus=MutableStateFlow("Stopped")
    internal val embeddedRelayProfile=MutableStateFlow<java.io.File?>(null)
    val nativeActive = MutableStateFlow(false)
    internal val nativeWifi = MutableStateFlow<InterfaceTraffic?>(null)
    internal val nativeMobile = MutableStateFlow<InterfaceTraffic?>(null)
    internal val wifiHealth = MutableStateFlow<LinkHealth?>(null)
    internal val mobileHealth = MutableStateFlow<LinkHealth?>(null)
    val wifiReady = MutableStateFlow(false)
    val mobileReady = MutableStateFlow(false)
    val internetHealth = MutableStateFlow("Not checked")
    val notice = MutableStateFlow("")
    val status = MutableStateFlow("Stopped")
    @Synchronized fun log(message: String) {
        // Only fixed lifecycle/diagnostic messages, never packet payloads or hostnames.
        val safe=message.take(240)
        runCatching { android.util.Log.i("NShield",safe) }
        if(!safe.startsWith("System route audit:")&&!safe.startsWith("Route audit:")&&(safe.contains("failed",true)||safe.contains("unavailable",true)||safe.contains("before starting",true)||safe.contains("requires",true)||safe.contains("Select apps",true)||safe.contains("No validated",true)||safe.contains("exited",true))) notice.value=safe
    }
}
object AppSelection {
    fun sanitize(raw:Set<String>,self:String):Set<String> = raw.asSequence().filter { it!=self && it.length in 1..255 && it.matches(Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")) }.sorted().take(10000).toSet()
}

/** No application is excluded by default.
 * Persist user choices (including an intentionally empty set). */
object Exclusions {
    val DEFAULT: Set<String> = emptySet()
}
