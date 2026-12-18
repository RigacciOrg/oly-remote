package org.rigacci.olyremote

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.Button
import org.rigacci.olyremote.debug.DebugLog

/**
 * Main page: a vertical stack of menu buttons, mirroring oly-imageshare.
 * Each opens its own Activity. Only the first item (Live View) differs.
 *
 * The menu screens use plain Android Views; only [LiveViewActivity] uses
 * Jetpack Compose, which keeps the Compose dependency confined to the one
 * screen that benefits from it.
 */
class MainActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        DebugLog.configure(this)                 // start recording at launch if enabled

        findViewById<Button>(R.id.btnLiveView).setOnClickListener {
            startActivity(Intent(this, LiveViewActivity::class.java))
        }
        findViewById<Button>(R.id.btnConnection).setOnClickListener {
            startActivity(Intent(this, ConnectionActivity::class.java))
        }
        findViewById<Button>(R.id.btnSettings).setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        findViewById<Button>(R.id.btnAbout).setOnClickListener {
            startActivity(Intent(this, AboutActivity::class.java))
        }
        findViewById<Button>(R.id.btnQuit).setOnClickListener { finishAffinity() }
    }
}
