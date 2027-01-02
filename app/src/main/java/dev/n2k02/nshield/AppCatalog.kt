package dev.n2k02.nshield

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Process

internal data class AcceleratorApp(val app:InstalledApp,val uid:Int?,val system:Boolean)
internal enum class AcceleratorFilter(val label:String){ALL("All"),ENABLED("Enabled"),DISABLED("Disabled"),SYSTEM("System"),INSTALLED("Installed")}
internal object AcceleratorSelection {
    fun eligible(uid:Int,selfUid:Int,enabled:Boolean,persistent:Boolean,internet:Boolean,unique:Boolean):Boolean =
        uid in 10000..19999&&uid!=selfUid&&enabled&&!persistent&&internet&&unique
    fun enabled(app:AcceleratorApp,excluded:Set<String>)=app.uid!=null&&app.app.pkg !in excluded
    fun filter(apps:List<AcceleratorApp>,excluded:Set<String>,filter:AcceleratorFilter,query:String):List<AcceleratorApp>{
        val q=query.trim()
        return apps.filter{
            (it.app.title.contains(q,true)||it.app.pkg.contains(q,true))&&when(filter){
                AcceleratorFilter.ALL->true
                AcceleratorFilter.ENABLED->enabled(it,excluded)
                AcceleratorFilter.DISABLED->!enabled(it,excluded)
                AcceleratorFilter.SYSTEM->it.system
                AcceleratorFilter.INSTALLED->!it.system
            }
        }.sortedWith(compareBy({it.app.title.lowercase(java.util.Locale.ROOT)},{it.app.pkg}))
    }
}
internal object AppCatalog {
    /** Only ordinary primary-user application UIDs can be independently routed.
     * No core UID, persistent process, shared UID or self-routing. */
    fun eligibleUid(pm:PackageManager,info:ApplicationInfo):Int? {
        val uid=info.uid
        if(uid !in 10000..19999||uid==Process.myUid()||!info.enabled||(info.flags and ApplicationInfo.FLAG_PERSISTENT)!=0)return null
        val internet=pm.checkPermission(android.Manifest.permission.INTERNET,info.packageName)==PackageManager.PERMISSION_GRANTED
        val unique=pm.getPackagesForUid(uid)?.toSet()==setOf(info.packageName)
        return uid.takeIf{AcceleratorSelection.eligible(uid,Process.myUid(),info.enabled,(info.flags and ApplicationInfo.FLAG_PERSISTENT)!=0,internet,unique)}
    }
    fun all(context:Context):List<AcceleratorApp>{
        val pm=context.packageManager
        return pm.getInstalledApplications(0).distinctBy{it.packageName}.map{info->
            val title=runCatching{info.loadLabel(pm).toString()}.getOrDefault(info.packageName)
            AcceleratorApp(InstalledApp(info.packageName,title),runCatching{eligibleUid(pm,info)}.getOrNull(),
                (info.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP))!=0)
        }
    }
    fun candidates(context:Context,excluded:Set<String>):Map<Int,String>{
        val pm=context.packageManager
        return pm.getInstalledApplications(0).asSequence().filter{it.packageName !in excluded}
            .mapNotNull{info->runCatching{eligibleUid(pm,info)}.getOrNull()?.let{it to info.packageName}}.toMap()
    }
}
