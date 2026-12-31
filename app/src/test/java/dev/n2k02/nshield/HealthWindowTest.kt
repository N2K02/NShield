package dev.n2k02.nshield
import org.junit.Assert.*
import org.junit.Test
class HealthWindowTest{
    @Test fun startupMustVerify(){val h=HealthWindow(1000);assertFalse(h.expired(15999));assertTrue(h.expired(16000));assertFalse(h.verified)}
    @Test fun failedChecksAndRecovery(){val h=HealthWindow(0);h.record(true,1000);assertTrue(h.verified);h.record(false,2000);assertFalse(h.expired(2000));h.record(true,3000);h.record(false,4000);h.record(false,5000);assertTrue(h.expired(5000))}
    @Test fun stalledProbeExpires(){val h=HealthWindow(0);h.record(true,1000);assertFalse(h.expired(60999));assertTrue(h.expired(61000))}
}
