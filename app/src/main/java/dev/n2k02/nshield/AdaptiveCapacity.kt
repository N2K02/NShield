package dev.n2k02.nshield

/** Capacity ratios are planning hints, not speed caps. No fixed Wi-Fi multiplier
 * when both Android link estimates are known. Unknown links use conservative defaults. */
internal object AdaptiveCapacity {
    data class Estimate(val wifi:Int,val mobile:Int)
    fun estimate(wifi:Int,mobile:Int,wifiMs:Long?,mobileMs:Long?):Estimate{
        val w=if(wifi>0)wifi else if(mobile>0)mobile else 1000
        val m=if(mobile>0)mobile else (w/3).coerceAtLeast(1)
        // HTTPS response time includes DNS/TLS/server latency and is not throughput.
        // Keep this parameter for the existing caller contract, not capacity scaling.
        return Estimate(w,m)
    }
}
