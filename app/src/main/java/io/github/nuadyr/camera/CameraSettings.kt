package io.github.nuadyr.camera

import android.content.Context
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit

private const val PREFS_NAME = "camera_settings"
private const val KEY_TIMER = "timer_seconds"
private const val KEY_GRID = "grid_on"
private const val KEY_LEVEL = "level_on"
private const val KEY_HQ = "hq_on"

/** Self-timer lengths in seconds; [TIMER_OFF] takes the photo at once. */
const val TIMER_OFF = 0
private val TIMER_STEPS = listOf(TIMER_OFF, 3, 10)

/** Viewfinder options that persist between launches. Plain SharedPreferences: no permission, no dependency. */
@Stable
class CameraSettings(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var timerSeconds by mutableIntStateOf(prefs.getInt(KEY_TIMER, TIMER_OFF).takeIf { it in TIMER_STEPS } ?: TIMER_OFF)
        private set

    var gridOn by mutableStateOf(prefs.getBoolean(KEY_GRID, false))
        private set

    /** On until the user switches it off; a choice already saved is kept. */
    var levelOn by mutableStateOf(prefs.getBoolean(KEY_LEVEL, true))
        private set

    /** Full-resolution photos from the main lens (1x), where the camera offers them. Off until the user switches it on. */
    var hqOn by mutableStateOf(prefs.getBoolean(KEY_HQ, false))
        private set

    fun cycleTimer() {
        timerSeconds = TIMER_STEPS[(TIMER_STEPS.indexOf(timerSeconds) + 1) % TIMER_STEPS.size]
        prefs.edit { putInt(KEY_TIMER, timerSeconds) }
    }

    fun toggleGrid() {
        gridOn = !gridOn
        prefs.edit { putBoolean(KEY_GRID, gridOn) }
    }

    fun toggleHq() {
        hqOn = !hqOn
        prefs.edit { putBoolean(KEY_HQ, hqOn) }
    }

    fun toggleLevel() {
        levelOn = !levelOn
        prefs.edit { putBoolean(KEY_LEVEL, levelOn) }
    }
}
