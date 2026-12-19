package io.github.huai_tian.guesswhat

import io.github.huai_tian.guesswhat.core.SensorType
import io.github.huai_tian.guesswhat.tile.BaseSensorTileService

class CameraPrivacyTileService : BaseSensorTileService() {
    override val sensorType: SensorType = SensorType.CAMERA
    override val sensorNameRes: Int = R.string.tile_camera_label
    override val enabledIconRes: Int = R.drawable.ic_camera_enabled
    override val disabledIconRes: Int = R.drawable.ic_camera_disabled
}
