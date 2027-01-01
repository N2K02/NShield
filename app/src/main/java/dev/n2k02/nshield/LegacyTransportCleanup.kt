package dev.n2k02.nshield

import android.content.Context
import java.io.File
import java.security.KeyStore
import java.util.concurrent.atomic.AtomicBoolean

/** Remove only obsolete app-private relay credentials after upgrading from
 * the experimental transport builds. Never touch network rollback journals,
 * user exports, updater settings or other AndroidKeyStore aliases. */
internal object LegacyTransportCleanup {
    private val running=AtomicBoolean(false)
    fun start(context:Context){
        val prefs=context.getSharedPreferences("shield_migrations",Context.MODE_PRIVATE)
        if(prefs.getBoolean("relay_removed_v1",false)||!running.compareAndSet(false,true))return
        Thread({
            try{
                val store=KeyStore.getInstance("AndroidKeyStore").apply{load(null)}
                val aliases=store.aliases().toList().filter{it.startsWith("nshield-relay-")}
                aliases.forEach{store.deleteEntry(it)}
                val root=File(context.filesDir,"relay-identities")
                check(!root.exists()||root.deleteRecursively())
                val cache=File(context.cacheDir,"nshield-pairing-current.json")
                check(!cache.exists()||cache.delete())
                val backup=File(context.cacheDir,"nshield-pairing-current.json.bak")
                check(!backup.exists()||backup.delete())
                val pending=File(context.cacheDir,"nshield-pairing-current.json.new")
                check(!pending.exists()||pending.delete())
                check(context.deleteSharedPreferences("bonding_relay"))
                prefs.edit().putBoolean("relay_removed_v1",true).commit()
            }catch(_:Exception){
                // A failed migration is retried on a later app launch.
                ShieldState.log("Obsolete transport cleanup incomplete")
            }finally{running.set(false)}
        },"nshield-migration").start()
    }
}
