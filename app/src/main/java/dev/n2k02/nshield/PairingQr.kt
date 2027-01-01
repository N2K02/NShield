package dev.n2k02.nshield

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/** Secret credential transport; reject oversized QR data before decompression. */
internal object PairingQr {
    private const val PREFIX="NSH1:"
    private const val MAX_PROFILE=65536
    private const val MAX_QR=2200
    fun encode(profile:ByteArray):String{
        require(profile.size in 1..MAX_PROFILE)
        val out=ByteArrayOutputStream()
        GZIPOutputStream(out).use{it.write(profile)}
        val value=PREFIX+Base64.getUrlEncoder().withoutPadding().encodeToString(out.toByteArray())
        require(value.length<=MAX_QR){"Pairing file exceeds QR capacity"}
        return value
    }
    fun decode(value:String):ByteArray{
        require(value.startsWith(PREFIX)&&value.length<=MAX_QR)
        val zipped=Base64.getUrlDecoder().decode(value.substring(PREFIX.length))
        val out=ByteArrayOutputStream()
        GZIPInputStream(ByteArrayInputStream(zipped)).use{input->
            val b=ByteArray(4096)
            while(true){
                val n=input.read(b)
                if(n<0)break
                require(out.size()+n<=MAX_PROFILE)
                out.write(b,0,n)
            }
        }
        require(out.size()>0)
        return out.toByteArray()
    }
}
