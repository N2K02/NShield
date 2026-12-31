package dev.n2k02.nshield

import android.app.*
import android.content.Intent
import android.net.*
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.flow.update

/** Two explicitly separate modes: resolver-only or selected-app deny-all VPN. */
class DnsVpnService : VpnService() {
    companion object { private val sequence = AtomicLong(0) }
    private val running = AtomicBoolean(false)
    @Volatile private var tun: ParcelFileDescriptor? = null
    @Volatile private var request: HttpsURLConnection? = null
    @Volatile private var worker: Thread? = null
    private val cm get() = getSystemService(ConnectivityManager::class.java)
    private var session = 0L
    @Volatile private var secondary:SecondaryNetwork?=null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action != "start") { stopSelf(); return START_NOT_STICKY }
        if (!running.compareAndSet(false, true)) return START_NOT_STICKY
        try {
            check(NativeCore.available)
            val prefs=getSharedPreferences("shield", MODE_PRIVATE)
            val mode=if(prefs.getString("mode","DNS")=="APP_BLOCK") ProtectionMode.APP_BLOCK else ProtectionMode.DNS
            val excluded=prefs.getStringSet("excludedApps",Exclusions.DEFAULT)?.toSet()?:Exclusions.DEFAULT
            val selected=Exclusions.blocked(prefs.getStringSet("blockedApps",emptySet())?:emptySet(),excluded,packageName)
            val resolver=DnsCatalog.selected(prefs)
            val manager=getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(NotificationChannel("shield","Network protection",NotificationManager.IMPORTANCE_LOW))
            val stop=PendingIntent.getService(this,1,Intent(this,DnsVpnService::class.java).setAction("stop"),PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val description=if(mode==ProtectionMode.DNS) "DNS filtering only" else "Selected apps blocked"
            startForeground(1,Notification.Builder(this,"shield").setSmallIcon(R.drawable.ic_shield).setContentTitle("NShield").setContentText(description).addAction(Notification.Action.Builder(null,"Stop",stop).build()).setOngoing(true).build())
            val builder=Builder().setSession("NShield "+description).setMtu(1500).setBlocking(false)
                .addAddress("10.111.0.2",32).addAddress("fd11:1100::2",128)
            if(mode==ProtectionMode.DNS){
                builder.addRoute("10.111.0.53",32).addDnsServer("10.111.0.53")
                    .addRoute("fd11:1100::53",128).addDnsServer("fd11:1100::53")
                // Missing packages remain saved for reinstall, but only installed
                // names may be passed to the Android builder. Never enable allowBypass.
                for(app in Exclusions.excluded(excluded,packageName)) {
                    try { builder.addDisallowedApplication(app) }
                    catch(e:android.content.pm.PackageManager.NameNotFoundException) { if(app==packageName)throw e }
                }
            }else{
                check(selected.isNotEmpty()){"Select at least one app"}
                // Never establish with an empty allowed list: it would capture every app.
                for(app in selected) builder.addAllowedApplication(app)
                builder.addRoute("0.0.0.0",0).addRoute("::",0)
                    .addDnsServer("10.111.0.53").addDnsServer("fd11:1100::53")
            }
            val fd=builder.establish()?:error("VPN consent required")
            tun=fd
            if(mode==ProtectionMode.DNS) secondary=SecondaryNetwork(this,prefs.getBoolean("dnsCellularFailover",false))
            session=sequence.incrementAndGet()
            NativeCore.cacheReset(session)
            ShieldState.allowed.value=0;ShieldState.blocked.value=0;ShieldState.failed.value=0
            ShieldState.cached.value=0;ShieldState.dropped.value=0;ShieldState.wifiQueries.value=0;ShieldState.mobileQueries.value=0
            val rules=prefs.getString("rules",Rules.DEFAULT)?:Rules.DEFAULT
            ShieldState.status.value=if(mode==ProtectionMode.DNS) "DNS filtering active" else "Blocking "+selected.size+" selected apps"
            ShieldState.log(description+" established")
            worker=Thread({runTunnel(fd,mode,rules,resolver)},"NShield-TUN").also{it.start()}
        }catch(e:Exception){ShieldState.log("Start failed: "+e.javaClass.simpleName);stopSelf()}
        return START_NOT_STICKY
    }
    private fun runTunnel(fd:ParcelFileDescriptor,mode:ProtectionMode,rules:String,resolver:DnsEndpoint){
        try{
            val descriptor=fd.fileDescriptor
            val poll=StructPollfd().apply{this.fd=descriptor;events=OsConstants.POLLIN.toShort()}
            val buffer=ByteArray(1500)
            var previous:Network?=null
            var cacheSession=session
            while(running.get()){
                if(mode==ProtectionMode.DNS) {
                    secondary?.refresh(cm.activeNetwork)
                    ShieldState.links.value=secondary?.describe()?:"Secondary network off"
                }
                if(Os.poll(arrayOf(poll),500)==0)continue
                if(poll.revents.toInt() and (OsConstants.POLLERR or OsConstants.POLLHUP or OsConstants.POLLNVAL)!=0)break
                if(poll.revents.toInt() and OsConstants.POLLIN==0)continue
                val size=try{Os.read(descriptor,buffer,0,buffer.size)}catch(e:android.system.ErrnoException){if(e.errno==OsConstants.EAGAIN||e.errno==OsConstants.EINTR)continue else throw e}
                if(size<=0)break
                if(mode==ProtectionMode.APP_BLOCK){ShieldState.dropped.update{it+1};continue}
                val packet=buffer.copyOf(size)
                val question=NativeCore.query(packet)?:continue
                val network=cm.activeNetwork
                if(network!=previous){
                    cacheSession=sequence.incrementAndGet();NativeCore.cacheReset(cacheSession);previous=network
                }
                val caps=network?.let{cm.getNetworkCapabilities(it)}
                val validated=caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)==true && !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
                val answer=if(NativeCore.blocked(question,rules)){
                    ShieldState.blocked.update{it+1};NativeCore.error(question,3)
                }else{
                    val cached=if(validated) NativeCore.cacheGet(cacheSession,question,SystemClock.elapsedRealtime()) else null
                    var usedSecondary=false
                    val upstream=cached?:if(validated&&network!=null) {
                        val primary=resolve(question,network,resolver)
                        if(primary!=null) {
                            val transport=cm.getNetworkCapabilities(network)
                            if(transport?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)==true)ShieldState.wifiQueries.update{it+1}
                            if(transport?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)==true)ShieldState.mobileQueries.update{it+1}
                            primary
                        } else {
                            val alternate=if(running.get()&&cm.activeNetwork==network)secondary?.reserveFailover(network)else null
                            if(alternate!=null) {
                                val response=resolve(question,alternate,resolver,true)
                                if(response!=null){usedSecondary=true;ShieldState.mobileQueries.update{it+1}}
                                response
                            }else null
                        }
                    } else null
                    if(!running.get())break
                    if(upstream!=null&&cm.activeNetwork==network&&NativeCore.reply(packet,upstream)!=null){
                        if(cached!=null)ShieldState.cached.update{it+1}
                        else if(!usedSecondary) NativeCore.cachePut(cacheSession,question,upstream,SystemClock.elapsedRealtime())
                        ShieldState.allowed.update{it+1};upstream
                    }else{ShieldState.failed.update{it+1};NativeCore.error(question,2)}
                }
                if(!running.get())break
                if(answer!=null) NativeCore.reply(packet,answer)?.let{
                    try{Os.write(descriptor,it,0,it.size)}catch(e:android.system.ErrnoException){if(e.errno!=OsConstants.EAGAIN&&e.errno!=OsConstants.EINTR)throw e}
                }
            }
        }catch(e:Exception){if(running.get())ShieldState.log("Network worker stopped: "+e.javaClass.simpleName)}
        finally{if(running.get())stopSelf()}
    }
    private fun resolve(question:ByteArray,network:Network,resolver:DnsEndpoint,alternate:Boolean=false):ByteArray?{
        val connection=try{network.openConnection(URL(resolver.endpoint)) as HttpsURLConnection}catch(_:Exception){return null}
        request=connection
        return try{
            if(!running.get()||(alternate&&secondary?.usable(network)!=true))return null
            connection.instanceFollowRedirects=false
            connection.connectTimeout=3000;connection.readTimeout=3000
            connection.requestMethod="POST";connection.doOutput=true
            connection.setRequestProperty("Content-Type","application/dns-message")
            connection.setRequestProperty("Accept","application/dns-message")
            connection.setFixedLengthStreamingMode(question.size)
            connection.outputStream.use{it.write(question)}
            if(connection.responseCode !in 200..299||!connection.contentType.orEmpty().substringBefore(';').trim().equals("application/dns-message",true))return null
            val body=connection.inputStream.use{input->
                val out=java.io.ByteArrayOutputStream();val b=ByteArray(1024)
                while(true){val n=input.read(b);if(n==-1)break;if(out.size()+n>4096||!running.get())return null;out.write(b,0,n)}
                out.toByteArray()
            }
            if(alternate){if(secondary?.usable(network)==true)body else null}else if(cm.activeNetwork!=network)null else body
        }catch(_:Exception){null}finally{connection.disconnect();request=null}
    }
    override fun onRevoke(){stopSelf();super.onRevoke()}
    override fun onDestroy(){
        running.set(false);secondary?.close();secondary=null
        ShieldState.status.value="Stopping protection"
        val connection=request;request=null
        try{tun?.close()}catch(_:Exception){}
        tun=null;worker?.interrupt();worker=null
        // HttpsURLConnection.disconnect can wait on a blocked read. Never do it on the UI thread.
        if(connection!=null)Thread({runCatching{connection.disconnect()}},"NShield-dns-stop").start()
        NativeCore.cacheReset(sequence.incrementAndGet())
        ShieldState.status.value="Stopped";ShieldState.log("VPN stopped")
        stopForeground(STOP_FOREGROUND_REMOVE);super.onDestroy()
    }
}
