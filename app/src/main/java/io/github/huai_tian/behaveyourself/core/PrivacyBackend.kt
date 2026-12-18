package io.github.huai_tian.behaveyourself.core

import android.content.Context
import android.hardware.SensorPrivacyManager
import android.os.Build
import android.os.Process
import io.github.huai_tian.behaveyourself.shizuku.ShizukuShellClient

data class RawPrivacySnapshot(
    val usersExitCode: Int,
    val usersOutput: String,
    val dumpExitCode: Int,
    val dumpOutput: String
)

/**
 * Abstraction seam for V1.0 (Shell via Shizuku UserService) and future backends.
 */
interface PrivacyBackend {
    fun isAuthorized(): Boolean
    fun requestPermissionIfNeeded(requestCode: Int): Boolean
    fun getCallerUserId(): Int
    fun probeCapabilities(sensor: SensorType): SensorCapabilities
    fun queryRawSnapshot(): Result<RawPrivacySnapshot>
    fun setSensorPrivacy(userId: Int, sensor: SensorType, block: Boolean): Result<Int>
}

class ShellSensorPrivacyBackend(
    private val appContext: Context
) : PrivacyBackend {

    override fun isAuthorized(): Boolean = ShizukuShellClient.isAuthorized()

    override fun requestPermissionIfNeeded(requestCode: Int): Boolean =
        ShizukuShellClient.requestPermissionIfNeeded(requestCode)

    override fun getCallerUserId(): Int = Process.myUserHandle().hashCode()

    override fun probeCapabilities(sensor: SensorType): SensorCapabilities {
        val spm = try {
            appContext.getSystemService(SensorPrivacyManager::class.java)
        } catch (_: Throwable) {
            return SensorCapabilities(
                software = CapabilityState.UNKNOWN,
                hardware = CapabilityState.UNKNOWN
            )
        } ?: return SensorCapabilities(
            software = CapabilityState.UNKNOWN,
            hardware = CapabilityState.UNKNOWN
        )

        val apiSensor = when (sensor) {
            SensorType.MICROPHONE -> SensorPrivacyManager.Sensors.MICROPHONE
            SensorType.CAMERA -> SensorPrivacyManager.Sensors.CAMERA
        }

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val sw = try {
                if (spm.supportsSensorToggle(SensorPrivacyManager.TOGGLE_TYPE_SOFTWARE, apiSensor)) {
                    CapabilityState.SUPPORTED
                } else {
                    CapabilityState.UNSUPPORTED
                }
            } catch (_: Throwable) {
                CapabilityState.UNKNOWN
            }
            val hw = try {
                if (spm.supportsSensorToggle(SensorPrivacyManager.TOGGLE_TYPE_HARDWARE, apiSensor)) {
                    CapabilityState.SUPPORTED
                } else {
                    CapabilityState.UNSUPPORTED
                }
            } catch (_: Throwable) {
                CapabilityState.UNKNOWN
            }
            SensorCapabilities(software = sw, hardware = hw)
        } else {
            val sw = try {
                if (spm.supportsSensorToggle(apiSensor)) {
                    CapabilityState.SUPPORTED
                } else {
                    CapabilityState.UNSUPPORTED
                }
            } catch (_: Throwable) {
                CapabilityState.UNKNOWN
            }
            SensorCapabilities(
                software = sw,
                hardware = CapabilityState.UNKNOWN
            )
        }
    }

    override fun queryRawSnapshot(): Result<RawPrivacySnapshot> =
        ShizukuShellClient.queryUsersAndPrivacyDump()

    override fun setSensorPrivacy(userId: Int, sensor: SensorType, block: Boolean): Result<Int> =
        ShizukuShellClient.setSensorPrivacy(userId, sensor, block)
}
