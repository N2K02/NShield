package dev.n2k02.nshield
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.io.IOException

class BondingLabCountersTest {
    @Test fun separateDirectionalCounters(){
        val c=BondingLabCounters()
        for(lane in 0..1)for(up in listOf(true,false)){
            val data=ByteArray(17000+lane*100+if(up)1 else 2){(it%127).toByte()}
            val out=ByteArrayOutputStream()
            c.transfer(lane,up,data.inputStream(),out)
            assertArrayEquals(data,out.toByteArray())
        }
        assertEquals(BondingLabTraffic(17001,17002,17101,17102),c.snapshot())
    }
    @Test fun failedWriteNotCounted(){
        val c=BondingLabCounters()
        val out=object:OutputStream(){override fun write(b:Int){throw IOException("test")}}
        try{c.transfer(1,true,byteArrayOf(1,2,3).inputStream(),out);fail("expected failure")}catch(_:IOException){}
        assertEquals(BondingLabTraffic(),c.snapshot())
    }
}
