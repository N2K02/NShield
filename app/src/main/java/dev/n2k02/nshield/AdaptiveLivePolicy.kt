package dev.n2k02.nshield
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import kotlinx.coroutines.flow.MutableStateFlow
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.PowerManager

/** Read-only global communication protection; never infer a call's UID or workload. */
internal object AdaptiveLivePolicy{
    val policySnapshot=MutableStateFlow<DevicePolicySnapshot?>(null)

    /** Independent public API reads; a charger never grants network permission. */
    @Synchronized fun refreshSnapshot(c:Context):DevicePolicySnapshot {
        val cm=c.getSystemService(ConnectivityManager::class.java)
        val pm=c.getSystemService(PowerManager::class.java)
        val data=DataSaverState.fromStatus(runCatching{cm?.restrictBackgroundStatus}.getOrNull())
        val saver=runCatching{pm?.isPowerSaveMode}.getOrNull()
        val thermal=if(Build.VERSION.SDK_INT>=29)runCatching{pm?.currentThermalStatus}.getOrNull() else null
        val battery=runCatching{c.registerReceiver(null,IntentFilter(Intent.ACTION_BATTERY_CHANGED))}.getOrNull()
        val plugged=battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED,-1)?.takeIf{it>=0}?.let{it!=0}
        val charging=battery?.getIntExtra(BatteryManager.EXTRA_STATUS,-1)
            ?.takeIf{it in BatteryManager.BATTERY_STATUS_CHARGING..BatteryManager.BATTERY_STATUS_FULL}
            ?.let{it==BatteryManager.BATTERY_STATUS_CHARGING||it==BatteryManager.BATTERY_STATUS_FULL}
        val snapshot=DevicePolicySnapshot(data,saver,thermal,plugged,charging,UsageDemand.allowed(c))
        if(policySnapshot.value!=snapshot){
            policySnapshot.value=snapshot
            ShieldState.log("Device policy: dataSaver="+data.name+" batterySaver="+saver+" thermal="+thermal+
                " plugged="+plugged+" charging="+charging+" usageAccess="+snapshot.usageAllowed)
        }
        return snapshot
    }
    fun communicationClear(c:Context)=runCatching{c.getSystemService(AudioManager::class.java)?.mode==AudioManager.MODE_NORMAL}.getOrDefault(false)
    fun permitted(c:Context,wifi:Network,mobile:Network):Boolean=blocker(c,wifi,mobile)==RoutingBlocker.NONE
    // Before acquiring a mobile lease, validate all policy and the default Wi-Fi,
    // but do not require the not-yet-requested cellular network to be visible.
    fun startupBlocker(c:Context,wifi:Network?):RoutingBlocker=blocker(c,wifi,null,requireMobile=false)
    fun blocker(c:Context,wifi:Network?,mobile:Network?,requireMobile:Boolean=true):RoutingBlocker=runCatching{
        val cm=c.getSystemService(ConnectivityManager::class.java)?:return RoutingBlocker.UNKNOWN
        val snapshot=refreshSnapshot(c)
        val powerSave=snapshot.batterySaver?:return RoutingBlocker.UNKNOWN
        val severeThermal=if(Build.VERSION.SDK_INT>=29)
            (snapshot.thermalStatus?:return RoutingBlocker.UNKNOWN)>=PowerManager.THERMAL_STATUS_SEVERE else false
        val w=wifi?.let{cm.getNetworkCapabilities(it)}
        val m=mobile?.let{cm.getNetworkCapabilities(it)}
        RoutingBlocker.evaluate(
            enabled=ShieldRun.enabled.value,
            powerSave=powerSave,
            severeThermal=severeThermal,
            communicationClear=communicationClear(c),
            cellularReady=CellularAvailability.read(c).dualEligible,
            dataSaver=snapshot.dataSaver,
            usageAllowed=snapshot.usageAllowed,
            requireMobile=requireMobile,
            vpnOrProxy=cm.defaultProxy!=null||cm.allNetworks.any{n->
                cm.getNetworkCapabilities(n)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN)==true
            }||wifi?.let{cm.getLinkProperties(it)?.let{lp->lp.httpProxy!=null}?:true}==true||
                mobile?.let{cm.getLinkProperties(it)?.let{lp->lp.httpProxy!=null}?:true}==true,
            wifiReady=w?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)==true&&w.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)&&w.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN),
            mobileReady=m?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)==true&&m.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)&&m.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
        )
    }.getOrDefault(RoutingBlocker.UNKNOWN)
    fun evidence(wifi:Network,mobile:Network,epoch:Long,now:Long):LongArray?{
        val floor=try{NativeCore.measuredCapacity(wifi.networkHandle,mobile.networkHandle,now)}catch(_:LinkageError){null}
            ?.takeIf{it.size==4&&it.all{n->n>=0}}?:IntArray(4)
        val calibration=ParallelLinkProbe.recent(wifi,mobile)?.takeIf{now>=it.measuredAt&&now-it.measuredAt<=180_000}
        // Actual measured parallel download goodput and acknowledged upload
        // goodput, not Android advertised rates or fabricated upload estimates.
        if(calibration!=null){
            // Fresh concurrent test is the conservative planning reference;
            // do not inflate it with independent historical bursts.
            calibration.weights()?.let{floor[0]=it[0];floor[2]=it[1]}
            calibration.uploadRates()?.let{floor[1]=maxOf(floor[1],it[0]);floor[3]=maxOf(floor[3],it[1])}
        }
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
    DATA_SAVER("Android Data Saver is ON; normal routing retained"),
    DATA_SAVER_EXEMPT("Data Saver is ON; NShield is exempt, but other apps may be restricted"),
    DATA_SAVER_UNKNOWN("Android Data Saver status unavailable; normal routing retained"),
    USAGE_ACCESS("Usage Access required; normal routing retained"),
    WIFI("Validated Wi-Fi unavailable; normal routing retained"),
    MOBILE("Validated mobile link unavailable; normal routing retained"),
    VPN_OR_PROXY("Existing VPN or proxy policy protected; normal routing retained"),
    UNKNOWN("Device policy could not be verified; normal routing retained");
    companion object{
        fun evaluate(enabled:Boolean=true,powerSave:Boolean=false,severeThermal:Boolean=false,
                     communicationClear:Boolean=true,cellularReady:Boolean=true,dataSaver:DataSaverState=DataSaverState.OFF,
                     wifiReady:Boolean=true,mobileReady:Boolean=true,
                     usageAllowed:Boolean=true,requireMobile:Boolean=true,vpnOrProxy:Boolean=false):RoutingBlocker=when{
            !enabled->DISABLED
            vpnOrProxy->VPN_OR_PROXY
            powerSave->BATTERY_SAVER
            severeThermal->THERMAL
            !communicationClear->COMMUNICATION
            !cellularReady->CELLULAR
            dataSaver==DataSaverState.RESTRICTED->DATA_SAVER
            dataSaver==DataSaverState.EXEMPT->DATA_SAVER_EXEMPT
            dataSaver==DataSaverState.UNKNOWN->DATA_SAVER_UNKNOWN
            !usageAllowed->USAGE_ACCESS
            !wifiReady->WIFI
            requireMobile&&!mobileReady->MOBILE
            else->NONE
        }
    }
}

/** ConnectivityManager reports app-relative status. Exemption for NShield is not
 * exemption for the other UIDs it would steer onto mobile data. */
internal enum class DataSaverState(val label:String){
    OFF("Off"),RESTRICTED("On — NShield restricted"),EXEMPT("On — NShield exempt"),UNKNOWN("Unknown");
    companion object{
        fun fromStatus(raw:Int?):DataSaverState=when(raw){
            ConnectivityManager.RESTRICT_BACKGROUND_STATUS_DISABLED->OFF
            ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED->RESTRICTED
            ConnectivityManager.RESTRICT_BACKGROUND_STATUS_WHITELISTED->EXEMPT
            else->UNKNOWN
        }
    }
}
internal data class DevicePolicySnapshot(
    val dataSaver:DataSaverState,val batterySaver:Boolean?,val thermalStatus:Int?,
    val plugged:Boolean?,val charging:Boolean?,val usageAllowed:Boolean
){
    val powerLabel:String get()=when{
        plugged==true&&charging==true->"Plugged in / charging or full"
        plugged==true&&charging==false->"Plugged in / not charging"
        plugged==true->"Plugged in / charge status unknown"
        plugged==false->"On battery"
        else->"Unknown"
    }
}
