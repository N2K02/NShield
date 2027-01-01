package dev.n2k02.nshield
import org.junit.Assert.*
import org.junit.Test
class RunAdmissionTest{
    @Test fun offCancelsQueuedStartAndStickyRestart(){
        val g=RunAdmission();assertNull(g.reserve(false))
        val queued=g.reserve(true)!!;g.cancelPending();assertNull(g.claim(queued,false));assertNull(g.claim(null,false))
        val next=g.reserve(true)!!;assertNotEquals(queued,next);g.reject(queued);assertEquals(next,g.claim(next,true))
        assertNull(g.reserve(true));assertNull(g.claim(next,true));g.finish(next);assertFalse(g.runningOrQueued())
    }
    @Test fun activeOrUnknownRestoreNeverLeasesAndOnIntentCanResumeAfterRelease(){
        val g=RunAdmission();assertNull(g.tryLease(false,true));assertNull(g.tryLease(true,false))
        val active=g.claim(null,true)!!;assertNull(g.tryLease(true,true));g.finish(active)
        val lease=g.tryLease(true,true)!!;assertTrue(lease.stillIdle(true,true));assertFalse(lease.stillIdle(false,true))
        assertTrue(g.installing());assertFalse(g.availableForInstall())
        assertNull(g.reserve(true));assertNull(g.claim(null,true));lease.close();assertFalse(g.installing())
        assertTrue(g.availableForInstall());assertNotNull(g.reserve(true));assertFalse(g.availableForInstall())
    }
    @Test fun staleCleanupAndDuplicateLeasesCannotAdmitConcurrentSession(){
        val g=RunAdmission();val one=g.reserve(true)!!;g.claim(one,true);g.finish(one)
        val two=g.reserve(true)!!;g.claim(two,true);g.finish(one);assertTrue(g.runningOrQueued());assertNull(g.tryLease(true,true))
        g.finish(two);val first=g.tryLease(true,true)!!;first.close();val later=g.tryLease(true,true)!!;first.close()
        assertTrue(later.stillIdle(true,true));assertNull(g.reserve(true));later.close()
    }
}
