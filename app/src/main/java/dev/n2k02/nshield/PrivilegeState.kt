package dev.n2k02.nshield
internal enum class ShellConnection { OFFLINE, UNSUPPORTED, UNAUTHORIZED, AUTHORIZED }
internal enum class SetupAction { UNAVAILABLE, CONNECT, AUTHORIZE, GRANT, GRANT_UNAVAILABLE, READY }
internal data class ShellGrant(val name:String,val granted:Boolean?)
internal data class PrivilegeState(val connection:ShellConnection,val writeGranted:Boolean,val supported:Boolean,val grants:List<ShellGrant> = emptyList()){
    val action:SetupAction get()=when{
        !supported||connection==ShellConnection.UNSUPPORTED->SetupAction.UNAVAILABLE
        connection==ShellConnection.OFFLINE->SetupAction.CONNECT
        connection==ShellConnection.UNAUTHORIZED->SetupAction.AUTHORIZE
        writeGranted->SetupAction.READY
        grants.any{it.name=="WRITE_SECURE_SETTINGS"&&it.granted==false}->SetupAction.GRANT_UNAVAILABLE
        else->SetupAction.GRANT
    }
    val ready get()=action==SetupAction.READY
    val title get()=when(action){
        SetupAction.UNAVAILABLE->"System mode unavailable"
        SetupAction.CONNECT->"Shizuku disconnected"
        SetupAction.AUTHORIZE->"Authorization required"
        SetupAction.GRANT->"One permission required"
        SetupAction.GRANT_UNAVAILABLE->"Permission unavailable"
        SetupAction.READY->"System accelerator ready"
    }
    val detail get()=when(action){
        SetupAction.UNAVAILABLE->"Requires Android 13 or newer and a supported primary-user ADB shell."
        SetupAction.CONNECT->"Start Shizuku or LocalADB, then return here."
        SetupAction.AUTHORIZE->"Allow NShield to connect to Shizuku."
        SetupAction.GRANT->"Grant access to save and restore system network preferences."
        SetupAction.GRANT_UNAVAILABLE->"The connected shell cannot grant this permission. Local VPN mode is still available."
        SetupAction.READY->"All required permissions are granted. No further action needed."
    }
}
