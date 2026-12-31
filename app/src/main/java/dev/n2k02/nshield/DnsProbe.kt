package dev.n2k02.nshield

import android.os.SystemClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.URL
import javax.net.ssl.HttpsURLConnection

/** Explicit, fixed example.com A query. Uses platform certificate validation,
 * bounded responses, no redirects, and the same Rust question validation. */
internal object DnsProbe {
    internal fun question()=byteArrayOf(0,0,1,0,0,1,0,0,0,0,0,0,7,101,120,97,109,112,108,101,3,99,111,109,0,0,1,0,1)
    internal fun result(query:ByteArray,answer:ByteArray):Boolean =
        answer.size in 12..4096 && NativeCore.available && NativeCore.matchesDns(query,answer) &&
            (answer[2].toInt() and 2)==0 && (answer[3].toInt() and 15)==0 &&
            (answer[6].toInt()!=0||answer[7].toInt()!=0)
    suspend fun test(endpoint:DnsEndpoint):String=withContext(Dispatchers.IO){
        if(!NativeCore.available)return@withContext "Native DNS validator unavailable"
        val url=DnsCatalog.validUrl(endpoint.endpoint)?:return@withContext "Invalid HTTPS endpoint"
        val started=SystemClock.elapsedRealtime()
        val connection=try{URL(url).openConnection() as HttpsURLConnection}catch(_:Exception){return@withContext "Could not open HTTPS endpoint"}
        try{
            val q=question()
            connection.instanceFollowRedirects=false
            connection.connectTimeout=3000;connection.readTimeout=3000
            connection.requestMethod="POST";connection.doOutput=true
            connection.setRequestProperty("Content-Type","application/dns-message")
            connection.setRequestProperty("Accept","application/dns-message")
            connection.setFixedLengthStreamingMode(q.size)
            connection.outputStream.use{it.write(q)}
            if(connection.responseCode !in 200..299)return@withContext "HTTP "+connection.responseCode
            if(!connection.contentType.orEmpty().substringBefore(';').trim().equals("application/dns-message",true))return@withContext "Endpoint did not return DNS wire format"
            val data=connection.inputStream.use{input->
                val out=java.io.ByteArrayOutputStream()
                val buffer=ByteArray(1024)
                while(true){
                    if(SystemClock.elapsedRealtime()-started>8000)return@withContext "DNS test timed out"
                    val n=input.read(buffer);if(n<0)break
                    if(out.size()+n>4096)return@withContext "DNS response too large"
                    out.write(buffer,0,n)
                }
                out.toByteArray()
            }
            if(result(q,data))"DNS response received • "+(SystemClock.elapsedRealtime()-started)+" ms"
            else "Invalid or unsuccessful DNS response"
        }catch(_:javax.net.ssl.SSLException){"TLS verification failed"}
        catch(_:java.net.SocketTimeoutException){"DNS test timed out"}
        catch(_:Exception){"Could not reach DNS endpoint"}
        finally{connection.disconnect()}
    }
}
