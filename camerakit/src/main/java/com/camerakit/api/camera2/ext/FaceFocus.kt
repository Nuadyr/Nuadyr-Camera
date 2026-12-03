package com.camerakit.api.camera2.ext

import com.camerakit.type.FaceBox
import kotlin.math.abs
import kotlin.math.max

/**
 * The geometry behind face autofocus: which face to follow, where it sits in the active array and in the picture the
 * preview shows, and when it has moved enough to be worth telling the camera or the app about.
 */
object FaceFocus {

    /** Faces the camera scores below this (of 100) are ignored. */
    const val MIN_SCORE = 50

    /** The autofocus region is only resent when the face moved by more than this share of the sensor width. */
    const val REGION_MOVE_FRACTION = 0.03f

    /** A face that only moves is sent to the camera at most this often; each change restarts the repeating request. */
    const val REGION_MIN_INTERVAL_MILLIS = 120L

    /** The app is only told about a face that moved by more than this share of the frame. */
    const val REPORT_MOVE_FRACTION = 0.01f

    /**
     * A face may take over autofocus only when its centre is within this radius of the resting focus point.
     * The radius is measured as a share of the preview's shorter dimension, so it behaves consistently in portrait
     * and landscape. The resting point is the centre of the viewfinder (0.5, 0.5).
     */
    const val START_POINT_RADIUS_FRACTION = 0.18f

    private const val NO_ZOOM = 1f

    /** One face the camera found: its bounds (active array pixels) and its score. */
    class Candidate(val box: FaceBox, val score: Int)

    /** The largest face scored [MIN_SCORE] or more, or null when there is none. */
    fun pick(candidates: List<Candidate>): FaceBox? {
        var best: FaceBox? = null
        var bestArea = 0f
        for (candidate in candidates) {
            val box = candidate.box
            if (candidate.score < MIN_SCORE || box.width <= 0f || box.height <= 0f) continue
            val area = box.width * box.height
            if (best == null || area > bestArea) {
                best = box
                bestArea = area
            }
        }
        return best
    }

    /**
     * True when a face that is already followed ([before]) only moved to [now] and [sinceLastMillis] is shorter than
     * [REGION_MIN_INTERVAL_MILLIS]. A face found or lost (either side null) is never held back.
     */
    fun moveTooSoon(before: FaceBox?, now: FaceBox?, sinceLastMillis: Long): Boolean =
            before != null && now != null && sinceLastMillis < REGION_MIN_INTERVAL_MILLIS

    /** [face] cut to [bounds], or null when nothing of it is left inside. */
    fun clamp(face: FaceBox, bounds: FaceBox): FaceBox? {
        val left = face.left.coerceIn(bounds.left, bounds.right)
        val top = face.top.coerceIn(bounds.top, bounds.bottom)
        val right = face.right.coerceIn(bounds.left, bounds.right)
        val bottom = face.bottom.coerceIn(bounds.top, bounds.bottom)
        return if (right > left && bottom > top) FaceBox(left, top, right, bottom) else null
    }

    /**
     * The part of the active array [array] the preview shows: the array divided by [zoomRatio] (a ratio below 1 shows
     * the whole array), centred, and cut to the stream's shape ([aspect], width over height, or 0 when unknown).
     */
    fun visibleRegion(array: FaceBox, zoomRatio: Float, aspect: Float): FaceBox {
        val zoom = if (zoomRatio > NO_ZOOM) zoomRatio else NO_ZOOM
        var width = array.width / zoom
        var height = array.height / zoom
        if (aspect > 0f && height > 0f) {
            if (width / height > aspect) width = height * aspect else height = width / aspect
        }
        val centreX = (array.left + array.right) / 2f
        val centreY = (array.top + array.bottom) / 2f
        return FaceBox(centreX - width / 2f, centreY - height / 2f, centreX + width / 2f, centreY + height / 2f)
    }

    /**
     * [face] as a share of [visible] (0 to 1 on both axes, cut to the frame), or null when it lies outside the
     * frame or the frame has no size.
     */
    fun inFrame(face: FaceBox, visible: FaceBox): FaceBox? {
        if (visible.width <= 0f || visible.height <= 0f) return null
        val left = (face.left - visible.left) / visible.width
        val top = (face.top - visible.top) / visible.height
        val right = (face.right - visible.left) / visible.width
        val bottom = (face.bottom - visible.top) / visible.height
        if (right <= 0f || left >= 1f || bottom <= 0f || top >= 1f) return null
        return FaceBox(left.coerceIn(0f, 1f), top.coerceIn(0f, 1f), right.coerceIn(0f, 1f), bottom.coerceIn(0f, 1f))
    }

    /**
     * Whether the centre of a preview-normalized [face] is close enough to the original centred focus point.
     * [aspect] is preview width / height. Distance is measured in units of the preview's shorter dimension, so the
     * same radius is used on tall and wide previews.
     */
    fun isNearStartPoint(
        face: FaceBox,
        aspect: Float,
        radiusFraction: Float = START_POINT_RADIUS_FRACTION,
    ): Boolean {
        if (face.width <= 0f || face.height <= 0f || radiusFraction < 0f) return false
        val safeAspect = aspect.takeIf { it.isFinite() && it > 0f } ?: 1f
        val scaleX = max(1f, safeAspect)
        val scaleY = max(1f, 1f / safeAspect)
        val dx = ((face.left + face.right) / 2f - 0.5f) * scaleX
        val dy = ((face.top + face.bottom) / 2f - 0.5f) * scaleY
        return dx * dx + dy * dy <= radiusFraction * radiusFraction
    }

    /**
     * True when [now] is different from [before] by more than [fraction] of [reference] on any edge, or when one of
     * them is null and the other is not. Two nulls do not differ.
     */
    fun differs(before: FaceBox?, now: FaceBox?, fraction: Float, reference: Float = 1f): Boolean {
        if (before == null || now == null) return (before == null) != (now == null)
        val move = max(
                max(abs(before.left - now.left), abs(before.top - now.top)),
                max(abs(before.right - now.right), abs(before.bottom - now.bottom)))
        return move > fraction * reference
    }
}

/**
 * Follows one face from frame to frame. A face that is seen is returned as it is; one that is missed is kept for
 * [maxMissedFrames] frames (a face is often lost for a frame or two), then dropped.
 */
class FaceTracker(private val maxMissedFrames: Int = MAX_MISSED_FRAMES) {

    private var face: FaceBox? = null
    private var missed = 0

    /** True while a face is being followed. */
    val hasFace: Boolean get() = face != null

    /** @return the face to follow after this frame, or null when there is none */
    fun onFrame(seen: FaceBox?): FaceBox? {
        if (seen != null) {
            face = seen
            missed = 0
            return seen
        }
        if (face == null) return null
        missed++
        if (missed >= maxMissedFrames) reset()
        return face
    }

    /** Forgets the face. */
    fun reset() {
        face = null
        missed = 0
    }

    companion object {
        const val MAX_MISSED_FRAMES = 10
    }
}
