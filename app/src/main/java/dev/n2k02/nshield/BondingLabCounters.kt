package dev.n2k02.nshield

import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicLongArray

internal data class BondingLabTraffic(
    val wifiUp:Long=0,val wifiDown:Long=0,val mobileUp:Long=0,val mobileDown:Long=0
)

/** Counts successful stream writes, not physical wire bytes or acknowledged data. */
internal class BondingLabCounters {
    private val bytes=AtomicLongArray(4)
    fun transfer(lane:Int,up:Boolean,input:InputStream,output:OutputStream){
        require(lane in 0..1)
        val index=lane*2+if(up)0 else 1
        val buffer=ByteArray(16384)
        while(true){
            val n=input.read(buffer)
            if(n<0)return
            if(n==0)continue
            output.write(buffer,0,n)
            bytes.getAndAdd(index,n.toLong())
        }
    }
    fun snapshot()=BondingLabTraffic(bytes.get(0),bytes.get(1),bytes.get(2),bytes.get(3))
}
