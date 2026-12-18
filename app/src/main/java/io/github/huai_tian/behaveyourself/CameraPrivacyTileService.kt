package io.github.huai_tian.behaveyourself

import io.github.huai_tian.behaveyourself.core.SensorType
import io.github.huai_tian.behaveyourself.tile.BaseSensorTileService

class CameraPrivacyTileService : BaseSensorTileService() {
    override val sensorType: SensorType = SensorType.CAMERA
    override val sensorNameRes: Int = R.string.tile_camera_label
    override val enabledIconRes: Int = R.drawable.ic_camera_enabled
    override val disabledIconRes: Int = R.drawable.ic_camera_disabled
}
