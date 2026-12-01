package com.camerakit.api.camera2.ext

/**
 * Measures how fast the camera answers, and turns it into the time a shot waits for the exposure pre-capture.
 *
 * What it measures (all in milliseconds, the clock is passed in so the class has no Android dependency):
 *  - *time to first frame*: from opening the camera to the first preview frame, per open;
 *  - *frame interval*: a running average of the gap between preview frames, so waits can be set in frames' worth of
 *    time instead of a count of callbacks that means 33 ms at 30 fps and a quarter of a second in the dark;
 *  - *shutter lag*: from the press to the finished JPEG, split into the wait before the still is fired (focus and
 *    pre-capture), the still itself, and the hand-over, so a slow step shows;
 *  - *pre-capture acknowledgement*: after the pre-capture trigger the camera should report the pre-capture state. How
 *    long it takes, and whether it ever does, decides the timeout.
 *
 * The pre-capture timeout (see [precaptureTimeoutMillis]) replaces a fixed count of frames. It starts at that count
 * turned into time with the measured frame interval, so a device it knows nothing about behaves as before, and it
 * learns from there:
 *  - a camera that always acknowledges quickly gets a short timeout (a few times its slowest recent acknowledgement),
 *    which only matters on the shot where it does not answer;
 *  - a camera that never acknowledges while its exposure is already settled (some HALs skip the pre-capture state) is
 *    not waited for: after [SKIP_STREAK_TO_TRUST] such shots the timeout is a few frames;
 *  - a timeout that happened while the exposure was still searching is not a skip. That is a slow camera, and the next
 *    timeout is longer, up to [SLOW_MAX_MILLIS].
 * The learned timeout is never longer than the starting one, except for the slow case.
 *
 * Time to first frame is measured and reported but is not an input of the timeout: it includes opening the device and
 * configuring the session, which say nothing about how long a pre-capture takes.
 */
class LatencyTracker {

    /** One shot's lag, in milliseconds from the press. */
    class ShutterLag(
            val shotNumber: Int,
            val pressToFire: Long,
            val fireToResult: Long,
            val resultToJpeg: Long,
            val total: Long
    ) {
        override fun toString(): String =
                "shot #$shotNumber total=$total ms (press to still $pressToFire, still $fireToResult, hand-over $resultToJpeg)"
    }

    // First frame.
    private var openStartedAt = -1L
    private var firstFrameReported = false

    /** Milliseconds from opening the camera to its first preview frame; -1 until it has delivered one. */
    var timeToFirstFrameMillis = -1L
        private set

    // Frame cadence.
    private var lastFrameNs = -1L

    /** Running average of the gap between preview frames in milliseconds; 0 until two frames were seen. */
    var frameIntervalMillis = 0f
        private set

    // Shutter lag.
    private var shots = 0
    private var pressedAt = -1L
    private var firedAt = -1L
    private var resultAt = -1L

    /** The lag of the last finished shot, null before the first. */
    var lastShutterLag: ShutterLag? = null
        private set

    // Pre-capture.
    private var precaptureTriggeredAt = -1L
    private val acks = ArrayList<Long>()
    private var skipStreak = 0
    private var slowStreak = 0

    /** A camera is being opened: the first-frame clock starts and the frame cadence starts over. */
    fun onOpenStart(nowMillis: Long) {
        openStartedAt = nowMillis
        firstFrameReported = false
        timeToFirstFrameMillis = -1L
        lastFrameNs = -1L
    }

    /** The first preview frame arrived. Returns the time to it once per open, null for every later call. */
    fun onFirstFrame(nowMillis: Long): Long? {
        if (firstFrameReported || openStartedAt < 0L) return null
        firstFrameReported = true
        timeToFirstFrameMillis = nowMillis - openStartedAt
        return timeToFirstFrameMillis
    }

    /** A preview frame with the sensor timestamp [timestampNs] was completed. */
    fun onFrame(timestampNs: Long) {
        val last = lastFrameNs
        lastFrameNs = timestampNs
        if (last < 0L || timestampNs <= last) return
        val gap = (timestampNs - last) / NANOS_PER_MILLI
        if (gap < 1f || gap > MAX_FRAME_GAP_MILLIS) return
        frameIntervalMillis = if (frameIntervalMillis == 0f) gap else frameIntervalMillis * (1f - FRAME_AVERAGE_WEIGHT) + gap * FRAME_AVERAGE_WEIGHT
    }

    fun onShutterPressed(nowMillis: Long) {
        shots++
        pressedAt = nowMillis
        firedAt = -1L
        resultAt = -1L
    }

    /** The still request is about to be handed to the camera. Only the first call per shot counts. */
    fun onStillFired(nowMillis: Long) {
        if (pressedAt >= 0L && firedAt < 0L) firedAt = nowMillis
    }

    /** The still's capture result arrived. Only the first call per shot counts. */
    fun onStillResult(nowMillis: Long) {
        if (firedAt >= 0L && resultAt < 0L) resultAt = nowMillis
    }

