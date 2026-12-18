package io.github.huai_tian.behaveyourself.core

/**
 * Pure, stateless parser and aggregator for `pm list users` and `dumpsys sensor_privacy`.
 * Supports both AOSP 12 legacy blocks and AOSP 13–17 DualDumpOutputStream single (`key={}`)
 * and repeated-array (`key=[ { ... } { ... } ]`) formats with strict structural validation.
 */
object SensorPrivacyDumpParser {

    private val USER_INFO_LINE_REGEX = Regex("""UserInfo\{(\d+):([^}]*)\}""")
    private val BLOCK_OPEN_REGEX = Regex("""^([a-zA-Z0-9_]+)\s*=?\s*\{$""")
    private val ARRAY_OPEN_REGEX = Regex("""^([a-zA-Z0-9_]+)\s*=\s*\[$""")
    private val KEY_VALUE_REGEX = Regex("""^([a-zA-Z0-9_]+)\s*[:=]\s*(.+)$""")

    private const val TOGGLE_TYPE_SOFTWARE = 1
    private const val TOGGLE_TYPE_HARDWARE = 2

    private val KNOWN_STORAGE_IMPLEMENTATIONS = setOf(
        "com.android.server.sensorprivacy.SensorPrivacyStateControllerImpl"
    )

    private val ALLOWED_ROOT_CHILDREN = setOf(
        "users",
        "user",
        "individual_enabled_sensor",
        "individual_enabled_sensors"
    )

    private val ALLOWED_USER_CHILDREN = setOf(
        "sensors",
        "sensor",
        "toggles",
        "toggle",
        "individual_enabled_sensor",
        "individual_enabled_sensors"
    )

    private val ALLOWED_SENSOR_CHILDREN = setOf(
        "toggles",
        "toggle"
    )

    fun parsePmListUsers(exitCode: Int, rawOutput: String): UserEnumResult {
        if (exitCode != 0) {
            return UserEnumResult.Failure("pm list users exited with $exitCode")
        }
        val lines = rawOutput.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        if (lines.isEmpty()) {
            return UserEnumResult.Failure("pm list users returned empty output")
        }

        var sawHeader = false
        val userIds = linkedSetOf<Int>()

        for (line in lines) {
            if (line.equals("Users:", ignoreCase = true)) {
                sawHeader = true
                continue
            }
            if (line.contains("UserInfo{")) {
                val match = USER_INFO_LINE_REGEX.find(line)
                    ?: return UserEnumResult.Failure("Malformed or truncated UserInfo line: $line")
                val uid = match.groupValues[1].toIntOrNull()
                    ?: return UserEnumResult.Failure("Invalid user id in line: $line")
                if (uid < 0) {
                    return UserEnumResult.Failure("Negative user id in line: $line")
                }
                userIds.add(uid)
            }
        }

        if (!sawHeader && userIds.isEmpty()) {
            return UserEnumResult.Failure("Unrecognized pm list users output")
        }
        return UserEnumResult.Success(userIds)
    }

