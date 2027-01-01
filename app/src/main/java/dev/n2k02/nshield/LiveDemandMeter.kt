package dev.n2k02.nshield

/** Two consecutive fixed-anchor usage snapshots. Counters can be delayed:
 * protect every UID with traffic in the latest interval and use the prior
 * interval as demand evidence for applications now apparently idle. */
internal data class LiveDemand(val predicted:DirectionalDemand,val busy:Set<Int>)
internal class LiveDemandMeter{
    private var last:DirectionalDemand?=null
    private var previous:DirectionalDemand?=null
    private var identities:Map<Int,String>?=null
    fun reset(){last=null;previous=null;identities=null}
    fun sample(snapshot:DirectionalDemand?,apps:Map<Int,String>):LiveDemand?{
        if(identities!=apps){reset();identities=apps.toMap()}
        return sample(snapshot,apps.keys)
    }
    fun sample(snapshot:DirectionalDemand?,ids:Set<Int>):LiveDemand?{
        if(snapshot==null||ids.isEmpty()){reset();return null}
        val old=last;last=snapshot
        if(old==null)return null
        fun delta(a:Map<Int,Long>,b:Map<Int,Long>):Map<Int,Long>?{
            val out=mutableMapOf<Int,Long>()
            for(uid in ids){
                val n=a[uid]?:0;val p=b[uid]?:0
                if(n<0||p<0||n<p)return null
                out[uid]=n-p
            }
            return out
        }
        val rx=delta(snapshot.download,old.download);val tx=delta(snapshot.upload,old.upload)
        if(rx==null||tx==null){previous=null;return null}
        val latest=DirectionalDemand(rx,tx)
        val prior=previous;previous=latest
        if(prior==null)return null
        val totals=latest.totals()
        // No newly accounted traffic is ambiguous, not proof of inactivity.
        if(totals.values.none{it>0})return null
        val predicted=DirectionalDemand(ids.associateWith{maxOf(rx[it]?:0,prior.download[it]?:0)},
            ids.associateWith{maxOf(tx[it]?:0,prior.upload[it]?:0)})
        return LiveDemand(predicted,totals.filterValues{it>0}.keys)
    }
}
internal enum class LiveResult{UNCHANGED,APPLIED,UNSAFE}
