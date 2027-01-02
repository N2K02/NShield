package dev.n2k02.nshield
import org.junit.Assert.*
import org.junit.Test
class LiveDemandMeterTest{
    private val apps=mapOf(10002 to "fixture.two",10001 to "fixture.one")
    private val counters=DirectionalDemand(mapOf(10001 to 100L,10002 to 200L),mapOf(10001 to 10L))
    private class Fake:DemandBackend{
        var result:LongArray?=longArrayOf(1);var epoch=0L;var resets=0;var received=IntArray(0)
        override fun reset(epoch:Long){this.epoch=epoch;resets++}
        override fun sample(epoch:Long,now:Long,ids:IntArray,down:LongArray,up:LongArray):LongArray?{
            received=ids;assertArrayEquals(longArrayOf(100,200),down);assertArrayEquals(longArrayOf(10,0),up)
            return if(result?.size==9)result!!.copyOf().also{it[1]=epoch;it[2]=now}else result
        }
    }
    @Test fun sortedPrimitiveSnapshotAndBusyContract(){
        val fake=Fake();val meter=LiveDemandMeter(fake)
        assertNull(meter.sample(counters,apps,1));assertArrayEquals(intArrayOf(10001,10002),fake.received)
        fake.result=longArrayOf(0,0,0,80,120,5,0,1,0)
        val d=meter.sample(counters,apps,2)!!
        assertEquals(80L,d.predicted.download[10001]);assertEquals(setOf(10001),d.busy)
    }
    @Test fun exactIdentityChangeResetsAndUnknownOrInvalidResultFailsClosed(){
        val fake=Fake();val meter=LiveDemandMeter(fake)
        meter.sample(counters,apps,1);val first=meter.epoch
        assertNull(meter.sample(counters,apps+(10001 to "fixture.replaced"),2));assertTrue(meter.epoch>first)
        fake.result=null;assertNull(meter.sample(counters,apps,3));assertEquals("Native demand evidence unavailable",meter.status)
        fake.result=longArrayOf(0,0,0,80,120,5,0,2,0);assertNull(meter.sample(counters,apps,4))
        fake.result=longArrayOf(5);assertNull(meter.sample(counters,apps,5));assertEquals("Waiting for fresh traffic accounting",meter.status)
        assertNull(meter.sample(null,apps,6))
    }
}
