package dev.n2k02.nshield
internal object StopPolicy {
    fun needsStop(status:String,active:Boolean,pending:Boolean)=status!="Stopped"||active||pending
    fun canRestore(active:Boolean,status:String)=!active&&status=="Stopped"
    fun completed(status:String,active:Boolean,pending:Boolean)=!needsStop(status,active,pending)
}
