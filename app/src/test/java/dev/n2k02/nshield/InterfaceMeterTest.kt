package dev.n2k02.nshield
import org.junit.Assert.*
import org.junit.Test
class InterfaceMeterTest {
    @Test fun independentDirections(){
        val meter=InterfaceMeter()
        meter.sample(InterfaceSample("wlan",100,200,1000))
        val v=meter.sample(InterfaceSample("wlan",1_000_100,500_200,2000))!!
        assertEquals(8.0,v.downMbps,0.0001);assertEquals(4.0,v.upMbps,0.0001)
        assertEquals(1_000_000L,v.rxBytes);assertEquals(500_000L,v.txBytes)
    }
    @Test fun resetAndUnavailable(){
        val m=InterfaceMeter()
        m.sample(InterfaceSample("old",10,10,1))
        assertEquals(0.0,m.sample(InterfaceSample("new",1000,1000,2))!!.downMbps,0.0)
        assertNull(m.sample(InterfaceSample("new",-1,10,3)))
        assertEquals(0.0,m.sample(InterfaceSample("new",100,100,4))!!.downMbps,0.0)
        assertEquals(0.0,m.sample(InterfaceSample("new",5,5,5))!!.downMbps,0.0)
    }
}
