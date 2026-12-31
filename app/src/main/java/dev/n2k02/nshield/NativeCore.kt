package dev.n2k02.nshield
object NativeCore {
    val available = try { System.loadLibrary("nshield"); true } catch (_: LinkageError) { false } catch (_: SecurityException) { false }
    @JvmStatic external fun query(packet: ByteArray): ByteArray?
    @JvmStatic external fun matchesDns(query:ByteArray,answer:ByteArray):Boolean
    @JvmStatic external fun blocked(query: ByteArray, rules: String): Boolean
    @JvmStatic external fun error(query: ByteArray, code: Int): ByteArray?
    @JvmStatic external fun reply(packet: ByteArray, answer: ByteArray): ByteArray?
    @JvmStatic external fun rate(rx: Long, tx: Long, now: Long, lastRx: Long, lastTx: Long, lastMs: Long, vpn: Boolean): DoubleArray?
    @JvmStatic external fun cacheReset(session: Long)
    @JvmStatic external fun cacheGet(session: Long, query: ByteArray, now: Long): ByteArray?
    @JvmStatic external fun cachePut(session: Long, query: ByteArray, answer: ByteArray, now: Long)
    @JvmStatic external fun distributeWeighted(uids:IntArray,weights:LongArray,existing:IntArray,wifiKbps:Int,cellKbps:Int):IntArray?
    @JvmStatic external fun distribute(uids:IntArray, existing:IntArray, wifiKbps:Int, cellKbps:Int):IntArray?
    @JvmStatic external fun forwardPrepare(id:Long):Boolean
    @JvmStatic external fun forwardUpdate(id:Long,wifi:Long,mobile:Long,wifiKbps:Int,mobileKbps:Int)
    @JvmStatic external fun forwardRun(service:android.net.VpnService,fd:Int,id:Long):Int
    @JvmStatic external fun forwardStop(id:Long)
    @JvmStatic external fun forwardStats(id:Long):LongArray?
}
