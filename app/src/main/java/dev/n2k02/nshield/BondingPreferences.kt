package dev.n2k02.nshield

import android.content.Context

/** Store only relay identity and KeyChain alias, never certificate private keys. */
internal object BondingPreferences {
    private fun prefs(context:Context)=context.getSharedPreferences("bonding_relay",Context.MODE_PRIVATE)
    fun load(context:Context):BondingConfig?{
        val p=prefs(context)
        return BondingConfig.parse(p.getString("host","").orEmpty(),p.getString("alias","").orEmpty())
    }
    fun save(context:Context,config:BondingConfig)=prefs(context).edit()
        .putString("host",config.host).putString("alias",config.alias).commit()
    fun clear(context:Context)=prefs(context).edit().clear().commit()
}
