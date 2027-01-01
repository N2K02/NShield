package dev.n2k02.nshield
object NativeCore {
    val available = try { System.loadLibrary("nshield"); true } catch (_: LinkageError) { false } catch (_: SecurityException) { false }
    /** 0: socket binding accepted; positive: errno; negative: unsupported/invalid. No traffic is sent. */
    @JvmStatic external fun probeSocketBinding(networkHandle:Long):Int
    @JvmStatic external fun reserveQuic():Long
    @JvmStatic external fun quicStatus(id:Long):Int
    @JvmStatic external fun quicTraffic(id:Long):LongArray?
    @JvmStatic external fun stopQuic(id:Long)
    @JvmStatic external fun releaseQuic(id:Long)
    @JvmStatic external fun replaceQuicSocket(id:Long,lane:Int,fd:Int):Boolean
    @JvmStatic external fun attachQuicTun(id:Long,fd:Int):Boolean
    @JvmStatic external fun runQuic(id:Long,wifi:Int,mobile:Int,host:String,address:String,leaf:ByteArray,ca:ByteArray,signer:NativeQuicSigner):Int
    @JvmStatic external fun runBonding(tun:Int,wifi:Int,mobile:Int,wifiWeight:Int,mobileWeight:Int):Int
    @JvmStatic external fun reserveEmbeddedRelay():Long
    @JvmStatic external fun runEmbeddedRelay(id:Long,dir:String,host:String):Int
    @JvmStatic external fun stopEmbeddedRelay(id:Long)
    @JvmStatic external fun embeddedRelayStatus(id:Long):Int
    @JvmStatic external fun startLocalServer():Boolean
    @JvmStatic external fun stopLocalServer()
    @JvmStatic external fun observeLocalServer(wifi:Long,mobile:Long,now:Long,elapsed:Long,wifiRx:Long,wifiTx:Long,mobileRx:Long,mobileTx:Long)
    @JvmStatic external fun localWeights(wifi:Long,mobile:Long,now:Long,wifiDown:Int,wifiUp:Int,mobileDown:Int,mobileUp:Int):IntArray?
    @JvmStatic external fun rate(rx: Long, tx: Long, now: Long, lastRx: Long, lastTx: Long, lastMs: Long, vpn: Boolean): DoubleArray?
    @JvmStatic external fun distributeDirectional(uids:IntArray,down:LongArray,up:LongArray,existing:IntArray,wifiDown:Int,wifiUp:Int,mobileDown:Int,mobileUp:Int):IntArray?
    @JvmStatic external fun distributeWeighted(uids:IntArray,weights:LongArray,existing:IntArray,wifiKbps:Int,cellKbps:Int):IntArray?
    @JvmStatic external fun parallelPayloads(wifiKbps:Int,mobileKbps:Int,totalBytes:Int):IntArray?
    @JvmStatic external fun calibratedWeights(wifiSolo:Int,mobileSolo:Int,wifiParallel:Int,mobileParallel:Int):IntArray?
    @JvmStatic external fun feedbackWeight(wifiBytes:Long,mobileBytes:Long,intervals:Int,wifiWeight:Int,mobileWeight:Int):Int
    @JvmStatic external fun distribute(uids:IntArray, existing:IntArray, wifiKbps:Int, cellKbps:Int):IntArray?
}
