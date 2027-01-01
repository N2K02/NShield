package dev.n2k02.nshield
import androidx.annotation.Keep
import java.security.PrivateKey
import java.security.Signature
/** Only signs TLS handshake input from the native rustls client. No key export. */
@Keep
class NativeQuicSigner(private val key:PrivateKey){
    @Keep fun sign(message:ByteArray):ByteArray{
        require(message.size in 1..65536)
        return Signature.getInstance("SHA256withECDSA").apply{initSign(key);update(message)}.sign()
    }
}