    fun parseDump(exitCode: Int, rawOutput: String): ParsedSensorPrivacyDump {
        if (exitCode != 0) {
            return invalidDump("dumpsys sensor_privacy exited with $exitCode")
        }
        if (rawOutput.isBlank()) {
            return invalidDump("dumpsys sensor_privacy returned empty output")
        }

        val root = BlockNode(name = "root", isArray = false)
        val stack = ArrayDeque<BlockNode>()
        stack.addLast(root)

        var recognizedStructure = false

        for (rawLine in rawOutput.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue

            if (stack.size == 1 && line.startsWith("SENSOR PRIVACY MANAGER STATE", ignoreCase = true)) {
                recognizedStructure = true
                continue
            }

            if (line == "}") {
                if (stack.size <= 1 || stack.last().isArray) {
                    return invalidDump("Unexpected closing brace '}'")
                }
                stack.removeLast()
                continue
            }

            if (line == "]") {
                if (stack.size <= 1 || !stack.last().isArray) {
                    return invalidDump("Unexpected closing bracket ']'")
                }
                stack.removeLast()
                continue
            }

            if (line == "{") {
                val parent = stack.last()
                val childName = if (parent.isArray) parent.name else "sensor_privacy"
                val child = BlockNode(name = childName, isArray = false)
                parent.children.add(child)
                stack.addLast(child)
                continue
            }

            if (line.endsWith("{}") || line.endsWith("[]")) {
                val name = line.dropLast(2).trim().removeSuffix("=").trim()
                if (name.isEmpty()) {
                    return invalidDump("Malformed empty container: $line")
                }
                val child = BlockNode(name = name, isArray = line.endsWith("[]"))
                stack.last().children.add(child)
                if (isKnownBlockName(name)) recognizedStructure = true
                continue
            }

            val arrayOpen = ARRAY_OPEN_REGEX.matchEntire(line)
            if (arrayOpen != null) {
                val name = arrayOpen.groupValues[1]
                val arrNode = BlockNode(name = name, isArray = true)
                stack.last().children.add(arrNode)
                stack.addLast(arrNode)
                if (isKnownBlockName(name)) recognizedStructure = true
                continue
            }

            val blockOpen = BLOCK_OPEN_REGEX.matchEntire(line)
            if (blockOpen != null) {
                val name = blockOpen.groupValues[1]
                val child = BlockNode(name = name, isArray = false)
                stack.last().children.add(child)
                stack.addLast(child)
                if (isKnownBlockName(name)) recognizedStructure = true
                continue
            }

            if (line.contains('{') || line.contains('}') || line.contains('[') || line.contains(']')) {
                return invalidDump("Unsupported or truncated container syntax: $line")
            }

            val kvMatch = KEY_VALUE_REGEX.matchEntire(line)
            if (kvMatch != null) {
                val key = kvMatch.groupValues[1]
                val value = kvMatch.groupValues[2].trim()
                stack.last().fields.add(key to value)
                if (key == "is_enabled" ||
                    key == "all_sensors_enabled" ||
                    key == "user_id" ||
                    key == "storage_implementation"
                ) {
                    recognizedStructure = true
                }
            } else {
                return invalidDump("Unrecognized dump line: $line")
            }
        }

        if (stack.size != 1) {
            return invalidDump("Truncated dump: ${stack.size - 1} unclosed container(s)")
        }
        if (!recognizedStructure) {
            return invalidDump("No recognized sensor_privacy fields found")
        }

        val effectiveRoot = if (
            root.fields.isEmpty() &&
            root.children.size == 1 &&
            !root.children[0].isArray &&
            root.children[0].name == "sensor_privacy"
        ) {
            root.children[0]
        } else {
            root
        }

        // Reject any unrecognized top-level container names (prevents silent fallback to UNRECORDED_DEFAULT)
        for (child in effectiveRoot.children) {
            if (child.name !in ALLOWED_ROOT_CHILDREN) {
                return invalidDump("Unrecognized root container: ${child.name}")
            }
        }

        val storageImplField = effectiveRoot.uniqueField("storage_implementation")
        val hasKnownStorageImpl = when (storageImplField) {
            is UniqueFieldResult.Duplicate -> return invalidDump("Duplicate storage_implementation field")
            is UniqueFieldResult.Present -> {
                if (storageImplField.value !in KNOWN_STORAGE_IMPLEMENTATIONS) {
                    return invalidDump("Unrecognized storage_implementation: ${storageImplField.value}")
                }
                true
            }
            UniqueFieldResult.Absent -> false
        }

        val topLevelGlobal = parseStrictBooleanField(
            effectiveRoot.fields,
            "is_enabled",
            "all_sensors_enabled"
        )
        if (topLevelGlobal is BoolFieldResult.Invalid) {
            return invalidDump("Invalid or duplicate top-level global flag")
        }

        val usersMap = linkedMapOf<Int, MutableUserBuilder>()

        // Legacy Android 12 top-level individual_enabled_sensor entries
        val topLegacyToggles = expandNamedElements(
            effectiveRoot,
            setOf("individual_enabled_sensor", "individual_enabled_sensors")
        )
        if (topLegacyToggles.isNotEmpty()) {
            val user0 = usersMap.getOrPut(0) { MutableUserBuilder(0) }
            for (node in topLegacyToggles) {
                applyToggleNode(user0, node, parentSensor = null, isLegacyIndividual = true)?.let {
                    return invalidDump(it)
                }
            }
        }

        // Standard per-user blocks: both `users={...}` and `users=[ {...} {...} ]`
        val userNodes = expandNamedElements(effectiveRoot, setOf("users", "user"))
        for (userNode in userNodes) {
            // Reject unrecognized child blocks inside a user node (e.g., renamed_sensors={})
            for (child in userNode.children) {
                if (child.name !in ALLOWED_USER_CHILDREN) {
                    return invalidDump("Unrecognized container under user: ${child.name}")
                }
            }

            val uidField = userNode.uniqueField("user_id")
            val uidRaw = when (uidField) {
                is UniqueFieldResult.Present -> uidField.value
                is UniqueFieldResult.Duplicate -> return invalidDump("Duplicate user_id in user block")
                UniqueFieldResult.Absent -> return invalidDump("User block missing user_id")
            }
            val uid = uidRaw.toIntOrNull()
                ?: return invalidDump("Invalid user_id: $uidRaw")
            if (uid < 0) {
                return invalidDump("Negative user_id: $uid")
            }

            val builder = usersMap.getOrPut(uid) { MutableUserBuilder(uid) }
            val userGlobal = parseStrictBooleanField(
                userNode.fields,
                "is_enabled",
                "all_sensors_enabled"
            )
            when (userGlobal) {
                is BoolFieldResult.Invalid -> return invalidDump("Invalid or duplicate user is_enabled for user $uid")
                is BoolFieldResult.Present -> {
                    if (builder.globalEnabled != null && builder.globalEnabled != userGlobal.value) {
                        return invalidDump("Conflicting user is_enabled for user $uid")
                    }
                    builder.globalEnabled = userGlobal.value
                }
                BoolFieldResult.Absent -> Unit
            }

            for (toggleNode in expandNamedElements(userNode, setOf("toggles", "toggle"))) {
                applyToggleNode(builder, toggleNode, parentSensor = null, isLegacyIndividual = false)?.let {
                    return invalidDump(it)
                }
            }

            for (legacyNode in expandNamedElements(
                userNode,
                setOf("individual_enabled_sensor", "individual_enabled_sensors")
            )) {
                applyToggleNode(builder, legacyNode, parentSensor = null, isLegacyIndividual = true)?.let {
                    return invalidDump(it)
                }
            }

            for (sensorNode in expandNamedElements(userNode, setOf("sensors", "sensor"))) {
                for (child in sensorNode.children) {
                    if (child.name !in ALLOWED_SENSOR_CHILDREN) {
                        return invalidDump("Unrecognized container under sensor: ${child.name}")
                    }
                }
                val parentSensorField = sensorNode.uniqueField("sensor")
                val parentSensor = when (parentSensorField) {
                    is UniqueFieldResult.Duplicate -> return invalidDump("Duplicate sensor field in sensor block")
                    is UniqueFieldResult.Present -> parseSensorType(parentSensorField.value)
                        ?: return invalidDump("Unknown sensor value: ${parentSensorField.value}")
                    UniqueFieldResult.Absent -> null
                }

                val nestedToggles = expandNamedElements(sensorNode, setOf("toggles", "toggle"))
                if (nestedToggles.isNotEmpty()) {
                    for (t in nestedToggles) {
                        applyToggleNode(
                            builder,
                            t,
                            parentSensor = parentSensor,
                            isLegacyIndividual = false
                        )?.let { return invalidDump(it) }
                    }
                } else {
                    applyToggleNode(
                        builder,
                        sensorNode,
                        parentSensor = parentSensor,
                        isLegacyIndividual = false
                    )?.let { return invalidDump(it) }
                }
            }
        }

        val parsedUsers = usersMap.mapValues { (_, b) -> b.build() }
        return ParsedSensorPrivacyDump(
            isFormatValid = true,
            hasStorageImplementation = hasKnownStorageImpl,
            topLevelGlobalEnabled = (topLevelGlobal as? BoolFieldResult.Present)?.value,
            users = parsedUsers
        )
    }

