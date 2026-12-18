package org.rigacci.olyremote.debug

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import android.widget.ArrayAdapter
import android.widget.ListView
import android.widget.TextView
import org.rigacci.olyremote.R

/**
 * Shows the debug log, one entry per row (newest at the bottom), with Share and
 * Clear in the action bar. Plain Android Views: ListView only draws the visible
 * rows, so long logs stay smooth.
 *
 * Shows the in-memory log; if that is empty (the app was restarted), the copy
 * saved at the end of the last session. Shared text has the serials masked.
 */
class DebugLogActivity : Activity() {

    private lateinit var list: ListView
    private lateinit var empty: TextView
    private var shareText = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_debug_log)
        actionBar?.setDisplayHomeAsUpEnabled(true)
        list = findViewById(R.id.debugList)
        empty = findViewById(R.id.debugEmpty)
        list.emptyView = empty
    }

    override fun onResume() {
        super.onResume()
        load()
    }

    private fun load() {
        val recorder = DebugLog.recorder
        val rows: List<String>
        if (recorder != null && !recorder.isEmpty()) {
            val header = DebugLog.header(this)
            rows = recorder.blocks(header)
            shareText = recorder.export(header, maskSerials = true, maxChars = DebugLog.SHARE_MAX_CHARS)
        } else {
            val saved = try { DebugLog.savedFile(this)?.readText() } catch (e: Exception) { null }
            if (saved != null) {
                rows = listOf(getString(R.string.debug_saved_copy)) + saved.lines()
                shareText = DebugRecorder.maskSerials(saved).takeLast(DebugLog.SHARE_MAX_CHARS)
            } else {
                rows = emptyList()
                shareText = ""
            }
        }
        empty.setText(if (DebugLog.isEnabled()) R.string.debug_empty else R.string.debug_disabled)
        list.adapter = ArrayAdapter(this, R.layout.debug_log_row, rows)
        if (rows.isNotEmpty()) list.setSelection(rows.size - 1)
        invalidateOptionsMenu()
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.debug_log, menu)
        return true
    }

    override fun onPrepareOptionsMenu(menu: Menu): Boolean {
        val has = shareText.isNotEmpty()
        menu.findItem(R.id.debugShare)?.isEnabled = has
        menu.findItem(R.id.debugClear)?.isEnabled = has
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean = when (item.itemId) {
        android.R.id.home -> { finish(); true }
        R.id.debugShare -> { share(); true }
        R.id.debugClear -> { DebugLog.clear(this); load(); true }
        else -> super.onOptionsItemSelected(item)
    }

    /** Standard Android share sheet, as plain text (mail, chat, notes, ...). */
    private fun share() {
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, getString(R.string.debug_share_subject))
            putExtra(Intent.EXTRA_TEXT, shareText)
        }
        startActivity(Intent.createChooser(send, getString(R.string.debug_share)))
    }
}
