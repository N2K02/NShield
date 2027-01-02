package dev.n2k02.nshield
import org.junit.Assert.*
import org.junit.Test
class TrafficAuditWindowTest {
    @Test fun directionalTotalsUseOnlyObservedIntervalsAndReset(){
        val w=TrafficAuditWindow()
        w.record(PairedTraffic(1000,TrafficDelta(5,7),TrafficDelta(11,13)))
        w.record(null)
        w.record(PairedTraffic(3000,TrafficDelta(17,19),TrafficDelta(23,29)))
        w.record(PairedTraffic(6000,TrafficDelta(11,11),TrafficDelta(11,11)))
        assertEquals(TrafficAuditTotals(4000,22,26,34,42),w.take())
        assertEquals(TrafficAuditTotals(),w.take())
    }
    @Test fun saturatesAndRejectsInvalidValues(){
        val w=TrafficAuditWindow()
        w.record(PairedTraffic(1000,TrafficDelta(Long.MAX_VALUE,0),TrafficDelta(0,Long.MAX_VALUE)))
        w.record(PairedTraffic(1000,TrafficDelta(1,1),TrafficDelta(1,1)))
        w.record(PairedTraffic(1000,TrafficDelta(-1,100),TrafficDelta(100,100)))
        assertEquals(TrafficAuditTotals(2000,Long.MAX_VALUE,1,1,Long.MAX_VALUE),w.take())
    }
}
