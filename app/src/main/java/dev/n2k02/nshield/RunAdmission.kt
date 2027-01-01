package dev.n2k02.nshield

/** Separate durable intent from actual operation admission. No network action here.
 * A pending start is owned before service enqueue; stale cleanup cannot release a later token.
 */
internal class RunAdmission {
    private var sequence=0L
    private var reservation:Long?=null
    private var claimed=false
    private var lease:Lease?=null
    @Synchronized fun reserve(enabled:Boolean):Long?{
        if(!enabled||reservation!=null||lease!=null||sequence==Long.MAX_VALUE)return null
        return (++sequence).also{reservation=it;claimed=false}
    }
    @Synchronized fun claim(token:Long?,enabled:Boolean):Long?{
        if(!enabled||lease!=null)return null
        val id=token?:reserve(enabled)?:return null
        if(reservation!=id||claimed)return null
        claimed=true;return id
    }
    @Synchronized fun reject(token:Long){if(reservation==token&&!claimed){reservation=null}}
    @Synchronized fun cancelPending(){if(!claimed)reservation=null}
    @Synchronized fun finish(token:Long){if(reservation==token){reservation=null;claimed=false}}
    @Synchronized fun runningOrQueued()=reservation!=null
    @Synchronized fun availableForInstall()=reservation==null&&lease==null
    @Synchronized fun installing()=lease!=null
    /** Active NShield route cannot be quiesced safely without verified external session idle proof.
     * Current host remains manual-only while route is active or journal unverified.
     * Desired ON is intentionally not mutated by install admission.
     */
    @Synchronized fun tryLease(restored:Boolean,protectedIdleProven:Boolean):Lease?{
        if(!restored||!protectedIdleProven||reservation!=null||lease!=null)return null
        return Lease().also{lease=it}
    }
    inner class Lease:AutoCloseable{
        fun stillIdle(restored:Boolean,protectedIdleProven:Boolean)=synchronized(this@RunAdmission){
            lease===this&&reservation==null&&restored&&protectedIdleProven
        }
        override fun close(){synchronized(this@RunAdmission){if(lease===this)lease=null}}
    }
}
