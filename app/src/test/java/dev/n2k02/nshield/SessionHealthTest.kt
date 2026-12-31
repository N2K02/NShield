package dev.n2k02.nshield
import org.junit.Assert.*
import org.junit.Test
class SessionHealthTest{
 @Test fun shortLossRecovers(){val h=SessionHealth();assertFalse(h.expired(false,0));assertFalse(h.expired(false,14999));assertFalse(h.expired(true,15000));assertFalse(h.expired(false,16000));assertTrue(h.expired(false,31000))}
 @Test fun clockResetRestartsGrace(){val h=SessionHealth();h.expired(false,1000);assertFalse(h.expired(false,500));assertTrue(h.expired(false,15500))}
}
