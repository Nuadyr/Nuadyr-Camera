package io.github.nuadyr.camera

import android.view.KeyEvent

/** Bridge from the activity's hardware key callbacks to the screen. [onPress] is null while volume keys are not shutter keys. */
class ShutterKeys {
    var onPress: (() -> Unit)? = null

    fun isShutterKey(keyCode: Int): Boolean = keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN

    /** Returns true when the key was taken, so the system does not change the volume. The shutter fires on release. */
    fun handleDown(keyCode: Int, @Suppress("UNUSED_PARAMETER") repeatCount: Int): Boolean =
        onPress != null && isShutterKey(keyCode)

    /** The shutter fires when the key lifts, not when it goes down, so the press itself is not in the exposure. */
    fun handleUp(keyCode: Int): Boolean {
        val press = onPress
        if (press == null || !isShutterKey(keyCode)) return false
        press()
        return true
    }
}