    fun aggregateEffectiveState(
        dump: ParsedSensorPrivacyDump,
        targetUserIds: Set<Int>,
        sensor: SensorType,
        capabilities: SensorCapabilities
    ): EffectiveSensorState {
        // 1. Confirmed unsupported software toggle
        if (capabilities.software == CapabilityState.UNSUPPORTED) {
            return EffectiveSensorState.UNSUPPORTED
        }

        // 2. Whole-snapshot untrustworthy / invalid preconditions
        if (capabilities.software == CapabilityState.UNKNOWN ||
            !dump.isFormatValid ||
            targetUserIds.isEmpty()
        ) {
            return EffectiveSensorState.UNKNOWN
        }

        var anyGlobalEnabled = false
        var anyGlobalUnknown = false
        var anyHardwareBlocked = false
        var anyHardwareUnknown = false
        val resolvedSoftwareStates = ArrayList<ToggleState>(targetUserIds.size)

        for (uid in targetUserIds) {
            val userPrivacy = dump.users[uid]

            // Global all-sensors switch resolution:
            // - Explicit true anywhere -> true.
            // - Explicit false -> false.
            // - Only in verified SensorPrivacyStateControllerImpl AOSP 13+ dumps
            //   (hasStorageImplementation == true), proto3 omits default boolean false.
            // - Otherwise, missing `is_enabled` stays null -> UNKNOWN.
            val userGlobal: Boolean? = when {
                dump.topLevelGlobalEnabled == true || userPrivacy?.allSensorsGlobalEnabled == true -> true
                userPrivacy?.allSensorsGlobalEnabled == false -> false
                dump.topLevelGlobalEnabled == false -> false
                dump.hasStorageImplementation -> false
                else -> null
            }
            when (userGlobal) {
                true -> anyGlobalEnabled = true
                null -> anyGlobalUnknown = true
                false -> Unit
            }

            val record = userPrivacy?.sensors?.get(sensor)
            val hwState = record?.hardwareState ?: HardwareToggleState.NOT_REPORTED
            when (hwState) {
                HardwareToggleState.BLOCKED -> anyHardwareBlocked = true
                HardwareToggleState.UNKNOWN -> anyHardwareUnknown = true
                HardwareToggleState.ALLOWED, HardwareToggleState.NOT_REPORTED -> Unit
            }

            val swState = resolveUserSoftwareState(record, capabilities)
            resolvedSoftwareStates.add(swState)
        }

        val allSoftwareBlocked = resolvedSoftwareStates.all { it == ToggleState.BLOCKED }

        // 3. Within a healthy dump, explicit hardware or global block takes precedence
        // over partial/missing software records (fail-closed, read-only on click).
        if (anyHardwareBlocked) {
            return if (allSoftwareBlocked) {
                EffectiveSensorState.BOTH_BLOCKED
            } else {
                EffectiveSensorState.HARDWARE_BLOCKED
            }
        }
        if (anyGlobalEnabled) {
            return EffectiveSensorState.GLOBAL_ALL_SENSORS_BLOCKED
        }

        // 4. Cannot prove global switch is off or hardware state is corrupt -> UNKNOWN
        if (anyGlobalUnknown || anyHardwareUnknown) {
            return EffectiveSensorState.UNKNOWN
        }

        // 5. Pure software domain (HardwareToggleState.NOT_REPORTED never forces UNKNOWN)
        if (resolvedSoftwareStates.any { it == ToggleState.UNKNOWN }) {
            return EffectiveSensorState.UNKNOWN
        }

        // Pure states MUST be checked before mixed/partial state so ALLOWED is always reachable.
        if (allSoftwareBlocked) {
            return EffectiveSensorState.SOFTWARE_BLOCKED
        }
        if (resolvedSoftwareStates.all {
                it == ToggleState.ALLOWED || it == ToggleState.UNRECORDED_DEFAULT
            }
        ) {
            return EffectiveSensorState.ALLOWED
        }
        return EffectiveSensorState.PARTIAL_RESTRICTED
    }

