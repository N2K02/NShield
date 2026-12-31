package dev.n2k02.nshield

import android.content.Context
import android.net.*
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import java.util.concurrent.atomic.AtomicBoolean

/** A service-owned, opt-in cellular lease. Used for resolver failover only until
 * the full forwarder exists. Never forces process-wide network binding. */
internal class SecondaryNetwork(context:Context, private val enabled:Boolean) : AutoCloseable {
    private val cm=context.getSystemService(ConnectivityManager::class.java)
    private val power=context.getSystemService(PowerManager::class.java)
    private val prefs=context.getSharedPreferences("shield",Context.MODE_PRIVATE)
    private val closed=AtomicBoolean(false)
    private val lock=Any()
    private var callback:ConnectivityManager.NetworkCallback?=null
    private var candidate:Network?=null
    private var valid=false
    private var blocked=true
    private var nextRequest=0L
    // Reserve each attempt (rather than claiming measured radio bytes). Includes
    // allowance for resolver TLS and handshake, but not a carrier data cap.
    private val reservation=64L*1024
    private val dailyAllowance=4L*1024*1024
    private fun today()=java.text.SimpleDateFormat("yyyy-MM-dd",java.util.Locale.ROOT).format(java.util.Date())
    private fun policy():Boolean = enabled && !closed.get() && !power.isPowerSaveMode &&
        (Build.VERSION.SDK_INT<29 || power.currentThermalStatus<PowerManager.THERMAL_STATUS_SEVERE) &&
        cm.restrictBackgroundStatus!=ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED
    private fun physicalWifi(n:Network?):Boolean {
        val c=n?.let{cm.getNetworkCapabilities(it)}?:return false
        return c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)&&c.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)&&
            c.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
    }
    fun refresh(default:Network?) {
        if(!policy()||!physicalWifi(default)){release();return}
        synchronized(lock){
            if(closed.get()||callback!=null||SystemClock.elapsedRealtime()<nextRequest)return
            val cb=object:ConnectivityManager.NetworkCallback(){
                override fun onAvailable(network:Network){synchronized(lock){if(callback!==this)return;candidate=network;valid=false;blocked=true}}
                override fun onCapabilitiesChanged(network:Network,c:NetworkCapabilities){synchronized(lock){
                    if(callback!==this||candidate!=network)return
                    valid=c.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)&&
                        c.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)&&
                        c.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)&&
                        c.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_ROAMING)&&
                        c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                }}
                override fun onBlockedStatusChanged(network:Network,isBlocked:Boolean){synchronized(lock){if(callback===this&&candidate==network)blocked=isBlocked}}
                override fun onLost(network:Network){synchronized(lock){if(callback===this&&candidate==network){candidate=null;valid=false;blocked=true}}}
                override fun onUnavailable(){synchronized(lock){if(callback===this){candidate=null;valid=false;blocked=true;callback=null;nextRequest=SystemClock.elapsedRealtime()+60_000}}}
            }
            callback=cb
            try{
                val request=NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN).build()
                cm.requestNetwork(request,cb,15_000)
                ShieldState.links.value="Requesting cellular alongside Wi-Fi (DNS only)"
            }catch(_:Exception){callback=null;nextRequest=SystemClock.elapsedRealtime()+60_000;ShieldState.links.value="Cellular request unavailable"}
        }
    }
    fun reserveFailover(default:Network?):Network?=synchronized(lock){
        if(!policy()||!physicalWifi(default)||!valid||blocked)return@synchronized null
        val n=candidate?:return@synchronized null
        val day=today()
        val used=if(prefs.getString("dnsCellularDay","")==day)prefs.getLong("dnsCellularReserved",0)else 0L
        if(used<0||used>dailyAllowance-reservation){ShieldState.links.value="DNS mobile attempt allowance exhausted";return@synchronized null}
        // Synchronous persist before using a paid link; fail closed on disk error.
        if(!prefs.edit().putString("dnsCellularDay",day).putLong("dnsCellularReserved",used+reservation).commit())return@synchronized null
        n
    }
    fun usable(n:Network):Boolean=synchronized(lock){policy()&&candidate==n&&valid&&!blocked}
    fun describe():String=synchronized(lock){
        when{!enabled->"Secondary network off";closed.get()->"Secondary network stopped";valid&&!blocked->"Wi-Fi + mobile available for DNS failover";callback!=null->"Waiting for validated mobile network";else->"Secondary network inactive"}
    }
    private fun release(){
        val old=synchronized(lock){val c=callback;callback=null;candidate=null;valid=false;blocked=true;c}
        if(old!=null)try{cm.unregisterNetworkCallback(old)}catch(_:IllegalArgumentException){}
    }
    override fun close(){closed.set(true);release();ShieldState.links.value="Secondary network off"}
}
