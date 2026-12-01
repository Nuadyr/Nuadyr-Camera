package com.camerakit.api.camera2.ext

/**
 * Bookkeeping for the throwaway still that warms up the JPEG pipeline.
 *
 * The first JPEG a session makes is slower than the rest: the encoder and its buffers are set up on the first still. One
 * discarded still, taken while the viewfinder is idle, moves that cost out of the first real shot. The still goes to
 * the same image reader as a real photo, so the only way to keep it from being handed to the user is to know which
 * JPEG is the warm-up's. That is this class: the first JPEG that arrives after [begin] is the warm-up's (a session
 * delivers its outputs in the order the requests were made), and nothing else is. It also says when a shot has to wait,
 * because a real still queued behind the warm-up one would arrive behind it.
 *
 * It is a plain state machine with no camera calls, used on the camera thread only.
 *
 * Once per session and image reader: [reset] when either is replaced.
 */
class JpegWarmup {

    private enum class Phase { IDLE, RUNNING, FINISHED }

    private var phase = Phase.IDLE
    private var resultSeen = false
    private var imageSeen = false
    private var ran = false
    private var startedAt = 0L

    /** True from [begin] until the warm-up still has produced both its result and its JPEG (or [abandon]). */
    val isRunning: Boolean
        get() = phase == Phase.RUNNING

    /** True when a warm-up was started for this session, finished or not: it is not started twice. */
    val hasRun: Boolean
        get() = ran

    /** True while the next JPEG that arrives is the warm-up's, and must be dropped, not delivered. */
    val expectsImage: Boolean
        get() = phase == Phase.RUNNING && !imageSeen

    /** Milliseconds from [begin] to the end of the warm-up, 0 until it has finished. */
    var durationMillis = 0L
        private set

    fun begin(nowMillis: Long) {
        phase = Phase.RUNNING
        resultSeen = false
        imageSeen = false
        ran = true
        startedAt = nowMillis
        durationMillis = 0L
    }

    /**
     * A JPEG arrived. Returns true when it is the warm-up's: the caller closes it without delivering it. Returns
     * false for every other JPEG, which is delivered as usual.
     */
    fun onImage(nowMillis: Long): Boolean {
        if (!expectsImage) return false
        imageSeen = true
        finishIfDone(nowMillis)
        return true
    }

    /** The warm-up request completed ([succeeded]) or failed. A failed request produces no JPEG, so none is waited for. */
    fun onResult(succeeded: Boolean, nowMillis: Long) {
        if (phase != Phase.RUNNING) return
        resultSeen = true
        if (!succeeded) imageSeen = true
        finishIfDone(nowMillis)
    }

    /** Gives up on a warm-up that did not finish in time, so a shot that waits for it can go ahead. */
    fun abandon(nowMillis: Long) {
        if (phase != Phase.RUNNING) return
        phase = Phase.FINISHED
        durationMillis = nowMillis - startedAt
    }

    /** A new session or image reader: nothing of the old one counts, and a warm-up may run again. */
    fun reset() {
        phase = Phase.IDLE
        resultSeen = false
        imageSeen = false
        ran = false
        durationMillis = 0L
    }

    private fun finishIfDone(nowMillis: Long) {
        if (resultSeen && imageSeen) {
            phase = Phase.FINISHED
            durationMillis = nowMillis - startedAt
        }
    }
}