    /**
     * Classifies write outcome strictly by per-user state delta and user-set consistency.
     */
    fun classifyWriteOutcome(
        preDump: ParsedSensorPrivacyDump,
        postDump: ParsedSensorPrivacyDump,
        preUsers: Set<Int>,
        postUsers: Set<Int>,
        sensor: SensorType,
        capabilities: SensorCapabilities,
        targetBlock: Boolean
    ): WriteOutcome {
        if (!preDump.isFormatValid || !postDump.isFormatValid ||
            preUsers.isEmpty() || postUsers.isEmpty()
        ) {
            return WriteOutcome.UNVERIFIED
        }

        var newlyChangedCount = 0
        var allPostAtTarget = true

        for (uid in postUsers) {
            val preSw = resolveUserSoftwareState(preDump.users[uid]?.sensors?.get(sensor), capabilities)
            val postSw = resolveUserSoftwareState(postDump.users[uid]?.sensors?.get(sensor), capabilities)
            if (postSw == ToggleState.UNKNOWN) {
                return WriteOutcome.UNVERIFIED
            }

            val wasAtTarget = isSoftwareAtTarget(preSw, targetBlock)
            val isAtTarget = isSoftwareAtTarget(postSw, targetBlock)

            if (!isAtTarget) {
                allPostAtTarget = false
            }
            if (!wasAtTarget && isAtTarget) {
                newlyChangedCount++
            }
        }

        val usersUnchanged = preUsers == postUsers
        return when {
            usersUnchanged && allPostAtTarget && newlyChangedCount > 0 -> WriteOutcome.FULL_SUCCESS
            newlyChangedCount > 0 -> WriteOutcome.PARTIAL_SUCCESS
            else -> WriteOutcome.NO_EFFECT
        }
    }

