package dev.n2k02.nshield.probe;
import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.view.accessibility.AccessibilityNodeInfo;
import java.io.File;
import java.io.FileOutputStream;
import android.os.Bundle;
import android.util.Log;
import java.lang.reflect.Method;
import java.util.Arrays;

/** Signed instrumentation of the installed APK's real JNI, no target library in fixture. */
public final class NativeProbe extends Instrumentation {
    private boolean guardOnly=false,wifiOnlyFixture=false;
    @Override public void onCreate(Bundle args){super.onCreate(args);guardOnly=args!=null&&"true".equals(args.getString("guard"));wifiOnlyFixture=args!=null&&"true".equals(args.getString("wifiOnly"));start();}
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
    private AccessibilityNodeInfo label(AccessibilityNodeInfo n,String wanted,boolean switchOnly){
        if(n==null)return null;
        if((wanted.contentEquals(n.getText()==null?"":n.getText())||
            wanted.contentEquals(n.getContentDescription()==null?"":n.getContentDescription()))&&
            (!switchOnly||n.isCheckable()))return n;
        for(int i=0;i<n.getChildCount();i++){
            AccessibilityNodeInfo found=label(n.getChild(i),wanted,switchOnly);
            if(found!=null)return found;
        }
        return null;
    }
    private AccessibilityNodeInfo scrollable(AccessibilityNodeInfo n){
        if(n==null)return null;if(n.isScrollable())return n;
        for(int i=0;i<n.getChildCount();i++){AccessibilityNodeInfo found=scrollable(n.getChild(i));if(found!=null)return found;}
        return null;
    }
    /** Actual signed target UI using synthetic known-no-SIM evidence only.
     * No production override, telephony setting or test permission grant. */
    @SuppressWarnings({"rawtypes","unchecked"})
    private void wifiOnlyScenario()throws Exception{
        Context c=getTargetContext();ClassLoader loader=c.getClassLoader();
        Class<?> bridge=loader.loadClass("dev.n2k02.nshield.NativeCore");
        Method mode=bridge.getMethod("cellularMode",int.class,boolean.class,int.class,int[].class);
        check((Integer)mode.invoke(null,1,false,1,new int[]{1,1})==2,"signed no-SIM Rust classification");
        check((Integer)mode.invoke(null,0,false,-1,new int[]{})==1,"signed no-hardware classification");
        check((Integer)mode.invoke(null,1,false,0,new int[]{2})==4,"disabled SIM not absent");
        check((Integer)mode.invoke(null,1,false,1,new int[]{1,0})==0,"unknown slot not absent");
        check((Integer)mode.invoke(null,1,false,1,new int[]{1,2})==3,"active second SIM");
        Method workers=bridge.getMethod("wifiWorkers",long.class,long.class,long.class,boolean.class);
        check((Integer)workers.invoke(null,1150L,1000L,400L,true)==2,"measured two-worker recommendation");
        check((Integer)workers.invoke(null,1149L,1000L,400L,true)==1,"no material parallel benefit");
        check((Integer)workers.invoke(null,1150L,1000L,0L,true)==0,"no overlap no evidence");
        // Launch the actual signed MainActivity. Inject synthetic evidence by its
        // own StateFlow only in the signed instrumented process; no override in APK.
        Intent intent=new Intent().setClassName(c.getPackageName(),"dev.n2k02.nshield.MainActivity")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK|Intent.FLAG_ACTIVITY_CLEAR_TASK);
        Activity activity=startActivitySync(intent);waitForIdleSync();
        Class<?> shield=loader.loadClass("dev.n2k02.nshield.ShieldState");
        Object state=shield.getField("INSTANCE").get(null);
        Method getter=Arrays.stream(shield.getMethods()).filter(m->m.getName().startsWith("getCellularMode")&&m.getParameterCount()==0)
            .findFirst().orElseThrow(()->new IllegalStateException("Cellular mode getter missing"));
        Object flow=getter.invoke(state);
        Class<?> stateFlow=loader.loadClass("kotlinx.coroutines.flow.MutableStateFlow");
        Method setValue=stateFlow.getMethod("setValue",Object.class),getValue=stateFlow.getMethod("getValue");
        Object previous=getValue.invoke(flow);
        Object noSim=Enum.valueOf((Class)loader.loadClass("dev.n2k02.nshield.CellularMode"),"NO_SIM");
        Class<?> run=loader.loadClass("dev.n2k02.nshield.ShieldRun");
        Object coordinator=run.getField("INSTANCE").get(null);
        Method set=run.getMethod("set",Context.class,boolean.class);
        try{
            runOnMainSync(()->{try{setValue.invoke(flow,noSim);check((Boolean)set.invoke(coordinator,c,true),"persisted synthetic ON");}
                catch(Exception e){throw new RuntimeException(e);}});
            AccessibilityNodeInfo root=null;boolean shown=false;
            for(int i=0;i<25;i++){
                Thread.sleep(200);root=getUiAutomation().getRootInActiveWindow();
                AccessibilityNodeInfo sw=label(root,"Accelerator power",true);
                if(label(root,"Wi-Fi diagnostics",false)!=null&&sw!=null&&sw.isChecked()){shown=true;break;}
            }
            check(shown,"actual Wi-Fi-only Home and checked ON switch");
            check(label(root,"Mobile data",false)==null,"absent cellular card hidden");
            boolean wifiCard=label(root,"Wi-Fi",false)!=null;
            for(int i=0;i<3&&!wifiCard;i++){
                AccessibilityNodeInfo sc=scrollable(root);if(sc==null||!sc.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD))break;
                Thread.sleep(350);root=getUiAutomation().getRootInActiveWindow();
                check(label(root,"Mobile data",false)==null,"absent cellular card hidden when scrolling");
                wifiCard=label(root,"Wi-Fi",false)!=null;
            }
            check(wifiCard,"actual Wi-Fi card retained");
            Bitmap image=getUiAutomation().takeScreenshot();
            if(image!=null){try(FileOutputStream out=new FileOutputStream(new File(c.getCacheDir(),"nshield-no-sim-ui.png"))){image.compress(Bitmap.CompressFormat.PNG,100,out);}finally{image.recycle();}}
        }finally{
            runOnMainSync(()->{try{set.invoke(coordinator,c,false);setValue.invoke(flow,previous);activity.finish();}
                catch(Exception e){throw new RuntimeException(e);}});
        }
    }
    private static void check(boolean b,String label){if(!b)throw new AssertionError(label);}
    @Override public void onStart(){
        Bundle result=new Bundle();
        try{
            if(wifiOnlyFixture){
                wifiOnlyScenario();
                result.putString("stream","\nNSHIELD_SYNTHETIC_NO_SIM_SIGNED_UI_AND_JNI_PASSED\n");
                finish(Activity.RESULT_OK,result);return;
            }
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
