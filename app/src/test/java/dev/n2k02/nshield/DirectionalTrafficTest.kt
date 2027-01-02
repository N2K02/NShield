package dev.n2k02.nshield
import org.junit.Assert.*
import org.junit.Test
class DirectionalTrafficTest{
 @Test fun neverAddUploadToDownload(){
    val w=InterfaceTraffic(100.0,30.0,100,50)
    val m=InterfaceTraffic(20.5,14.9,20,15)
    val totals=TrafficMetrics.combined(w,m)!!
    assertEquals(120.5,totals.first,0.00001)
    assertEquals(44.9,totals.second,0.00001)
    assertEquals(100.0 to 30.0,TrafficMetrics.combined(w,null))
    assertNull(TrafficMetrics.combined(null,null))
 }
}
