package dev.n2k02.nshield
object NativeCore {
    val available = try { System.loadLibrary("nshield"); true } catch (_: LinkageError) { false } catch (_: SecurityException) { false }
    @JvmStatic external fun rate(rx: Long, tx: Long, now: Long, lastRx: Long, lastTx: Long, lastMs: Long, vpn: Boolean): DoubleArray?
    @JvmStatic external fun distributeWeighted(uids:IntArray,weights:LongArray,existing:IntArray,wifiKbps:Int,cellKbps:Int):IntArray?
    @JvmStatic external fun distribute(uids:IntArray, existing:IntArray, wifiKbps:Int, cellKbps:Int):IntArray?
}
