package dev.n2k02.nshield
import org.junit.Assert.*
import org.junit.Test
class ForwardMetricsTest{
 @Test fun parsesMetrics(){val m=ForwardMetrics.read(LongArray(13){it.toLong()})!!;assertEquals(3L,m.wifiDown);assertEquals(6L,m.mobileUp);assertEquals(11L,m.failed);assertNull(ForwardMetrics.read(LongArray(3)));assertNull(ForwardMetrics.read(LongArray(13){-1}))}
 @Test fun downloadRate(){assertEquals(8.0,DownloadSample(1_000_000,1000).mbps,0.0001);assertEquals(0.0,DownloadSample(1,0).mbps,0.0)}
}
