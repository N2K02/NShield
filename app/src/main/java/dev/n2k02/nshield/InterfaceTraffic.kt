package dev.n2k02.nshield

/** Physical interface samples are device-wide and partial, not attributed to NShield.
 * Reset baseline on interface changes, counter reset or unsupported counters. */
internal data class InterfaceTraffic(val downMbps:Double,val upMbps:Double,val rxBytes:Long,val txBytes:Long){val totalBytes:Long get()=rxBytes+txBytes.coerceAtMost(Long.MAX_VALUE-rxBytes)}
internal data class InterfaceSample(val name:String,val rx:Long,val tx:Long,val at:Long){
    fun valid()=name.isNotBlank()&&rx>=0&&tx>=0&&at>=0
}
internal class InterfaceMeter(private val rate:(InterfaceSample,InterfaceSample)->DoubleArray?={n,p->
    if(NativeCore.available)NativeCore.rate(n.rx,n.tx,n.at,p.rx,p.tx,p.at,false)else null
}) {
    private var previous:InterfaceSample?=null
    private var rxTotal=0L
    private var txTotal=0L
    fun sample(next:InterfaceSample?):InterfaceTraffic? {
        if(next==null||!next.valid()){previous=null;return null}
        val p=previous;previous=next
        if(p==null||p.name!=next.name||p.rx>next.rx||p.tx>next.tx||p.at>=next.at)
            return InterfaceTraffic(0.0,0.0,rxTotal,txTotal)
        val rx=next.rx-p.rx;val tx=next.tx-p.tx
        rxTotal+=rx.coerceAtMost(Long.MAX_VALUE-rxTotal)
        txTotal+=tx.coerceAtMost(Long.MAX_VALUE-txTotal)
        val shared=rate(next,p)?.takeIf{it.size==2&&it.all{v->v.isFinite()&&v>=0.0}}
        return InterfaceTraffic(shared?.get(0)?.div(1e6)?:TrafficMetrics.mbps(next.rx,p.rx,next.at-p.at),
            shared?.get(1)?.div(1e6)?:TrafficMetrics.mbps(next.tx,p.tx,next.at-p.at),rxTotal,txTotal)
    }
}
