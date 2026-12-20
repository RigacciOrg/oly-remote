package org.rigacci.olyremote

import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.method.LinkMovementMethod
import android.text.util.Linkify
import android.view.WindowManager
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import org.rigacci.olyremote.camera.OlympusCameraController
import org.rigacci.olyremote.ui.GridOptions
import org.rigacci.olyremote.ui.LiveViewScreen

/**
 * The one Compose screen in the app. Everything else (menu, Settings, About)
 * stays on plain Android Views.
 *
 * Lifecycle: Live View starts when the screen becomes visible. Leaving it, with
 * Back or by sending the app to the background (Home, screen off, a call), stops
 * Live View and returns to the main menu: the stop sequence keeps running in the
 * background after this activity is gone. An error ends the session the same way.
 *
 * (FakeCameraController still exists, for UI work without a camera.)
 */
class LiveViewActivity : ComponentActivity() {

    private lateinit var controller: OlympusCameraController

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        controller = OlympusCameraController(this, onExit = { if (!isFinishing) finish() })
        // Read once: Settings cannot be opened while this screen is up (leaving it
        // finishes the activity), so a new session always sees the current values.
        val grid = GridOptions(
            live = Prefs.gridEnabled(this),
            preview = Prefs.gridInPreview(this),           // independent of the other
        )
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface(modifier = Modifier.fillMaxSize(), color = Color.Black) {
                    LiveViewScreen(controller, grid, onPlay = ::openImageShare)
                }
            }
        }
    }

    /**
     * Play: open oly-imageshare on its main screen, after closing the Live View
     * session (the camera is handed over; oly-imageshare switches it to playback
     * itself). Leaving finishes this screen, so coming back lands on the menu.
     */
    private fun openImageShare() {
        val intent = packageManager.getLaunchIntentForPackage(IMAGESHARE_PACKAGE)
        if (intent == null) {                  // not installed (or disabled)
            showImageShareMissing()
            return
        }
        controller.closeAndThen {
            try {
                startActivity(intent)
            } catch (e: ActivityNotFoundException) {
                Toast.makeText(this, R.string.play_missing_title, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun showImageShareMissing() {
        val dialog = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(R.string.play_missing_title)
            .setMessage(getString(R.string.play_missing_message))
            .setPositiveButton(android.R.string.ok, null)
            .setNeutralButton(R.string.play_open_page) { _, _ ->
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(getString(R.string.play_missing_url))))
                } catch (e: ActivityNotFoundException) { /* no browser */ }
            }
            .show()
        // The address in the text is clickable too.
        dialog.findViewById<TextView>(android.R.id.message)?.let {
            Linkify.addLinks(it, Linkify.WEB_URLS)
            it.movementMethod = LinkMovementMethod.getInstance()
        }
    }

    override fun onStart() {
        super.onStart()
        controller.start()
    }

    override fun onStop() {
        controller.stop()
        if (!isFinishing) finish()           // background -> back to the main menu
        super.onStop()
    }

    companion object {
        /** The app the Play button opens (oly-imageshare). */
        const val IMAGESHARE_PACKAGE = "org.rigacci.olyshare"
    }
}
