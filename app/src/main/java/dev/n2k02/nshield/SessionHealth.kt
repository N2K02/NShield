package dev.n2k02.nshield
internal class SessionHealth(private val graceMs:Long=15_000){
    private var unhealthySince:Long?=null
    fun expired(healthy:Boolean,now:Long):Boolean{
        if(healthy){unhealthySince=null;return false}
        val since=unhealthySince
        if(since==null||now<since){unhealthySince=now;return false}
        return now-since>=graceMs
    }
}

// Retry only network-related interruptions. Authorization, policy ownership,
// UID reuse and restore failures must terminate rather than overwrite state.
internal object RecoveryPolicy{
    fun delayMs(attempt:Int):Long=when(attempt.coerceAtLeast(0)){0->2000L;1->5000L;2->10000L;else->30000L}
    fun mayRetry(networkFailure:Boolean,restored:Boolean,authorized:Boolean,active:Boolean)=
        networkFailure&&restored&&authorized&&active
}
