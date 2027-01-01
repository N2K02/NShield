package dev.n2k02.nshield

import android.content.Context
import android.security.keystore.KeyProperties
import android.security.keystore.KeyProtection
import android.util.Base64
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.security.KeyFactory
import java.security.KeyStore
import java.security.PrivateKey
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.PKCS8EncodedKeySpec
import java.util.UUID
import javax.net.ssl.TrustManager
import javax.net.ssl.TrustManagerFactory

/** Pairing file is secret. Private key is imported into AndroidKeyStore,
 * never stored in preferences. The private CA is scoped to the relay TLS context. */
internal object BondingPreferences {
    private const val PREFIX="nshield-relay-"
    private fun prefs(context:Context)=context.getSharedPreferences("bonding_relay",Context.MODE_PRIVATE)
    private fun store()=KeyStore.getInstance("AndroidKeyStore").apply{load(null)}
    private fun decode(value:String)=Base64.decode(value,Base64.NO_WRAP)
    private fun cert(bytes:ByteArray)=CertificateFactory.getInstance("X.509")
        .generateCertificate(ByteArrayInputStream(bytes)) as X509Certificate
    fun load(context:Context):BondingConfig?{
        val p=prefs(context)
        val alias=p.getString("alias","").orEmpty()
        if(!alias.startsWith(PREFIX)||p.getString("ca","").isNullOrEmpty())return null
        return BondingConfig.parse(p.getString("host","").orEmpty(),alias)
    }
    fun importProfile(context:Context,input:InputStream):BondingConfig{
        val out=java.io.ByteArrayOutputStream()
        val buffer=ByteArray(4096)
        while(true){
            val n=input.read(buffer);if(n<0)break
            if(out.size()+n>65536)error("Pairing file too large")
            out.write(buffer,0,n)
        }
        val profile=JSONObject(out.toString("UTF-8"))
        require(profile.getInt("version")==1)
        val host=BondingConfig.normalizeHost(profile.getString("host"))?:error("Invalid relay address")
        val ca=cert(decode(profile.getString("ca")))
        val client=cert(decode(profile.getString("client_cert")))
        ca.checkValidity();client.checkValidity()
        require(ca.basicConstraints>=0&&client.basicConstraints<0)
        ca.verify(ca.publicKey);client.verify(ca.publicKey)
        require(client.extendedKeyUsage?.contains("1.3.6.1.5.5.7.3.2")==true)
        val keyBytes=decode(profile.getString("client_key"))
        val key=try{KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(keyBytes))}
            finally{keyBytes.fill(0)}
        val challenge=ByteArray(32).also{java.security.SecureRandom().nextBytes(it)}
        val signature=Signature.getInstance("SHA256withECDSA").apply{initSign(key);update(challenge)}.sign()
        require(Signature.getInstance("SHA256withECDSA").apply{initVerify(client.publicKey);update(challenge)}.verify(signature))
        val alias=PREFIX+UUID.randomUUID().toString()
        val ks=store()
        val old=load(context)?.alias
        try{
            ks.setEntry(alias,KeyStore.PrivateKeyEntry(key,arrayOf(client,ca)),
                KeyProtection.Builder(KeyProperties.PURPOSE_SIGN)
                    .setDigests(KeyProperties.DIGEST_SHA256,KeyProperties.DIGEST_SHA384,KeyProperties.DIGEST_SHA512).build())
            check(prefs(context).edit().putString("host",host).putString("alias",alias)
                .putString("ca",Base64.encodeToString(ca.encoded,Base64.NO_WRAP)).putString("addressHint",RelayDiscovery.numericAddress(profile.optString("address"))?.hostAddress.orEmpty()).putBoolean("internetApproved",false).commit())
        }catch(e:Exception){runCatching{ks.deleteEntry(alias)};throw e}
        if(old!=null)runCatching{ks.deleteEntry(old)}
        return BondingConfig(host,alias)
    }
    fun identity(context:Context,config:BondingConfig):Triple<PrivateKey,Array<X509Certificate>,Array<TrustManager>>{
        require(load(context)==config)
        val ks=store()
        val key=ks.getKey(config.alias,null) as PrivateKey
        val chain=ks.getCertificateChain(config.alias).map{it as X509Certificate}.toTypedArray()
        require(chain.isNotEmpty())
        val ca=cert(decode(prefs(context).getString("ca","").orEmpty()))
        ca.checkValidity()
        val trust=KeyStore.getInstance(KeyStore.getDefaultType()).apply{load(null);setCertificateEntry("relay-ca",ca)}
        val managers=TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply{init(trust)}.trustManagers
        return Triple(key,chain,managers)
    }
    fun quicCa(context:Context,config:BondingConfig):ByteArray{
        require(load(context)==config)
        return cert(decode(prefs(context).getString("ca","").orEmpty())).encoded
    }
    fun addressHint(context:Context,config:BondingConfig):java.net.Inet4Address?{
        require(load(context)==config)
        return RelayDiscovery.numericAddress(prefs(context).getString("addressHint",null))
    }
    fun rememberAddress(context:Context,config:BondingConfig,address:java.net.Inet4Address){
        if(load(context)==config)prefs(context).edit().putString("addressHint",address.hostAddress).apply()
    }
    fun internetApproved(context:Context)=load(context)!=null&&prefs(context).getBoolean("internetApproved",false)
    fun approveInternet(context:Context,approved:Boolean)=prefs(context).edit().putBoolean("internetApproved",approved).commit()
    fun clear(context:Context):Boolean{
        val old=load(context)?.alias
        if(!prefs(context).edit().clear().commit())return false
        if(old!=null)runCatching{store().deleteEntry(old)}
        return true
    }
}
