package dev.n2k02.nshield
import org.junit.Assert.*
import org.junit.Test
class DemandForecastTest{
 @Test fun recentTrafficHasInfluence(){
    val ids=setOf(10001,10002,10003)
    val daily=mapOf(10001 to 12000L,10002 to 6000L,10004 to 90000L)
    val recent=mapOf(10002 to 2000L)
    val result=DemandForecast.combine(daily,recent,ids)
    assertEquals(mapOf(10001 to 6000L,10002 to 15000L,10003 to 0L),result)
    assertEquals(mapOf(10001 to 12000L,10002 to 6000L,10003 to 0L),DemandForecast.combine(daily,null,ids))
 }
 @Test fun overflowAndNegativeSafe(){
    val result=DemandForecast.combine(mapOf(10001 to Long.MAX_VALUE,10002 to -10L),mapOf(10001 to Long.MAX_VALUE,10002 to -10L),setOf(10001,10002))
    assertTrue(result.getValue(10001)>0)
    assertEquals(0L,result.getValue(10002))
 }
 @Test fun routeShareUsesEvidenceNotAppCount(){
    val apps=listOf(RouteApp("a",RoutePreference.MOBILE,20500L),RouteApp("b",RoutePreference.DEFAULT,100000L))
    assertEquals(170,DemandForecast.mobileSharePermille(apps))
    assertNull(DemandForecast.mobileSharePermille(listOf(RouteApp("a",RoutePreference.DEFAULT,null))))
    assertNull(DemandForecast.mobileSharePermille(emptyList()))
 }
}