    internal fun resolveUserSoftwareState(
        record: UserSensorRecord?,
        capabilities: SensorCapabilities
    ): ToggleState {
        if (capabilities.software != CapabilityState.SUPPORTED) {
            return ToggleState.UNKNOWN
        }
        if (record == null) {
            return ToggleState.UNRECORDED_DEFAULT
        }
        if (record.hasConflictOrUnknownType) {
            return ToggleState.UNKNOWN
        }
        if (record.softwareState != null) {
            return record.softwareState
        }
        if (record.untypedToggleState != null) {
            return when {
                capabilities.hardware == CapabilityState.UNSUPPORTED -> record.untypedToggleState
                record.hasLegacyIndividualRecord &&
                    capabilities.hardware != CapabilityState.SUPPORTED -> record.untypedToggleState
                else -> ToggleState.UNKNOWN
            }
        }
        if (record.hardwareState != HardwareToggleState.NOT_REPORTED) {
            return ToggleState.UNKNOWN
        }
        return ToggleState.UNRECORDED_DEFAULT
    }

    private fun invalidDump(reason: String) = ParsedSensorPrivacyDump(
        isFormatValid = false,
        formatError = reason
    )

    private fun expandNamedElements(parent: BlockNode, names: Set<String>): List<BlockNode> {
        val result = mutableListOf<BlockNode>()
        for (child in parent.children) {
            if (child.name in names) {
                if (child.isArray) {
                    result.addAll(child.children)
                } else {
                    result.add(child)
                }
            }
        }
        return result
    }

    private fun isSoftwareAtTarget(state: ToggleState, targetBlock: Boolean): Boolean =
        if (targetBlock) {
            state == ToggleState.BLOCKED
        } else {
            state == ToggleState.ALLOWED || state == ToggleState.UNRECORDED_DEFAULT
        }

