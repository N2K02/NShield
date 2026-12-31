package dev.n2k02.nshield
import android.content.SharedPreferences
import java.net.URI
import org.json.JSONArray
import org.json.JSONObject

internal data class DnsEndpoint(val id:String,val title:String,val endpoint:String,val custom:Boolean=false)
internal object DnsCatalog {
    const val LIMIT=32
    val defaults=Resolver.entries.map{DnsEndpoint(it.name,it.title,it.endpoint)}
    fun validUrl(raw:String):String? {
        val value=raw.trim()
        if(value.length !in 9..2048||value.any{it.isWhitespace()||it.isISOControl()})return null
        return runCatching{
            val uri=URI(value)
            if(!uri.scheme.equals("https",true)||uri.host.isNullOrBlank()||uri.rawUserInfo!=null||uri.rawFragment!=null||
                uri.port==0||uri.port>65535||uri.rawPath.isNullOrEmpty()||uri.rawPath=="/"||uri.rawAuthority.isNullOrBlank())null
            else uri.toASCIIString()
        }.getOrNull()
    }
    fun validName(raw:String):String?=raw.trim().takeIf{it.length in 1..64&&it.none{c->c.isISOControl()}}
    fun read(prefs:SharedPreferences):List<DnsEndpoint>{
        val raw=prefs.getString("customResolvers","[]")?:"[]"
        if(raw.length>100_000)return defaults
        val custom=runCatching{
            val array=JSONArray(raw)
            (0 until minOf(array.length(),LIMIT)).mapNotNull{i->
                val o=array.optJSONObject(i)?:return@mapNotNull null
                val id=o.optString("id");val name=validName(o.optString("title"))?:return@mapNotNull null
                val url=validUrl(o.optString("url"))?:return@mapNotNull null
                if(!id.matches(Regex("custom-[a-f0-9-]{36}")))null else DnsEndpoint(id,name,url,true)
            }.distinctBy{it.id}.distinctBy{it.endpoint}.filter{c->defaults.none{it.endpoint==c.endpoint}}
        }.getOrDefault(emptyList())
        return defaults+custom
    }
    fun selected(prefs:SharedPreferences):DnsEndpoint=read(prefs).firstOrNull{it.id==prefs.getString("resolver",null)}?:defaults.first()
    fun write(prefs:SharedPreferences,items:List<DnsEndpoint>,selected:String){
        val a=JSONArray()
        items.filter{it.custom}.take(LIMIT).forEach{a.put(JSONObject().put("id",it.id).put("title",it.title).put("url",it.endpoint))}
        prefs.edit().putString("customResolvers",a.toString()).putString("resolver",selected).apply()
    }
}
