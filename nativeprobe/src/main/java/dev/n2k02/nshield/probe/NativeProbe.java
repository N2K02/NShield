package dev.n2k02.nshield.probe;
import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.os.Bundle;
import android.util.Log;
import java.lang.reflect.Method;
import java.util.Arrays;

/** Signed instrumentation of the installed APK's real JNI, no target library in fixture. */
public final class NativeProbe extends Instrumentation {
    private boolean guardOnly=false;
    @Override public void onCreate(Bundle args){super.onCreate(args);guardOnly=args!=null&&"true".equals(args.getString("guard"));start();}
    /** Actual target's admission gate, read-only routing state. No test hook in product. */
    private void guardCheck(boolean expectIdle) throws Exception {
        Context context=getTargetContext();
        Class<?> gate=context.getClassLoader().loadClass("dev.n2k02.nshield.NShieldUpdateAdmission");
        Method preflight=gate.getMethod("preflight",Context.class);
        Method acquire=gate.getMethod("tryAcquire",Context.class);
        boolean idle=(Boolean)preflight.invoke(null,context);
        check(idle==expectIdle,expectIdle?"known idle not proven":"unknown usage must block");
        Object lease=acquire.invoke(null,context);
        if(!expectIdle){check(lease==null,"unknown usage lease not allowed");return;}
        check(lease!=null,"real host idle lease");
        try{
            check(!(Boolean)preflight.invoke(null,context),"second update cannot race lease");
            check(acquire.invoke(null,context)==null,"exclusive update admission");
            Method still=gate.getMethod("stillIdle",Context.class,lease.getClass());
            check((Boolean)still.invoke(null,context,lease),"real final idle recheck");
            Class<?> state=context.getClassLoader().loadClass("dev.n2k02.nshield.ShieldRun");
            Object coordinator=state.getField("INSTANCE").get(null);
            Object admission=state.getMethod("getAdmission").invoke(coordinator);
            check(admission.getClass().getMethod("reserve",boolean.class).invoke(admission,true)==null,
                "verified install lease blocks actual service-start reservation");
        }finally{((AutoCloseable)lease).close();}
        check((Boolean)preflight.invoke(null,context),"failed/abandoned lease closes and returns idle admission");
    }
    private static void check(boolean b,String label){if(!b)throw new AssertionError(label);}
    @Override public void onStart(){
        Bundle result=new Bundle();
        try{
            if(guardOnly){
                guardCheck(true);
                result.putString("stream","\nNSHIELD_HOST_IDLE_LEASE_PASSED\n");
                finish(Activity.RESULT_OK,result);return;
            }
            guardCheck(false);
            Class<?> bridge=getTargetContext().getClassLoader().loadClass("dev.n2k02.nshield.NativeCore");
            Method start=bridge.getMethod("startPlanningWorker"),stop=bridge.getMethod("stopPlanningWorker");
            check((Boolean)start.invoke(null),"worker start");
            try{
                Method sample=bridge.getMethod("sampleDemand",long.class,long.class,int[].class,long[].class,long[].class);
                Method plan=bridge.getMethod("recommendDemand",long.class,long.class,long.class,long.class,int[].class,int[].class,int[].class,int[].class,long[].class,boolean.class);
                int[] ids={10001,10002,10003,10004};
                long[] zero={0,0,0,0};
                check(Arrays.equals((long[])sample.invoke(null,1L,0L,ids,zero,zero),new long[]{1}),"baseline");
                long[] first=(long[])sample.invoke(null,1L,120000L,ids,new long[]{2000000,30000000,500000,0},new long[]{2000000,1000000,100000,0});
                check(first[0]==0&&first[11]==1,"busy");
                sample.invoke(null,1L,240000L,ids,new long[]{2000000,60000000,500000,0},new long[]{2000000,2000000,100000,0});
                long[] ready=(long[])sample.invoke(null,1L,360000L,ids,new long[]{2000000,90000000,500000,0},new long[]{2000000,3000000,100000,0});
                check(ready.length==15&&ready[3]==1125000L&&ready[7]==1125000L&&ready[11]==0&&ready[12]==1,"quiet directional forecast");
                long[] links={360000,1,100000,50000,80,15,5,1,1,360000,1,20000,10000,20,3,0,1,1};
                int[] classes={2,1,0,0},mobile={10003},empty={};
                int[] active=(int[])plan.invoke(null,1L,360000L,360000L,0L,mobile,empty,new int[]{10001,10002},classes,links,true);
                check(active[0]==0,"ongoing call and video protected");
                int[] idle=(int[])plan.invoke(null,1L,360000L,360000L,0L,mobile,empty,new int[]{10002},classes,links,true);
                check(idle[0]==10001&&idle[1]==9,"future verified realtime latency");
                int[] blocked=(int[])plan.invoke(null,1L,360000L,360000L,360001L,mobile,empty,new int[]{10002},classes,links,true);
                check(blocked[0]==0&&blocked[1]==1,"cooldown");
                check(sample.invoke(null,1L,360100L,new int[]{10001},zero,zero)==null,"malformed shape");
                bridge.getMethod("resetDemand",long.class).invoke(null,2L);
                check(sample.invoke(null,1L,480000L,ids,zero,zero)==null,"stale generation");
                check(Arrays.equals((long[])sample.invoke(null,2L,480000L,ids,zero,zero),new long[]{1}),"new identity baseline");
            } finally {stop.invoke(null);}
            result.putString("stream","\nNSHIELD_NATIVE_ASSERTIONS_PASSED\n");
            finish(Activity.RESULT_OK,result);
        }catch(Throwable t){result.putString("stream",Log.getStackTraceString(t));finish(Activity.RESULT_CANCELED,result);}
    }
}
