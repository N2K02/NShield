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
    fun permitted(c:Context,wifi:Network,mobile:Network):Boolean=runCatching{
        val pm=c.getSystemService(PowerManager::class.java)?:return false
        if(pm.isPowerSaveMode||Build.VERSION.SDK_INT>=29&&pm.currentThermalStatus>=PowerManager.THERMAL_STATUS_SEVERE)return false
        if(!ShieldRun.enabled.value||!communicationClear(c)||!CellularAvailability.read(c).dualEligible)return false
        val cm=c.getSystemService(ConnectivityManager::class.java)?:return false
        if(cm.restrictBackgroundStatus==ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED)return false
        val w=cm.getNetworkCapabilities(wifi)?:return false;val m=cm.getNetworkCapabilities(mobile)?:return false
        w.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)&&m.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }.getOrDefault(false)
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
