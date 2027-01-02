package dev.n2k02.nshield
import org.junit.Assert.*
import org.junit.Test
class SessionHealthTest{
 @Test fun shortLossRecovers(){val h=SessionHealth();assertFalse(h.expired(false,0));assertFalse(h.expired(false,14999));assertFalse(h.expired(true,15000));assertFalse(h.expired(false,16000));assertTrue(h.expired(false,31000))}
 @Test fun clockResetRestartsGrace(){val h=SessionHealth();h.expired(false,1000);assertFalse(h.expired(false,500));assertTrue(h.expired(false,15500))}

    @org.junit.Test fun recoveryBackoffAndSafety(){
        org.junit.Assert.assertEquals(listOf(2000L,5000L,10000L,30000L,30000L),(0..4).map(RecoveryPolicy::delayMs))
        org.junit.Assert.assertTrue(RecoveryPolicy.mayRetry(true,true,true,true))
        for(i in 0..3){
            val inputs=BooleanArray(4){it!=i}
            org.junit.Assert.assertFalse(RecoveryPolicy.mayRetry(inputs[0],inputs[1],inputs[2],inputs[3]))
        }
    }
}
