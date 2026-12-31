package dev.n2k02.nshield
import org.junit.Assert.*
import org.junit.Test
class TrafficMetricsTest{
    @Test fun speedUsesElapsedTimeAndPayloadBytes(){assertEquals(8.0,TrafficMetrics.mbps(1_000_000,0,1000),0.0001);assertEquals(4.0,TrafficMetrics.mbps(1_000_000,0,2000),0.0001)}
    @Test fun resetsAndInvalidSamples(){assertEquals(0.0,TrafficMetrics.mbps(1,2,1000),0.0);assertEquals(0.0,TrafficMetrics.mbps(5,1,0),0.0);assertEquals(0.0,TrafficMetrics.mbps(5,-1,1000),0.0)}
    @Test fun displayUnits(){assertEquals("1.0 MiB",TrafficMetrics.bytes(1048576));assertEquals("0 B",TrafficMetrics.bytes(-1));assertEquals("1.0 GiB",TrafficMetrics.bytes(1073741824))}
}
