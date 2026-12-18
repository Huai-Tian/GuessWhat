package io.github.huai_tian.behaveyourself.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class PrivacyControllerTest {

    private val directExecutor = Executor { it.run() }

    @Test
    fun partialRestricted_firstClickBlocksAll_secondClickUnblocksAll() {
        val backend = FakePrivacyBackend(
            liveUsers = linkedSetOf(0, 10),
            cameraStates = linkedMapOf(0 to 2, 10 to 1) // 0 allowed, 10 blocked
        )
        val controller = PrivacyController(backend, directExecutor)

        var refreshEval: RefreshEvaluation? = null
        controller.refreshAsync(SensorType.CAMERA) { refreshEval = it }
        assertEquals(EffectiveSensorState.PARTIAL_RESTRICTED, refreshEval!!.effectiveState)
        assertEquals(TileUiState.ENABLED, refreshEval!!.uiState)
        assertEquals(ToggleAction.BLOCK, refreshEval!!.executableAction)
        assertEquals(setOf(0, 10), refreshEval!!.liveUsers)

        // First click: unify to all blocked
        var firstToggle: ToggleEvaluation? = null
        assertTrue(
            controller.toggleAsync(
                SensorType.CAMERA,
                expectedAction = refreshEval!!.executableAction!!,
                expectedUsers = refreshEval!!.liveUsers
            ) { firstToggle = it }
        )
        assertEquals(WriteOutcome.FULL_SUCCESS, firstToggle!!.outcome)
        assertEquals(EffectiveSensorState.SOFTWARE_BLOCKED, firstToggle!!.postEffectiveState)
        assertEquals(TileUiState.DISABLED, firstToggle!!.uiState)
        assertEquals(ToggleAction.UNBLOCK, firstToggle!!.executableAction)
        assertEquals(
            listOf(Triple(0, SensorType.CAMERA, true), Triple(10, SensorType.CAMERA, true)),
            backend.writeCalls
        )

        // Second click: unify to all allowed
        backend.writeCalls.clear()
        var secondToggle: ToggleEvaluation? = null
        assertTrue(
            controller.toggleAsync(
                SensorType.CAMERA,
                expectedAction = firstToggle!!.executableAction!!,
                expectedUsers = firstToggle!!.liveUsers
            ) { secondToggle = it }
        )
        assertEquals(WriteOutcome.FULL_SUCCESS, secondToggle!!.outcome)
        assertEquals(EffectiveSensorState.ALLOWED, secondToggle!!.postEffectiveState)
        assertEquals(TileUiState.ENABLED, secondToggle!!.uiState)
        assertEquals(ToggleAction.BLOCK, secondToggle!!.executableAction)
        assertEquals(
            listOf(Triple(0, SensorType.CAMERA, false), Triple(10, SensorType.CAMERA, false)),
            backend.writeCalls
        )
    }

    @Test
    fun externalFlipBeforeClick_abortsInsteadOfReversingUserIntent() {
        // Codex P1-1: Tile rendered ENABLED (user intends BLOCK), but system externally flipped
        // to SOFTWARE_BLOCKED before click executes -> must ABORTED_STATE_CHANGED with 0 writes!
        val backend = FakePrivacyBackend(
            liveUsers = linkedSetOf(0, 10),
            cameraStates = linkedMapOf(0 to 2, 10 to 2)
        )
        val controller = PrivacyController(backend, directExecutor)

        var rendered: RefreshEvaluation? = null
        controller.refreshAsync(SensorType.CAMERA) { rendered = it }
        assertEquals(ToggleAction.BLOCK, rendered!!.executableAction)

        // External system switches both users to BLOCKED before user's tap runs
        backend.cameraStates[0] = 1
        backend.cameraStates[10] = 1

        var toggleEval: ToggleEvaluation? = null
        controller.toggleAsync(
            SensorType.CAMERA,
            expectedAction = rendered!!.executableAction!!,
            expectedUsers = rendered!!.liveUsers
        ) { toggleEval = it }

        assertEquals(WriteOutcome.ABORTED_STATE_CHANGED, toggleEval!!.outcome)
        assertEquals(EffectiveSensorState.SOFTWARE_BLOCKED, toggleEval!!.postEffectiveState)
        assertEquals(TileUiState.DISABLED, toggleEval!!.uiState)
        assertEquals(ToggleAction.UNBLOCK, toggleEval!!.executableAction)
        assertTrue("Must NOT reverse direction and unblock", backend.writeCalls.isEmpty())
    }

    @Test
    fun userSetShiftBeforeClick_abortsWithoutWriting() {
        val backend = FakePrivacyBackend(
            liveUsers = linkedSetOf(0),
            cameraStates = linkedMapOf(0 to 2)
        )
        val controller = PrivacyController(backend, directExecutor)

        var rendered: RefreshEvaluation? = null
        controller.refreshAsync(SensorType.CAMERA) { rendered = it }
        assertEquals(setOf(0), rendered!!.liveUsers)

        // New user 10 appears before click executes
        backend.liveUsers.add(10)
        backend.cameraStates[10] = 2

        var toggleEval: ToggleEvaluation? = null
        controller.toggleAsync(
            SensorType.CAMERA,
            expectedAction = rendered!!.executableAction!!,
            expectedUsers = rendered!!.liveUsers
        ) { toggleEval = it }

        assertEquals(WriteOutcome.ABORTED_STATE_CHANGED, toggleEval!!.outcome)
        assertEquals(setOf(0, 10), toggleEval!!.liveUsers)
        assertTrue(backend.writeCalls.isEmpty())
    }

    @Test
    fun writeThenDisconnect_returnsUnverified_clearsAction_reconnectRefreshesOnly() {
        // Codex v4.1 #1 & P1-1: after UNVERIFIED, executableAction is null so first tap after
        // recovery only refreshes instead of blindly writing.
        val backend = FakePrivacyBackend(
            liveUsers = linkedSetOf(0, 10),
            cameraStates = linkedMapOf(0 to 1, 10 to 1),
            failWriteForUser = 10
        )
        val controller = PrivacyController(backend, directExecutor)

        var toggleEval: ToggleEvaluation? = null
        controller.toggleAsync(
            SensorType.CAMERA,
            expectedAction = ToggleAction.UNBLOCK,
            expectedUsers = setOf(0, 10)
        ) { toggleEval = it }

        assertEquals(WriteOutcome.UNVERIFIED, toggleEval!!.outcome)
        assertEquals(TileUiState.UNAUTHORIZED, toggleEval!!.uiState)
        assertNull(toggleEval!!.executableAction)
        assertTrue(toggleEval!!.liveUsers.isEmpty())
        assertEquals(2, backend.writeCalls.size)

        // Reconnect: refresh reads real mixed state (0 allowed, 10 still blocked)
        backend.failWriteForUser = null
        backend.writeCalls.clear()
        var refreshEval: RefreshEvaluation? = null
        controller.refreshAsync(SensorType.CAMERA) { refreshEval = it }
        assertEquals(EffectiveSensorState.PARTIAL_RESTRICTED, refreshEval!!.effectiveState)
        assertEquals(TileUiState.ENABLED, refreshEval!!.uiState)
        assertEquals(ToggleAction.BLOCK, refreshEval!!.executableAction)
        assertTrue(backend.writeCalls.isEmpty())
    }

    @Test
    fun refusesBlindWriteOnHardwareOrGlobalBlocked() {
        val hwBackend = FakePrivacyBackend(
            liveUsers = linkedSetOf(0),
            cameraStates = linkedMapOf(0 to 1),
            cameraHwStates = linkedMapOf(0 to 1),
            capabilities = SensorCapabilities(CapabilityState.SUPPORTED, CapabilityState.SUPPORTED)
        )
        val hwController = PrivacyController(hwBackend, directExecutor)
        var hwEval: ToggleEvaluation? = null
        hwController.toggleAsync(SensorType.CAMERA, ToggleAction.UNBLOCK, setOf(0)) { hwEval = it }
        assertEquals(WriteOutcome.REJECTED_UNSAFE, hwEval!!.outcome)
        assertEquals(EffectiveSensorState.BOTH_BLOCKED, hwEval!!.postEffectiveState)
        assertNull(hwEval!!.executableAction)
        assertTrue(hwBackend.writeCalls.isEmpty())

        val globalBackend = FakePrivacyBackend(
            liveUsers = linkedSetOf(0),
            cameraStates = linkedMapOf(0 to 1),
            globalEnabledForUser0 = true
        )
        val globalController = PrivacyController(globalBackend, directExecutor)
        var globalEval: ToggleEvaluation? = null
        globalController.toggleAsync(SensorType.CAMERA, ToggleAction.UNBLOCK, setOf(0)) { globalEval = it }
        assertEquals(WriteOutcome.REJECTED_UNSAFE, globalEval!!.outcome)
        assertEquals(EffectiveSensorState.GLOBAL_ALL_SENSORS_BLOCKED, globalEval!!.postEffectiveState)
        assertNull(globalEval!!.executableAction)
        assertTrue(globalBackend.writeCalls.isEmpty())
    }

    @Test
    fun sharedSnapshotCrossTileEpochIsolation_staleMicReadNeverOverwritesCameraWrite() {
        val pool = Executors.newFixedThreadPool(4)
        try {
            val firstQueryEntered = CountDownLatch(1)
            val releaseFirstQuery = CountDownLatch(1)
            val queryCount = AtomicInteger(0)

            val backend = FakePrivacyBackend(
                liveUsers = linkedSetOf(0),
                cameraStates = linkedMapOf(0 to 2),
                micStates = linkedMapOf(0 to 2),
                onQueryHook = {
                    if (queryCount.incrementAndGet() == 1) {
                        firstQueryEntered.countDown()
                        releaseFirstQuery.await(5, TimeUnit.SECONDS)
                    }
                }
            )
            val controller = PrivacyController(backend, pool)

            val micResults = CopyOnWriteArrayList<RefreshEvaluation>()
            val camRefreshResults = CopyOnWriteArrayList<RefreshEvaluation>()
            val camWriteDone = CountDownLatch(1)
            val micReadDone = CountDownLatch(1)

            controller.refreshAsync(SensorType.MICROPHONE) {
                micResults.add(it)
                micReadDone.countDown()
            }
            assertTrue(firstQueryEntered.await(5, TimeUnit.SECONDS))

            controller.refreshAsync(SensorType.CAMERA) {
                camRefreshResults.add(it)
            }

            var camToggleEval: ToggleEvaluation? = null
            assertTrue(
                controller.toggleAsync(SensorType.CAMERA, ToggleAction.BLOCK, setOf(0)) {
                    camToggleEval = it
                    camWriteDone.countDown()
                }
            )
            assertTrue(camWriteDone.await(5, TimeUnit.SECONDS))
            assertEquals(WriteOutcome.FULL_SUCCESS, camToggleEval!!.outcome)
            assertEquals(TileUiState.DISABLED, camToggleEval!!.uiState)

            releaseFirstQuery.countDown()
            assertTrue(micReadDone.await(5, TimeUnit.SECONDS))

            pool.shutdown()
            assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS))

            assertEquals(1, micResults.size)
            assertEquals(TileUiState.ENABLED, micResults[0].uiState)
            assertTrue("Stale camera snapshot must not deliver after newer write", camRefreshResults.isEmpty())
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun midWritePanelReopenAndSlowOldRead_neverRollBackPostWriteUi() {
        // Codex P2-1:
        // 1) Slow read captures pre-write ALLOWED snapshot.
        // 2) Write starts (blocking camera) and pauses inside setSensorPrivacy.
        // 3) Panel reopens mid-write and calls refreshAsync(CAMERA) -> must wait for write & read fresh post-write state.
        // 4) Write finishes (DISABLED).
        // 5) Slow pre-write read finally finishes LAST -> must be dropped, UI stays DISABLED!
        val pool = Executors.newFixedThreadPool(4)
        try {
            val oldReadEntered = CountDownLatch(1)
            val releaseOldRead = CountDownLatch(1)
            val writeEntered = CountDownLatch(1)
            val releaseWrite = CountDownLatch(1)
            val querySeq = AtomicInteger(0)

            val backend = FakePrivacyBackend(
                liveUsers = linkedSetOf(0),
                cameraStates = linkedMapOf(0 to 2),
                onQueryHook = {
                    if (querySeq.incrementAndGet() == 1) {
                        oldReadEntered.countDown()
                        releaseOldRead.await(5, TimeUnit.SECONDS)
                    }
                },
                onWriteHook = {
                    writeEntered.countDown()
                    releaseWrite.await(5, TimeUnit.SECONDS)
                }
            )
            val controller = PrivacyController(backend, pool)

            val oldReadDelivered = CopyOnWriteArrayList<RefreshEvaluation>()
            val reopenReadDelivered = CopyOnWriteArrayList<RefreshEvaluation>()
            val reopenDone = CountDownLatch(1)
            val writeDone = CountDownLatch(1)

            // 1) Start slow pre-write read
            controller.refreshAsync(SensorType.CAMERA) { oldReadDelivered.add(it) }
            assertTrue(oldReadEntered.await(5, TimeUnit.SECONDS))

            // 2) Start write (pauses inside setSensorPrivacy)
            assertTrue(
                controller.toggleAsync(SensorType.CAMERA, ToggleAction.BLOCK, setOf(0)) {
                    writeDone.countDown()
                }
            )
            assertTrue(writeEntered.await(5, TimeUnit.SECONDS))

            // 3) Panel reopens mid-write -> coalesces onto write completion
            controller.refreshAsync(SensorType.CAMERA) {
                reopenReadDelivered.add(it)
                reopenDone.countDown()
            }

            // 4) Allow write to finish
            releaseWrite.countDown()
            assertTrue(writeDone.await(5, TimeUnit.SECONDS))
            assertTrue(reopenDone.await(5, TimeUnit.SECONDS))

            // 5) Release slow pre-write read LAST
            releaseOldRead.countDown()
            pool.shutdown()
            assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS))

            assertTrue("Old pre-write read must be discarded", oldReadDelivered.isEmpty())
            assertEquals(1, reopenReadDelivered.size)
            assertEquals(EffectiveSensorState.SOFTWARE_BLOCKED, reopenReadDelivered[0].effectiveState)
            assertEquals(TileUiState.DISABLED, reopenReadDelivered[0].uiState)
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun rapidDoubleTapSameSensorIsIgnoredWhileWriteInFlight() {
        val pool = Executors.newFixedThreadPool(2)
        try {
            val writeEntered = CountDownLatch(1)
            val releaseWrite = CountDownLatch(1)
            val writeDone = CountDownLatch(1)

            val backend = FakePrivacyBackend(
                liveUsers = linkedSetOf(0),
                cameraStates = linkedMapOf(0 to 2),
                onWriteHook = {
                    writeEntered.countDown()
                    releaseWrite.await(5, TimeUnit.SECONDS)
                }
            )
            val controller = PrivacyController(backend, pool)

            assertTrue(
                controller.toggleAsync(SensorType.CAMERA, ToggleAction.BLOCK, setOf(0)) {
                    writeDone.countDown()
                }
            )
            assertTrue(writeEntered.await(5, TimeUnit.SECONDS))

            assertFalse(controller.toggleAsync(SensorType.CAMERA, ToggleAction.BLOCK, setOf(0)) {})

            releaseWrite.countDown()
            assertTrue(writeDone.await(5, TimeUnit.SECONDS))
            assertEquals(1, backend.writeCalls.size)
        } finally {
            pool.shutdownNow()
        }
    }

    private class FakePrivacyBackend(
        val liveUsers: MutableSet<Int>,
        val cameraStates: MutableMap<Int, Int>,
        val micStates: MutableMap<Int, Int> = linkedMapOf(0 to 2),
        val cameraHwStates: MutableMap<Int, Int> = linkedMapOf(),
        var globalEnabledForUser0: Boolean = false,
        var failWriteForUser: Int? = null,
        var capabilities: SensorCapabilities = SensorCapabilities(
            software = CapabilityState.SUPPORTED,
            hardware = CapabilityState.UNSUPPORTED
        ),
        val onQueryHook: (() -> Unit)? = null,
        val onWriteHook: (() -> Unit)? = null
    ) : PrivacyBackend {

        val writeCalls = CopyOnWriteArrayList<Triple<Int, SensorType, Boolean>>()

        override fun isAuthorized(): Boolean = true
        override fun requestPermissionIfNeeded(requestCode: Int): Boolean = false
        override fun getCallerUserId(): Int = 0
        override fun probeCapabilities(sensor: SensorType): SensorCapabilities = capabilities

        override fun queryRawSnapshot(): Result<RawPrivacySnapshot> {
            onQueryHook?.invoke()
            val usersText = buildString {
                appendLine("Users:")
                for (uid in liveUsers) {
                    appendLine("\tUserInfo{$uid:User$uid:13} running")
                }
            }
            val dumpText = buildString {
                appendLine("SENSOR PRIVACY MANAGER STATE (dumpsys sensor_privacy)")
                appendLine("{")
                appendLine("  storage_implementation=com.android.server.sensorprivacy.SensorPrivacyStateControllerImpl")
                if (globalEnabledForUser0) {
                    appendLine("  is_enabled=true")
                }
                appendLine("  users=[")
                for (uid in liveUsers) {
                    appendLine("    {")
                    appendLine("      user_id=$uid")
                    appendLine("      sensors=[")
                    cameraStates[uid]?.let { st ->
                        appendLine("        {")
                        appendLine("          sensor=2")
                        appendLine("          toggles=[")
                        appendLine("            {")
                        appendLine("              toggle_type=1")
                        appendLine("              state_type=$st")
                        appendLine("            }")
                        cameraHwStates[uid]?.let { hwSt ->
                            appendLine("            {")
                            appendLine("              toggle_type=2")
                            appendLine("              state_type=$hwSt")
                            appendLine("            }")
                        }
                        appendLine("          ]")
                        appendLine("        }")
                    }
                    micStates[uid]?.let { st ->
                        appendLine("        {")
                        appendLine("          sensor=1")
                        appendLine("          toggles={")
                        appendLine("            toggle_type=1")
                        appendLine("            state_type=$st")
                        appendLine("          }")
                        appendLine("        }")
                    }
                    appendLine("      ]")
                    appendLine("    }")
                }
                appendLine("  ]")
                appendLine("}")
            }
            return Result.success(
                RawPrivacySnapshot(
                    usersExitCode = 0,
                    usersOutput = usersText,
                    dumpExitCode = 0,
                    dumpOutput = dumpText
                )
            )
        }

        override fun setSensorPrivacy(userId: Int, sensor: SensorType, block: Boolean): Result<Int> {
            writeCalls.add(Triple(userId, sensor, block))
            onWriteHook?.invoke()
            if (failWriteForUser == userId) {
                return Result.failure(RuntimeException("Simulated Shizuku disconnect"))
            }
            val newState = if (block) 1 else 2
            when (sensor) {
                SensorType.CAMERA -> cameraStates[userId] = newState
                SensorType.MICROPHONE -> micStates[userId] = newState
            }
            return Result.success(0)
        }
    }
}
