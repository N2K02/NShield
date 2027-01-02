package dev.n2k02.nshield

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.telephony.TelephonyManager

internal enum class CellularMode(val wire:Int){
    UNKNOWN(0),NO_HARDWARE(1),NO_SIM(2),READY(3),UNAVAILABLE(4);
    val wifiOnly get()=this==NO_HARDWARE||this==NO_SIM
    val dualEligible get()=this==READY
    val explanation get()=when(this){
        NO_HARDWARE->"Wi-Fi only • no cellular data hardware"
        NO_SIM->"Wi-Fi only • no active SIM"
        READY->"Wi-Fi and mobile data"
        UNAVAILABLE->"Mobile data unavailable or disabled"
        UNKNOWN->"Mobile availability not verified"
    }
    companion object{fun fromWire(n:Int)=entries.firstOrNull{it.wire==n}?:UNKNOWN}
}
internal enum class CellularStartPath { PASSIVE, RESTORE_ONLY, DUAL }
internal fun cellularStartPath(mode:CellularMode,ownedJournalPending:Boolean,singleLink:SingleLink=SingleLink.NONE):CellularStartPath=when{
    singleLink!=SingleLink.NONE->if(ownedJournalPending)CellularStartPath.RESTORE_ONLY else CellularStartPath.PASSIVE
    mode.dualEligible->CellularStartPath.DUAL
    ownedJournalPending->CellularStartPath.RESTORE_ONLY
    else->CellularStartPath.PASSIVE
}
internal enum class SingleLink { NONE, WIFI, MOBILE }
internal fun singleLinkFor(mode:CellularMode,wifi:Boolean,cell:Boolean,validated:Boolean,notVpn:Boolean):SingleLink=when{
    validated&&notVpn&&cell&&!wifi&&mode.dualEligible->SingleLink.MOBILE
    mode.wifiOnly->SingleLink.WIFI
    validated&&notVpn&&wifi&&!cell&&!mode.dualEligible->SingleLink.WIFI
    else->SingleLink.NONE
}
/** Public capability reads only. No SIM identifiers, subscription identifiers,
 * permission grant, network request, or telephony setting writes. */
internal object CellularAvailability{
    internal fun fallback(hardware:Int,observed:Boolean,data:Int,slots:IntArray):CellularMode{
        if(hardware !in -1..1||data !in -1..1||slots.size>4||slots.any{it !in 0..3})return CellularMode.UNKNOWN
        if(observed)return if(data==0)CellularMode.UNAVAILABLE else CellularMode.READY
        if(hardware==0)return CellularMode.NO_HARDWARE
        if(hardware!=1||slots.isEmpty())return CellularMode.UNKNOWN
        if(slots.all{it==1})return CellularMode.NO_SIM
        if(data==0)return CellularMode.UNAVAILABLE
        if(slots.contains(2))return if(data==1)CellularMode.READY else CellularMode.UNKNOWN
        if(slots.contains(3))return CellularMode.UNAVAILABLE
        return CellularMode.UNKNOWN
    }
    fun classify(hardware:Int,observed:Boolean,data:Int,slots:IntArray):CellularMode{
        val managed=fallback(hardware,observed,data,slots)
        if(!NativeCore.available)return managed
        val rust=try{CellularMode.fromWire(NativeCore.cellularMode(hardware,observed,data,slots))}catch(_:LinkageError){return managed}
        return if(rust==managed)rust else CellularMode.UNKNOWN // mismatch fails closed
    }
    @Suppress("DEPRECATION")
    fun read(c:Context):CellularMode=runCatching{
        val cm=c.getSystemService(ConnectivityManager::class.java)?:return CellularMode.UNKNOWN
        val observed=cm.allNetworks.any{n->cm.getNetworkCapabilities(n)?.let{caps->
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)&&caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)&&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)&&caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        }==true}
        val pm=c.packageManager
        val hardware=if(Build.VERSION.SDK_INT>=33)pm.hasSystemFeature(PackageManager.FEATURE_TELEPHONY_DATA)
            else pm.hasSystemFeature(PackageManager.FEATURE_TELEPHONY)
        if(!hardware)return classify(0,observed,-1,IntArray(0))
        val tm=c.getSystemService(TelephonyManager::class.java)?:return classify(1,observed,-1,IntArray(0))
        // Only the already declared normal network-state permission is used.
        // Revocation/OEM restrictions remain unknown rather than assuming data enabled.
        val data=if(c.checkSelfPermission(Manifest.permission.ACCESS_NETWORK_STATE)!=PackageManager.PERMISSION_GRANTED)-1
            else try{if(tm.isDataEnabled)1 else 0}
            catch(_:SecurityException){-1}
            catch(_:UnsupportedOperationException){-1}
        val count=runCatching{if(Build.VERSION.SDK_INT>=30)tm.activeModemCount else tm.phoneCount}.getOrDefault(0)
        val slots=if(count in 1..4)IntArray(count){slot->
            when(runCatching{tm.getSimState(slot)}.getOrDefault(TelephonyManager.SIM_STATE_UNKNOWN)){
                TelephonyManager.SIM_STATE_ABSENT->1
                TelephonyManager.SIM_STATE_READY->2
                TelephonyManager.SIM_STATE_PIN_REQUIRED,TelephonyManager.SIM_STATE_PUK_REQUIRED,
                TelephonyManager.SIM_STATE_NETWORK_LOCKED,TelephonyManager.SIM_STATE_PERM_DISABLED,
                TelephonyManager.SIM_STATE_CARD_IO_ERROR,TelephonyManager.SIM_STATE_CARD_RESTRICTED->3
                else->0
            }
        }else IntArray(0)
        classify(1,observed,data,slots)
    }.getOrDefault(CellularMode.UNKNOWN)
    fun singleLink(c:Context,mode:CellularMode=read(c)):SingleLink=runCatching{
        val cm=c.getSystemService(ConnectivityManager::class.java)
        val caps=cm?.activeNetwork?.let{cm.getNetworkCapabilities(it)}
        singleLinkFor(mode,caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)==true,
            caps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)==true,
            caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)==true,
            caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)==true)
    }.getOrDefault(if(mode.wifiOnly)SingleLink.WIFI else SingleLink.NONE)
    fun refresh(c:Context)=read(c).also{
        ShieldState.singleLink.value=singleLink(c,it)
        if(ShieldState.cellularMode.value!=it){
            ShieldState.cellularMode.value=it
            ShieldState.log("Cellular mode: "+it.name)
        }
    }
}
