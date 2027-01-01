package dev.n2k02.nshield

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.SettingsInputAntenna
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

/** Follows VRec's Shizuku connection page, with NShield-specific grants. */
@Composable
internal fun ShizukuSettingsPage(state:PrivilegeState?,busy:Boolean,onRefresh:()->Unit,onAuthorize:()->Unit,onGrant:()->Unit){
    val context=LocalContext.current
    val ready=state?.ready==true
    val connected=state?.serverOnline==true
    val authorized=state?.shellAuthorized==true
    Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(14.dp)){
        Card(shape=RoundedCornerShape(28.dp),colors=CardDefaults.cardColors(containerColor=MaterialTheme.colorScheme.surfaceContainerHigh)){
            Column(Modifier.fillMaxWidth().padding(20.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
                Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)){
                    Icon(Icons.Rounded.SettingsInputAntenna,null,modifier=Modifier.size(30.dp),tint=MaterialTheme.colorScheme.primary)
                    Column{
                        Text("Shizuku status",style=MaterialTheme.typography.titleLarge)
                        Text("Secure shell service",style=MaterialTheme.typography.bodySmall)
                    }
                }
                StatusPill(if(state==null)"Checking connection" else if(ready)"CONNECTED · SHELL READY" else "ACTION REQUIRED",ready)
                Text(state?.detail?:"Checking live Shizuku authorization.",style=MaterialTheme.typography.bodyMedium)
                when(state?.action){
                    SetupAction.CONNECT->Button(enabled=!busy,onClick={
                        val opened=runCatching{
                            val intent=context.packageManager.getLaunchIntentForPackage("moe.shizuku.privileged.api")
                                ?:context.packageManager.getLaunchIntentForPackage("dev.n2k02.localadb")
                            if(intent==null)false else {context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));true}
                        }.getOrDefault(false)
                        if(!opened)runCatching{context.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse("https://shizuku.rikka.app/guide/setup/")))}
                        onRefresh()
                    },modifier=Modifier.fillMaxWidth().heightIn(min=48.dp)){Text("Open Shizuku")}
                    SetupAction.AUTHORIZE->Button(enabled=!busy,onClick=onAuthorize,modifier=Modifier.fillMaxWidth().heightIn(min=48.dp)){Text("Authorize Shizuku")}
                    else->{}
                }
            }
        }
        Card(shape=RoundedCornerShape(24.dp),colors=CardDefaults.cardColors(containerColor=MaterialTheme.colorScheme.surfaceContainerLow)){
            Column(Modifier.fillMaxWidth().padding(18.dp),verticalArrangement=Arrangement.spacedBy(14.dp)){
                Text("Connection diagnostics",style=MaterialTheme.typography.titleMedium)
                ShizukuDiagnosticRow("Server",if(state==null)"CHECKING" else if(connected)"ONLINE" else "OFFLINE",connected)
                HorizontalDivider()
                ShizukuDiagnosticRow("Shell access",if(state==null)"CHECKING" else if(authorized)"GRANTED" else "NOT VERIFIED",authorized)
                HorizontalDivider()
                ShizukuDiagnosticRow("Shell identity",if(authorized)"UID 2000" else "NOT VERIFIED",authorized)
                HorizontalDivider()
                ShizukuDiagnosticRow("Network permission",if(state==null)"CHECKING" else if(state.writeGranted)"GRANTED" else "REQUIRED",state?.writeGranted==true)
                HorizontalDivider()
                ShizukuDiagnosticRow("Usage access",if(state?.usageGranted==true)"GRANTED" else "NEEDED FOR SAFE CHANGES",state?.usageGranted==true)
            }
        }
        Card(shape=RoundedCornerShape(24.dp),colors=CardDefaults.cardColors(containerColor=MaterialTheme.colorScheme.surfaceContainerLow)){
            Column(Modifier.fillMaxWidth().padding(18.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
                Text("Manage access",style=MaterialTheme.typography.titleMedium)
                if(state?.action==SetupAction.GRANT)Button(enabled=!busy,onClick=onGrant,modifier=Modifier.fillMaxWidth().heightIn(min=48.dp)){Text(if(busy)"Granting…" else "Grant network permission")}
                if(state!=null&&!ready)OutlinedButton(enabled=!busy,onClick={
                    runCatching{context.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse("https://shizuku.rikka.app/guide/setup/")))}
                },modifier=Modifier.fillMaxWidth()){Text("Shizuku setup guide")}
                if(state!=null&&!state.usageGranted){
                    OutlinedButton(enabled=!busy,onClick={
                        runCatching{context.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))}
                    },modifier=Modifier.fillMaxWidth()){Text("Allow Usage Access")}
                    Text("Usage Access provides foreground evidence for safe routing changes and automatic installation. Without it, NShield will not initiate new routing changes or install automatically.",style=MaterialTheme.typography.bodySmall)
                }
                OutlinedButton(enabled=!busy,onClick=onRefresh,modifier=Modifier.fillMaxWidth()){Text("Refresh connection status")}
                Text("Android system routing • No VPN",style=MaterialTheme.typography.bodySmall)
            }
        }

    }
}
@Composable internal fun ShizukuDiagnosticRow(label:String,badge:String,good:Boolean){
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
        Text(label,modifier=Modifier.weight(1f))
        StatusPill(badge,good)
    }
}
