package io.github.huai_tian.behaveyourself.tile

import android.graphics.drawable.Icon
import android.os.Handler
import android.os.Looper
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import io.github.huai_tian.behaveyourself.R
import io.github.huai_tian.behaveyourself.core.PrivacyController
import io.github.huai_tian.behaveyourself.core.SensorType
import io.github.huai_tian.behaveyourself.core.TileUiState
import io.github.huai_tian.behaveyourself.core.ToggleAction
import io.github.huai_tian.behaveyourself.shizuku.ShizukuShellClient
import rikka.shizuku.Shizuku
import java.util.concurrent.atomic.AtomicLong

/**
 * Passive, zero-Toast, zero-timer Quick Settings tile base for sensor privacy control.
 * Tracks only the last rendered executable snapshot of the current listening session
 * (ephemeral in-memory; never persisted) so clicks never reverse intent or write blindly
 * before a valid render completes.
 */
abstract class BaseSensorTileService : TileService() {

    protected abstract val sensorType: SensorType
    protected abstract val sensorNameRes: Int
    protected abstract val enabledIconRes: Int
    protected abstract val disabledIconRes: Int

    private val mainHandler = Handler(Looper.getMainLooper())
    private val listeningSessionId = AtomicLong(0L)

    @Volatile
    private var isListening: Boolean = false

    // Ephemeral rendered snapshot for the current listening session only (MainLooper confined).
    private var lastRenderedSessionId: Long = -1L
    private var lastRenderedAction: ToggleAction? = null
    private var lastRenderedUsers: Set<Int> = emptySet()

    private val permissionListener =
        Shizuku.OnRequestPermissionResultListener { requestCode, _ ->
            if (requestCode == permissionRequestCode() && isListening) {
                // Strictly refresh only — never replay a pre-grant click.
                triggerRefresh()
            }
        }

    override fun onStartListening() {
        super.onStartListening()
        val sessionId = listeningSessionId.incrementAndGet()
        isListening = true
        // Reset rendered action for the new listening session until a fresh snapshot renders.
        lastRenderedSessionId = -1L
        lastRenderedAction = null
        lastRenderedUsers = emptySet()
        runCatching { Shizuku.addRequestPermissionResultListener(permissionListener) }
        triggerRefresh(sessionId)
    }

    override fun onStopListening() {
        isListening = false
        listeningSessionId.incrementAndGet()
        lastRenderedSessionId = -1L
        lastRenderedAction = null
        lastRenderedUsers = emptySet()
        runCatching { Shizuku.removeRequestPermissionResultListener(permissionListener) }
        super.onStopListening()
    }

    override fun onClick() {
        super.onClick()
        // Lock-screen entry gate: never write, never pop permission dialog while locked.
        if (isLocked) {
            triggerRefresh()
            return
        }

        val controller = PrivacyController.shared(applicationContext)
        if (controller.isWriting(sensorType)) {
            return
        }

        // Strict live Shizuku authorization check (never infer solely from 3-state UI).
        if (!ShizukuShellClient.isAuthorized()) {
            if (!isLocked) {
                val requested = ShizukuShellClient.requestPermissionIfNeeded(permissionRequestCode())
                if (!requested) {
                    triggerRefresh()
                }
            }
            return
        }

        val currentSession = listeningSessionId.get()
        val actionToExecute = if (lastRenderedSessionId == currentSession) lastRenderedAction else null
        val expectedUsers = if (lastRenderedSessionId == currentSession) lastRenderedUsers else emptySet()

        // If no valid executable state was rendered yet in this session (e.g. first frame pending,
        // previous UNAUTHORIZED/UNKNOWN/UNVERIFIED, or read-only hardware/global block),
        // strictly refresh instead of blindly writing.
        if (actionToExecute == null || expectedUsers.isEmpty()) {
            triggerRefresh(currentSession)
            return
        }

        controller.toggleAsync(
            sensor = sensorType,
            expectedAction = actionToExecute,
            expectedUsers = expectedUsers
        ) { eval ->
            applyTileUiOnMainThread(
                uiState = eval.uiState,
                executableAction = eval.executableAction,
                liveUsers = eval.liveUsers,
                expectedEpoch = eval.epoch,
                expectedSessionId = currentSession
            )
        }
    }

    private fun triggerRefresh(sessionId: Long = listeningSessionId.get()) {
        val controller = PrivacyController.shared(applicationContext)
        controller.refreshAsync(sensorType) { eval ->
            applyTileUiOnMainThread(
                uiState = eval.uiState,
                executableAction = eval.executableAction,
                liveUsers = eval.liveUsers,
                expectedEpoch = eval.epoch,
                expectedSessionId = sessionId
            )
        }
    }

    private fun applyTileUiOnMainThread(
        uiState: TileUiState,
        executableAction: ToggleAction?,
        liveUsers: Set<Int>,
        expectedEpoch: Long,
        expectedSessionId: Long
    ) {
        mainHandler.post {
            if (!isListening || listeningSessionId.get() != expectedSessionId) return@post
            val controller = PrivacyController.shared(applicationContext)
            if (controller.currentEpoch(sensorType) != expectedEpoch) return@post

            lastRenderedSessionId = expectedSessionId
            lastRenderedAction = executableAction
            lastRenderedUsers = liveUsers

            val tile = qsTile ?: return@post
            val sensorName = getString(sensorNameRes)
            when (uiState) {
                TileUiState.ENABLED -> {
                    val stateText = getString(R.string.tile_state_enabled)
                    tile.state = Tile.STATE_ACTIVE
                    tile.icon = Icon.createWithResource(this, enabledIconRes)
                    tile.label = stateText
                    tile.subtitle = null
                    tile.contentDescription = "$sensorName $stateText"
                }

                TileUiState.DISABLED -> {
                    val stateText = getString(R.string.tile_state_disabled)
                    tile.state = Tile.STATE_INACTIVE
                    tile.icon = Icon.createWithResource(this, disabledIconRes)
                    tile.label = stateText
                    tile.subtitle = null
                    tile.contentDescription = "$sensorName $stateText"
                }

                TileUiState.UNAUTHORIZED -> {
                    // Never use STATE_UNAVAILABLE so tile always remains clickable.
                    val stateText = getString(R.string.tile_state_unauthorized)
                    tile.state = Tile.STATE_INACTIVE
                    tile.icon = Icon.createWithResource(this, disabledIconRes)
                    tile.label = stateText
                    tile.subtitle = null
                    tile.contentDescription = "$sensorName $stateText"
                }
            }
            tile.updateTile()
        }
    }

    private fun permissionRequestCode(): Int = PERMISSION_REQ_BASE + sensorType.code

    companion object {
        private const val PERMISSION_REQ_BASE = 2000
    }
}
