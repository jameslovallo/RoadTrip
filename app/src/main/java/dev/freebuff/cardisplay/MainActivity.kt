package dev.freebuff.cardisplay

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import dev.freebuff.cardisplay.ui.RoadTripApp
import dev.freebuff.cardisplay.ui.RoadTripTheme

/**
 * Phone-side control screen: grants Shizuku access, starts audio capture consent,
 * and can launch an app on the active virtual display.
 */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        ShizukuManager.get().init(this)
        if (ShizukuManager.get().hasPermission()) {
            ShizukuManager.get().bind(this)
        }
        setContent {
            RoadTripTheme {
                RoadTripApp()
            }
        }
    }
}
