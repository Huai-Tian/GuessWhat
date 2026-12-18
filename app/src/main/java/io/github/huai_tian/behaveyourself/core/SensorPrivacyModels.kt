package io.github.huai_tian.behaveyourself.core

enum class SensorType(val code: Int) {
    MICROPHONE(1),
    CAMERA(2);

    companion object {
        fun fromCode(code: Int): SensorType? = entries.firstOrNull { it.code == code }
    }
}

/**
 * Tri-state result for public SensorPrivacyManager.supportsSensorToggle(...).
 * Probe exceptions must map to UNKNOWN, never UNSUPPORTED.
 */
enum class CapabilityState {
    SUPPORTED,
    UNSUPPORTED,
    UNKNOWN
}

data class SensorCapabilities(
    val software: CapabilityState,
    val hardware: CapabilityState
)

enum class ToggleState {
    BLOCKED,
    ALLOWED,
    ALLOWLISTED_PARTIAL,
    UNRECORDED_DEFAULT,
    UNKNOWN
}

enum class HardwareToggleState {
    BLOCKED,
    ALLOWED,
    NOT_REPORTED,
    UNKNOWN
}

enum class EffectiveSensorState {
    ALLOWED,
    PARTIAL_RESTRICTED,
    SOFTWARE_BLOCKED,
    HARDWARE_BLOCKED,
    BOTH_BLOCKED,
    GLOBAL_ALL_SENSORS_BLOCKED,
    UNSUPPORTED,
    UNKNOWN
}

/**
 * Strict 3-state external UI representation for Quick Settings tiles.
 */
enum class TileUiState {
    ENABLED,
    DISABLED,
    UNAUTHORIZED
}

enum class WriteOutcome {
    FULL_SUCCESS,
    PARTIAL_SUCCESS,
    NO_EFFECT,
    UNVERIFIED,
    ABORTED_STATE_CHANGED,
    REJECTED_UNSAFE
}

enum class ToggleAction {
    BLOCK,
    UNBLOCK
}

fun EffectiveSensorState.toExecutableAction(): ToggleAction? = when (this) {
    EffectiveSensorState.ALLOWED,
    EffectiveSensorState.PARTIAL_RESTRICTED -> ToggleAction.BLOCK

    EffectiveSensorState.SOFTWARE_BLOCKED -> ToggleAction.UNBLOCK

    EffectiveSensorState.HARDWARE_BLOCKED,
    EffectiveSensorState.BOTH_BLOCKED,
    EffectiveSensorState.GLOBAL_ALL_SENSORS_BLOCKED,
    EffectiveSensorState.UNSUPPORTED,
    EffectiveSensorState.UNKNOWN -> null
}

sealed class UserEnumResult {
    data class Success(val userIds: Set<Int>) : UserEnumResult()
    data class Failure(val reason: String) : UserEnumResult()
}

data class UserSensorRecord(
    val softwareState: ToggleState? = null,
    val hardwareState: HardwareToggleState = HardwareToggleState.NOT_REPORTED,
    val untypedToggleState: ToggleState? = null,
    val hasLegacyIndividualRecord: Boolean = false,
    val hasConflictOrUnknownType: Boolean = false
)

data class ParsedUserPrivacy(
    val userId: Int,
    val allSensorsGlobalEnabled: Boolean? = null,
    val sensors: Map<SensorType, UserSensorRecord> = emptyMap()
)

data class ParsedSensorPrivacyDump(
    val isFormatValid: Boolean,
    val hasStorageImplementation: Boolean = false,
    val topLevelGlobalEnabled: Boolean? = null,
    val users: Map<Int, ParsedUserPrivacy> = emptyMap(),
    val formatError: String? = null
)

fun EffectiveSensorState.toTileUiState(): TileUiState = when (this) {
    EffectiveSensorState.ALLOWED,
    EffectiveSensorState.PARTIAL_RESTRICTED -> TileUiState.ENABLED

    EffectiveSensorState.SOFTWARE_BLOCKED,
    EffectiveSensorState.HARDWARE_BLOCKED,
    EffectiveSensorState.BOTH_BLOCKED,
    EffectiveSensorState.GLOBAL_ALL_SENSORS_BLOCKED -> TileUiState.DISABLED

    EffectiveSensorState.UNSUPPORTED,
    EffectiveSensorState.UNKNOWN -> TileUiState.UNAUTHORIZED
}
