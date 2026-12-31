package dev.n2k02.nshield
import org.junit.Assert.*
import org.junit.Test
class AdaptiveFeedbackTest{
 @Test fun verifiedWindow(){val m=FeedbackMeter();val p=PairedTraffic(1000,TrafficDelta(100,200),TrafficDelta(400,500));repeat(29){assertNull(m.sample(p,true))};assertEquals(FeedbackWindow(9000,27000,30),m.sample(p,true));assertNull(m.sample(p,true))}
 @Test fun invalidResets(){val m=FeedbackMeter();val p=PairedTraffic(1000,TrafficDelta(1,1),TrafficDelta(2,2));repeat(29){m.sample(p,true)};assertNull(m.sample(p,false));assertNull(m.sample(p,true))}
 @Test fun hintExpiryAndBounds(){assertTrue(FeedbackPolicy.reusable(1000,2000,100,200,110,180));assertFalse(FeedbackPolicy.reusable(1000,1000+7*3600000,100,200,100,200));assertFalse(FeedbackPolicy.reusable(1000,2000,100,200,300,200));assertEquals(125,FeedbackPolicy.boost(100,125));assertEquals(Int.MAX_VALUE,FeedbackPolicy.boost(Int.MAX_VALUE,125))}
}
