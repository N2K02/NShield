package dev.n2k02.nshield

import android.content.Context
import android.content.pm.PackageManager
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import java.io.Closeable
import java.net.Inet4Address
import java.net.InetAddress
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

/** Discovery is only an address hint. Trust always comes from the paired CA,
 * certificate hostname and authenticated TLS/QUIC handshake. No secret is advertised. */
internal object RelayDiscovery {
    const val PERMISSION="android.permission.ACCESS_LOCAL_NETWORK"
    private const val TYPE="_nshield._tcp."
    fun permitted(context:Context)=Build.VERSION.SDK_INT<37||context.checkSelfPermission(PERMISSION)==PackageManager.PERMISSION_GRANTED
    fun serviceName(ca:ByteArray):String="nshield-"+MessageDigest.getInstance("SHA-256").digest(ca).take(16).joinToString(""){(it.toInt() and 255).toString(16).padStart(2,'0')}
    fun numericAddress(value:String?):Inet4Address?{
        val parts=value?.split('.')?:return null
        if(parts.size!=4||parts.any{!it.matches(Regex("0|[1-9][0-9]{0,2}"))||(it.toIntOrNull()?:256)>255})return null
        val ip=InetAddress.getByAddress(parts.map{it.toInt().toByte()}.toByteArray()) as Inet4Address
        return ip.takeIf(BondingConfig::usableAddress)
    }
    fun advertise(context:Context,ca:ByteArray,address:String):Closeable?{
        if(!permitted(context)||numericAddress(address)==null)return null
        val manager=context.getSystemService(NsdManager::class.java)?:return null
        val closed=AtomicBoolean(false)
        val info=NsdServiceInfo().apply{
            serviceName=RelayDiscovery.serviceName(ca);serviceType=TYPE;port=8443
            setAttribute("addr",address)
        }
        val listener=object:NsdManager.RegistrationListener{
            override fun onServiceRegistered(info:NsdServiceInfo){if(closed.get())runCatching{manager.unregisterService(this)}}
            override fun onRegistrationFailed(info:NsdServiceInfo,errorCode:Int){ShieldState.log("Relay discovery registration unavailable")}
            override fun onServiceUnregistered(info:NsdServiceInfo){}
            override fun onUnregistrationFailed(info:NsdServiceInfo,errorCode:Int){}
        }
        return try{
            manager.registerService(info,NsdManager.PROTOCOL_DNS_SD,listener)
            Closeable{if(closed.compareAndSet(false,true))runCatching{manager.unregisterService(listener)}}
        }catch(_:Exception){null}
    }
    @Suppress("DEPRECATION")
    suspend fun find(context:Context,ca:ByteArray):Inet4Address?{
        if(!permitted(context))return null
        val manager=context.getSystemService(NsdManager::class.java)?:return null
        val expected=serviceName(ca)
        return withTimeoutOrNull(4000L){
            suspendCancellableCoroutine<Inet4Address?>{continuation->
                val finished=AtomicBoolean(false);val resolving=AtomicBoolean(false)
                lateinit var listener:NsdManager.DiscoveryListener
                fun finish(value:Inet4Address?){
                    if(finished.compareAndSet(false,true)){
                        runCatching{manager.stopServiceDiscovery(listener)}
                        if(continuation.isActive)continuation.resume(value)
                    }
                }
                listener=object:NsdManager.DiscoveryListener{
                    override fun onDiscoveryStarted(type:String){if(finished.get())runCatching{manager.stopServiceDiscovery(this)}}
                    override fun onDiscoveryStopped(type:String){}
                    override fun onStartDiscoveryFailed(type:String,errorCode:Int){finish(null)}
                    override fun onStopDiscoveryFailed(type:String,errorCode:Int){}
                    override fun onServiceLost(info:NsdServiceInfo){}
                    override fun onServiceFound(info:NsdServiceInfo){
                        if(finished.get()||info.serviceName!=expected||!resolving.compareAndSet(false,true))return
                        try{
                            manager.resolveService(info,object:NsdManager.ResolveListener{
                                override fun onResolveFailed(info:NsdServiceInfo,errorCode:Int){resolving.set(false)}
                                override fun onServiceResolved(info:NsdServiceInfo){
                                    val hint=info.attributes["addr"]?.toString(Charsets.UTF_8)?.let(::numericAddress)
                                    val ip=hint?: (info.host as? Inet4Address)?.takeIf(BondingConfig::usableAddress)
                                    if(info.port==8443&&ip!=null)finish(ip)else resolving.set(false)
                                }
                            })
                        }catch(_:Exception){resolving.set(false)}
                    }
                }
                continuation.invokeOnCancellation{if(finished.compareAndSet(false,true))runCatching{manager.stopServiceDiscovery(listener)}}
                try{manager.discoverServices(TYPE,NsdManager.PROTOCOL_DNS_SD,listener)}
                catch(_:Exception){finish(null)}
            }
        }
    }
}
