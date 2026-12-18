package io.github.huai_tian.behaveyourself

import io.github.huai_tian.behaveyourself.core.SensorType
import io.github.huai_tian.behaveyourself.tile.BaseSensorTileService

class MicPrivacyTileService : BaseSensorTileService() {
    override val sensorType: SensorType = SensorType.MICROPHONE
    override val sensorNameRes: Int = R.string.tile_mic_label
    override val enabledIconRes: Int = R.drawable.ic_mic_enabled
    override val disabledIconRes: Int = R.drawable.ic_mic_disabled
}