    /** The JPEG was handed to the app. Returns the shot's lag, or null when no shot was being timed. */
    fun onJpegDelivered(nowMillis: Long): ShutterLag? {
        if (pressedAt < 0L) return null
        val fired = if (firedAt >= 0L) firedAt else pressedAt
        val result = if (resultAt >= 0L) resultAt else nowMillis
        val lag = ShutterLag(shots, fired - pressedAt, result - fired, nowMillis - result, nowMillis - pressedAt)
        pressedAt = -1L
        firedAt = -1L
        resultAt = -1L
        lastShutterLag = lag
        return lag
    }

    /** The pre-capture trigger was sent. */
    fun onPrecaptureTriggered(nowMillis: Long) {
        precaptureTriggeredAt = nowMillis
    }

    /** The camera reported the pre-capture state: it answers. Returns how long it took, or null without a trigger. */
    fun onPrecaptureAck(nowMillis: Long): Long? {
        if (precaptureTriggeredAt < 0L) return null
        val delay = (nowMillis - precaptureTriggeredAt).coerceAtLeast(0L)
        precaptureTriggeredAt = -1L
        acks.add(delay)
        while (acks.size > ACK_SAMPLES) acks.removeAt(0)
        skipStreak = 0
        slowStreak = 0
        return delay
    }

    /**
     * The wait for the pre-capture state timed out and the shot went ahead.
     * @param settled true when the exposure state never showed it was still searching during the wait, i.e. the camera
     *     had nothing to do and just did not report the state
     */
    fun onPrecaptureTimeout(settled: Boolean) {
        precaptureTriggeredAt = -1L
        if (settled) {
            skipStreak++
            slowStreak = 0
        } else {
            slowStreak++
            skipStreak = 0
        }
    }

    /** How long a shot waits for the pre-capture state before it goes ahead, see the class description. */
    fun precaptureTimeoutMillis(): Long {
        val interval = if (frameIntervalMillis > 0f) frameIntervalMillis else DEFAULT_FRAME_INTERVAL_MILLIS
        val cold = (DEFAULT_TIMEOUT_FRAMES * interval).toLong().coerceIn(MIN_TIMEOUT_MILLIS, COLD_MAX_MILLIS)
        return when {
            slowStreak > 0 -> (cold shl minOf(slowStreak, MAX_BACKOFF_DOUBLINGS)).coerceAtMost(SLOW_MAX_MILLIS)
            skipStreak >= SKIP_STREAK_TO_TRUST ->
                (SKIP_FRAMES * interval).toLong().coerceIn(MIN_TIMEOUT_MILLIS, SKIP_MAX_MILLIS)
            acks.size >= MIN_ACK_SAMPLES ->
                (acks.max() * ACK_MARGIN + ACK_EXTRA_FRAMES * interval).toLong().coerceIn(MIN_TIMEOUT_MILLIS, cold)
            else -> cold
        }
    }

    /** What is worth keeping between launches, as text; [restore] reads it back. */
    fun snapshot(): String =
            "v1;frame=$frameIntervalMillis;skip=$skipStreak;slow=$slowStreak;ack=${acks.joinToString(",")}"

    /** Reads a [snapshot]. Anything that does not parse is ignored and leaves the tracker as it was. */
    fun restore(text: String?) {
        if (text.isNullOrBlank()) return
        val fields = text.split(';').mapNotNull {
            val at = it.indexOf('=')
            if (at <= 0) null else it.substring(0, at) to it.substring(at + 1)
        }.toMap()
        if (!text.startsWith("v1;")) return
        try {
            val frame = fields["frame"]?.toFloat() ?: 0f
            val skip = fields["skip"]?.toInt() ?: 0
            val slow = fields["slow"]?.toInt() ?: 0
            val ackList = fields["ack"].orEmpty().split(',').filter { it.isNotBlank() }.map { it.toLong() }
            frameIntervalMillis = if (frame in 1f..MAX_FRAME_GAP_MILLIS) frame else 0f
            skipStreak = skip.coerceAtLeast(0)
            slowStreak = slow.coerceAtLeast(0)
            acks.clear()
            acks.addAll(ackList.filter { it >= 0L }.takeLast(ACK_SAMPLES))
        } catch (e: NumberFormatException) {
            // A damaged value: start from what is known now.
        }
    }

    companion object {
        /** The wait before this class existed: this many result callbacks, about one frame each. */
        const val DEFAULT_TIMEOUT_FRAMES = 40

        const val MIN_TIMEOUT_MILLIS = 250L
        const val COLD_MAX_MILLIS = 4_000L
        const val SKIP_MAX_MILLIS = 800L
        const val SLOW_MAX_MILLIS = 6_000L

        const val ACK_SAMPLES = 8
        const val MIN_ACK_SAMPLES = 2
        const val ACK_MARGIN = 3f
        const val ACK_EXTRA_FRAMES = 2

        const val SKIP_STREAK_TO_TRUST = 2
        const val SKIP_FRAMES = 6
        const val MAX_BACKOFF_DOUBLINGS = 2

        /** Used until two preview frames have been seen. */
        const val DEFAULT_FRAME_INTERVAL_MILLIS = 33f

        /** A gap longer than this is a stall or a long exposure, not the frame cadence. */
        const val MAX_FRAME_GAP_MILLIS = 500f

        private const val FRAME_AVERAGE_WEIGHT = 0.2f
        private const val NANOS_PER_MILLI = 1_000_000f
    }
}
