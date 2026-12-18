package io.github.huai_tian.behaveyourself.core

import java.util.EnumMap
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

data class RefreshEvaluation(
    val sensor: SensorType,
    val effectiveState: EffectiveSensorState,
    val uiState: TileUiState,
    val executableAction: ToggleAction?,
    val liveUsers: Set<Int>,
    val epoch: Long
)

data class ToggleEvaluation(
    val sensor: SensorType,
    val outcome: WriteOutcome,
    val postEffectiveState: EffectiveSensorState,
    val uiState: TileUiState,
    val executableAction: ToggleAction?,
    val liveUsers: Set<Int>,
    val epoch: Long
)

/**
 * Stateless privacy controller:
 * - Zero persisted config or expected-state FSM.
 * - Single-flight deduplication for concurrent read-only refreshes across both tiles.
 * - Per-sensor independent monotonic epochs incremented on BOTH write start and write finish,
 *   plus invalidating in-flight shared reads on write start, preventing stale reads or mid-write
 *   reopen refreshes from ever rolling back fresh write results.
 * - Explicit click-intent verification prevents silent direction reversal when external state
 *   changes between render and click.
 */
class PrivacyController(
    private val backend: PrivacyBackend,
    private val ioExecutor: Executor = defaultIoExecutor
) {

    private val epochs: Map<SensorType, AtomicLong> = EnumMap<SensorType, AtomicLong>(SensorType::class.java).apply {
        put(SensorType.CAMERA, AtomicLong(0L))
        put(SensorType.MICROPHONE, AtomicLong(0L))
    }

    private val writing: Map<SensorType, AtomicBoolean> = EnumMap<SensorType, AtomicBoolean>(SensorType::class.java).apply {
        put(SensorType.CAMERA, AtomicBoolean(false))
        put(SensorType.MICROPHONE, AtomicBoolean(false))
    }

    private val writeLock = Any()
    private val activeWrites: MutableMap<SensorType, CompletableFuture<ToggleEvaluation>> =
        EnumMap(SensorType::class.java)

    private val readLock = Any()
    private var inFlightRead: CompletableFuture<Result<RawPrivacySnapshot>>? = null

    fun currentEpoch(sensor: SensorType): Long = epochs.getValue(sensor).get()

    fun isWriting(sensor: SensorType): Boolean = writing.getValue(sensor).get()

    /**
     * Read-only refresh path. Safe on both locked and unlocked states.
     * If a write for the same [sensor] is currently in flight (e.g. panel reopened mid-write),
     * waits for that write to finish and then performs a fresh post-write read instead of
     * joining a stale pre-write snapshot.
     */
    fun refreshAsync(
        sensor: SensorType,
        onResult: (RefreshEvaluation) -> Unit
    ) {
        val pendingWrite = synchronized(writeLock) { activeWrites[sensor] }
        if (pendingWrite != null) {
            pendingWrite.whenComplete { _, _ ->
                // After write settles, run one clean read at the latest post-write epoch.
                launchReadOnly(sensor, onResult)
            }
            return
        }
        launchReadOnly(sensor, onResult)
    }

    private fun launchReadOnly(
        sensor: SensorType,
        onResult: (RefreshEvaluation) -> Unit
    ) {
        val myEpoch = epochs.getValue(sensor).get()
        ioExecutor.execute {
            val evaluation = evaluateReadOnly(sensor, myEpoch)
            if (epochs.getValue(sensor).get() == myEpoch) {
                onResult(evaluation)
            }
        }
    }

    /**
     * Write path for unlocked clicks carrying the explicit action and live user set
     * last rendered to the user in the current listening session.
     * If the live pre-write snapshot disagrees with [expectedAction] or [expectedUsers],
     * aborts without writing (never reverses direction) and returns the fresh state.
     */
    fun toggleAsync(
        sensor: SensorType,
        expectedAction: ToggleAction,
        expectedUsers: Set<Int>,
        onResult: (ToggleEvaluation) -> Unit
    ): Boolean {
        val writeFlag = writing.getValue(sensor)
        if (!writeFlag.compareAndSet(false, true)) {
            return false
        }

        val writeFuture = CompletableFuture<ToggleEvaluation>()
        synchronized(writeLock) {
            activeWrites[sensor] = writeFuture
        }
        // Invalidate any shared pre-write read so subsequent reads cannot attach to pre-write data.
        synchronized(readLock) {
            inFlightRead = null
        }
        // Invalidate all older reads for this sensor immediately on write start.
        epochs.getValue(sensor).incrementAndGet()

        ioExecutor.execute {
            val evaluation = try {
                executeToggleLocked(sensor, expectedAction, expectedUsers)
            } catch (_: Throwable) {
                val finalEpoch = epochs.getValue(sensor).incrementAndGet()
                ToggleEvaluation(
                    sensor = sensor,
                    outcome = WriteOutcome.UNVERIFIED,
                    postEffectiveState = EffectiveSensorState.UNKNOWN,
                    uiState = TileUiState.UNAUTHORIZED,
                    executableAction = null,
                    liveUsers = emptySet(),
                    epoch = finalEpoch
                )
            } finally {
                synchronized(writeLock) {
                    if (activeWrites[sensor] === writeFuture) {
                        activeWrites.remove(sensor)
                    }
                }
                writeFlag.set(false)
            }

            writeFuture.complete(evaluation)
            if (epochs.getValue(sensor).get() == evaluation.epoch) {
                onResult(evaluation)
            }
        }
        return true
    }

    private fun evaluateReadOnly(sensor: SensorType, epoch: Long): RefreshEvaluation {
        val capabilities = backend.probeCapabilities(sensor)
        if (capabilities.software == CapabilityState.UNSUPPORTED) {
            return RefreshEvaluation(
                sensor = sensor,
                effectiveState = EffectiveSensorState.UNSUPPORTED,
                uiState = TileUiState.UNAUTHORIZED,
                executableAction = null,
                liveUsers = emptySet(),
                epoch = epoch
            )
        }
        if (!backend.isAuthorized()) {
            return RefreshEvaluation(
                sensor = sensor,
                effectiveState = EffectiveSensorState.UNKNOWN,
                uiState = TileUiState.UNAUTHORIZED,
                executableAction = null,
                liveUsers = emptySet(),
                epoch = epoch
            )
        }

        val raw = fetchSharedReadSnapshot().getOrElse {
            return RefreshEvaluation(
                sensor = sensor,
                effectiveState = EffectiveSensorState.UNKNOWN,
                uiState = TileUiState.UNAUTHORIZED,
                executableAction = null,
                liveUsers = emptySet(),
                epoch = epoch
            )
        }

        val analysis = parseAndAggregate(raw, sensor, capabilities)
        val effective = analysis.effectiveState
        return RefreshEvaluation(
            sensor = sensor,
            effectiveState = effective,
            uiState = effective.toTileUiState(),
            executableAction = effective.toExecutableAction(),
            liveUsers = analysis.liveUsers,
            epoch = epoch
        )
    }

    private fun executeToggleLocked(
        sensor: SensorType,
        expectedAction: ToggleAction,
        expectedUsers: Set<Int>
    ): ToggleEvaluation {
        val capabilities = backend.probeCapabilities(sensor)
        if (capabilities.software == CapabilityState.UNSUPPORTED) {
            return finishToggle(
                sensor = sensor,
                outcome = WriteOutcome.REJECTED_UNSAFE,
                effectiveState = EffectiveSensorState.UNSUPPORTED,
                liveUsers = emptySet()
            )
        }
        if (!backend.isAuthorized()) {
            return finishToggle(
                sensor = sensor,
                outcome = WriteOutcome.REJECTED_UNSAFE,
                effectiveState = EffectiveSensorState.UNKNOWN,
                liveUsers = emptySet()
            )
        }

        // Forced fresh pre-write snapshot (never reuses shared read cache)
        val preRaw = backend.queryRawSnapshot().getOrElse {
            return finishToggle(
                sensor = sensor,
                outcome = WriteOutcome.UNVERIFIED,
                effectiveState = EffectiveSensorState.UNKNOWN,
                liveUsers = emptySet()
            )
        }
        val preParsed = parseAndAggregate(preRaw, sensor, capabilities)
        val callerUserId = backend.getCallerUserId()

        if (preParsed.liveUsers.isEmpty() || callerUserId !in preParsed.liveUsers) {
            return finishToggle(
                sensor = sensor,
                outcome = WriteOutcome.REJECTED_UNSAFE,
                effectiveState = EffectiveSensorState.UNKNOWN,
                liveUsers = emptySet()
            )
        }

        val liveAction = preParsed.effectiveState.toExecutableAction()
        if (liveAction == null) {
            return finishToggle(
                sensor = sensor,
                outcome = WriteOutcome.REJECTED_UNSAFE,
                effectiveState = preParsed.effectiveState,
                liveUsers = preParsed.liveUsers
            )
        }

        // Strict click-intent guard: never reverse direction or write against a shifted user set.
        if (liveAction != expectedAction || preParsed.liveUsers != expectedUsers) {
            return finishToggle(
                sensor = sensor,
                outcome = WriteOutcome.ABORTED_STATE_CHANGED,
                effectiveState = preParsed.effectiveState,
                liveUsers = preParsed.liveUsers
            )
        }

        val targetBlock = (expectedAction == ToggleAction.BLOCK)

        // Serial dispatch across all live users; break immediately on binder/comm failure (no auto-retry)
        var commBroken = false
        for (uid in preParsed.liveUsers) {
            val writeResult = backend.setSensorPrivacy(uid, sensor, targetBlock)
            if (writeResult.isFailure) {
                commBroken = true
                break
            }
        }

        if (commBroken) {
            return finishToggle(
                sensor = sensor,
                outcome = WriteOutcome.UNVERIFIED,
                effectiveState = EffectiveSensorState.UNKNOWN,
                liveUsers = emptySet()
            )
        }

        // Immediate synchronous cache-bypass readback (0ms guessed delay)
        val postRaw = backend.queryRawSnapshot().getOrElse {
            return finishToggle(
                sensor = sensor,
                outcome = WriteOutcome.UNVERIFIED,
                effectiveState = EffectiveSensorState.UNKNOWN,
                liveUsers = emptySet()
            )
        }
        val postParsed = parseAndAggregate(postRaw, sensor, capabilities)
        if (!postParsed.dump.isFormatValid || postParsed.liveUsers.isEmpty()) {
            return finishToggle(
                sensor = sensor,
                outcome = WriteOutcome.UNVERIFIED,
                effectiveState = EffectiveSensorState.UNKNOWN,
                liveUsers = emptySet()
            )
        }

        val outcome = SensorPrivacyDumpParser.classifyWriteOutcome(
            preDump = preParsed.dump,
            postDump = postParsed.dump,
            preUsers = preParsed.liveUsers,
            postUsers = postParsed.liveUsers,
            sensor = sensor,
            capabilities = capabilities,
            targetBlock = targetBlock
        )

        val finalEffective = if (outcome == WriteOutcome.UNVERIFIED) {
            EffectiveSensorState.UNKNOWN
        } else {
            postParsed.effectiveState
        }
        val finalUsers = if (outcome == WriteOutcome.UNVERIFIED) emptySet() else postParsed.liveUsers

        return finishToggle(
            sensor = sensor,
            outcome = outcome,
            effectiveState = finalEffective,
            liveUsers = finalUsers
        )
    }

    /**
     * Advances sensor epoch on write completion so any read started before or during the write
     * is strictly older and cannot roll back the post-write UI.
     */
    private fun finishToggle(
        sensor: SensorType,
        outcome: WriteOutcome,
        effectiveState: EffectiveSensorState,
        liveUsers: Set<Int>
    ): ToggleEvaluation {
        synchronized(readLock) {
            inFlightRead = null
        }
        val finalEpoch = epochs.getValue(sensor).incrementAndGet()
        return ToggleEvaluation(
            sensor = sensor,
            outcome = outcome,
            postEffectiveState = effectiveState,
            uiState = effectiveState.toTileUiState(),
            executableAction = effectiveState.toExecutableAction(),
            liveUsers = liveUsers,
            epoch = finalEpoch
        )
    }

    private fun fetchSharedReadSnapshot(): Result<RawPrivacySnapshot> {
        var leader = false
        val future: CompletableFuture<Result<RawPrivacySnapshot>> = synchronized(readLock) {
            val existing = inFlightRead
            if (existing != null) {
                existing
            } else {
                leader = true
                CompletableFuture<Result<RawPrivacySnapshot>>().also { inFlightRead = it }
            }
        }

        if (leader) {
            val result = try {
                backend.queryRawSnapshot()
            } catch (t: Throwable) {
                Result.failure(t)
            } finally {
                synchronized(readLock) {
                    if (inFlightRead === future) {
                        inFlightRead = null
                    }
                }
            }
            future.complete(result)
            return result
        }

        return try {
            future.get()
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    private data class SnapshotAnalysis(
        val liveUsers: Set<Int>,
        val dump: ParsedSensorPrivacyDump,
        val effectiveState: EffectiveSensorState
    )

    private fun parseAndAggregate(
        raw: RawPrivacySnapshot,
        sensor: SensorType,
        capabilities: SensorCapabilities
    ): SnapshotAnalysis {
        val usersResult = SensorPrivacyDumpParser.parsePmListUsers(raw.usersExitCode, raw.usersOutput)
        val dump = SensorPrivacyDumpParser.parseDump(raw.dumpExitCode, raw.dumpOutput)
        val liveUsers = when (usersResult) {
            is UserEnumResult.Success -> usersResult.userIds
            is UserEnumResult.Failure -> emptySet()
        }
        val effective = if (usersResult is UserEnumResult.Failure) {
            EffectiveSensorState.UNKNOWN
        } else {
            SensorPrivacyDumpParser.aggregateEffectiveState(
                dump = dump,
                targetUserIds = liveUsers,
                sensor = sensor,
                capabilities = capabilities
            )
        }
        return SnapshotAnalysis(
            liveUsers = liveUsers,
            dump = dump,
            effectiveState = effective
        )
    }

    companion object {
        private val defaultIoExecutor: Executor = Executors.newFixedThreadPool(2) { runnable ->
            Thread(runnable, "BehavePrivacyIO").apply { isDaemon = true }
        }

        @Volatile
        private var sharedInstance: PrivacyController? = null

        fun shared(context: android.content.Context): PrivacyController {
            return sharedInstance ?: synchronized(this) {
                sharedInstance ?: PrivacyController(
                    backend = ShellSensorPrivacyBackend(context.applicationContext)
                ).also { sharedInstance = it }
            }
        }
    }
}
