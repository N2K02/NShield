package dev.n2k02.nshield

/** One-time relay identity. Transport ports and address discovery are automatic.
 * The TLS hostname remains the security identity, independent of DNS results. */
internal data class BondingConfig(val host:String,val alias:String){
    val wifiPort:Int get()=8443
    val mobilePort:Int get()=8444
    companion object {
        fun normalizeHost(host:String):String?{
            val name=host.trim().lowercase(java.util.Locale.ROOT)
            if(name.matches(Regex("[0-9]+(?:\\.[0-9]+){3}"))){
                val parts=name.split('.')
                if(parts.any{!it.matches(Regex("0|[1-9][0-9]{0,2}"))||(it.toIntOrNull()?:256)>255})return null
                return if(usableAddress(java.net.InetAddress.getByAddress(parts.map{it.toInt().toByte()}.toByteArray())))name else null
            }
            val labels=name.split('.')
            if(name.length !in 1..253||labels.size<2||labels.any{!it.matches(Regex("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?"))}||labels.last().all{it.isDigit()})return null
            return name
        }
        fun parse(host:String,alias:String):BondingConfig?{
            val name=normalizeHost(host)?:return null
            if(alias.isBlank()||alias.length>512)return null
            return BondingConfig(name,alias)
        }
        fun usableAddress(address:java.net.InetAddress):Boolean{
            if(address.isAnyLocalAddress||address.isLoopbackAddress||address.isMulticastAddress||address.isLinkLocalAddress)return false
            if(address is java.net.Inet4Address){val first=address.address[0].toInt() and 255;if(first==0||first>=224)return false}
            return address.hostAddress!="10.77.0.1"&&address.hostAddress!="10.77.0.2"
        }
        /** Full tunnel retry: bounded exponential backoff; VPN remains installed. */
        fun reconnectDelayMs(attempt:Int):Long=when(attempt){0->2000L;1->5000L;2->10000L;else->30000L}
        /** Bounded connection attempts without changing the user's settings. */
        fun retryDelayMs(attempt:Int):Long?=when(attempt){0->1000L;1->2000L;2->4000L;else->null}
    }
}
