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
    public boolean set(android.content.Context, boolean);
}
-keep,allowoptimization class dev.n2k02.nshield.RunAdmission {
    public java.lang.Long reserve(boolean);
}
-keep,allowoptimization class dev.n2k02.nshield.RunAdmission$Lease {
    public void close();
}

# Signed synthetic no-SIM UI evidence: keep the existing observable mode name,
# not a test-specific production setter or an exported test activity.
-keepnames class dev.n2k02.nshield.ShieldState
-keepclassmembers class dev.n2k02.nshield.ShieldState {
    public static final dev.n2k02.nshield.ShieldState INSTANCE;
    public *** getCellularMode*(...);
}
-keep enum dev.n2k02.nshield.CellularMode { *; }
