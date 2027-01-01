package dev.n2k02.nshield
import android.app.AppOpsManager
import android.app.usage.NetworkStats
import android.app.usage.NetworkStatsManager
import android.content.Context
import android.net.ConnectivityManager
import android.os.Process

/** Optional user-granted historical traffic data, sampled once at Start. No live polling. */
internal object UsageDemand {
    fun allowed(c:Context):Boolean=runCatching{
        val ops=c.getSystemService(AppOpsManager::class.java)
        @Suppress("DEPRECATION")
        ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS,Process.myUid(),c.packageName)==AppOpsManager.MODE_ALLOWED
    }.getOrDefault(false)
    @Suppress("DEPRECATION")
    fun read(c:Context,eligible:Set<Int>):DirectionalDemand?{
        if(!allowed(c)||eligible.isEmpty())return null
        val manager=c.getSystemService(NetworkStatsManager::class.java)
        val end=System.currentTimeMillis()
        val daily=query(manager,eligible,end-24*60*60*1000L,end)?:return null
        val recent=query(manager,eligible,end-2*60*60*1000L,end)
        val result=DirectionalDemand(DemandForecast.combine(daily.download,recent?.download,eligible),
            DemandForecast.combine(daily.upload,recent?.upload,eligible))
        ShieldState.log("Demand forecast: eligible="+eligible.size+" dailyActive="+daily.totals().values.count{it>0}+" recentActive="+(recent?.totals()?.values?.count{it>0}?:-1)+" model="+if(recent!=null)"2h+24h" else "24h fallback")
        return result.takeIf{it.totals().values.any{n->n>0}}
    }
    @Suppress("DEPRECATION")
    private fun query(manager:NetworkStatsManager,eligible:Set<Int>,start:Long,end:Long):DirectionalDemand?{
        val down=mutableMapOf<Int,Long>();val up=mutableMapOf<Int,Long>()
        return runCatching{
            for(type in listOf(ConnectivityManager.TYPE_WIFI,ConnectivityManager.TYPE_MOBILE)){
                val stats=manager.querySummary(type,null,start,end)?:return null
                try{
                    val bucket=NetworkStats.Bucket()
                    var count=0
                    while(stats.hasNextBucket()&&count++<100_000){
                        if(!stats.getNextBucket(bucket))break
                        if(bucket.uid !in eligible)continue
                        val rx=down[bucket.uid]?:0L;val tx=up[bucket.uid]?:0L
                        down[bucket.uid]=rx+bucket.rxBytes.coerceIn(0,Long.MAX_VALUE-rx)
                        up[bucket.uid]=tx+bucket.txBytes.coerceIn(0,Long.MAX_VALUE-tx)
                    }
                    if(stats.hasNextBucket())return null
                }finally{stats.close()}
            }
            DirectionalDemand(down,up)
        }.getOrNull()
    }
}
internal enum class RoutePreference { MOBILE, DEFAULT, EXISTING_MOBILE }
internal data class RouteApp(val pkg:String,val preference:RoutePreference,val recentBytes:Long?)
internal data class RoutePlan(val mobile:Int,val defaultRoute:Int,val method:String,val settingsVerified:Boolean,val apps:List<RouteApp> = emptyList(),val ownedIdentities:Map<Int,String> = emptyMap())
internal object RouteAssignments{
    fun build(packages:Map<Int,String>,added:Set<Int>,existing:Set<Int>,usage:Map<Int,Long>?):List<RouteApp> =
        packages.map{(uid,pkg)->
            RouteApp(pkg,when(uid){in existing->RoutePreference.EXISTING_MOBILE;in added->RoutePreference.MOBILE;else->RoutePreference.DEFAULT},usage?.let{it[uid]?:0L})
        }.sortedBy{it.pkg}
}
internal data class LinkActivity(val label:String,val bothObserved:Boolean)
internal class LinkActivityMeter{
    private val wifiWindow=ArrayDeque<Pair<Long,Long>>()
    private val mobileWindow=ArrayDeque<Pair<Long,Long>>()
    private var lastWifi:Long?=null
    private var lastMobile:Long?=null
    fun sample(wifi:Long?,mobile:Long?,now:Long):LinkActivity{
        val w=lastWifi;val m=lastMobile
        fun observed(window:ArrayDeque<Pair<Long,Long>>,prev:Long?,next:Long?):Boolean{
            if(prev==null||next==null||next<prev)window.clear()
            else if(next>prev)window.addLast(now to (next-prev))
            while(window.isNotEmpty()&&(now-window.first().first>10_000||window.size>64))window.removeFirst()
            return window.sumOf{it.second.coerceAtMost(32768)}>=32768
        }
        val wa=observed(wifiWindow,w,wifi);val ma=observed(mobileWindow,m,mobile)
        lastWifi=wifi;lastMobile=mobile
        return LinkActivity(when{
            wifi==null||mobile==null->"Interface counters unavailable"
            wa&&ma->"Traffic observed on both links"
            wa->"Wi-Fi traffic observed"
            ma->"Mobile traffic observed"
            else->"Waiting for application traffic"
        },wa&&ma)
    }
}
