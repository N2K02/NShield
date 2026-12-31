package dev.n2k02.nshield
import org.junit.Assert.*
import org.junit.Test
class RoutingAuditTest{
    private fun dump(route:String,ids:String="{10001, 10002}")=
        "Current network preferences:\n Mobile data preferred UIDs:\n  "+ids+"\n Default requests:\n Request: [uid/pid:1000/1] - Satisfier: ["+route+"] Preference order: 30 Tracked UIDs: ...\nCurrent Networks:\n"
    @Test fun splitRequests(){
        val ids=setOf(10001,10002)
        val line=" Request: [uid/pid:1000/2] - Satisfier: [152] Preference order: 30 Tracked UIDs: ...\n"
        val combined=dump("152").replace("Current Networks:",line+"Current Networks:")
        assertEquals(RoutingAuditResult.CELLULAR,RoutingAuditParser.parse(combined,ids,152))
        assertEquals(RoutingAuditResult.FALLBACK,RoutingAuditParser.parse(combined.replace(line,line.replace("[152]","[150]")),ids,152))
    }
    @Test fun inlineUidList(){
        val inline=dump("152").replace("UIDs:\n  ","UIDs: ")
        assertEquals(RoutingAuditResult.CELLULAR,RoutingAuditParser.parse(inline,setOf(10001,10002),152))
    }
    @Test fun routeStates(){
        val ids=setOf(10001,10002)
        assertEquals(RoutingAuditResult.CELLULAR,RoutingAuditParser.parse(dump("152"),ids,152))
        assertEquals(RoutingAuditResult.FALLBACK,RoutingAuditParser.parse(dump("150"),ids,152))
        assertEquals(RoutingAuditResult.NO_SERVICE,RoutingAuditParser.parse(dump("no service network"),ids,152))
        assertEquals(RoutingAuditResult.NOT_APPLIED,RoutingAuditParser.parse(dump("152","{10001}"),ids,152))
        assertEquals(RoutingAuditResult.UNAVAILABLE,RoutingAuditParser.parse("unrecognized OEM output",ids,152))
    }
}