    /**
     * Parses a toggle node strictly. Returns an error message if the node is structurally
     * corrupt/conflicting (whole-dump invalidation), or null on success.
     */
    private fun applyToggleNode(
        user: MutableUserBuilder,
        node: BlockNode,
        parentSensor: SensorType?,
        isLegacyIndividual: Boolean
    ): String? {
        if (node.children.isNotEmpty()) {
            return "Unexpected nested container under toggle: ${node.children[0].name}"
        }

        val nodeSensor = when (val sf = node.uniqueField("sensor")) {
            is UniqueFieldResult.Duplicate -> return "Duplicate sensor field in toggle"
            is UniqueFieldResult.Present -> parseSensorType(sf.value)
                ?: return "Unknown sensor value in toggle: ${sf.value}"
            UniqueFieldResult.Absent -> null
        }

        if (nodeSensor != null && parentSensor != null && nodeSensor != parentSensor) {
            return "Conflicting sensor values between parent ($parentSensor) and toggle ($nodeSensor)"
        }
        val sensor = nodeSensor ?: parentSensor ?: return "Toggle block missing sensor identifier"

        val toggleTypeField = node.uniqueField("toggle_type")
        if (toggleTypeField is UniqueFieldResult.Duplicate) {
            return "Duplicate toggle_type in toggle for $sensor"
        }
        val stateTypeField = node.uniqueField("state_type")
        if (stateTypeField is UniqueFieldResult.Duplicate) {
            return "Duplicate state_type in toggle for $sensor"
        }
        val isEnabledField = node.uniqueField("is_enabled")
        if (isEnabledField is UniqueFieldResult.Duplicate) {
            return "Duplicate is_enabled in toggle for $sensor"
        }
        if (stateTypeField is UniqueFieldResult.Present && isEnabledField is UniqueFieldResult.Present) {
            return "Conflicting state_type and is_enabled in same toggle for $sensor"
        }

        val entry = user.sensors.getOrPut(sensor) { MutableSensorRecordBuilder() }
        if (isLegacyIndividual) {
            entry.hasLegacyIndividualRecord = true
        }

        val parsedToggleState: ToggleState = when {
            stateTypeField is UniqueFieldResult.Present -> parseStateType(stateTypeField.value)
            isEnabledField is UniqueFieldResult.Present -> when (parseBooleanLiteral(isEnabledField.value)) {
                true -> ToggleState.BLOCKED
                false -> ToggleState.ALLOWED
                null -> return "Invalid boolean is_enabled in toggle: ${isEnabledField.value}"
            }
            else -> ToggleState.UNKNOWN
        }

        val toggleTypeRaw = (toggleTypeField as? UniqueFieldResult.Present)?.value
        if (toggleTypeRaw == null) {
            mergeUntyped(entry, parsedToggleState)
            return null
        }

        when (parseToggleType(toggleTypeRaw)) {
            TOGGLE_TYPE_SOFTWARE -> mergeSoftware(entry, parsedToggleState)
            TOGGLE_TYPE_HARDWARE -> mergeHardware(entry, parsedToggleState)
            else -> entry.hasConflictOrUnknownType = true
        }
        return null
    }

    private fun mergeSoftware(entry: MutableSensorRecordBuilder, incoming: ToggleState) {
        val existing = entry.softwareState
        if (existing != null && existing != incoming) {
            entry.hasConflictOrUnknownType = true
            entry.softwareState = ToggleState.UNKNOWN
        } else {
            entry.softwareState = incoming
        }
    }

    private fun mergeHardware(entry: MutableSensorRecordBuilder, incoming: ToggleState) {
        val hw = when (incoming) {
            ToggleState.BLOCKED, ToggleState.ALLOWLISTED_PARTIAL -> HardwareToggleState.BLOCKED
            ToggleState.ALLOWED -> HardwareToggleState.ALLOWED
            ToggleState.UNRECORDED_DEFAULT, ToggleState.UNKNOWN -> HardwareToggleState.UNKNOWN
        }
        if (entry.hardwareState != HardwareToggleState.NOT_REPORTED && entry.hardwareState != hw) {
            entry.hardwareState = HardwareToggleState.UNKNOWN
        } else {
            entry.hardwareState = hw
        }
    }

    private fun mergeUntyped(entry: MutableSensorRecordBuilder, incoming: ToggleState) {
        val existing = entry.untypedToggleState
        if (existing != null && existing != incoming) {
            entry.hasConflictOrUnknownType = true
            entry.untypedToggleState = ToggleState.UNKNOWN
        } else {
            entry.untypedToggleState = incoming
        }
    }

