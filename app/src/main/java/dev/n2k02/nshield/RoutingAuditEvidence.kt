package dev.n2k02.nshield

/** Fixed diagnostic vocabulary. Never return a dump, UID, package, network ID or exception text. */
internal enum class RoutingAuditResult(val label:String){
    NOT_CHECKED("Not checked"),
    CELLULAR("Android cellular preference confirmed"),
    FALLBACK("Android reports another default network"),
    NO_SERVICE("Android reports no route for preferred apps"),
    NOT_APPLIED("Android preference does not match saved policy"),
    UNAVAILABLE("Framework route audit unavailable");
    val unhealthy get()=this==NO_SERVICE||this==NOT_APPLIED
}

internal enum class AuditReason {
    NOT_CHECKED, INVALID_INPUT, DUMP_DENIED, DUMP_START_FAILED, DUMP_TIMEOUT, DUMP_EXIT_FAILED,
    DUMP_READ_FAILED, DUMP_TRUNCATED, HEADER_MISSING, SECTION_INCOMPLETE, UID_LIST_MISSING,
    UID_LIST_INVALID, UID_SET_MISMATCH, ROUTE_LIST_MISSING, ROUTE_FORMAT_INVALID,
    ROUTE_NO_SERVICE, ROUTE_FALLBACK, VERIFIED, SHELL_UNAUTHORIZED, BIND_TIMEOUT,
    TRANSACTION_UNSUPPORTED, BINDER_ERROR, LEGACY_DETAIL,
    BIND_FAILED, SERVICE_DISCONNECTED, SERVICE_DEAD, TRANSACT_FAILED, REPLY_INVALID,
    CALLER_LOOKUP_FAILED, CALLER_NOT_ALLOWED, SERVICE_IDENTITY_INVALID, SERVICE_INTERNAL_ERROR
}

internal data class RoutingAuditEvidence(
    val result:RoutingAuditResult,
    val reason:AuditReason,
    val expectedCount:Int=-1,
    val actualCount:Int=-1,
    val routeCount:Int=-1
) {
    fun detail()="reason=${reason.name} expected=$expectedCount actual=$actualCount routes=$routeCount"

    companion object {
        fun unavailable(reason:AuditReason,expectedCount:Int=-1)=RoutingAuditEvidence(RoutingAuditResult.UNAVAILABLE,reason,expectedCount)
        private val wire=Regex("reason=([A-Z_]+) expected=(-?\\d{1,5}) actual=(-?\\d{1,5}) routes=(-?\\d{1,5})")
        // Old helper or unexpected Binder reply: do not affirm or reject a route without known evidence.
        fun fromWire(result:RoutingAuditResult,detail:String?):RoutingAuditEvidence {
            val parsed=detail?.takeIf{it.length<=128}?.let{wire.matchEntire(it)}
            val reason=parsed?.groupValues?.get(1)?.let{value->AuditReason.entries.firstOrNull{it.name==value}}
            val counts=parsed?.groupValues?.drop(2)?.map{it.toIntOrNull()}
            if(reason==null||counts==null||counts.any{it==null||it !in -1..4096})
                return RoutingAuditEvidence(RoutingAuditResult.UNAVAILABLE,AuditReason.LEGACY_DETAIL)
            val expectedResult=when(reason){
                AuditReason.VERIFIED->RoutingAuditResult.CELLULAR
                AuditReason.ROUTE_NO_SERVICE->RoutingAuditResult.NO_SERVICE
                AuditReason.ROUTE_FALLBACK->RoutingAuditResult.FALLBACK
                AuditReason.UID_SET_MISMATCH->RoutingAuditResult.NOT_APPLIED
                AuditReason.NOT_CHECKED->RoutingAuditResult.NOT_CHECKED
                else->RoutingAuditResult.UNAVAILABLE
            }
            if(expectedResult!=result)return RoutingAuditEvidence(RoutingAuditResult.UNAVAILABLE,AuditReason.LEGACY_DETAIL)
            return RoutingAuditEvidence(result,reason,counts[0]!!,counts[1]!!,counts[2]!!)
        }
    }
}

internal object RoutingAuditParser {
    private const val LIMIT=262144
    private const val UID_LIMIT=65536
    private const val HEADER="Current network preferences:"
    private const val END="Current Networks:"
    private const val UID_MARKER="Mobile data preferred UIDs:"
    private val order=Regex("""(?:^|\s)Preference\s+order\s*:\s*30(?=\s|$)""")
    private val satisfier=Regex("""(?:^|\s)Satisfier\s*:\s*\[([^\]]*)\]""")

    fun hasCompleteSection(text:String):Boolean {
        if(text.length>LIMIT)return false
        val lines=text.lineSequence().map{it.trim()}
        var start=false
        for(line in lines){
            if(line==HEADER){if(start)return false;start=true}
            if(line==END&&start)return true
        }
        return false
    }

    fun parse(text:String,expected:Set<Int>,mobileId:Int)=inspect(text,expected,mobileId).result

