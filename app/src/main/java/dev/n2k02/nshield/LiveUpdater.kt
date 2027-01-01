package dev.n2k02.nshield

import android.app.Activity
import android.content.Context
import android.os.Build
import dev.n2k02.updater.UpdateConfig
import dev.n2k02.updater.UpdateInstallGuard
import dev.n2k02.updater.UpdateStatus
import dev.n2k02.updater.UpdaterController
import kotlinx.coroutines.flow.MutableStateFlow

/** Shared updater for NShield. No network measurement service is stopped by update checks. */
internal object LiveUpdater {
    private lateinit var app: Context
    private var instance: UpdaterController? = null
    val experimentalEnabled = MutableStateFlow(false)
    // Manual installation retains user confirmation, but requires explicit OFF to
    // prevent a pending persistent ON start from racing the system installer.
    val installGuard = UpdateInstallGuard { !ShieldRun.enabled.value && ShieldRun.admission.availableForInstall() &&
        ShieldState.status.value == "Stopped" && !SystemRouting(app).pending }

    fun init(context: Context) {
        app = context.applicationContext
        if (instance != null) return
        experimentalEnabled.value = prefs().getBoolean("experimentalEnabled", installedExperimental())
        instance = create()
    }

    private fun installedExperimental():Boolean = runCatching {
        app.packageManager.getPackageInfo(app.packageName,0).versionName?.contains("-experimental.",ignoreCase=true)==true
    }.getOrDefault(false)

    private fun prefs() = app.getSharedPreferences("app_updater", Context.MODE_PRIVATE)

    @Suppress("DEPRECATION")
    private fun versionCode(): Long {
        val info = app.packageManager.getPackageInfo(app.packageName, 0)
        return if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
    }

    private fun create() = UpdaterController(
        context = app,
        config = UpdateConfig(
            repository = "N2K02/NShield",
            packageName = app.packageName,
            installedVersionCode = versionCode(),
            experimentalEnabled = experimentalEnabled.value,
        ),
        offerPreferences = prefs(),
    ).also { it.configureAutoInstall(NShieldUpdateAdmission.guard(app)) }

    val controller: UpdaterController get() = requireNotNull(instance)

    fun setExperimentalEnabled(enabled: Boolean) {
        if (enabled == experimentalEnabled.value || controller.autoInstallRunning.value) return
        controller.cancel()
        prefs().edit().putBoolean("experimentalEnabled", enabled).apply()
        experimentalEnabled.value = enabled
        instance = create()
        controller.check(manual = true)
    }

    fun onResume(activity: Activity) {
        controller.onHostResume(activity, installGuard)
    }
}
