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
    fun waitingMs(interactive:Boolean)=if(interactive)1000L else 3000L
    fun memoryMs(interactive:Boolean)=if(interactive)120_000L else 300_000L
}

/** Aggregate only validated paired sample intervals, never interpolate gaps.
 * Counters are device-wide, not a measure of app policy or bonded throughput. */
internal data class TrafficAuditTotals(
    val durationMs:Long=0,
    val wifiRx:Long=0,val wifiTx:Long=0,val mobileRx:Long=0,val mobileTx:Long=0
)
internal class TrafficAuditWindow {
    private var totals=TrafficAuditTotals()
    private fun add(a:Long,b:Long)=a+b.coerceIn(0,Long.MAX_VALUE-a)
    fun record(paired:PairedTraffic?) {
        if(paired==null||paired.elapsedMs !in 500..5000||
            paired.wifi.rx<0||paired.wifi.tx<0||paired.mobile.rx<0||paired.mobile.tx<0)return
        totals=TrafficAuditTotals(
            add(totals.durationMs,paired.elapsedMs),
            add(totals.wifiRx,paired.wifi.rx),add(totals.wifiTx,paired.wifi.tx),
            add(totals.mobileRx,paired.mobile.rx),add(totals.mobileTx,paired.mobile.tx))
    }
    fun take():TrafficAuditTotals=totals.also{totals=TrafficAuditTotals()}
}
