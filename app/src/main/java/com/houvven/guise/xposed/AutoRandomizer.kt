package com.houvven.guise.xposed

import android.util.Log
import androidx.core.content.edit
import com.houvven.guise.util.android.Randoms
import com.houvven.guise.xposed.config.ModuleConfig

/**
 * AutoRandomizer — re-rolls the *unique-identity* fields of a ModuleConfig
 * whenever the target app's data has been cleared, then persists the new
 * config through the remote preferences so hooks in the same process
 * start-up (and the Guise UI afterwards) see the fresh values.
 *
 * IMPORTANT design constraints (learned from the broken first version):
 * 1. NEVER touch the Build/device-profile fields here.  The manual flow that
 *    is proven to work (randomize unique IDs only, keep the real device
 *    model) is exactly what we replicate.  Changing brand/model/sdkInt from
 *    inside the target process produced unusable identities.
 * 2. Persist via [ModernXposedPreferences] (the remote prefs obtained from
 *    the Xposed service).  PackageConfig.safePrefs depends on
 *    ContextAmbient, which only exists in the Guise UI process — calling it
 *    here threw and killed the entire hook setup.
 * 3. The whole entry point is wrapped in runCatching: a failure here must
 *    degrade to "no re-roll", never to "no hooks".
 *
 * Detection strategy
 * ------------------
 * A tiny marker file inside the target app's own files directory
 * (/data/data/<pkg>/files/.guise_ar).  We run inside the target process, so
 * we hold the app's own uid and can create/write that path.  Clearing app
 * data removes it; absence at start-up means "data was wiped" → re-roll.
 */
internal object AutoRandomizer {

    private const val TAG = "Guise/AutoRandom"
    private const val MARKER_FILENAME = ".guise_ar"

    /**
     * Entry point called from HookInit right after PackageConfig.doRefresh().
     * No-ops when [ModuleConfig.autoRandomOnFreshInstall] is false or the
     * marker file is present (normal launch).
     */
    fun maybeRandomizeOnFreshStart(packageName: String) {
        runCatching {
            val config = PackageConfig.current
            if (!config.autoRandomOnFreshInstall) return

            val markerFile = java.io.File("/data/data/$packageName/files", MARKER_FILENAME)
            if (markerFile.exists()) return   // normal launch — nothing to do

            // Data was cleared (or first launch with the flag on) — re-roll.
            randomize(config)

            // Marker only after a successful persist; on failure we simply
            // retry on the next launch.
            markerFile.parentFile?.mkdirs()
            markerFile.writeText(Randoms.uuidNoDash())
        }.onFailure { e ->
            // Absolute worst case: log and continue with the existing config
            // so hook setup still runs.
            Log.w(TAG, "auto-random failed, continuing with saved config", e)
        }
    }

    /**
     * Delete the marker so the **next** launch triggers a re-roll.
     * Exposed for a future Guise UI "re-roll on next launch" action.
     */
    fun scheduleReroll(packageName: String) {
        runCatching {
            java.io.File("/data/data/$packageName/files", MARKER_FILENAME).delete()
        }
    }

    /**
     * Re-rolls ONLY the unique-identity fields, mirroring the manual flow
     * that is proven to work:
     *   imei, androidId, phoneNum, serialNumber, wifiMacAddress,
     *   widevineSpoofEnabled (MediaDrmHook already yields fresh bytes per
     *   process), batteryLevel.
     * Build/device profile, location, language, time-zone, Wi-Fi SSID, SIM,
     * version fields are all left untouched.
     */
    fun randomize(config: ModuleConfig) {
        config.imei         = Randoms.randomIMEI()
        config.androidId    = Randoms.randomAndroidId()
        config.phoneNum     = Randoms.randomPhoneNum()
        config.serialNumber = Randoms.randomSerialNumber()
        config.wifiMacAddress = Randoms.randomMacAddress()
        config.widevineSpoofEnabled = true
        config.widevineDeviceId = Randoms.randomWidevineDeviceId()
        config.batteryLevel  = (40..95).random()

        // Persist through the remote preferences — the same store that
        // PackageConfig.doRefresh() reads, and that syncs back to the Guise
        // app's storage.  Never touch ContextAmbient here (UI-process only).
        val prefs = ModernXposedPreferences.current
        prefs.edit(commit = true) {
            putString(config.packageName, config.toJson())
        }

        // Make this process's hooks see the new values immediately.
        PackageConfig.current = config

        Log.i(TAG, "Re-rolled identity: imei=${config.imei} " +
            "androidId=${config.androidId} serial=${config.serialNumber}")
    }
}
