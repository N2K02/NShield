package dev.n2k02.nshield

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.TrafficStats
import android.os.Build
import android.os.SystemClock

/** Only used for foreground display while normal routing is restored.
 * No requestNetwork(), HTTP traffic, process-wide binding or other privileges. */
internal data class WifiOnlyReading(val validated:Boolean,val traffic:InterfaceTraffic?)
internal class WifiOnlyMeter(private val mobile:Boolean=false){
    private var network:Network?=null
    private var meter=InterfaceMeter()
    fun read(c:Context):WifiOnlyReading=runCatching{
        val cm=c.getSystemService(ConnectivityManager::class.java)?:return WifiOnlyReading(false,null)
        val current=cm.activeNetwork?:run{network=null;meter=InterfaceMeter();return WifiOnlyReading(false,null)}
        val cap=cm.getNetworkCapabilities(current)
        val valid=cap?.hasTransport(if(mobile)NetworkCapabilities.TRANSPORT_CELLULAR else NetworkCapabilities.TRANSPORT_WIFI)==true&&
            cap.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)&&cap.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
        if(!valid||current!=network){network=if(valid)current else null;meter=InterfaceMeter()}
        if(!valid)return WifiOnlyReading(false,null)
        val name=cm.getLinkProperties(current)?.interfaceName?.takeIf{it.isNotBlank()}
        val sample=if(Build.VERSION.SDK_INT>=31&&name!=null) InterfaceSample(name,TrafficStats.getRxBytes(name),TrafficStats.getTxBytes(name),SystemClock.elapsedRealtime()) else null
        WifiOnlyReading(true,meter.sample(sample))
    }.getOrElse{network=null;meter=InterfaceMeter();WifiOnlyReading(false,null)}
}
