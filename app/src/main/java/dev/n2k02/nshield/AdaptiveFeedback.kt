package dev.n2k02.nshield
import android.content.Context

internal data class FeedbackWindow(val wifi:Long,val mobile:Long,val intervals:Int)
internal class FeedbackMeter{
    private var wifi=0L
    private var mobile=0L
    private var count=0
    fun sample(p:PairedTraffic?,verified:Boolean):FeedbackWindow?{
        if(!verified||p==null){reset();return null}
        wifi+=p.wifi.total.coerceAtMost(Long.MAX_VALUE-wifi)
        mobile+=p.mobile.total.coerceAtMost(Long.MAX_VALUE-mobile)
        count++
        if(count<30)return null
        return FeedbackWindow(wifi,mobile,count).also{reset()}
    }
    private fun reset(){wifi=0;mobile=0;count=0}
}
internal object FeedbackPolicy{
    fun reusable(savedAt:Long,now:Long,savedWifi:Int,savedMobile:Int,wifi:Int,mobile:Int):Boolean{
        if(savedAt<=0||now<savedAt||now-savedAt>6*60*60*1000L||minOf(savedWifi,savedMobile,wifi,mobile)<=0)return false
        fun similar(a:Int,b:Int)=a.toLong()*2>=b&&b.toLong()*2>=a
        return similar(savedWifi,wifi)&&similar(savedMobile,mobile)
    }
    fun boost(wifi:Int,percent:Int):Int=(wifi.toLong()*percent.coerceIn(100,125)/100).coerceIn(1,Int.MAX_VALUE.toLong()).toInt()
}
/** Store only coarse link estimates and a bounded policy hint, never app history or network IDs. */
internal class FeedbackStore(context:Context){
    private val prefs=context.getSharedPreferences("adaptive_feedback",Context.MODE_PRIVATE)
    fun weight(wifi:Int,mobile:Int,now:Long=System.currentTimeMillis()):Int{
        if(!FeedbackPolicy.reusable(prefs.getLong("at",0),now,prefs.getInt("wifi",0),prefs.getInt("mobile",0),wifi,mobile))return 100
        return prefs.getInt("weight",100).coerceIn(100,125)
    }
    fun record(wifi:Int,mobile:Int,weight:Int){
        prefs.edit().putLong("at",System.currentTimeMillis()).putInt("wifi",wifi).putInt("mobile",mobile).putInt("weight",weight.coerceIn(100,125)).apply()
    }
}
internal object MultipathCapability{
    fun status():String{
        val flag=runCatching{java.io.File("/proc/sys/net/mptcp/enabled").bufferedReader().use{it.readLine()?.trim()}}.getOrNull()
        val socket=try{
            val fd=android.system.Os.socket(android.system.OsConstants.AF_INET,android.system.OsConstants.SOCK_STREAM,262)
            try{"socket creation supported"}finally{runCatching{android.system.Os.close(fd)}}
        }catch(e:android.system.ErrnoException){"socket rejected errno="+e.errno}
        catch(_:Exception){"socket capability unknown"}
        return "kernel flag="+(flag?.takeIf{it=="0"||it=="1"}?:"unknown")+"; "+socket+"; subflows and endpoint unverified"
    }
}
