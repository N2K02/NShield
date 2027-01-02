package dev.n2k02.nshield
object NativeCore {
    val available = try { System.loadLibrary("nshield"); true } catch (_: LinkageError) { false } catch (_: SecurityException) { false }
    /** 0: socket binding accepted; positive: errno; negative: unsupported/invalid. No traffic is sent. */
    @JvmStatic external fun probeSocketBinding(networkHandle:Long):Int
    @JvmStatic external fun startPlanningWorker():Boolean
    @JvmStatic external fun stopPlanningWorker()
    @JvmStatic external fun observePlanningWorker(wifi:Long,mobile:Long,now:Long,elapsed:Long,wifiRx:Long,wifiTx:Long,mobileRx:Long,mobileTx:Long)
    @JvmStatic external fun localWeights(wifi:Long,mobile:Long,now:Long,wifiDown:Int,wifiUp:Int,mobileDown:Int,mobileUp:Int):IntArray?
    @JvmStatic external fun rate(rx: Long, tx: Long, now: Long, lastRx: Long, lastTx: Long, lastMs: Long, vpn: Boolean): DoubleArray?
    @JvmStatic external fun resetDemand(epoch:Long)
    @JvmStatic external fun sampleDemand(epoch:Long,now:Long,ids:IntArray,down:LongArray,up:LongArray):LongArray?
    @JvmStatic external fun measuredCapacity(wifi:Long,mobile:Long,now:Long):IntArray?
    @JvmStatic external fun recommendDemand(epoch:Long,observedAt:Long,now:Long,nextMove:Long,mobile:IntArray,fixed:IntArray,foreground:IntArray,classes:IntArray,evidence:LongArray,policy:Boolean):IntArray?
    @JvmStatic external fun observeDemandBalance(epoch:Long,now:Long,mobile:IntArray,paired:LongArray,verified:Boolean):Int
    @JvmStatic external fun cellularMode(hardware:Int,observed:Boolean,data:Int,slots:IntArray):Int
    @JvmStatic external fun wifiWorkers(solo:Long,parallel:Long,overlap:Long,allowed:Boolean):Int
    @JvmStatic external fun liveMove(uids:IntArray,down:LongArray,up:LongArray,current:IntArray,locked:IntArray,wifiDown:Int,wifiUp:Int,mobileDown:Int,mobileUp:Int):Int
    @JvmStatic external fun distributeDirectional(uids:IntArray,down:LongArray,up:LongArray,existing:IntArray,wifiDown:Int,wifiUp:Int,mobileDown:Int,mobileUp:Int):IntArray?
    @JvmStatic external fun distributeDirectionalProtected(uids:IntArray,down:LongArray,up:LongArray,existing:IntArray,protected:IntArray,wifiDown:Int,wifiUp:Int,mobileDown:Int,mobileUp:Int):IntArray?
    @JvmStatic external fun distributeWeighted(uids:IntArray,weights:LongArray,existing:IntArray,wifiKbps:Int,cellKbps:Int):IntArray?
    @JvmStatic external fun parallelPayloads(wifiKbps:Int,mobileKbps:Int,totalBytes:Int):IntArray?
    @JvmStatic external fun deadlinePayloads(sampleBytes:Int,wifiElapsed:Int,wifiBody:Int,mobileElapsed:Int,mobileBody:Int,totalBytes:Int):IntArray?
    @JvmStatic external fun calibratedWeights(wifiSolo:Int,mobileSolo:Int,wifiParallel:Int,mobileParallel:Int):IntArray?
    @JvmStatic external fun feedbackWeight(wifiBytes:Long,mobileBytes:Long,intervals:Int,wifiWeight:Int,mobileWeight:Int):Int
    @JvmStatic external fun distribute(uids:IntArray, existing:IntArray, wifiKbps:Int, cellKbps:Int):IntArray?
}
