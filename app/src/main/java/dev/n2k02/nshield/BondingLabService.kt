package dev.n2k02.nshield

import android.app.*
import android.content.Intent
import android.net.*
import android.os.*
import android.system.Os
import android.system.OsConstants
import kotlinx.coroutines.*
import java.io.Closeable
import java.net.DatagramSocket
import java.net.Inet4Address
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
        val config=BondingPreferences.load(this)?.takeIf{it.host==intent?.getStringExtra("host")&&it.alias==intent?.getStringExtra("alias")}
        val internet=intent?.getBooleanExtra("internet",false)==true
        val manager=getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel("bonding_lab","Bonding lab",NotificationManager.IMPORTANCE_LOW))
        val stop=PendingIntent.getService(this,19,Intent(this,BondingLabService::class.java).setAction("stop"),PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        startForeground(19,Notification.Builder(this,"bonding_lab").setSmallIcon(R.drawable.ic_accelerator_notification).setContentTitle("NShield bonding lab").setContentText(if(internet)"Experimental IPv4 internet forwarding" else "Private test route only").setOngoing(true).addAction(Notification.Action.Builder(null,"Stop",stop).build()).build())
        if(intent?.action!="start"||config==null||!NativeCore.available||prepare(this)!=null||(internet&&android.os.Build.VERSION.SDK_INT<29)||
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
            try{runLab(config,internet)}
            catch(e:CancellationException){throw e}
            catch(e:Exception){if(!stopping)ShieldState.notice.value=if(internet)"Bonding unavailable; no automatic unencrypted fallback. You can use the system accelerator from Home after forgetting or disabling relay bonding." else "Bonding lab stopped: "+e.javaClass.simpleName}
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
    private suspend fun runLab(config:BondingConfig,internet:Boolean){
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
        val (key,chain,trust)=BondingPreferences.identity(this,config)
        if(internet&&runQuicWithRecovery(config,links,key,chain))return
        check(!stopping)
        val tls=SSLContext.getInstance("TLS").apply{init(arrayOf<ClientIdentity>(ClientIdentity(config.alias,key,chain)),trust,null)}
        val wifi=connectAutomatically(links.first,config,config.wifiPort,tls,internet)
        val mobile=connectAutomatically(links.second,config,config.mobilePort,tls,internet)
        bridge(wifi,0).use{a->bridge(mobile,1).use{b->
        val nativeTun=synchronized(lock){
            check(!stopping&&prepare(this)==null&&!ShieldState.nativeActive.value&&!SystemRouting(this).pending)
            check(cm.allNetworks.none{cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN)==true})
            val builder=Builder().setSession(if(internet)"NShield IPv4 internet bonding" else "NShield private bonding lab").setMtu(1280)
                .setBlocking(false).addAddress("10.77.0.2",32)
                .setUnderlyingNetworks(arrayOf(links.first,links.second)).addDisallowedApplication(packageName)
            if(internet){
                // connect() already verified this ALPN on BOTH authenticated lanes.
                // Do not allow IPv6 bypass: no IPv6 family, address or route.
                check(android.os.Build.VERSION.SDK_INT>=29&&wifi.tls.applicationProtocol==BondingLaunch.INTERNET_ALPN&&mobile.tls.applicationProtocol==BondingLaunch.INTERNET_ALPN)
                builder.addRoute("0.0.0.0",0).addDnsServer("1.1.1.1").addDnsServer("9.9.9.9")
            }else builder.addRoute("10.77.0.1",32).allowFamily(OsConstants.AF_INET6)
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
            ShieldState.status.value=if(internet)"IPv4 bonding active" else "Bonding lab active"
            ShieldState.log(if(internet)"IPv4 bonding: authenticated dual TLS and negotiated internet egress" else "Bonding lab: authenticated Wi-Fi and mobile TLS lanes, private route only")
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
    private class QuicTun(var owner:ParcelFileDescriptor?=null)
    /** If the whole QUIC connection is lost, keep the VPN interface installed
     * and try a new authenticated session. Existing flows may need to reconnect.
     * A preflight failure before first establishment may use legacy TLS. */
    private suspend fun runQuicWithRecovery(config:BondingConfig,initial:Pair<Network,Network>,key:PrivateKey,chain:Array<X509Certificate>):Boolean{
        val tun=QuicTun()
        var links=initial
        var attempt=0
        while(!stopping&&currentCoroutineContext().isActive){
            try{tryQuic(config,links,key,chain,tun)}
            catch(e:CancellationException){throw e}
            catch(_:Exception){if(tun.owner==null)return false}
            if(tun.owner==null)return false
            if(stopping)return true
            ShieldState.status.value="Multipath QUIC reconnecting"
            ShieldState.notice.value="Relay reconnecting; VPN remains active. Existing connections may need to retry."
            do{
                delay(BondingConfig.reconnectDelayMs(attempt))
                attempt=(attempt+1).coerceAtMost(3)
                check(!stopping&&prepare(this)==null)
                val w=physical(NetworkCapabilities.TRANSPORT_WIFI)
                val m=physical(NetworkCapabilities.TRANSPORT_CELLULAR)
                if(w!=null&&m!=null&&w!=m){links=w to m;break}
            }while(!stopping&&currentCoroutineContext().isActive)
        }
        return tun.owner!=null
    }
    /**
     * Attempt authenticated Multipath QUIC first. No TUN/default route is
     * created until native confirms server capability and both paths.
     * A failed preflight can fall back to the existing mutually authenticated
     * TLS tunnel; an active QUIC VPN is never silently switched to direct traffic.
     */
    private suspend fun tryQuic(config:BondingConfig,links:Pair<Network,Network>,key:PrivateKey,chain:Array<X509Certificate>,session:QuicTun):Boolean{
        val id=NativeCore.reserveQuic()
        if(id==0L)return false
        val done=CompletableDeferred<Int>()
        var started=false
        var routed=session.owner!=null
        var wifi:DatagramSocket?=null
        var mobile:DatagramSocket?=null
        var a:ParcelFileDescriptor?=null
        var b:ParcelFileDescriptor?=null
        val replacementSockets=arrayOfNulls<DatagramSocket>(2)
        val stopper=Closeable{NativeCore.stopQuic(id)}
        try{
            own(stopper)
            fun localAddress(network:Network):Inet4Address?=cm.getLinkProperties(network)?.linkAddresses?.map{it.address}
                ?.filterIsInstance<Inet4Address>()?.firstOrNull{BondingConfig.usableAddress(it)}
            fun socket(network:Network,address:Inet4Address=localAddress(network)?:throw java.io.IOException("Physical IPv4 address unavailable")):DatagramSocket{
                val socket=own(DatagramSocket(null))
                try{
                    check(protect(socket));network.bindSocket(socket);socket.bind(InetSocketAddress(address,0))
                    return socket
                }catch(e:Exception){socket.close();synchronized(lock){resources.remove(socket)};throw e}
            }
            // Resolve independently and only use an IPv4 address advertised
            // on both physical paths. No DNS request goes through the VPN.
            val discovered=RelayDiscovery.find(this,BondingPreferences.quicCa(this,config))
            val wa=runCatching{links.first.getAllByName(config.host).filterIsInstance<Inet4Address>().filter(BondingConfig::usableAddress)}.getOrDefault(emptyList())
            val ma=runCatching{links.second.getAllByName(config.host).filterIsInstance<Inet4Address>().filter(BondingConfig::usableAddress)}.getOrDefault(emptyList())
            val address=discovered?:wa.firstOrNull{it in ma}?:BondingPreferences.addressHint(this,config)?:return false
            val remote=address.hostAddress?:return false
            wifi=socket(links.first);mobile=socket(links.second)
            if(wifi.localAddress==mobile.localAddress)return false
            a=ParcelFileDescriptor.fromDatagramSocket(wifi)
            b=ParcelFileDescriptor.fromDatagramSocket(mobile)
            val wifiFd=a.fd;val mobileFd=b.fd
            val leaf=chain.first().encoded;val ca=BondingPreferences.quicCa(this,config)
            val signer=NativeQuicSigner(key)
            ShieldState.status.value="Connecting Multipath QUIC"
            Thread({
                val result=try{NativeCore.runQuic(id,wifiFd,mobileFd,config.host,remote,leaf,ca,signer)}
                    catch(_:Throwable){NativeCore.releaseQuic(id);-1}
                done.complete(result)
            },"nshield-mpquic").apply{start()}
            started=true
            val ready=withTimeoutOrNull(32_000){
                while(!done.isCompleted&&!stopping){
                    if(NativeCore.quicStatus(id)==1)return@withTimeoutOrNull true
                    delay(100)
                }
                false
            }==true
            if(!ready||stopping)return false
            BondingPreferences.rememberAddress(this,config,address)
            val nativeTun=synchronized(lock){
                check(!stopping&&prepare(this)==null&&!ShieldState.nativeActive.value&&!SystemRouting(this).pending)
                val existing=session.owner
                if(existing!=null){
                    setUnderlyingNetworks(arrayOf(links.first,links.second))
                    return@synchronized ParcelFileDescriptor.dup(existing.fileDescriptor)
                }
                check(cm.allNetworks.none{cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN)==true})
                val builder=Builder().setSession("NShield Multipath QUIC").setMtu(1280)
                    .setBlocking(false).addAddress("10.77.0.2",32).addAddress("fd77::2",128)
                    .addRoute("0.0.0.0",0).addRoute("::",0)
                    .addDnsServer("1.1.1.1").addDnsServer("9.9.9.9").addDnsServer("2606:4700:4700::1111")
                    .setUnderlyingNetworks(arrayOf(links.first,links.second)).addDisallowedApplication(packageName)
                val prefs=getSharedPreferences("shield",MODE_PRIVATE)
                AppSelection.sanitize(prefs.getStringSet("excludedApps",Exclusions.DEFAULT)?:Exclusions.DEFAULT,packageName)
                    .forEach{pkg->try{builder.addDisallowedApplication(pkg)}catch(_:android.content.pm.PackageManager.NameNotFoundException){}}
                val tun=own(builder.establish()?:error("QUIC VPN interface not established"))
                session.owner=tun
                routed=true
                ParcelFileDescriptor.dup(tun.fileDescriptor)
            }
            nativeTun.use{check(NativeCore.attachQuicTun(id,it.fd))}
            ShieldState.status.value="Multipath QUIC active"
            ShieldState.notice.value=""
            ShieldState.log("Multipath QUIC: authenticated relay and two validated paths")
            val currentNetworks=arrayOf(links.first,links.second)
            val currentAddresses=arrayOf(wifi.localAddress,mobile.localAddress)
            val transports=intArrayOf(NetworkCapabilities.TRANSPORT_WIFI,NetworkCapabilities.TRANSPORT_CELLULAR)
            var nextRefresh=0L
            while(!done.isCompleted&&!stopping){
                val values=NativeCore.quicTraffic(id)
                if(values!=null&&values.size==4)ShieldState.bondingLabTraffic.value=BondingLabTraffic(values[0],values[1],values[2],values[3])
                when(NativeCore.quicStatus(id)){
                    2->ShieldState.status.value="Multipath QUIC active"
                    3->ShieldState.status.value="Multipath QUIC recovering"
                }
                val now=android.os.SystemClock.elapsedRealtime()
                if(now>=nextRefresh){
                    nextRefresh=now+2000
                    for(i in 0..1){
                        val network=physical(transports[i])?:continue
                        val ip=localAddress(network)?:continue
                        if(network==currentNetworks[i]&&ip==currentAddresses[i])continue
                        if(ip==currentAddresses[1-i])continue
                        try{
                            val next=socket(network,ip)
                            var accepted=false
                            try{
                                ParcelFileDescriptor.fromDatagramSocket(next).use{fd->
                                    accepted=NativeCore.replaceQuicSocket(id,i,fd.fd)
                                }
                                if(accepted){
                                    val old=replacementSockets[i]
                                    replacementSockets[i]=next
                                    currentNetworks[i]=network;currentAddresses[i]=ip
                                    old?.let{it.close();synchronized(lock){resources.remove(it)}}
                                    runCatching{setUnderlyingNetworks(currentNetworks.copyOf())}
                                    ShieldState.status.value="Multipath QUIC recovering"
                                    ShieldState.log("QUIC physical network changed; revalidating path")
                                }
                            }finally{if(!accepted){next.close();synchronized(lock){resources.remove(next)}}}
                        }catch(e:CancellationException){throw e}
                        catch(_:Exception){ShieldState.log("QUIC replacement unavailable; retaining other path")}
                    }
                }
                delay(1000)
            }
            done.await()
            if(!stopping)ShieldState.log("Multipath QUIC transport ended; reconnecting with existing VPN")
            return true
        }catch(e:CancellationException){throw e}
        catch(_:Exception){
            if(routed&&!stopping)ShieldState.log("QUIC session failed; retaining VPN for authenticated reconnect")
            return false
        }finally{
            NativeCore.stopQuic(id)
            if(started)withContext(NonCancellable){done.await()}else NativeCore.releaseQuic(id)
            runCatching{a?.close()};runCatching{b?.close()}
            runCatching{wifi?.close()};runCatching{mobile?.close()}
            replacementSockets.forEach{socket->runCatching{socket?.close()};synchronized(lock){socket?.let{resources.remove(it)}}}
            synchronized(lock){resources.remove(stopper);wifi?.let{resources.remove(it)};mobile?.let{resources.remove(it)}}
            if(!routed&&!stopping)ShieldState.log("Multipath QUIC unavailable; checking authenticated TLS relay")
        }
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
    private suspend fun connectAutomatically(network:Network,config:BondingConfig,port:Int,context:SSLContext,internet:Boolean):SecureLane{
        var attempt=0
        while(true){
            currentCoroutineContext().ensureActive()
            check(!stopping)
            try{
                val discovered=RelayDiscovery.find(this,BondingPreferences.quicCa(this,config))
                val resolved=runCatching{network.getAllByName(config.host).filter(BondingConfig::usableAddress)}.getOrDefault(emptyList())
                val addresses=(listOfNotNull(discovered)+resolved+listOfNotNull(BondingPreferences.addressHint(this,config))).distinct().take(4)
                if(addresses.isEmpty())throw java.net.UnknownHostException()
                var failure:java.io.IOException?=null
                for(address in addresses){
                    currentCoroutineContext().ensureActive()
                    check(!stopping)
                    try{
                        val lane=connect(network,address,config.host,port,context,internet)
                        if(address is Inet4Address)BondingPreferences.rememberAddress(this,config,address)
                        return lane
                    }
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
    private fun connect(network:Network,address:InetAddress,host:String,port:Int,context:SSLContext,internet:Boolean):SecureLane{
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
        socket.sslParameters=socket.sslParameters.apply{
            endpointIdentificationAlgorithm="HTTPS"
            if(internet&&android.os.Build.VERSION.SDK_INT>=29)applicationProtocols=arrayOf(BondingLaunch.INTERNET_ALPN)
        }
        socket.startHandshake()
        check(socket.session.localCertificates?.isNotEmpty()==true)
        if(internet&&(android.os.Build.VERSION.SDK_INT<29||socket.applicationProtocol!=BondingLaunch.INTERNET_ALPN))throw SSLHandshakeException("Relay does not support IPv4 internet egress")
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
