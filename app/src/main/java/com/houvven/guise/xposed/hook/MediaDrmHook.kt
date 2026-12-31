package com.houvven.guise.xposed.hook

import android.media.MediaDrm
import androidx.core.content.edit
import com.houvven.guise.util.android.Randoms
import com.houvven.guise.xposed.LoadPackageHandler
import com.houvven.guise.xposed.ModernXposedPreferences
import com.houvven.ktx_xposed.hook.beforeHookedMethod
import com.houvven.ktx_xposed.hook.beforeHookAllMethods
import com.houvven.ktx_xposed.hook.findClassIfExists
import com.houvven.ktx_xposed.logger.XposedLogger
import com.houvven.ktx_xposed.utils.runXposedCatching
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Proxy
import java.util.UUID

/**
 * Hook MediaDrm to spoof the Widevine device unique ID.
 *
 * Many apps (e.g. VPN/proxy clients, streaming) call
 * MediaDrm(WIDEVINE_UUID).getPropertyByteArray("deviceUniqueId") and use the
 * result as a hardware-bound device fingerprint sent to their backend.
 *
 * The spoofed value is persisted in ModuleConfig.widevineDeviceId so it stays
 * STABLE across process restarts. Re-rolled only when AutoRandomizer runs
 * (after app-data clear).
 */
class MediaDrmHook : LoadPackageHandler {

    companion object {
        private val WIDEVINE_UUID = UUID(-0x121074568629b532L, -0x5c37d8232ae2de13L)
        private const val PROP_DEVICE_UNIQUE_ID = "deviceUniqueId"
        private const val BITBOO_PACKAGE = "com.omer.bitboo"
        private val ECHECK_SUFFIX = Regex("h\\d+_m\\d+_l\\d+$")
    }

    private fun stableHex(): String {
        val cfg = config
        var hex = cfg.widevineDeviceId
        if (hex.length != 32 || !hex.all { it in "0123456789abcdef" }) {
            hex = Randoms.randomWidevineDeviceId()
            cfg.widevineDeviceId = hex
            runCatching {
                ModernXposedPreferences.current.edit(commit = true) {
                    putString(cfg.packageName, cfg.toJson())
                }
            }.onFailure { XposedLogger.d("MediaDrmHook: persist widevineDeviceId failed: $it") }
        }
        return hex
    }

    private fun hexToBytes(hex: String): ByteArray =
        ByteArray(hex.length / 2) { i ->
            hex.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }

    override fun onHook() {
        hookMediaDrmJava()
        hookMediaDrmNativeClass()
        if (config.packageName == BITBOO_PACKAGE) {
            hookBitBooChannel()
        }
    }

    private fun hookMediaDrmJava() {
        runXposedCatching("MediaDrm.getPropertyByteArray") {
            MediaDrm::class.java.beforeHookedMethod(
                "getPropertyByteArray",
                String::class.java
            ) { param ->
                val propertyName = param.args[0] as? String ?: return@beforeHookedMethod
                if (propertyName == PROP_DEVICE_UNIQUE_ID) {
                    param.result = hexToBytes(stableHex())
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
                    param.result = stableHex()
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
                    param.result = hexToBytes(stableHex())
                }
            }
        }
    }

    /**
     * BitBoo 4.0.0 only exposes device identity through its Flutter channel
     * "flutter.bitbo/bridge": did -> native getWidevineId(), echeck -> native
     * environment scan (returns "<cpu>_<sensors>_<sensors>_h<H>_m<M>_l<L>").
     * We wrap the Result object so the values the Dart side receives are
     * stable and clean.
     */
    private fun hookBitBooChannel() {
        runXposedCatching("BitBoo.channel") {
            val activityInner = findClassIfExists("com.omer.bitboo.MainActivity\$2") ?: return@runXposedCatching
            val methodCallCls = findClassIfExists("io.flutter.plugin.common.MethodCall") ?: return@runXposedCatching
            val resultCls = findClassIfExists("io.flutter.plugin.common.MethodChannel\$Result") ?: return@runXposedCatching

            activityInner.beforeHookedMethod("onMethodCall", methodCallCls, resultCls) { param ->
                val call = param.args[0] ?: return@beforeHookedMethod
                val methodName = runCatching {
                    call.javaClass.getField("method").get(call) as? String
                }.getOrNull() ?: return@beforeHookedMethod
                val original = param.args[1] ?: return@beforeHookedMethod
                if (methodName != "did" && methodName != "echeck") return@beforeHookedMethod
                param.args[1] = wrapResult(original, resultCls, methodName)
            }
        }
    }

    private fun wrapResult(original: Any, resultCls: Class<*>, methodName: String): Any {
        val handler = InvocationHandler { proxy, method, args ->
            if (method.name == "success" && args != null && args.isNotEmpty()) {
                val value = args[0]
                val replaced: Any? = when {
                    methodName == "did" && value is String -> "mdrm" + md5Hex(stableHex())
                    methodName == "echeck" && value is String ->
                        value.replace(ECHECK_SUFFIX, "h0_m0_l0")
                    else -> value
                }
                if (replaced !== value) {
                    XposedLogger.d("BitBooChannel: $methodName result rewritten")
                    val success = resultCls.getMethod("success", Any::class.java)
                    return@InvocationHandler success.invoke(original, replaced)
                }
            }
            method.invoke(original, *(args ?: emptyArray()))
        }
        return Proxy.newProxyInstance(resultCls.classLoader, arrayOf(resultCls), handler)
    }

    private fun md5Hex(s: String): String {
        val md = java.security.MessageDigest.getInstance("MD5")
        return md.digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
    }
}
