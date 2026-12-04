package com.houvven.guise.xposed.hook

import android.media.MediaDrm
import com.houvven.guise.xposed.LoadPackageHandler
import com.houvven.ktx_xposed.hook.beforeHookedMethod
import com.houvven.ktx_xposed.hook.beforeHookAllMethods
import com.houvven.ktx_xposed.hook.findClassIfExists
import com.houvven.ktx_xposed.logger.XposedLogger
import com.houvven.ktx_xposed.utils.runXposedCatching
import java.util.UUID
import kotlin.random.Random

/**
 * Hook MediaDrm to spoof the Widevine device unique ID.
 *
 * Many apps (e.g. VPN/proxy clients, streaming) call
 * MediaDrm(WIDEVINE_UUID).getPropertyByteArray("deviceUniqueId") and use the
 * result as a hardware-bound device fingerprint sent to their backend.  This
 * hook intercepts that call and returns a stable-per-process random byte array
 * so each app launch (after data wipe) is seen as a fresh device.
 *
 * Also hooks getPropertyString("deviceUniqueId") for apps that read the string
 * variant, and hooks the native JNI symbol name used by some apps that call
 * MediaDrm indirectly via their own native layer.
 */
class MediaDrmHook : LoadPackageHandler {

    companion object {
        // Lazily generated once per process — stable within a single app run,
        // fresh after a data-clear or Xposed restart (which re-injects the module).
        private val fakeDeviceIdBytes: ByteArray by lazy {
            Random.Default.nextBytes(16)
        }

        private val fakeDeviceIdHex: String by lazy {
            fakeDeviceIdBytes.joinToString("") { "%02x".format(it) }
        }

        // Widevine UUID constant — same value the app uses to construct MediaDrm
        private val WIDEVINE_UUID = UUID(-0x121074568629b532L, -0x5c37d8232ae2de13L)

        private const val PROP_DEVICE_UNIQUE_ID = "deviceUniqueId"
    }

    override fun onHook() {
        hookMediaDrmJava()
        hookMediaDrmNativeClass()
    }

    private fun hookMediaDrmJava() {
        runXposedCatching("MediaDrm.getPropertyByteArray") {
            MediaDrm::class.java.beforeHookedMethod(
                "getPropertyByteArray",
                String::class.java
            ) { param ->
                val propertyName = param.args[0] as? String ?: return@beforeHookedMethod
                if (propertyName == PROP_DEVICE_UNIQUE_ID) {
                    param.result = fakeDeviceIdBytes.copyOf()
                    XposedLogger.d("MediaDrmHook: spoofed deviceUniqueId (bytes)")
                }
            }
        }

        runXposedCatching("MediaDrm.getPropertyString") {
            MediaDrm::class.java.beforeHookedMethod(
                "getPropertyString",
                String::class.java
            ) { param ->
                val propertyName = param.args[0] as? String ?: return@beforeHookedMethod
                if (propertyName == PROP_DEVICE_UNIQUE_ID) {
                    param.result = fakeDeviceIdHex
                    XposedLogger.d("MediaDrmHook: spoofed deviceUniqueId (string)")
                }
            }
        }
    }

    // Some apps call MediaDrm via a hidden/internal class on older API levels.
    private fun hookMediaDrmNativeClass() {
        runXposedCatching("android.media.MediaDrmEngine") {
            val cls = findClassIfExists("android.media.MediaDrmEngine") ?: return@runXposedCatching
            cls.beforeHookAllMethods("getPropertyByteArray") { param ->
                val propertyName = param.args.firstOrNull() as? String ?: return@beforeHookAllMethods
                if (propertyName == PROP_DEVICE_UNIQUE_ID) {
                    param.result = fakeDeviceIdBytes.copyOf()
                }
            }
        }
    }
}
