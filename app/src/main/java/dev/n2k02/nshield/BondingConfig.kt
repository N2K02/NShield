package dev.n2k02.nshield

/** Strictly numeric IPv4 to prevent DNS leaks or accidental relay resolution
 * over the wrong network. TLS independently checks the configured DNS identity. */
internal data class BondingConfig(val host:String,val ip:String,val wifiPort:Int,val mobilePort:Int,val alias:String){
    companion object {
        fun parse(host:String,ip:String,wifiPort:String,mobilePort:String,alias:String):BondingConfig?{
            val name=host.trim().lowercase(java.util.Locale.ROOT)
            val labels=name.split('.')
            if(name.length !in 1..253||labels.size<2||labels.any{!it.matches(Regex("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?"))}||labels.last().all{it.isDigit()})return null
            val addr=ip.trim()
            val parts=addr.split('.')
            if(parts.size!=4||parts.any{!it.matches(Regex("0|[1-9][0-9]{0,2}"))||(it.toIntOrNull()?:256)>255})return null
            val octets=parts.map{it.toInt()}
            if(octets[0]==0||octets[0]==127||octets[0]>=224||addr=="10.77.0.1"||addr=="10.77.0.2")return null
            val w=wifiPort.trim().toIntOrNull()?:return null
            val m=mobilePort.trim().toIntOrNull()?:return null
            if(w !in 1..65535||m !in 1..65535||w==m||alias.isBlank()||alias.length>512)return null
            return BondingConfig(name,addr,w,m,alias)
        }
    }
    fun addressBytes()=ip.split('.').map{it.toInt().toByte()}.toByteArray()
}
