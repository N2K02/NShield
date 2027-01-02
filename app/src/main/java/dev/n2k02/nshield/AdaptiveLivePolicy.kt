package dev.n2k02.nshield
import android.content.Context
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.PowerManager

/** Read-only global communication protection; never infer a call's UID or workload. */
internal object AdaptiveLivePolicy{
    fun communicationClear(c:Context)=runCatching{c.getSystemService(AudioManager::class.java)?.mode==AudioManager.MODE_NORMAL}.getOrDefault(false)
    fun permitted(c:Context,wifi:Network,mobile:Network):Boolean=blocker(c,wifi,mobile)==RoutingBlocker.NONE
    // Before acquiring a mobile lease, validate all policy and the default Wi-Fi,
    // but do not require the not-yet-requested cellular network to be visible.
    fun startupBlocker(c:Context,wifi:Network?):RoutingBlocker=blocker(c,wifi,null,requireMobile=false)
    fun blocker(c:Context,wifi:Network?,mobile:Network?,requireMobile:Boolean=true):RoutingBlocker=runCatching{
        val pm=c.getSystemService(PowerManager::class.java)?:return RoutingBlocker.UNKNOWN
        val cm=c.getSystemService(ConnectivityManager::class.java)?:return RoutingBlocker.UNKNOWN
        val w=wifi?.let{cm.getNetworkCapabilities(it)}
        val m=mobile?.let{cm.getNetworkCapabilities(it)}
        RoutingBlocker.evaluate(
            enabled=ShieldRun.enabled.value,
            powerSave=pm.isPowerSaveMode,
            severeThermal=Build.VERSION.SDK_INT>=29&&pm.currentThermalStatus>=PowerManager.THERMAL_STATUS_SEVERE,
            communicationClear=communicationClear(c),
            cellularReady=CellularAvailability.read(c).dualEligible,
            dataSaver=cm.restrictBackgroundStatus==ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED,
            usageAllowed=UsageDemand.allowed(c),
            requireMobile=requireMobile,
            wifiReady=w?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)==true&&w.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)&&w.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN),
            mobileReady=m?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)==true&&m.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)&&m.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
        )
    }.getOrDefault(RoutingBlocker.UNKNOWN)
    fun evidence(wifi:Network,mobile:Network,epoch:Long,now:Long):LongArray?{
        val floor=try{NativeCore.measuredCapacity(wifi.networkHandle,mobile.networkHandle,now)}catch(_:LinkageError){null}
            ?.takeIf{it.size==4&&it.all{n->n>=0}}?:return null
        val calibration=ParallelLinkProbe.recent(wifi,mobile)?.takeIf{now>=it.measuredAt&&now-it.measuredAt<=180_000}
            ?.weights()?.takeIf{it.size==2&&it.all{n->n>0}}
        if(calibration!=null){floor[0]=maxOf(floor[0],calibration[0]);floor[2]=maxOf(floor[2],calibration[1])}
        return LongArray(18).also{out->for(i in 0..1){val o=i*9
            out[o]=now;out[o+1]=epoch;out[o+2]=floor[i*2].toLong();out[o+3]=floor[i*2+1].toLong()
            out[o+7]=if(floor[i*2]>0&&floor[i*2+1]>0)1 else 0
            out[o+8]=0 // HTTPS elapsed time isn't verified RTT/jitter/loss.
        }}
    }
}

/** Fixed, non-sensitive reasons; a failed platform read is never treated as permission. */
internal enum class RoutingBlocker(val detail:String){
    NONE("Routing checks passed"),
    DISABLED("NShield is switched off"),
    BATTERY_SAVER("Battery Saver is enabled; normal routing retained"),
    THERMAL("Thermal protection active; normal routing retained"),
    COMMUNICATION("Active or unverified communication protected; normal routing retained"),
    CELLULAR("Mobile data unavailable or unverified; normal routing retained"),
    DATA_SAVER("Data Saver is enabled; normal routing retained"),
    USAGE_ACCESS("Usage Access required; normal routing retained"),
    WIFI("Validated Wi-Fi unavailable; normal routing retained"),
    MOBILE("Validated mobile link unavailable; normal routing retained"),
    UNKNOWN("Device policy could not be verified; normal routing retained");
    companion object{
        fun evaluate(enabled:Boolean=true,powerSave:Boolean=false,severeThermal:Boolean=false,
                     communicationClear:Boolean=true,cellularReady:Boolean=true,dataSaver:Boolean=false,
                     wifiReady:Boolean=true,mobileReady:Boolean=true,
                     usageAllowed:Boolean=true,requireMobile:Boolean=true):RoutingBlocker=when{
            !enabled->DISABLED
            powerSave->BATTERY_SAVER
            severeThermal->THERMAL
            !communicationClear->COMMUNICATION
            !cellularReady->CELLULAR
            dataSaver->DATA_SAVER
            !usageAllowed->USAGE_ACCESS
            !wifiReady->WIFI
            requireMobile&&!mobileReady->MOBILE
            else->NONE
        }
    }
}
