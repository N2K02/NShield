package dev.n2k02.nshield

/** Short-window estimate gives a recently busy app more influence, without
 * discarding its longer history. Values are relative planning weights only.
 * Android may aggregate or delay network statistics; never call these live rates. */
internal object DemandForecast {
    private fun add(a:Long,b:Long)=a+b.coerceIn(0,Long.MAX_VALUE-a)
    fun combine(daily:Map<Int,Long>,recent:Map<Int,Long>?,eligible:Set<Int>):Map<Int,Long>{
        return eligible.associateWith{uid->
            val day=(daily[uid]?:0L).coerceAtLeast(0)
            if(recent==null)day else {
                val now=(recent[uid]?:0L).coerceAtLeast(0)
                // Normalize 2 hours to 24 hours, give recent and daily evidence
                // comparable influence. Saturate before multiplication.
                val normalized=now.coerceAtMost(Long.MAX_VALUE/12)*12
                add(day/2,normalized/2)
            }
        }
    }
    /** A short window can be noisy or delayed. It changes the relative demand
     * distribution, not the total amount of forecast traffic. Preserve the
     * historical model when short-window accounting is empty or very sparse. */
    fun withShortWindow(history:Map<Int,Long>,short:Map<Int,Long>?,eligible:Set<Int>):Map<Int,Long>{
        val base=eligible.associateWith{(history[it]?:0L).coerceAtLeast(0)}
        if(short==null||eligible.isEmpty())return base
        val recent=eligible.associateWith{(short[it]?:0L).coerceAtLeast(0)}
        val shortTotal=recent.values.sumOf{it.toDouble()}
        if(shortTotal<262144.0)return base
        val historyTotal=base.values.sumOf{it.toDouble()}
        if(historyTotal<=0.0)return recent
        // Half the weight comes from recent relative demand; retain the
        // other half for applications that might become busy again.
        return eligible.associateWith{uid->
            val historical=base.getValue(uid).toDouble()*0.5
            val immediate=recent.getValue(uid).toDouble()/shortTotal*historyTotal*0.5
            (historical+immediate).coerceIn(0.0,Long.MAX_VALUE.toDouble()).toLong()
        }
    }
    fun mobileSharePermille(apps:List<RouteApp>):Int?{
        var total=0.0
        var mobile=0.0
        for(app in apps){
            val demand=app.recentBytes?.coerceAtLeast(0)?.toDouble()?:return null
            total+=demand
            if(app.preference!=RoutePreference.DEFAULT)mobile+=demand
        }
        return if(total>0)(1000*mobile/total).toInt().coerceIn(0,1000)else null
    }
}

internal data class DirectionalDemand(val download:Map<Int,Long>,val upload:Map<Int,Long>){
    fun totals():Map<Int,Long> = (download.keys+upload.keys).associateWith{uid->
        val rx=(download[uid]?:0L).coerceAtLeast(0)
        rx+(upload[uid]?:0L).coerceIn(0,Long.MAX_VALUE-rx)
    }
}
