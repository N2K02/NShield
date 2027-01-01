package dev.n2k02.nshield
import org.junit.Assert.*
import org.junit.Test
class LiveDemandMeterTest{
    private fun sample(a:Long,b:Long)=DirectionalDemand(mapOf(10001 to a,10002 to b),emptyMap())
    @Test fun protectsLatestBusyAndRetainsPriorDemand(){
        val meter=LiveDemandMeter();val ids=setOf(10001,10002)
        assertNull(meter.sample(sample(10,10),ids))
        assertNull(meter.sample(sample(100,10),ids))
        val d=meter.sample(sample(100,200),ids)!!
        assertEquals(setOf(10002),d.busy)
        assertEquals(90L,d.predicted.download[10001])
        assertEquals(190L,d.predicted.download[10002])
    }
    @Test fun resetsAndIgnoresUnchangedOrDecreasingStats(){
        val meter=LiveDemandMeter();val ids=setOf(10001,10002)
        assertNull(meter.sample(sample(10,10),ids))
        assertNull(meter.sample(sample(20,20),ids))
        assertNull(meter.sample(sample(20,20),ids))
        assertNull(meter.sample(sample(1,1),ids))
        assertNull(meter.sample(null,ids))
        assertNull(meter.sample(sample(50,50),ids))
    }
    @Test fun changedAppIdentityDiscardsAccumulatedDemand(){
        val meter=LiveDemandMeter()
        val old=mapOf(10001 to "app.one",10002 to "app.two")
        val replacement=mapOf(10001 to "app.new",10002 to "app.two")
        assertNull(meter.sample(sample(10,10),old))
        assertNull(meter.sample(sample(100,10),old))
        assertNull(meter.sample(sample(100,200),replacement))
    }
}