    fun inspect(text:String,expected:Set<Int>,mobileId:Int):RoutingAuditEvidence {
        fun unavailable(reason:AuditReason,actual:Int=-1,routes:Int=-1)=
            RoutingAuditEvidence(RoutingAuditResult.UNAVAILABLE,reason,expected.size,actual,routes)
        if(expected.isEmpty()||expected.size>4096||expected.any{it<0}||mobileId<=0)return unavailable(AuditReason.INVALID_INPUT)
        if(text.length>LIMIT)return unavailable(AuditReason.DUMP_TRUNCATED)
        // The framework dump is diagnostic, not a stable API. Only a complete,
        // unambiguous preference section can support a result.
        val lines=text.lineSequence().map{it.trim()}.toList()
        val start=lines.indexOf(HEADER)
        if(start<0){
            if(lines.any{it.startsWith("Permission Denial",true)||it.startsWith("SecurityException",true)})return unavailable(AuditReason.DUMP_DENIED)
            return unavailable(AuditReason.HEADER_MISSING)
        }
        val end=(start+1 until lines.size).firstOrNull{lines[it]==END}?:return unavailable(AuditReason.SECTION_INCOMPLETE)
        val section=lines.subList(start+1,end)
        if(HEADER in section)return unavailable(AuditReason.SECTION_INCOMPLETE)
        val markers=section.indices.filter{section[it].startsWith(UID_MARKER)}
        if(markers.isEmpty())return unavailable(AuditReason.UID_LIST_MISSING)
        if(markers.size!=1)return unavailable(AuditReason.UID_LIST_INVALID)
        val index=markers.single()
        val first=section[index].removePrefix(UID_MARKER).trim()
        var position=index+1
        val value=StringBuilder(first.ifEmpty{section.getOrNull(position++)?:""})
        if(value.isEmpty()||value.first() !in charArrayOf('{','['))return unavailable(AuditReason.UID_LIST_INVALID)
        val close=if(value.first()=='{')'}' else ']'
        while(!value.endsWith(close)){
            val next=section.getOrNull(position++)?:return unavailable(AuditReason.UID_LIST_INVALID)
            if(value.length+next.length+1>UID_LIMIT||next.any{it !in "0123456789,{}[] \t"})return unavailable(AuditReason.UID_LIST_INVALID)
            value.append(' ').append(next)
        }
        if(value.length !in 2..UID_LIMIT)return unavailable(AuditReason.UID_LIST_INVALID)
        val body=value.substring(1,value.length-1).trim()
        val actual=HashSet<Int>()
        if(body.isNotEmpty()){
            for(token in body.split(',')){
                val uid=token.trim().takeIf{it.isNotEmpty()&&it.all{c->c in '0'..'9'}}?.toIntOrNull()
                    ?:return unavailable(AuditReason.UID_LIST_INVALID)
                actual.add(uid)
                if(actual.size>4096)return unavailable(AuditReason.UID_LIST_INVALID)
            }
        }
        if(actual!=expected)return RoutingAuditEvidence(RoutingAuditResult.NOT_APPLIED,AuditReason.UID_SET_MISMATCH,expected.size,actual.size)
        val routeRows=section.filter{order.containsMatchIn(it)}
        if(routeRows.isEmpty())return unavailable(AuditReason.ROUTE_LIST_MISSING,actual.size,0)
        if(routeRows.size>4096)return unavailable(AuditReason.ROUTE_FORMAT_INVALID,actual.size)
        val routes=routeRows.map{line->
            if(!line.startsWith("Request:"))return unavailable(AuditReason.ROUTE_FORMAT_INVALID,actual.size,routeRows.size)
            satisfier.find(line)?.groupValues?.get(1)?.trim()?.takeIf{it.isNotEmpty()}
                ?:return unavailable(AuditReason.ROUTE_FORMAT_INVALID,actual.size,routeRows.size)
        }
        if(routes.any{it!="null"&&it!="no service network"&&(it.toIntOrNull()?:0)<=0})
            return unavailable(AuditReason.ROUTE_FORMAT_INVALID,actual.size,routeRows.size)
        val (result,reason)=when{
            routes.any{it=="null"||it=="no service network"}->RoutingAuditResult.NO_SERVICE to AuditReason.ROUTE_NO_SERVICE
            routes.all{it.toIntOrNull()==mobileId}->RoutingAuditResult.CELLULAR to AuditReason.VERIFIED
            else->RoutingAuditResult.FALLBACK to AuditReason.ROUTE_FALLBACK
        }
        return RoutingAuditEvidence(result,reason,expected.size,actual.size,routeRows.size)
    }
}

/** Exact package match; reject shared UID, malformed or empty shell output. */
internal object AuditCallerPolicy{
    fun matches(output:String,callerUid:Int):Boolean{
        if(output.length>4096||callerUid !in 10000..19999)return false
        val lines=output.lineSequence().map{it.trim()}.filter{it.isNotEmpty()}.toList()
        // AOSP --uid implicitly enables -U. Require exactly one package and
        // the actual Binder caller UID, not a caller-supplied value.
        return lines==listOf("package:dev.n2k02.nshield uid:"+callerUid)
    }
}
