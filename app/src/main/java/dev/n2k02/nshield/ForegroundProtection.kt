package dev.n2k02.nshield

/** Conservative package-level foreground history. The most recent resumes
 * are protected even if a pause follows. A long-running resumed package
 * remains protected until a pause; incomplete or unordered evidence is
 * treated as unavailable. Only transient names are held, never logged. */
internal class ForegroundProtection(private val now:Long){
    private val resumed=mutableSetOf<String>()
    private val recent=mutableSetOf<String>()
    private var observed=false
    private var invalid=false
    private var lastAt=0L
    private fun valid(pkg:String?,at:Long):Boolean{
        if(pkg.isNullOrBlank()||at<lastAt||at>now||at<0){invalid=true;return false}
        lastAt=at;return true
    }
    fun resume(pkg:String?,at:Long){
        if(!valid(pkg,at))return
        val name=pkg!!;observed=true;resumed.add(name)
        if(now-at<=10*60_000L)recent.add(name)
    }
    fun pause(pkg:String?,at:Long){
        if(!valid(pkg,at))return
        resumed.remove(pkg!!)
    }
    fun protectedPackages():Set<String>?=if(observed&&!invalid)(resumed+recent)else null
}
