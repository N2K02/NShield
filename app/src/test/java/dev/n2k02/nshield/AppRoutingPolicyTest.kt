package dev.n2k02.nshield
import org.junit.Assert.*
import org.junit.Test
class AppRoutingPolicyTest{
    private val snapshot=AppRoutingSnapshot(setOf(10001,10002),AppConnection.WIFI,setOf("app.accelerated"),false)
    @Test fun simpleCategories(){
        assertEquals(AppConnection.ACCELERATOR,AppRoutingPolicy.classify("app.accelerated",10001,emptySet(),snapshot))
        assertEquals(AppConnection.MOBILE,AppRoutingPolicy.classify("app.other",10002,emptySet(),snapshot))
        assertEquals(AppConnection.WIFI,AppRoutingPolicy.classify("app.wifi",10003,emptySet(),snapshot))
        assertEquals(AppConnection.MOBILE,AppRoutingPolicy.classify("app.accelerated",10001,setOf("app.accelerated"),snapshot))
    }
    @Test fun uncertainAndStale(){
        assertEquals(AppConnection.UNKNOWN,AppRoutingPolicy.classify("app.accelerated",10003,emptySet(),snapshot))
        assertEquals(AppConnection.UNKNOWN,AppRoutingPolicy.classify("app.accelerated",null,emptySet(),snapshot))
        assertEquals(AppConnection.UNKNOWN,AppRoutingPolicy.classify("app.accelerated",10001,emptySet(),snapshot.copy(sessionUncertain=true)))
        assertEquals(AppConnection.UNKNOWN,AppRoutingPolicy.classify("app.accelerated",10001,emptySet(),snapshot.copy(preferredUids=null)))
        assertEquals(AppConnection.MOBILE,AppRoutingPolicy.classify("app.wifi",10003,emptySet(),snapshot.copy(defaultConnection=AppConnection.MOBILE)))
    }
    @Test fun searchAndFilter(){
        val rows=listOf(AppConnectionRow(InstalledApp("app.music","Music"),AppConnection.ACCELERATOR),AppConnectionRow(InstalledApp("app.browser","Browser"),AppConnection.WIFI))
        assertEquals(listOf(rows.first()),AppRoutingPolicy.filter(rows,AppConnection.ACCELERATOR,""))
        assertEquals(listOf(rows.last()),AppRoutingPolicy.filter(rows,null,"BROWSER"))
        assertTrue(AppRoutingPolicy.filter(rows,AppConnection.MOBILE,"").isEmpty())
    }
}
