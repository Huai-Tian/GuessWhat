package io.github.huai_tian.guesswhat

import io.github.huai_tian.guesswhat.core.SensorType
import io.github.huai_tian.guesswhat.tile.BaseSensorTileService

class MicPrivacyTileService : BaseSensorTileService() {
    override val sensorType: SensorType = SensorType.MICROPHONE
    override val sensorNameRes: Int = R.string.tile_mic_label
    override val enabledIconRes: Int = R.drawable.ic_mic_enabled
    override val disabledIconRes: Int = R.drawable.ic_mic_disabled
}
