package dev.n2k02.nshield
import org.junit.Assert.*
import org.junit.Test
class RouteAssignmentsTest{
 @Test fun keepsExistingAndUsesHistory(){
    val p=mapOf(10001 to "com.a",10002 to "com.b",10003 to "com.c")
    val result=RouteAssignments.build(p,setOf(10002),setOf(10001),mapOf(10001 to 500L))
    assertEquals(listOf(RoutePreference.EXISTING_MOBILE,RoutePreference.MOBILE,RoutePreference.DEFAULT),result.map{it.preference})
    assertEquals(listOf(500L,0L,0L),result.map{it.recentBytes})
    assertTrue(RouteAssignments.build(p,emptySet(),emptySet(),null).all{it.recentBytes==null})
 }
}
