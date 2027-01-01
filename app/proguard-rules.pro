-keep class dev.n2k02.nshield.NativeCore { *; }

-keep class dev.n2k02.nshield.NetworkGrantService { public <init>(); *; }

# Retain only the exact real host admission reflection entry points exercised by
# signed nativeprobe. No test-mode controls or activity/service exports in APK.
-keep,allowoptimization class dev.n2k02.nshield.NShieldUpdateAdmission {
    public static boolean preflight(android.content.Context);
    public static dev.n2k02.nshield.RunAdmission$Lease tryAcquire(android.content.Context);
    public static boolean stillIdle(android.content.Context, dev.n2k02.nshield.RunAdmission$Lease);
}
-keep,allowoptimization class dev.n2k02.nshield.ShieldRun {
    public static final dev.n2k02.nshield.ShieldRun INSTANCE;
    public dev.n2k02.nshield.RunAdmission getAdmission();
}
-keep,allowoptimization class dev.n2k02.nshield.RunAdmission {
    public java.lang.Long reserve(boolean);
}
-keep,allowoptimization class dev.n2k02.nshield.RunAdmission$Lease {
    public void close();
}
