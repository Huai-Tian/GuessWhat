package io.github.huai_tian.behaveyourself.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SensorPrivacyDumpParserTest {

    private val swOnlyCaps = SensorCapabilities(
        software = CapabilityState.SUPPORTED,
        hardware = CapabilityState.UNSUPPORTED
    )

    private val swAndHwCaps = SensorCapabilities(
        software = CapabilityState.SUPPORTED,
        hardware = CapabilityState.SUPPORTED
    )

    @Test
    fun parsePmListUsers_validMultiUser() {
        val output = """
            Users:
            	UserInfo{0:Owner:c13} running
            	UserInfo{10:Work profile:1030} running
            	UserInfo{999:MultiApp:4000010} running
        """.trimIndent()
        val result = SensorPrivacyDumpParser.parsePmListUsers(0, output)
        assertEquals(UserEnumResult.Success(setOf(0, 10, 999)), result)
    }

    @Test
    fun parsePmListUsers_emptyHeaderIsDistinctFromFailure() {
        val emptySuccess = SensorPrivacyDumpParser.parsePmListUsers(0, "Users:\n")
        assertEquals(UserEnumResult.Success(emptySet()), emptySuccess)

        val nonZeroFail = SensorPrivacyDumpParser.parsePmListUsers(1, "Users:\n")
        assertTrue(nonZeroFail is UserEnumResult.Failure)

        val truncatedFail = SensorPrivacyDumpParser.parsePmListUsers(
            0,
            "Users:\n\tUserInfo{0:Owner:c13"
        )
        assertTrue(truncatedFail is UserEnumResult.Failure)
    }

    @Test
    fun aggregate_untouchedFreshDeviceIsAllowedViaUnrecordedDefault() {
        val rawDump = """
            sensor_privacy {
              users={
                user_id=0
                is_enabled=false
              }
            }
        """.trimIndent()
        val dump = SensorPrivacyDumpParser.parseDump(0, rawDump)
        assertTrue(dump.isFormatValid)

        val state = SensorPrivacyDumpParser.aggregateEffectiveState(
            dump = dump,
            targetUserIds = setOf(0),
            sensor = SensorType.CAMERA,
            capabilities = swOnlyCaps
        )
        assertEquals(EffectiveSensorState.ALLOWED, state)
        assertEquals(TileUiState.ENABLED, state.toTileUiState())
    }

    @Test
    fun aggregate_allAllowedVsPartialRestricted_internalEnumDistinction() {
        // Codex v4.2 #1: [ALLOWED, ALLOWED] must be ALLOWED, NOT PARTIAL_RESTRICTED.
        val allAllowedDump = SensorPrivacyDumpParser.parseDump(
            0,
            """
            sensor_privacy {
              users={
                user_id=0
                is_enabled=false
                toggles={
                  sensor=2
                  toggle_type=1
                  state_type=2
                }
              }
              users={
                user_id=10
                is_enabled=false
                toggles={
                  sensor=2
                  toggle_type=1
                  state_type=2
                }
              }
            }
            """.trimIndent()
        )
        assertEquals(
            EffectiveSensorState.ALLOWED,
            SensorPrivacyDumpParser.aggregateEffectiveState(
                allAllowedDump,
                setOf(0, 10),
                SensorType.CAMERA,
                swOnlyCaps
            )
        )

        // Contrast: [BLOCKED, ALLOWED] must be PARTIAL_RESTRICTED.
        val mixedDump = SensorPrivacyDumpParser.parseDump(
            0,
            """
            sensor_privacy {
              users={
                user_id=0
                is_enabled=false
                toggles={
                  sensor=2
                  toggle_type=1
                  state_type=1
                }
              }
              users={
                user_id=10
                is_enabled=false
                toggles={
                  sensor=2
                  toggle_type=1
                  state_type=2
                }
              }
            }
            """.trimIndent()
        )
        val mixedState = SensorPrivacyDumpParser.aggregateEffectiveState(
            mixedDump,
            setOf(0, 10),
            SensorType.CAMERA,
            swOnlyCaps
        )
        assertEquals(EffectiveSensorState.PARTIAL_RESTRICTED, mixedState)
        assertEquals(TileUiState.ENABLED, mixedState.toTileUiState())
    }

    @Test
    fun aggregate_allowlistedPartialMapsToPartialRestricted() {
        val dump = SensorPrivacyDumpParser.parseDump(
            0,
            """
            sensor_privacy {
              users={
                user_id=0
                is_enabled=false
                toggles={
                  sensor=1
                  toggle_type=1
                  state_type=3
                }
              }
            }
            """.trimIndent()
        )
        assertEquals(
            EffectiveSensorState.PARTIAL_RESTRICTED,
            SensorPrivacyDumpParser.aggregateEffectiveState(
                dump,
                setOf(0),
                SensorType.MICROPHONE,
                swOnlyCaps
            )
        )
    }

    @Test
    fun aggregate_globalSwitchTakesPrecedenceOverAllSoftwareBlocked() {
        // Codex v4.1 #3: All users software blocked + global switch enabled -> GLOBAL_ALL_SENSORS_BLOCKED
        val dump = SensorPrivacyDumpParser.parseDump(
            0,
            """
            sensor_privacy {
              users={
                user_id=0
                is_enabled=true
                toggles={
                  sensor=2
                  toggle_type=1
                  state_type=1
                }
              }
              users={
                user_id=10
                is_enabled=false
                toggles={
                  sensor=2
                  toggle_type=1
                  state_type=1
                }
              }
            }
            """.trimIndent()
        )
        val state = SensorPrivacyDumpParser.aggregateEffectiveState(
            dump,
            setOf(0, 10),
            SensorType.CAMERA,
            swOnlyCaps
        )
        assertEquals(EffectiveSensorState.GLOBAL_ALL_SENSORS_BLOCKED, state)
        assertEquals(TileUiState.DISABLED, state.toTileUiState())
    }

    @Test
    fun aggregate_hardwareBlockedTakesPrecedenceOverLocalSoftwareUnknown() {
        // Codex v4.2 #2: Healthy dump with hardware BLOCKED + local software unknown -> HARDWARE_BLOCKED
        val dump = SensorPrivacyDumpParser.parseDump(
            0,
            """
            sensor_privacy {
              users={
                user_id=0
                is_enabled=false
                toggles={
                  sensor=2
                  toggle_type=2
                  state_type=1
                }
                toggles={
                  sensor=2
                  toggle_type=1
                  state_type=99
                }
              }
            }
            """.trimIndent()
        )
        val state = SensorPrivacyDumpParser.aggregateEffectiveState(
            dump,
            setOf(0),
            SensorType.CAMERA,
            swAndHwCaps
        )
        assertEquals(EffectiveSensorState.HARDWARE_BLOCKED, state)
        assertEquals(TileUiState.DISABLED, state.toTileUiState())
    }

    @Test
    fun aggregate_bothHardwareAndSoftwareBlocked() {
        val dump = SensorPrivacyDumpParser.parseDump(
            0,
            """
            sensor_privacy {
              users={
                user_id=0
                is_enabled=false
                toggles={
                  sensor=2
                  toggle_type=1
                  state_type=1
                }
                toggles={
                  sensor=2
                  toggle_type=2
                  state_type=1
                }
              }
            }
            """.trimIndent()
        )
        assertEquals(
            EffectiveSensorState.BOTH_BLOCKED,
            SensorPrivacyDumpParser.aggregateEffectiveState(
                dump,
                setOf(0),
                SensorType.CAMERA,
                swAndHwCaps
            )
        )
    }

    @Test
    fun aggregate_hardwareOnlyAllowedDoesNotInferSoftwareAllowed() {
        // Codex v4 #2: Only hardware ALLOWED record -> software is UNKNOWN, must NOT highlight ALLOWED
        val dump = SensorPrivacyDumpParser.parseDump(
            0,
            """
            sensor_privacy {
              users={
                user_id=0
                is_enabled=false
                toggles={
                  sensor=2
                  toggle_type=2
                  state_type=2
                }
              }
            }
            """.trimIndent()
        )
        val state = SensorPrivacyDumpParser.aggregateEffectiveState(
            dump,
            setOf(0),
            SensorType.CAMERA,
            swAndHwCaps
        )
        assertEquals(EffectiveSensorState.UNKNOWN, state)
        assertEquals(TileUiState.UNAUTHORIZED, state.toTileUiState())
    }

    @Test
    fun aggregate_untypedPersistedStateDump_safeOnlyWhenHardwareUnsupported() {
        val untypedDump = SensorPrivacyDumpParser.parseDump(
            0,
            """
            sensor_privacy {
              users={
                user_id=0
                is_enabled=false
                toggles={
                  sensor=2
                  state_type=1
                  last_change=1700000000000
                }
              }
            }
            """.trimIndent()
        )
        // Software-only device (hardware UNSUPPORTED): unambiguously SOFTWARE_BLOCKED
        assertEquals(
            EffectiveSensorState.SOFTWARE_BLOCKED,
            SensorPrivacyDumpParser.aggregateEffectiveState(
                untypedDump,
                setOf(0),
                SensorType.CAMERA,
                swOnlyCaps
            )
        )
        // Device with hardware toggle SUPPORTED: source lost -> UNKNOWN
        assertEquals(
            EffectiveSensorState.UNKNOWN,
            SensorPrivacyDumpParser.aggregateEffectiveState(
                untypedDump,
                setOf(0),
                SensorType.CAMERA,
                swAndHwCaps
            )
        )
    }

    @Test
    fun aggregate_missingGlobalSwitchIsUnknownNotFalse() {
        // Codex v4 #2: allSensorsGlobalEnabled == null must NEVER default to false.
        val dump = SensorPrivacyDumpParser.parseDump(
            0,
            """
            sensor_privacy {
              users={
                user_id=0
                toggles={
                  sensor=2
                  toggle_type=1
                  state_type=2
                }
              }
            }
            """.trimIndent()
        )
        assertEquals(
            EffectiveSensorState.UNKNOWN,
            SensorPrivacyDumpParser.aggregateEffectiveState(
                dump,
                setOf(0),
                SensorType.CAMERA,
                swOnlyCaps
            )
        )
    }

    @Test
    fun aggregate_capabilityTriState_unsupportedVsUnknown() {
        // Codex v4.1 #4: capability probe error -> UNKNOWN, confirmed unsupported -> UNSUPPORTED
        val healthyDump = SensorPrivacyDumpParser.parseDump(
            0,
            """
            sensor_privacy {
              users={
                user_id=0
                is_enabled=false
              }
            }
            """.trimIndent()
        )

        assertEquals(
            EffectiveSensorState.UNSUPPORTED,
            SensorPrivacyDumpParser.aggregateEffectiveState(
                healthyDump,
                setOf(0),
                SensorType.CAMERA,
                SensorCapabilities(CapabilityState.UNSUPPORTED, CapabilityState.UNSUPPORTED)
            )
        )
        assertEquals(
            EffectiveSensorState.UNKNOWN,
            SensorPrivacyDumpParser.aggregateEffectiveState(
                healthyDump,
                setOf(0),
                SensorType.CAMERA,
                SensorCapabilities(CapabilityState.UNKNOWN, CapabilityState.UNKNOWN)
            )
        )
    }

    @Test
    fun parseDump_truncatedOrCorruptOutputRejected() {
        val truncated = SensorPrivacyDumpParser.parseDump(
            0,
            """
            sensor_privacy {
              users={
                user_id=0
                is_enabled=false
            """.trimIndent()
        )
        assertFalse(truncated.isFormatValid)

        val emptyUsers = SensorPrivacyDumpParser.aggregateEffectiveState(
            SensorPrivacyDumpParser.parseDump(0, "sensor_privacy {\n  is_enabled=false\n}"),
            emptySet(),
            SensorType.CAMERA,
            swOnlyCaps
        )
        assertEquals(EffectiveSensorState.UNKNOWN, emptyUsers)
    }

    @Test
    fun classifyWriteOutcome_countsOnlyActualDelta() {
        // Codex v4.1 #2: 0 already blocked, 10 allowed; attempt block all, 10 rejected -> 0 delta -> NO_EFFECT
        val pre = dumpForUsers(mapOf(0 to 1, 10 to 2))
        val postSame = dumpForUsers(mapOf(0 to 1, 10 to 2))
        assertEquals(
            WriteOutcome.NO_EFFECT,
            SensorPrivacyDumpParser.classifyWriteOutcome(
                preDump = pre,
                postDump = postSame,
                preUsers = setOf(0, 10),
                postUsers = setOf(0, 10),
                sensor = SensorType.CAMERA,
                capabilities = swOnlyCaps,
                targetBlock = true
            )
        )

        // Contrast: 0 already blocked, 10 newly blocked, 11 still allowed -> 1 delta -> PARTIAL_SUCCESS
        val preThree = dumpForUsers(mapOf(0 to 1, 10 to 2, 11 to 2))
        val postPartial = dumpForUsers(mapOf(0 to 1, 10 to 1, 11 to 2))
        assertEquals(
            WriteOutcome.PARTIAL_SUCCESS,
            SensorPrivacyDumpParser.classifyWriteOutcome(
                preDump = preThree,
                postDump = postPartial,
                preUsers = setOf(0, 10, 11),
                postUsers = setOf(0, 10, 11),
                sensor = SensorType.CAMERA,
                capabilities = swOnlyCaps,
                targetBlock = true
            )
        )

        // User set changed mid-write must NEVER be FULL_SUCCESS
        val postAddedUser = dumpForUsers(mapOf(0 to 1, 10 to 1, 11 to 1))
        assertEquals(
            WriteOutcome.PARTIAL_SUCCESS,
            SensorPrivacyDumpParser.classifyWriteOutcome(
                preDump = pre,
                postDump = postAddedUser,
                preUsers = setOf(0, 10),
                postUsers = setOf(0, 10, 11),
                sensor = SensorType.CAMERA,
                capabilities = swOnlyCaps,
                targetBlock = true
            )
        )
    }

    @Test
    fun realDevice_oppoAndroid15_untouchedAndArrayFormats() {
        // 1. Verbatim untouched OPPO Android 15 (API 35) output: only storage_implementation
        val untouched = SensorPrivacyDumpParser.parseDump(
            0,
            """
            SENSOR PRIVACY MANAGER STATE (dumpsys sensor_privacy)
            {
              storage_implementation=com.android.server.sensorprivacy.SensorPrivacyStateControllerImpl
            }
            """.trimIndent()
        )
        assertTrue(untouched.isFormatValid)
        assertTrue(untouched.hasStorageImplementation)
        assertEquals(
            EffectiveSensorState.ALLOWED,
            SensorPrivacyDumpParser.aggregateEffectiveState(
                untouched,
                setOf(0, 999),
                SensorType.CAMERA,
                swOnlyCaps
            )
        )

        // 2. Verbatim single-user enabled (`users={}`, `sensors={}`), user 999 unrecorded -> PARTIAL_RESTRICTED
        val singleUserBlocked = SensorPrivacyDumpParser.parseDump(
            0,
            """
            SENSOR PRIVACY MANAGER STATE (dumpsys sensor_privacy)
            {
              storage_implementation=com.android.server.sensorprivacy.SensorPrivacyStateControllerImpl
              users={
                user_id=0
                sensors={
                  sensor=2
                  toggles={
                    toggle_type=1
                    state_type=1
                    last_change=410991
                  }
                }
              }
            }
            """.trimIndent()
        )
        assertEquals(
            EffectiveSensorState.PARTIAL_RESTRICTED,
            SensorPrivacyDumpParser.aggregateEffectiveState(
                singleUserBlocked,
                setOf(0, 999),
                SensorType.CAMERA,
                swOnlyCaps
            )
        )

        // 3. Verbatim multi-user & multi-sensor array format (`users=[ ... ]`, `sensors=[ ... ]`)
        val multiUserMultiSensor = SensorPrivacyDumpParser.parseDump(
            0,
            """
            SENSOR PRIVACY MANAGER STATE (dumpsys sensor_privacy)
            {
              storage_implementation=com.android.server.sensorprivacy.SensorPrivacyStateControllerImpl
              users=[
                {
                  user_id=0
                  sensors=[
                    {
                      sensor=1
                      toggles={
                        toggle_type=1
                        state_type=1
                        last_change=424696
                      }
                    }
                    {
                      sensor=2
                      toggles={
                        toggle_type=1
                        state_type=2
                        last_change=411428
                      }
                    }
                  ]
                }
                {
                  user_id=999
                  sensors={
                    sensor=2
                    toggles={
                      toggle_type=1
                      state_type=2
                      last_change=411645
                    }
                  }
                }
              ]
            }
            """.trimIndent()
        )
        assertTrue(multiUserMultiSensor.isFormatValid)
        assertEquals(
            EffectiveSensorState.ALLOWED,
            SensorPrivacyDumpParser.aggregateEffectiveState(
                multiUserMultiSensor,
                setOf(0, 999),
                SensorType.CAMERA,
                swOnlyCaps
            )
        )
        assertEquals(
            EffectiveSensorState.PARTIAL_RESTRICTED,
            SensorPrivacyDumpParser.aggregateEffectiveState(
                multiUserMultiSensor,
                setOf(0, 999),
                SensorType.MICROPHONE,
                swOnlyCaps
            )
        )

        // 4. Truncated array `[` must fail format validation
        val truncatedArray = SensorPrivacyDumpParser.parseDump(
            0,
            """
            SENSOR PRIVACY MANAGER STATE (dumpsys sensor_privacy)
            {
              storage_implementation=com.android.server.sensorprivacy.SensorPrivacyStateControllerImpl
              users=[
                {
                  user_id=0
                }
            }
            """.trimIndent()
        )
        assertFalse(truncatedArray.isFormatValid)

        // 5. Paired global switch ON check on SensorPrivacyStateControllerImpl format
        val globalOn = SensorPrivacyDumpParser.parseDump(
            0,
            """
            SENSOR PRIVACY MANAGER STATE (dumpsys sensor_privacy)
            {
              storage_implementation=com.android.server.sensorprivacy.SensorPrivacyStateControllerImpl
              is_enabled=true
              users={
                user_id=0
                sensors={
                  sensor=2
                  toggles={
                    toggle_type=1
                    state_type=1
                  }
                }
              }
            }
            """.trimIndent()
        )
        assertTrue(globalOn.isFormatValid)
        assertEquals(
            EffectiveSensorState.GLOBAL_ALL_SENSORS_BLOCKED,
            SensorPrivacyDumpParser.aggregateEffectiveState(
                globalOn,
                setOf(0),
                SensorType.CAMERA,
                swOnlyCaps
            )
        )
    }

    @Test
    fun codexProbeCases_untrustedAndConflictingInputsMustReturnUnknown() {
        val base = """
            SENSOR PRIVACY MANAGER STATE (dumpsys sensor_privacy)
            {
              storage_implementation=com.android.server.sensorprivacy.SensorPrivacyStateControllerImpl
              users={
                user_id=0
                sensors={
                  sensor=2
                  toggles={
                    toggle_type=1
                    state_type=1
                  }
                }
              }
            }
        """.trimIndent()

        // 1. Baseline valid camera disabled -> SOFTWARE_BLOCKED
        val d1 = SensorPrivacyDumpParser.parseDump(0, base)
        assertTrue(d1.isFormatValid)
        assertEquals(
            EffectiveSensorState.SOFTWARE_BLOCKED,
            SensorPrivacyDumpParser.aggregateEffectiveState(d1, setOf(0), SensorType.CAMERA, swOnlyCaps)
        )

        // 2. sensor=bogus -> UNKNOWN (must NOT fall back to UNRECORDED_DEFAULT / ALLOWED)
        val d2 = SensorPrivacyDumpParser.parseDump(0, base.replace("sensor=2", "sensor=bogus"))
        assertFalse(d2.isFormatValid)
        assertEquals(
            EffectiveSensorState.UNKNOWN,
            SensorPrivacyDumpParser.aggregateEffectiveState(d2, setOf(0), SensorType.CAMERA, swOnlyCaps)
        )

        // 3. Duplicate conflicting state_type=1 then state_type=2 -> UNKNOWN
        val d3 = SensorPrivacyDumpParser.parseDump(
            0,
            base.replace("state_type=1", "state_type=1\n        state_type=2")
        )
        assertFalse(d3.isFormatValid)
        assertEquals(
            EffectiveSensorState.UNKNOWN,
            SensorPrivacyDumpParser.aggregateEffectiveState(d3, setOf(0), SensorType.CAMERA, swOnlyCaps)
        )

        // 4. Renamed sensors container -> UNKNOWN
        val d4 = SensorPrivacyDumpParser.parseDump(0, base.replace("sensors={", "renamed_sensors={"))
        assertFalse(d4.isFormatValid)
        assertEquals(
            EffectiveSensorState.UNKNOWN,
            SensorPrivacyDumpParser.aggregateEffectiveState(d4, setOf(0), SensorType.CAMERA, swOnlyCaps)
        )

        // 5. Hardware-only block control -> HARDWARE_BLOCKED
        val d5 = SensorPrivacyDumpParser.parseDump(0, base.replace("toggle_type=1", "toggle_type=2"))
        assertTrue(d5.isFormatValid)
        assertEquals(
            EffectiveSensorState.HARDWARE_BLOCKED,
            SensorPrivacyDumpParser.aggregateEffectiveState(d5, setOf(0), SensorType.CAMERA, swOnlyCaps)
        )

        // 6. Reverse duplicate conflicting state_type=2 then state_type=1 -> UNKNOWN
        val d6 = SensorPrivacyDumpParser.parseDump(
            0,
            base.replace("state_type=1", "state_type=2\n        state_type=1")
        )
        assertFalse(d6.isFormatValid)
        assertEquals(
            EffectiveSensorState.UNKNOWN,
            SensorPrivacyDumpParser.aggregateEffectiveState(d6, setOf(0), SensorType.CAMERA, swOnlyCaps)
        )

        // 7. Arbitrary unknown storage_implementation -> rejected as invalid
        val d7 = SensorPrivacyDumpParser.parseDump(
            0,
            base.replace(
                "com.android.server.sensorprivacy.SensorPrivacyStateControllerImpl",
                "com.example.UnknownImpl"
            )
        )
        assertFalse(d7.isFormatValid)
        assertEquals(
            EffectiveSensorState.UNKNOWN,
            SensorPrivacyDumpParser.aggregateEffectiveState(d7, setOf(0), SensorType.CAMERA, swOnlyCaps)
        )
    }

    @Test
    fun realDevice_honorAndroid12_magicOs7_legacyIndividualFormats() {
        // API 31 capabilities: software SUPPORTED, hardware UNKNOWN (2-arg API added in API 33)
        val api31Caps = SensorCapabilities(
            software = CapabilityState.SUPPORTED,
            hardware = CapabilityState.UNKNOWN
        )

        // 1. Verbatim untouched Honor SDY-AN00 (Android 12 / API 31 / MagicOS 7.0.0)
        val untouched = SensorPrivacyDumpParser.parseDump(
            0,
            """
            SENSOR PRIVACY MANAGER STATE (dumpsys sensor_privacy)
            {
              users={
                user_id=0
                is_enabled=false
              }
            }
            """.trimIndent()
        )
        assertTrue(untouched.isFormatValid)
        assertEquals(
            EffectiveSensorState.ALLOWED,
            SensorPrivacyDumpParser.aggregateEffectiveState(
                untouched,
                setOf(0),
                SensorType.CAMERA,
                api31Caps
            )
        )

        // 2. Verbatim single-sensor enabled (`individual_enabled_sensor={...}`)
        val camBlocked = SensorPrivacyDumpParser.parseDump(
            0,
            """
            SENSOR PRIVACY MANAGER STATE (dumpsys sensor_privacy)
            {
              users={
                user_id=0
                is_enabled=false
                individual_enabled_sensor={
                  sensor=2
                  is_enabled=true
                }
              }
            }
            """.trimIndent()
        )
        assertTrue(camBlocked.isFormatValid)
        assertEquals(
            EffectiveSensorState.SOFTWARE_BLOCKED,
            SensorPrivacyDumpParser.aggregateEffectiveState(
                camBlocked,
                setOf(0),
                SensorType.CAMERA,
                api31Caps
            )
        )
        assertEquals(
            EffectiveSensorState.ALLOWED,
            SensorPrivacyDumpParser.aggregateEffectiveState(
                camBlocked,
                setOf(0),
                SensorType.MICROPHONE,
                api31Caps
            )
        )

        // 3. Verbatim multi-sensor array (`individual_enabled_sensor=[ {...} {...} ]`)
        val bothBlocked = SensorPrivacyDumpParser.parseDump(
            0,
            """
            SENSOR PRIVACY MANAGER STATE (dumpsys sensor_privacy)
            {
              users={
                user_id=0
                is_enabled=false
                individual_enabled_sensor=[
                  {
                    sensor=1
                    is_enabled=true
                  }
                  {
                    sensor=2
                    is_enabled=true
                  }
                ]
              }
            }
            """.trimIndent()
        )
        assertTrue(bothBlocked.isFormatValid)
        assertEquals(
            EffectiveSensorState.SOFTWARE_BLOCKED,
            SensorPrivacyDumpParser.aggregateEffectiveState(
                bothBlocked,
                setOf(0),
                SensorType.MICROPHONE,
                api31Caps
            )
        )
        assertEquals(
            EffectiveSensorState.SOFTWARE_BLOCKED,
            SensorPrivacyDumpParser.aggregateEffectiveState(
                bothBlocked,
                setOf(0),
                SensorType.CAMERA,
                api31Caps
            )
        )
    }

    private fun dumpForUsers(states: Map<Int, Int>): ParsedSensorPrivacyDump {
        val blocks = states.entries.joinToString("\n") { (uid, st) ->
            """
              users={
                user_id=$uid
                is_enabled=false
                toggles={
                  sensor=2
                  toggle_type=1
                  state_type=$st
                }
              }
            """.trimIndent()
        }
        return SensorPrivacyDumpParser.parseDump(0, "sensor_privacy {\n$blocks\n}")
    }
}
