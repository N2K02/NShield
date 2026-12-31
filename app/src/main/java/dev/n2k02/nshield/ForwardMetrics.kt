package dev.n2k02.nshield
internal data class ForwardMetrics(
    val wifiDown:Long=0,val wifiUp:Long=0,val mobileDown:Long=0,val mobileUp:Long=0,
    val wifiFlows:Long=0,val mobileFlows:Long=0,val wifiConnectMs:Long=0,val mobileConnectMs:Long=0,
    val failed:Long=0
){
    companion object{
        fun read(a:LongArray):ForwardMetrics?{
            if(a.size!=13||a.any{it<0})return null
            return ForwardMetrics(a[3],a[4],a[5],a[6],a[7],a[8],a[9],a[10],a[11])
        }
    }
}
