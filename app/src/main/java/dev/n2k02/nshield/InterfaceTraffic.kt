package dev.n2k02.nshield

/** Physical interface samples are device-wide and partial, not attributed to NShield.
 * Reset baseline on interface changes, counter reset or unsupported counters. */
internal data class InterfaceTraffic(val downMbps:Double,val upMbps:Double,val rxBytes:Long,val txBytes:Long)
internal data class InterfaceSample(val name:String,val rx:Long,val tx:Long,val at:Long){
    fun valid()=name.isNotBlank()&&rx>=0&&tx>=0&&at>=0
}
internal class InterfaceMeter {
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
        return InterfaceTraffic(TrafficMetrics.mbps(next.rx,p.rx,next.at-p.at),
            TrafficMetrics.mbps(next.tx,p.tx,next.at-p.at),rxTotal,txTotal)
    }
}
