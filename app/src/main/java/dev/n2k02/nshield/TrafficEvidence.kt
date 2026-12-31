package dev.n2k02.nshield

/** Same paired observation interval; no claim of simultaneous packets or speed gain. */
internal data class TrafficDelta(val rx:Long,val tx:Long){
    val total get()=rx+tx.coerceAtMost(Long.MAX_VALUE-rx)
}
internal data class PairedTraffic(val elapsedMs:Long,val wifi:TrafficDelta,val mobile:TrafficDelta){
    val bothObserved get()=wifi.total>=4096&&mobile.total>=4096
    val downMbps get()=(wifi.rx.toDouble()+mobile.rx.toDouble())*8/elapsedMs/1000
    val upMbps get()=(wifi.tx.toDouble()+mobile.tx.toDouble())*8/elapsedMs/1000
}
internal class TrafficEvidence{
    private var previous:Pair<InterfaceSample,InterfaceSample>?=null
    fun sample(w:InterfaceSample?,m:InterfaceSample?):PairedTraffic?{
        if(w==null||m==null||!w.valid()||!m.valid()||w.name==m.name||kotlin.math.abs(w.at-m.at)>250){previous=null;return null}
        val p=previous;previous=w to m
        if(p==null)return null
        val elapsed=w.at-p.first.at
        if(elapsed !in 500..5000||m.at<=p.second.at||kotlin.math.abs((m.at-p.second.at)-elapsed)>250)return null
        fun delta(n:InterfaceSample,o:InterfaceSample):TrafficDelta? =
            if(n.name!=o.name||n.rx<o.rx||n.tx<o.tx)null else TrafficDelta(n.rx-o.rx,n.tx-o.tx)
        return PairedTraffic(elapsed,delta(w,p.first)?:return null,delta(m,p.second)?:return null)
    }
}
internal object SamplingPolicy{
    fun delayMs(interactive:Boolean,recovering:Boolean)=if(recovering||interactive)1000L else 3000L
    fun probeMs(interactive:Boolean,failed:Boolean)=if(failed)3000L else if(interactive)60_000L else 120_000L
    fun memoryMs(interactive:Boolean)=if(interactive)120_000L else 300_000L
}