    private fun parseSensorType(raw: String?): SensorType? {
        if (raw == null) return null
        val cleaned = raw.trim().uppercase()
        return when (cleaned) {
            "1", "MICROPHONE" -> SensorType.MICROPHONE
            "2", "CAMERA" -> SensorType.CAMERA
            else -> null
        }
    }

    private fun parseToggleType(raw: String): Int? = when (raw.trim().uppercase()) {
        "1", "SOFTWARE", "TOGGLE_TYPE_SOFTWARE" -> TOGGLE_TYPE_SOFTWARE
        "2", "HARDWARE", "TOGGLE_TYPE_HARDWARE" -> TOGGLE_TYPE_HARDWARE
        else -> null
    }

    private fun parseStateType(raw: String): ToggleState = when (raw.trim().uppercase()) {
        "1", "ENABLED" -> ToggleState.BLOCKED
        "2", "DISABLED" -> ToggleState.ALLOWED
        "3", "ENABLED_EXCEPT_ALLOWLISTED_APPS" -> ToggleState.ALLOWLISTED_PARTIAL
        else -> ToggleState.UNKNOWN
    }

    private fun parseBooleanLiteral(raw: String): Boolean? = when (raw.trim().lowercase()) {
        "true" -> true
        "false" -> false
        else -> null
    }

    private sealed class UniqueFieldResult {
        data class Present(val value: String) : UniqueFieldResult()
        data object Absent : UniqueFieldResult()
        data object Duplicate : UniqueFieldResult()
    }

    private sealed class BoolFieldResult {
        data class Present(val value: Boolean) : BoolFieldResult()
        data object Absent : BoolFieldResult()
        data object Invalid : BoolFieldResult()
    }

    private fun parseStrictBooleanField(
        fields: List<Pair<String, String>>,
        vararg keys: String
    ): BoolFieldResult {
        var found: Boolean? = null
        var seenCount = 0
        for ((k, v) in fields) {
            if (k in keys) {
                seenCount++
                if (seenCount > 1) return BoolFieldResult.Invalid
                val parsed = parseBooleanLiteral(v) ?: return BoolFieldResult.Invalid
                found = parsed
            }
        }
        return if (found != null) BoolFieldResult.Present(found) else BoolFieldResult.Absent
    }

    private fun isKnownBlockName(name: String): Boolean = name in setOf(
        "sensor_privacy",
        "users",
        "user",
        "toggles",
        "toggle",
        "sensor",
        "sensors",
        "individual_enabled_sensor",
        "individual_enabled_sensors"
    )

    private class BlockNode(
        val name: String,
        val isArray: Boolean,
        val fields: MutableList<Pair<String, String>> = mutableListOf(),
        val children: MutableList<BlockNode> = mutableListOf()
    ) {
        fun uniqueField(key: String): UniqueFieldResult {
            var found: String? = null
            for ((k, v) in fields) {
                if (k == key) {
                    if (found != null) return UniqueFieldResult.Duplicate
                    found = v
                }
            }
            return if (found != null) UniqueFieldResult.Present(found) else UniqueFieldResult.Absent
        }
    }

    private class MutableUserBuilder(val userId: Int) {
        var globalEnabled: Boolean? = null
        val sensors: MutableMap<SensorType, MutableSensorRecordBuilder> = linkedMapOf()

        fun build(): ParsedUserPrivacy = ParsedUserPrivacy(
            userId = userId,
            allSensorsGlobalEnabled = globalEnabled,
            sensors = sensors.mapValues { (_, b) -> b.build() }
        )
    }

    private class MutableSensorRecordBuilder {
        var softwareState: ToggleState? = null
        var hardwareState: HardwareToggleState = HardwareToggleState.NOT_REPORTED
        var untypedToggleState: ToggleState? = null
        var hasLegacyIndividualRecord: Boolean = false
        var hasConflictOrUnknownType: Boolean = false

        fun build(): UserSensorRecord = UserSensorRecord(
            softwareState = softwareState,
            hardwareState = hardwareState,
            untypedToggleState = untypedToggleState,
            hasLegacyIndividualRecord = hasLegacyIndividualRecord,
            hasConflictOrUnknownType = hasConflictOrUnknownType
        )
    }
}
