package dev.n2k02.nshield
import org.junit.Assert.*
import org.junit.Test
import java.util.zip.GZIPOutputStream
import java.io.ByteArrayOutputStream
import java.util.Base64
class PairingQrTest{
    @Test fun roundTrip(){
        val profile=ByteArray(2000){(it%127).toByte()}
        assertArrayEquals(profile,PairingQr.decode(PairingQr.encode(profile)))
    }
    @Test fun rejectsUnknownFormatAndOversizedExpansion(){
        assertTrue(runCatching{PairingQr.decode("other")}.isFailure)
        val output=ByteArrayOutputStream()
        GZIPOutputStream(output).use{it.write(ByteArray(65537))}
        assertTrue(runCatching{PairingQr.decode("NSH1:"+Base64.getUrlEncoder().withoutPadding().encodeToString(output.toByteArray()))}.isFailure)
    }
}
