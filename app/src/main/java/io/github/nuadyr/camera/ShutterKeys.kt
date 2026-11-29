package io.github.nuadyr.camera

import android.view.KeyEvent

/** Bridge from the activity's hardware key callbacks to the screen. [onPress] is null while volume keys are not shutter keys. */
class ShutterKeys {
    var onPress: (() -> Unit)? = null

    fun isShutterKey(keyCode: Int): Boolean = keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN

    /** Returns true when the key was taken, so the system does not change the volume. Held-key repeats are swallowed. */
    fun handleDown(keyCode: Int, repeatCount: Int): Boolean {
        val press = onPress
        if (press == null || !isShutterKey(keyCode)) return false
        if (repeatCount == 0) press()
        return true
    }

    fun handleUp(keyCode: Int): Boolean = onPress != null && isShutterKey(keyCode)
}
