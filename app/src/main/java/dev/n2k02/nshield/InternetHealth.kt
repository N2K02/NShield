package dev.n2k02.nshield
import android.net.Network
import android.os.SystemClock
import java.net.URL
import javax.net.ssl.HttpsURLConnection

/** Fixed HTTPS checks, no browsing history, payload logging or redirects. */
internal object InternetHealth {
    private val urls=listOf("https://www.google.com/generate_204","https://connectivitycheck.gstatic.com/generate_204")
    fun probe(network:Network):Boolean = measure(network).reachable
    fun measure(network:Network):LinkHealth {
        val started=SystemClock.elapsedRealtime()
        for(url in urls){
            if(Thread.currentThread().isInterrupted)return LinkHealth(false,null)
            val c=runCatching{network.openConnection(URL(url)) as HttpsURLConnection}.getOrNull()?:continue
            try{
                c.instanceFollowRedirects=false;c.useCaches=false
                c.connectTimeout=2500;c.readTimeout=2500
                c.setRequestProperty("Connection","close")
                if(c.responseCode==204)return LinkHealth(true,(SystemClock.elapsedRealtime()-started).coerceAtLeast(1))
            }catch(_:Exception){}finally{runCatching{c.disconnect()}}
        }
        return LinkHealth(false,null)
    }
}
internal data class LinkHealth(val reachable:Boolean,val httpsMs:Long?)
