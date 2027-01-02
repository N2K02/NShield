package dev.n2k02.nshield
import org.junit.Assert.*
import org.junit.Test
class LinkActivityTest{
    @Test fun distinguishesTrafficFromConfiguration(){
        val m=LinkActivityMeter()
        assertFalse(m.sample(0,0,0).bothObserved)
        assertFalse(m.sample(100_000,100,1000).bothObserved)
        assertTrue(m.sample(110_000,100_000,2000).bothObserved)
        assertFalse(m.sample(110_000,100_000,13000).bothObserved)
    }
    @Test fun counterResetAndUnavailable(){
        val m=LinkActivityMeter()
        m.sample(0,0,0);assertTrue(m.sample(100000,100000,1000).bothObserved)
        assertFalse(m.sample(0,100000,2000).bothObserved)
        assertFalse(m.sample(null,100000,3000).bothObserved)
    }
}
