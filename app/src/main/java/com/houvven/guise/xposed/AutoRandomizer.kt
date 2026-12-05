package com.houvven.guise.xposed

import android.util.Log
import androidx.core.content.edit
import com.houvven.guise.util.android.Randoms
import com.houvven.guise.xposed.config.ModuleConfig

/**
 * AutoRandomizer — re-rolls every identity field in a ModuleConfig whenever the
 * target app's data has been cleared, then persists the new config so hooks in the
 * same process start-up see the fresh values.
 *
 * Detection strategy
 * ------------------
 * A tiny marker file is written inside the target app's own files directory
 * (/data/data/<pkg>/files/.guise_ar).  Because we run *inside* the target
 * app's process we have full permission to read/write that path.  When the
 * user clears app data the file disappears; we detect the absence and
 * re-randomize.  Guise's own remote prefs (which survive a target-app data
 * clear) are used only to persist the updated config JSON.
 */
internal object AutoRandomizer {

    private const val TAG = "Guise/AutoRandom"
    private const val MARKER_FILENAME = ".guise_ar"

    // ---------------------------------------------------------------------------
    // Public API
    // ---------------------------------------------------------------------------

    /**
     * Entry point called from HookInit right after PackageConfig.doRefresh().
     * No-ops if [ModuleConfig.autoRandomOnFreshInstall] is false.
     */
    fun maybeRandomizeOnFreshStart(packageName: String) {
        val config = PackageConfig.current
        if (!config.autoRandomOnFreshInstall) return

        val markerFile = java.io.File("/data/data/$packageName/files", MARKER_FILENAME)
        if (markerFile.exists()) return   // normal launch — do nothing

        // Data was cleared (or first ever launch with the flag on) — re-roll.
        randomize(config)

        // Write the marker so the next normal launch is NOT re-rolled.
        runCatching {
            markerFile.parentFile?.mkdirs()
            markerFile.writeText(Randoms.uuidNoDash())
        }.onFailure { e ->
            Log.w(TAG, "Could not write AR marker for $packageName: ${e.message}")
        }
    }

    /**
     * Delete the marker so the **next** launch triggers a re-roll.
     * Exposed for the Guise UI "Re-roll on next launch" button.
     */
    fun scheduleReroll(packageName: String) {
        runCatching {
            java.io.File("/data/data/$packageName/files", MARKER_FILENAME).delete()
        }
    }

    // ---------------------------------------------------------------------------
    // Core randomization
    // ---------------------------------------------------------------------------

    /**
     * Fills all identity fields with fresh random values, persists the config,
     * and updates [PackageConfig.current] so subsequent hooks see the new values
     * within the same process start-up.
     *
     * Randomized:  Build identity, IMEI, Android ID, phone number, serial number,
     *              Wi-Fi MAC, BSSID, Widevine spoof flag, battery level.
     * Preserved:   Location, language, time-zone, Wi-Fi SSID, SIM operator,
     *              version code/name — these are user-intentional settings.
     */
    fun randomize(config: ModuleConfig) {
        Log.i(TAG, "Auto-randomizing identity for ${config.packageName}")

        val profile = DEVICE_PROFILES.random()
        val av      = profile.androidVersion
        val buildId = Randoms.randomBuildId(av)

        config.brand          = profile.brand
        config.manufacturer   = profile.manufacturer
        config.model          = profile.model
        config.product        = profile.product
        config.device         = profile.device
        config.board          = profile.board
        config.hardware       = profile.hardware
        config.androidVersion = av
        config.sdkInt         = profile.sdkInt
        config.buildId        = buildId
        config.fingerPrint    = Randoms.randomFingerprint(
            brand          = profile.brand,
            product        = profile.product,
            device         = profile.device,
            androidVersion = av,
            buildId        = buildId,
        )

        config.imei         = Randoms.randomIMEI()
        config.androidId    = Randoms.randomAndroidId()
        config.phoneNum     = Randoms.randomPhoneNum()
        config.serialNumber = Randoms.randomSerialNumber()

        config.wifiMacAddress    = Randoms.randomMacAddress()
        config.wifiBSSID         = Randoms.randomMacAddress()
        config.widevineSpoofEnabled = true
        config.batteryLevel      = (40..95).random()

        PackageConfig.safePrefs.edit(commit = true) {
            putString(config.packageName, config.toJson())
        }
        PackageConfig.current = config

        Log.i(TAG, "Done: brand=${config.brand} model=${config.model} " +
            "imei=${config.imei} androidId=${config.androidId}")
    }

    // ---------------------------------------------------------------------------
    // Curated device profiles
    // Each entry is a real production device; all fields are mutually consistent.
    // ---------------------------------------------------------------------------

    private data class DeviceProfile(
        val brand: String,
        val manufacturer: String,
        val model: String,
        val product: String,
        val device: String,
        val board: String,
        val hardware: String,
        val androidVersion: String,
        val sdkInt: Int,
    )

    private val DEVICE_PROFILES = listOf(
        DeviceProfile("samsung","samsung","SM-S928B","star2qltechn","star2qltechn","msm8998","qcom","15",35),
        DeviceProfile("samsung","samsung","SM-A556E","a55xeea","a55x","mt6878","mt6878","14",34),
        DeviceProfile("samsung","samsung","SM-G991B","o1sxxx","o1s","lahaina","qcom","13",33),
        DeviceProfile("google","Google","Pixel 9 Pro","tokay","tokay","tokay","tokay","15",35),
        DeviceProfile("google","Google","Pixel 8","shiba","shiba","shiba","shiba","14",34),
        DeviceProfile("google","Google","Pixel 7a","lynx","lynx","lynx","lynx","14",34),
        DeviceProfile("xiaomi","Xiaomi","23116PN5BC","missi","missi","pineapple","qcom","14",34),
        DeviceProfile("xiaomi","Xiaomi","2312DRA50G","diting","diting","diting","qcom","13",33),
        DeviceProfile("OnePlus","OnePlus","CPH2581","OnePlus12","OP594FL1","kalama","qcom","14",34),
        DeviceProfile("OPPO","OPPO","CPH2525","OP4F9FL1","OP4F9FL1","cape","qcom","13",33),
        DeviceProfile("vivo","vivo","V2309A","PD2309F_EX","vivo","mt6855","mt6855","13",33),
        DeviceProfile("HONOR","HONOR","ANY-AN00","ANY-AN00","ANY-AN00","kirin9000s","kirin9000s","13",33),
    )
}
