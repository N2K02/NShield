package dev.n2k02.nshield

/** Classifies the configured route, not the actual sockets of another app. */
internal enum class AppConnection(val label:String){
    ACCELERATOR("Accelerator"), WIFI("Normal Wi-Fi"), MOBILE("Normal mobile"), UNKNOWN("Not verified")
}
internal data class AppRoutingSnapshot(
    val preferredUids:Set<Int>?,
    val defaultConnection:AppConnection,
    val acceleratorPackages:Set<String>,
    val sessionUncertain:Boolean
)
internal data class AppConnectionRow(val app:InstalledApp,val connection:AppConnection)
internal object AppRoutingPolicy{
    fun classify(pkg:String,uid:Int?,excluded:Set<String>,snapshot:AppRoutingSnapshot):AppConnection{
        if(uid==null||snapshot.preferredUids==null||snapshot.sessionUncertain)return AppConnection.UNKNOWN
        if(pkg !in excluded&&pkg in snapshot.acceleratorPackages)
            return if(uid in snapshot.preferredUids)AppConnection.ACCELERATOR else AppConnection.UNKNOWN
        return if(uid in snapshot.preferredUids)AppConnection.MOBILE else snapshot.defaultConnection
    }
    fun filter(rows:List<AppConnectionRow>,connection:AppConnection?,query:String):List<AppConnectionRow>{
        val q=query.trim()
        return rows.filter{(connection==null||it.connection==connection)&&(it.app.title.contains(q,true)||it.app.pkg.contains(q,true))}
            .sortedWith(compareBy({it.app.title.lowercase(java.util.Locale.ROOT)},{it.app.pkg}))
    }
}
