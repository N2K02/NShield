package dev.n2k02.nshield
import org.junit.Assert.*
import org.junit.Test
class RoutingAuditTest{
    private fun dump(route:String,ids:String="{10001, 10002}")=
        "Current network preferences:\n Mobile data preferred UIDs:\n  "+ids+"\n Default requests:\n Request: [uid/pid:1000/1] - Satisfier: ["+route+"] Preference order: 30 Tracked UIDs: ...\nCurrent Networks:\n"
    @Test fun exactCallerValidation(){
        val uid=10378
        assertTrue(AuditCallerPolicy.matches("package:dev.n2k02.nshield uid:10378\n",uid))
        assertFalse(AuditCallerPolicy.matches("package:dev.n2k02.nshield",uid))
        assertFalse(AuditCallerPolicy.matches("package:dev.n2k02.nshield uid:10379",uid))
        assertFalse(AuditCallerPolicy.matches("package:dev.n2k02.nshield uid:10378,10379",uid))
        assertFalse(AuditCallerPolicy.matches("package:dev.n2k02.nshield.fake uid:10378",uid))
        assertFalse(AuditCallerPolicy.matches("package:dev.n2k02.nshield uid:10378\npackage:other.app uid:10378",uid))
        assertFalse(AuditCallerPolicy.matches("Warning\npackage:dev.n2k02.nshield uid:10378",uid))
        assertFalse(AuditCallerPolicy.matches("",uid))
        assertFalse(AuditCallerPolicy.matches("x".repeat(4097),uid))
    }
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
    @Test fun exactDiagnosticReasonsAndCounts(){
        val ids=setOf(10001,10002)
        fun reason(text:String)=RoutingAuditParser.inspect(text,ids,152).reason
        assertEquals(AuditReason.HEADER_MISSING,reason("other diagnostic text"))
        assertEquals(AuditReason.DUMP_DENIED,reason("Permission Denial: synthetic fixture"))
        assertEquals(AuditReason.SECTION_INCOMPLETE,reason(dump("152").substringBefore("Current Networks:")))
        assertEquals(AuditReason.UID_LIST_MISSING,reason(dump("152").replace("Mobile data preferred UIDs:", "Other UIDs:")))
        assertEquals(AuditReason.UID_LIST_INVALID,reason(dump("152","{10001, oops}")))
        assertEquals(AuditReason.UID_SET_MISMATCH,reason(dump("152","{10001}")))
        assertEquals(AuditReason.ROUTE_LIST_MISSING,reason(dump("152").replace("order: 30","order: 300")))
        assertEquals(AuditReason.ROUTE_FORMAT_INVALID,reason(dump("152").replace("Satisfier:","Unknown:")))
        assertEquals(AuditReason.ROUTE_NO_SERVICE,reason(dump("null")))
        assertEquals(AuditReason.ROUTE_FALLBACK,reason(dump("150")))
        val result=RoutingAuditParser.inspect(dump("152"),ids,152)
        assertEquals(RoutingAuditEvidence(RoutingAuditResult.CELLULAR,AuditReason.VERIFIED,2,2,1),result)
        assertEquals(result,RoutingAuditEvidence.fromWire(result.result,result.detail()))
    }
    @Test fun wrappedUidListAndIndentedBoundary(){
        val text=dump("152","{10001,\n 10002}").replace("Current Networks:","  Current Networks: ").replace("\n","\r\n")
        assertTrue(RoutingAuditParser.hasCompleteSection(text))
        assertEquals(RoutingAuditResult.CELLULAR,RoutingAuditParser.parse(text,setOf(10001,10002),152))
    }
    @Test fun refusesMissingAmbiguousOrUntrustedEvidence(){
        val ids=setOf(10001,10002)
        assertFalse(RoutingAuditParser.hasCompleteSection("prefix Current network preferences:\nCurrent Networks:"))
        assertEquals(AuditReason.SECTION_INCOMPLETE,RoutingAuditParser.inspect(dump("152").replace(" Default requests:", " Current network preferences:\n Default requests:"),ids,152).reason)
        assertEquals(AuditReason.UID_LIST_INVALID,RoutingAuditParser.inspect(dump("152").replace(" Default requests:"," Mobile data preferred UIDs: {10001,10002}\n Default requests:"),ids,152).reason)
        assertEquals(AuditReason.ROUTE_FORMAT_INVALID,RoutingAuditParser.inspect(dump("152").replace("Request:","Unrelated:"),ids,152).reason)
        assertEquals(AuditReason.DUMP_TRUNCATED,RoutingAuditParser.inspect("x".repeat(262145),ids,152).reason)
        assertEquals(AuditReason.LEGACY_DETAIL,RoutingAuditEvidence.fromWire(RoutingAuditResult.UNAVAILABLE,"private arbitrary string").reason)
        assertFalse(RoutingAuditEvidence.fromWire(RoutingAuditResult.UNAVAILABLE,"private arbitrary string").detail().contains("private"))
        assertEquals(AuditReason.LEGACY_DETAIL,RoutingAuditEvidence.fromWire(RoutingAuditResult.UNAVAILABLE,"reason=VERIFIED expected=99999 actual=2 routes=1").reason)
        assertEquals(RoutingAuditResult.UNAVAILABLE,RoutingAuditEvidence.fromWire(RoutingAuditResult.CELLULAR,"reason=ROUTE_FALLBACK expected=2 actual=2 routes=1").result)
        assertEquals(RoutingAuditResult.UNAVAILABLE,RoutingAuditEvidence.fromWire(RoutingAuditResult.CELLULAR,"framework preference section parsed").result)
    }
}
