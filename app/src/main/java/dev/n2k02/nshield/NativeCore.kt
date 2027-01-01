package dev.n2k02.nshield
object NativeCore {
    val available = try { System.loadLibrary("nshield"); true } catch (_: LinkageError) { false } catch (_: SecurityException) { false }
    @JvmStatic external fun rate(rx: Long, tx: Long, now: Long, lastRx: Long, lastTx: Long, lastMs: Long, vpn: Boolean): DoubleArray?
    @JvmStatic external fun distributeDirectional(uids:IntArray,down:LongArray,up:LongArray,existing:IntArray,wifiDown:Int,wifiUp:Int,mobileDown:Int,mobileUp:Int):IntArray?
    @JvmStatic external fun distributeWeighted(uids:IntArray,weights:LongArray,existing:IntArray,wifiKbps:Int,cellKbps:Int):IntArray?
    @JvmStatic external fun parallelPayloads(wifiKbps:Int,mobileKbps:Int,totalBytes:Int):IntArray?
    @JvmStatic external fun calibratedWeights(wifiSolo:Int,mobileSolo:Int,wifiParallel:Int,mobileParallel:Int):IntArray?
    @JvmStatic external fun feedbackWeight(wifiBytes:Long,mobileBytes:Long,intervals:Int,wifiWeight:Int,mobileWeight:Int):Int
    @JvmStatic external fun distribute(uids:IntArray, existing:IntArray, wifiKbps:Int, cellKbps:Int):IntArray?
}
