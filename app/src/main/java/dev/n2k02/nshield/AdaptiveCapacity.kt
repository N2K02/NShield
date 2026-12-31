package dev.n2k02.nshield

/** Planning weights, never traffic limits. Android estimates are not speed tests.
 * Prefer healthy Wi-Fi unless the mobile link has materially better evidence. */
internal object AdaptiveCapacity {
    data class Estimate(val wifi:Int,val mobile:Int)
    fun estimate(wifi:Int,mobile:Int,wifiMs:Long?,mobileMs:Long?):Estimate{
        val known=wifi>0&&mobile>0
        val w=if(known)wifi.toLong() else 1000L
        val m=if(known)mobile.toLong() else 1000L
        val wifiComparable=wifiMs==null||mobileMs==null||
            wifiMs.coerceIn(1,120000)<=2*mobileMs.coerceIn(1,120000)
        val adjusted=w*(if(wifiComparable)3L else 1L)
        // Rescale both values together if required; preserve their relative weight.
        val scale=maxOf(1L,(maxOf(adjusted,m)+Int.MAX_VALUE-1)/Int.MAX_VALUE)
        return Estimate((adjusted/scale).coerceAtLeast(1).toInt(),(m/scale).coerceAtLeast(1).toInt())
    }
}
