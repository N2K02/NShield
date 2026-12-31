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
