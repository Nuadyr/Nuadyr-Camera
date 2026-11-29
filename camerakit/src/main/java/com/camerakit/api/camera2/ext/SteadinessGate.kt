package com.camerakit.api.camera2.ext

/**
 * Tells from gyroscope samples whether the phone is held still enough to start a long exposure. Pressing the
 * shutter on the screen shakes the phone for a moment; in the dark the exposure is long, so a shot that starts in
 * that shake is smeared. The gate is "steady" once the turning speed has stayed at or below [maxRadPerSec] for
 * [holdNanos] without a break, and drops back to "not steady" on the first sample above the limit.
 *
 * It only decides when to shoot. It never touches the pixels of a photo, and the caller bounds the wait, so a
 * phone that never settles still takes its photo.
 *
 * @param maxRadPerSec turning speed (rad/s, magnitude of the three gyroscope axes) that still counts as steady
 * @param holdNanos how long the speed must stay under the limit
 */
class SteadinessGate(private val maxRadPerSec: Float = DEFAULT_MAX_RAD_PER_SEC,
                     private val holdNanos: Long = DEFAULT_HOLD_NANOS) {

    @Volatile
    var isSteady: Boolean = false
        private set

    private var steadySince = NOT_STEADY

    /** Feeds one gyroscope sample; [timestampNanos] is the sensor event time, [radPerSec] the turning speed. */
    @Synchronized
    fun onSample(timestampNanos: Long, radPerSec: Float) {
        if (radPerSec.isNaN() || radPerSec > maxRadPerSec) {
            steadySince = NOT_STEADY
            isSteady = false
            return
        }

        if (steadySince == NOT_STEADY) steadySince = timestampNanos
        if (timestampNanos - steadySince >= holdNanos) isSteady = true
    }

    @Synchronized
    fun reset() {
        steadySince = NOT_STEADY
        isSteady = false
    }

    companion object {
        /** About 4.6 degrees per second: a hand held still enough, above the jolt of a tap on the screen. */
        const val DEFAULT_MAX_RAD_PER_SEC = 0.08f

        const val DEFAULT_HOLD_NANOS = 100_000_000L // 0.1 s

        private const val NOT_STEADY = Long.MIN_VALUE
    }
}
