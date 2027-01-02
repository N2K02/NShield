package dev.n2k02.nshield
import org.junit.Assert.*
import org.junit.Test
class CalibrationLoadPolicyTest{
    private fun evaluate(cpu:Double?=null,mem:Double?=null,low:Boolean?=false,
                         avail:Long?=150,total:Long?=1000,threshold:Long?=50,lag:Long?=null)=
        CalibrationLoadPolicy.evaluate(cpu,mem,low,avail,total,threshold,lag)
    @Test fun readsOnlyValidSomePressure(){
        assertEquals(26.9,CalibrationLoadPolicy.psiAvg10("some avg10=26.9 avg60=2.0 avg300=0.1 total=42")!!,0.001)
        assertEquals(0.0,CalibrationLoadPolicy.psiAvg10("some avg10=0.00")!!,0.001)
        for(s in listOf(null,"full avg10=90","some avg10=NaN","some avg10=101","some avg10=-1","some avg60=2"))
            assertNull(CalibrationLoadPolicy.psiAvg10(s))
    }
    @Test fun pressureAndLowMemoryDeferOptionalTests(){
        assertEquals(CalibrationLoadBlocker.CPU_PRESSURE,evaluate(cpu=26.9))
        assertEquals(CalibrationLoadBlocker.CPU_PRESSURE,evaluate(cpu=20.0))
        assertEquals(CalibrationLoadBlocker.MEMORY_PRESSURE,evaluate(mem=10.0))
        assertEquals(CalibrationLoadBlocker.LOW_MEMORY,evaluate(low=true))
        assertEquals(CalibrationLoadBlocker.LOW_MEMORY,evaluate(avail=80))
        assertEquals(CalibrationLoadBlocker.LOW_MEMORY,evaluate(avail=100,threshold=100))
        assertEquals(CalibrationLoadBlocker.MEMORY_UNKNOWN,evaluate(avail=null))
        assertEquals(CalibrationLoadBlocker.MEMORY_UNKNOWN,evaluate(total=0))
    }
    @Test fun restrictedProcfsUsesConservativeFallback(){
        assertEquals(CalibrationLoadBlocker.SCHEDULER_BUSY,evaluate(lag=100))
        assertEquals(CalibrationLoadBlocker.NONE,evaluate(lag=15))
        assertEquals(CalibrationLoadBlocker.NONE,evaluate(cpu=19.9,mem=9.9))
        assertEquals(CalibrationLoadBlocker.LOW_MEMORY,evaluate(cpu=0.0,low=true))
    }
}
