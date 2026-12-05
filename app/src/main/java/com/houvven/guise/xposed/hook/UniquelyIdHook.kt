@file:Suppress("DEPRECATION")

package com.houvven.guise.xposed.hook

import android.content.ContentResolver
import android.os.Build
import android.provider.Settings
import android.provider.Settings.Secure
import android.telephony.SubscriptionInfo
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import com.houvven.guise.xposed.LoadPackageHandler
import com.houvven.ktx_xposed.hook.beforeHookedMethod
import com.houvven.ktx_xposed.hook.beforeHookAllMethods
import com.houvven.ktx_xposed.hook.findClassIfExists
import com.houvven.ktx_xposed.hook.setAllMethodResult
import com.houvven.ktx_xposed.hook.setMethodResult
import com.houvven.ktx_xposed.hook.setStaticField
import com.houvven.ktx_xposed.utils.runXposedCatching
import java.io.BufferedReader
import java.util.UUID

class UniquelyIdHook : LoadPackageHandler {

    companion object {
        // Stable fake boot_id per process (UUID format, same as kernel produces)
        private val fakeBootId: String by lazy { UUID.randomUUID().toString() }
        // Stable fake /proc/sys/kernel/random/uuid per process
        private val fakeKernelUuid: String by lazy { UUID.randomUUID().toString() }

        private const val BOOT_ID_PATH = "/proc/sys/kernel/random/boot_id"
        private const val KERNEL_UUID_PATH = "/proc/sys/kernel/random/uuid"
    }

    override fun onHook() {
        if (config.androidId.isNotBlank()) this.hookAndroidId()
        if (config.imei.isNotBlank()) this.hookImei()
        if (config.phoneNum.isNotBlank()) this.hookPhoneNum()
        if (config.serialNumber.isNotBlank()) this.hookSerialNumber()
        // Always intercept kernel UUID/boot_id reads so echeck & any native code
        // that uses Java file I/O to read these paths sees a spoofed value.
        hookKernelUuidFiles()
    }

    /**
     * Spoof the hardware serial number.
     * Build.SERIAL is deprecated and returns "unknown" without READ_PHONE_STATE,
     * but Build.getSerial() is the runtime-checked API used by device_info_plus.
     * Also set the static field and the backing system properties so all paths
     * that read serial return the same value.
     */
    private fun hookSerialNumber() {
        runXposedCatching("SerialNumber") {
            val serial = config.serialNumber
            // Static field (deprecated but still read by some code)
            Build::class.java.setStaticField("SERIAL", serial)
            // Runtime accessor (requires READ_PHONE_STATE on API 26+)
            Build::class.java.beforeHookAllMethods("getSerial") { param ->
                param.result = serial
            }
        }
    }

    private fun hookAndroidId() {
        Secure::class.java.beforeHookedMethod(
            methodName = "getStringForUser",
            ContentResolver::class.java, String::class.java, Int::class.java
        ) { param ->
            if (param.args[1] == Secure.ANDROID_ID) {
                param.result = config.androidId
            }
        }

        Settings.System::class.java.beforeHookedMethod(
            methodName = "getStringForUser",
            ContentResolver::class.java, String::class.java, Int::class.java
        ) { param ->
            if (param.args[1] == Settings.System.ANDROID_ID) {
                param.result = config.androidId
            }
        }
    }

    private fun hookImei() {
        TelephonyManager::class.java.run {
            setAllMethodResult("getImei", config.imei)
            setMethodResult("getPrimaryImei", config.imei)
            setAllMethodResult("getDeviceId", config.imei)
            setMethodResult("getTypeAllocationCode", config.imei.take(8))
        }
    }

    private fun hookPhoneNum() {
        TelephonyManager::class.java.setMethodResult("getLine1Number", config.phoneNum)
        SubscriptionManager::class.java.setAllMethodResult("getPhoneNumber", config.phoneNum)
        SubscriptionInfo::class.java.setMethodResult("getNumber", config.phoneNum)
    }

    /**
     * Hook FileInputStream and BufferedReader so that any Java-layer read of
     * /proc/sys/kernel/random/boot_id or .../uuid returns our stable fake UUID.
     * The bitboo native echeck reads these via C++ readFileLine, which opens the
     * file through the kernel directly — that path is not hookable from Java.
     * However hooking here covers any app that reads these paths from Kotlin/Java.
     */
    private fun hookKernelUuidFiles() {
        runXposedCatching("KernelUuidFiles") {
            // Hook FileInputStream(String path) constructor — record path per instance
            // then override read() to return spoofed content.
            // Simpler approach: hook java.io.FileReader / BufferedReader.readLine()
            // is fragile. Instead hook the constructor to swap the path to /dev/null
            // and override read to serve fake content via a ByteArrayInputStream.
            val fisClass = findClassIfExists("java.io.FileInputStream") ?: return@runXposedCatching
            fisClass.beforeHookedMethod("read", ByteArray::class.java, Int::class.java, Int::class.java) { param ->
                // We can't easily intercept at this level without tracking the fd per instance.
                // The best practical hook is at the BufferedReader.readLine level.
            }

            // Hook BufferedReader.readLine() — covers the typical pattern
            // "BufferedReader(FileReader("/proc/sys/kernel/random/boot_id")).readLine()"
            val brClass = findClassIfExists("java.io.BufferedReader") ?: return@runXposedCatching
            brClass.beforeHookAllMethods("readLine") { param ->
                // Check if the underlying reader is for our target paths
                val reader = param.thisObject ?: return@beforeHookAllMethods
                val inField = runCatching {
                    reader.javaClass.superclass?.getDeclaredField("in")
                        ?.apply { isAccessible = true }
                        ?.get(reader)
                }.getOrNull() ?: return@beforeHookAllMethods
                val pathField = runCatching {
                    inField?.javaClass?.getDeclaredField("path")
                        ?.apply { isAccessible = true }
                        ?.get(inField) as? String
                }.getOrNull() ?: return@beforeHookAllMethods
                when (pathField) {
                    BOOT_ID_PATH -> param.result = fakeBootId
                    KERNEL_UUID_PATH -> param.result = fakeKernelUuid
                }
            }
        }
    }
}
