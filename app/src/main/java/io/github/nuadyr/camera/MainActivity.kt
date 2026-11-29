package io.github.nuadyr.camera

import android.graphics.Color
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import io.github.nuadyr.theme.NuadyrTheme

class MainActivity : ComponentActivity() {
    private val shutterKeys = ShutterKeys()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // The viewfinder runs edge to edge, so the bars always carry light icons over the camera image.
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )

        setContent {
            NuadyrTheme {
                CameraScreen(shutterKeys)
            }
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean =
        shutterKeys.handleDown(keyCode, event.repeatCount) || super.onKeyDown(keyCode, event)

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean =
        shutterKeys.handleUp(keyCode) || super.onKeyUp(keyCode, event)
}
