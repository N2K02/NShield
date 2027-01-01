package dev.n2k02.nshield

import android.app.*
import android.content.Intent
import android.net.*
import android.os.*
import android.security.KeyChain
import android.system.Os
import android.system.OsConstants
import kotlinx.coroutines.*
import java.io.Closeable
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.security.Principal
import java.security.PrivateKey
import java.security.cert.X509Certificate
import javax.net.ssl.*

/** Deliberately narrow: only 10.77.0.1/32 is routed into the lab tunnel.
 * No default route, DNS interception, or unattended VPN replacement. */
class BondingLabService:VpnService(){
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
    private val lock=Any()
    private val resources=mutableListOf<Closeable>()
    @Volatile private var stopping=false
    private var job:Job?=null
    private var ownsState=false
    private val counters=BondingLabCounters()

    private fun <T:Closeable> own(value:T):T=synchronized(lock){
        if(stopping){runCatching{value.close()};throw java.io.IOException("stopping")}
        resources.add(value);value
    }
    private fun closeResources(){
        val snapshot=synchronized(lock){stopping=true;resources.asReversed().toList().also{resources.clear()}}
        snapshot.forEach{runCatching{it.close()}}
    }
    private val cm get()=getSystemService(ConnectivityManager::class.java)
    private fun physical(transport:Int):Network?=cm.allNetworks.firstOrNull{n->
        cm.getNetworkCapabilities(n)?.let{c->c.hasTransport(transport)&&c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)&&c.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)&&c.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)}==true
    }
    private fun request(transport:Int){
        val callback=object:ConnectivityManager.NetworkCallback(){}
        cm.requestNetwork(NetworkRequest.Builder().addTransportType(transport).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN).build(),callback)
        own(Closeable{runCatching{cm.unregisterNetworkCallback(callback)}})
    }
    override fun onStartCommand(intent:Intent?,flags:Int,startId:Int):Int{
        if(intent?.action=="stop"){closeResources();job?.cancel();stopSelf();return START_NOT_STICKY}
        if(job!=null)return START_NOT_STICKY
        val config=BondingConfig.parse(intent?.getStringExtra("host").orEmpty(),intent?.getStringExtra("alias").orEmpty())
        val manager=getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel("bonding_lab","Bonding lab",NotificationManager.IMPORTANCE_LOW))
        val stop=PendingIntent.getService(this,19,Intent(this,BondingLabService::class.java).setAction("stop"),PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        startForeground(19,Notification.Builder(this,"bonding_lab").setSmallIcon(R.drawable.ic_accelerator_notification).setContentTitle("NShield bonding lab").setContentText("Private test route only").setOngoing(true).addAction(Notification.Action.Builder(null,"Stop",stop).build()).build())
        if(intent?.action!="start"||config==null||!NativeCore.available||prepare(this)!=null||
            ShieldState.nativeActive.value||SystemRouting(this).pending||
            ShieldState.status.value!="Starting bonding lab"||
            cm.allNetworks.any{cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN)==true}){
            if(ShieldState.status.value=="Starting bonding lab"){ShieldState.status.value="Stopped";ShieldState.bondingLabActive.value=false}
            ShieldState.notice.value="Bonding lab cannot start: check consent, relay setup and existing VPN."
            stopSelf();return START_NOT_STICKY
        }
        ownsState=true
        ShieldState.bondingLabTraffic.value=BondingLabTraffic()
        job=scope.launch{
            try{runLab(config)}
            catch(e:CancellationException){throw e}
            catch(e:Exception){if(!stopping)ShieldState.notice.value="Bonding lab stopped: "+e.javaClass.simpleName}
            finally{closeResources()}
        }.also{ worker->
            // Completion also runs if cancellation happens before the coroutine
            // body begins. Keep the shared status reserved until the worker exits.
            worker.invokeOnCompletion{
                closeResources()
                Handler(Looper.getMainLooper()).post{
                    if(ownsState){
                        ownsState=false
                        ShieldState.bondingLabActive.value=false
                        ShieldState.status.value="Stopped"
                        ShieldState.log("Bonding lab cleanup complete")
                    }
                    stopSelf()
                }
            }
        }
        return START_NOT_STICKY
    }
    private suspend fun runLab(config:BondingConfig){
        request(NetworkCapabilities.TRANSPORT_WIFI);request(NetworkCapabilities.TRANSPORT_CELLULAR)
        val links=withTimeout(25_000){
            while(true){
                val w=physical(NetworkCapabilities.TRANSPORT_WIFI)
                val m=physical(NetworkCapabilities.TRANSPORT_CELLULAR)
                if(w!=null&&m!=null&&w!=m)return@withTimeout w to m
                delay(250)
            }
            @Suppress("UNREACHABLE_CODE") error("links")
        }
        val key=KeyChain.getPrivateKey(this,config.alias)?:error("client certificate key unavailable")
        val chain=KeyChain.getCertificateChain(this,config.alias)?.takeIf{it.isNotEmpty()}?:error("client certificate unavailable")
        val tls=SSLContext.getInstance("TLS").apply{init(arrayOf<ClientIdentity>(ClientIdentity(config.alias,key,chain)),null,null)}
        val wifi=connectAutomatically(links.first,config.host,config.wifiPort,tls)
        val mobile=connectAutomatically(links.second,config.host,config.mobilePort,tls)
        bridge(wifi,0).use{a->bridge(mobile,1).use{b->
        val nativeTun=synchronized(lock){
            check(!stopping&&prepare(this)==null&&!ShieldState.nativeActive.value&&!SystemRouting(this).pending)
            check(cm.allNetworks.none{cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN)==true})
            val builder=Builder().setSession("NShield private bonding lab").setMtu(1280)
                .setBlocking(false).addAddress("10.77.0.2",32).addRoute("10.77.0.1",32)
                .allowFamily(OsConstants.AF_INET6).setUnderlyingNetworks(arrayOf(links.first,links.second))
                .addDisallowedApplication(packageName)
            val prefs=getSharedPreferences("shield",MODE_PRIVATE)
            AppSelection.sanitize(prefs.getStringSet("excludedApps",Exclusions.DEFAULT)?:Exclusions.DEFAULT,packageName)
                .forEach{pkg->try{builder.addDisallowedApplication(pkg)}catch(_:android.content.pm.PackageManager.NameNotFoundException){}}
            val tun=own(builder.establish()?:error("VPN interface not established"))
            // Duplicate while the owner is protected by the lock.
            ParcelFileDescriptor.dup(tun.fileDescriptor)
        }
        // Native-side descriptors are not in the asynchronous resource list:
        // the worker alone closes them, after synchronous JNI returns.
        nativeTun.use{
            check(!stopping)
            ShieldState.status.value="Bonding lab active"
            ShieldState.log("Bonding lab: authenticated Wi-Fi and mobile TLS lanes, private route only")
            val wifiWeight=(cm.getNetworkCapabilities(links.first)?.linkUpstreamBandwidthKbps?:1).coerceAtLeast(1)
            val mobileWeight=(cm.getNetworkCapabilities(links.second)?.linkUpstreamBandwidthKbps?:1).coerceAtLeast(1)
            val reporter=scope.launch{
                var previous=BondingLabTraffic()
                var ticks=0
                while(isActive&&!stopping){
                    val current=counters.snapshot()
                    ShieldState.bondingLabTraffic.value=current
                    if(++ticks%10==0&&current!=previous){
                        ShieldState.log("Bonding TLS stream bytes: wifi up="+current.wifiUp+" down="+current.wifiDown+" mobile up="+current.mobileUp+" down="+current.mobileDown)
                        previous=current
                    }
                    delay(1000)
                }
            }
            try{
                val result=NativeCore.runBonding(nativeTun.fd,a.fd,b.fd,wifiWeight,mobileWeight)
                if(!stopping)ShieldState.notice.value="Bonding lab transport ended ("+result+")."
            }finally{
                reporter.cancel()
                ShieldState.bondingLabTraffic.value=counters.snapshot()
            }
        }
        }}
    }
    private class SecureLane(val raw:Socket,val tls:SSLSocket):Closeable{
        private val closed=java.util.concurrent.atomic.AtomicBoolean(false)
        override fun close(){
            if(closed.compareAndSet(false,true)){
                runCatching{raw.close()}
                runCatching{tls.close()}
            }
        }
    }
    // Resolve using the intended physical network, never the default VPN DNS.
    // Retry transient reachability failures; authentication failure is terminal.
    private suspend fun connectAutomatically(network:Network,host:String,port:Int,context:SSLContext):SecureLane{
        var attempt=0
        while(true){
            currentCoroutineContext().ensureActive()
            check(!stopping)
            try{
                val addresses=network.getAllByName(host).filter(BondingConfig::usableAddress).distinct().take(4)
                if(addresses.isEmpty())throw java.net.UnknownHostException()
                var failure:java.io.IOException?=null
                for(address in addresses){
                    currentCoroutineContext().ensureActive()
                    check(!stopping)
                    try{return connect(network,address,host,port,context)}
                    catch(e:SSLException){throw e}
                    catch(e:java.io.IOException){failure=e}
                }
                throw failure?:java.io.IOException("relay unavailable")
            }catch(e:SSLException){throw e}
            catch(e:java.io.IOException){
                val backoff=BondingConfig.retryDelayMs(attempt++)?:throw e
                ShieldState.status.value="Connecting relay automatically"
                delay(backoff)
            }
        }
    }
    private fun connect(network:Network,address:InetAddress,host:String,port:Int,context:SSLContext):SecureLane{
        val raw=own(Socket())
        var secure:SecureLane?=null
        try{
        check(protect(raw))
        network.bindSocket(raw)
        raw.connect(InetSocketAddress(address,port),8_000)
        val socket=context.socketFactory.createSocket(raw,host,port,true) as SSLSocket
        val lane=own(SecureLane(raw,socket))
        secure=lane
        socket.soTimeout=8_000
        socket.enabledProtocols=socket.supportedProtocols.filter{it=="TLSv1.3"||it=="TLSv1.2"}.toTypedArray()
        socket.sslParameters=socket.sslParameters.apply{endpointIdentificationAlgorithm="HTTPS"}
        socket.startHandshake()
        check(socket.session.localCertificates?.isNotEmpty()==true)
        socket.soTimeout=0
        return lane
        }catch(e:Exception){
            runCatching{secure?.close()?:raw.close()}
            synchronized(lock){resources.remove(raw);secure?.let{resources.remove(it)}}
            throw e
        }
    }
    private fun bridge(lane:SecureLane,index:Int):ParcelFileDescriptor{
        val pair=ParcelFileDescriptor.createSocketPair()
        val native=pair[0]
        val bridge=try{own(pair[1])}catch(e:Exception){native.close();throw e}
        val tls=lane.tls
        // Stop uses shutdown to wake both directions even while duplicated file
        // descriptors are held by the stream readers and writers.
        val closed=java.util.concurrent.atomic.AtomicBoolean(false)
        val closeLane=Closeable{
            if(closed.compareAndSet(false,true)){
                runCatching{Os.shutdown(bridge.fileDescriptor,OsConstants.SHUT_RDWR)}
                lane.close()
                runCatching{bridge.close()}
            }
        }
        try{
            own(closeLane)
            scope.launch{
                try{ParcelFileDescriptor.AutoCloseInputStream(ParcelFileDescriptor.dup(bridge.fileDescriptor)).use{counters.transfer(index,true,it,tls.outputStream)}}
                catch(_:Exception){}finally{closeLane.close()}
            }
            scope.launch{
                try{ParcelFileDescriptor.AutoCloseOutputStream(ParcelFileDescriptor.dup(bridge.fileDescriptor)).use{counters.transfer(index,false,tls.inputStream,it)}}
                catch(_:Exception){}finally{closeLane.close()}
            }
            return native
        }catch(e:Exception){native.close();closeLane.close();throw e}
    }
    override fun onRevoke(){closeResources();job?.cancel();stopSelf();super.onRevoke()}
    override fun onDestroy(){
        closeResources();job?.cancel()
        if(job==null&&ownsState){ShieldState.bondingLabActive.value=false;ShieldState.status.value="Stopped"}
        scope.cancel()
        super.onDestroy()
    }
    private class ClientIdentity(private val alias:String,private val key:PrivateKey,private val chain:Array<X509Certificate>):X509ExtendedKeyManager(){
        override fun getClientAliases(keyType:String?,issuers:Array<out Principal>?):Array<String>?=if(keyType!=null&&keyType.startsWith(key.algorithm,true))arrayOf(alias) else null
        override fun chooseClientAlias(keyType:Array<out String>?,issuers:Array<out Principal>?,socket:Socket?):String?=if(keyType?.any{getClientAliases(it,issuers)!=null}==true)alias else null
        override fun getServerAliases(keyType:String?,issuers:Array<out Principal>?):Array<String>?=null
        override fun chooseServerAlias(keyType:String?,issuers:Array<out Principal>?,socket:Socket?):String?=null
        override fun getCertificateChain(requested:String?):Array<X509Certificate>?=if(requested==alias)chain.clone() else null
        override fun getPrivateKey(requested:String?):PrivateKey?=if(requested==alias)key else null
        override fun chooseEngineClientAlias(keyType:Array<out String>?,issuers:Array<out Principal>?,engine:SSLEngine?):String?=chooseClientAlias(keyType,issuers,null)
    }
}
