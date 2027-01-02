package dev.n2k02.nshield
import org.junit.Assert.*
import org.junit.Test
class TrafficEvidenceTest{
    private fun s(name:String,rx:Long,tx:Long,at:Long)=InterfaceSample(name,rx,tx,at)
    @Test fun pairedDirections(){
        val e=TrafficEvidence()
        assertNull(e.sample(s("w",0,0,0),s("m",0,0,0)))
        val p=e.sample(s("w",10000,2000,1000),s("m",20000,3000,1000))!!
        assertTrue(p.bothObserved);assertEquals(10000L,p.wifi.rx);assertEquals(3000L,p.mobile.tx)
        assertEquals(.24,p.downMbps,.0001);assertEquals(.04,p.upMbps,.0001)
    }
    @Test fun disjointTrafficNotPaired(){
        val e=TrafficEvidence();e.sample(s("w",0,0,0),s("m",0,0,0))
        assertFalse(e.sample(s("w",10000,0,1000),s("m",0,0,1000))!!.bothObserved)
        assertFalse(e.sample(s("w",10000,0,2000),s("m",10000,0,2000))!!.bothObserved)
    }
    @Test fun resetAndLongGap(){
        val e=TrafficEvidence();e.sample(s("w",100,0,0),s("m",100,0,0))
        assertNull(e.sample(s("w2",200,0,1000),s("m",200,0,1000)))
        assertNull(e.sample(s("w2",300,0,9000),s("m",300,0,9000)))
        assertNull(e.sample(s("w2",100,0,10000),s("m",400,0,10000)))
        assertNull(e.sample(s("same",100,0,11000),s("same",400,0,11000)))
    }
    @Test fun powerCadence(){
        assertEquals(3000L,SamplingPolicy.delayMs(false,false))
        assertEquals(1000L,SamplingPolicy.delayMs(false,true))
        assertEquals(120000L,SamplingPolicy.probeMs(false,false))
        assertEquals(3000L,SamplingPolicy.probeMs(false,true))
    }

    @org.junit.Test fun waitingPollSlowsWhenScreenIsOff(){
        org.junit.Assert.assertEquals(1000L,SamplingPolicy.waitingMs(true))
        org.junit.Assert.assertEquals(3000L,SamplingPolicy.waitingMs(false))
    }
}
