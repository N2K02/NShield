package dev.n2k02.nshield

/** Bonding never overlaps a native routing journal or an already-active VPN. */
internal object BondingGate {
    fun mayStart(nativeActive:Boolean,status:String,pendingJournal:Boolean,existingVpn:Boolean):Boolean =
        !nativeActive&&status=="Stopped"&&!pendingJournal&&!existingVpn
    fun validPort(port:Int)=port in 1..65535
    fun validLinkSize(length:Int)=length in 1..8192
    fun validAllowlist(packages:Map<Int,String>):Boolean =
        packages.isNotEmpty()&&packages.keys.all{it in 10000..19999}&&packages.values.toSet().size==packages.size
}
