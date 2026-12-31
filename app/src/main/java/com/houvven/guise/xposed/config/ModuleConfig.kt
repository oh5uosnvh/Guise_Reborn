package com.houvven.guise.xposed.config

import com.houvven.guise.xposed.PackageConfig
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.json.Json

@Serializable
data class ModuleConfig(
    @Transient var packageName: String = "",
    var enabled: Boolean = true,
    var brand: String = "",
    var manufacturer: String = "",
    var model: String = "",
    var product: String = "",
    var device: String = "",
    var board: String = "",
    var hardware: String = "",
    var buildId: String = "",
    var androidVersion: String = "",
    var sdkInt: Int = -1,
    var densityDpi: Int = -1,
    var networkType: Int = HooksValue.NET_UNHOOK,
    var fingerPrint: String = "",
    var wifiSSID: String = "",
    var wifiBSSID: String = "",
    var wifiMacAddress: String = "",
    var simOperator: String = "",
    var simOperatorName: String = "",
    var simCountry: String = "",
    var imei: String = "",
    var phoneNum: String = "",
    var androidId: String = "",
    var lac: Int = -1,
    var cid: Int = -1,
    var language: String = "",
    var timeZone: String = "",
    var longitude: Double = -1.0,
    var latitude: Double = -1.0,
    var randomOffset: Boolean = false,
    var randomOffsetMeters: Double = DEFAULT_RANDOM_OFFSET_METERS,
    var makeWifiLocationFail: Boolean = false,
    var makeCellLocationFail: Boolean = false,

    var versionCode: Int = -1,
    var versionName: String = "",
    var batteryLevel: Int = -1,
    var screenshotsFlag: Int = HooksValue.SCREENSHOTS_UNHOOK,
    var passContacts: Boolean = false,
    var passPhoto: Boolean = false,
    var passVideo: Boolean = false,
    var passAudio: Boolean = false,
    var passApplications: Boolean = false,
    // Spoof Widevine MediaDrm deviceUniqueId — defeats hardware-bound device binding
    // used by apps that fingerprint devices via DRM (e.g. error 1046 in some VPN apps).
    var widevineSpoofEnabled: Boolean = false,
    // Stable 32-hex (16-byte) Widevine deviceUniqueId. Empty = auto-generate on
    // first hook and persist. Kept across process restarts so the derived
    // "mdrm"+md5(...) device id stays constant; re-rolled by AutoRandomizer on
    // app-data clear.
    var widevineDeviceId: String = "",
    // Spoof Build.SERIAL / ro.serialno / ro.boot.serialno — the hardware serial number
    // exposed by device_info_plus and read by some apps as a secondary device fingerprint.
    var serialNumber: String = "",
    // When true: on every fresh app-data wipe (clear data / reinstall), Guise
    // automatically generates a brand-new device identity before any hook runs.
    // The user never needs to open Guise and tap "random" again.
    var autoRandomOnFreshInstall: Boolean = false,
) {
    val isEnable: Boolean get() = enabled

    fun toJson() = json.encodeToString(serializer(), this)

    fun hasSameParameters(other: ModuleConfig): Boolean =
        copy(packageName = "", enabled = false) == other.copy(packageName = "", enabled = false)

    fun parameterSignature(): String =
        json.encodeToString(serializer(), copy(packageName = "", enabled = false))

    fun toModuleConfigState() = ModuleConfigState.of(this)

    companion object {
        const val DEFAULT_RANDOM_OFFSET_METERS = 5.0
        const val MAX_RANDOM_OFFSET_METERS = 100_000.0

        private val json = Json { ignoreUnknownKeys = true }

        fun fromJson(value: String) = json.decodeFromString(serializer(), value)

        fun get(packageName: String): ModuleConfig {
            val config = PackageConfig.safePrefs.getString(packageName, null)?.let { fromJson(it) }
            config?.packageName = packageName
            return config ?: ModuleConfig(packageName = packageName, enabled = false)
        }

        fun getAllSaved(): List<ModuleConfig> =
            PackageConfig.safePrefs.all.mapNotNull { (packageName, value) ->
                val json = value as? String ?: return@mapNotNull null
                runCatching { fromJson(json) }.getOrNull()?.apply {
                    this.packageName = packageName
                }
            }
    }
}
