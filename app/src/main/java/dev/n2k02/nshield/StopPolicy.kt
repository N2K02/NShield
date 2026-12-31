package dev.n2k02.nshield

/** Keep the Stop action available for a saved routing journal even if no service runs. */
internal object StopPolicy {
    fun needsStop(status:String,native:Boolean,forward:Boolean,pending:Boolean):Boolean =
        status!="Stopped"||native||forward||pending
    fun canRestore(native:Boolean,forward:Boolean,status:String):Boolean =
        !native&&!forward&&status=="Stopped"
    fun completed(status:String,native:Boolean,forward:Boolean,pending:Boolean):Boolean =
        !needsStop(status,native,forward,pending)
}
