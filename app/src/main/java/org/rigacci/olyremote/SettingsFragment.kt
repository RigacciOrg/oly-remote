package org.rigacci.olyremote

import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.widget.Toast
import androidx.preference.EditTextPreference
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.SwitchPreferenceCompat
import org.rigacci.olyremote.debug.DebugLog
import org.rigacci.olyremote.debug.DebugLogActivity

class SettingsFragment : PreferenceFragmentCompat() {

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        setPreferencesFromResource(R.xml.preferences, rootKey)

        findPreference<EditTextPreference>(Prefs.CAMERA_IP)?.apply {
            setOnBindEditTextListener { it.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI }
            setOnPreferenceChangeListener { _, newValue ->
                val ok = Prefs.isValidHost(newValue as String)
                if (!ok) Toast.makeText(requireContext(), R.string.settings_invalid_ip, Toast.LENGTH_SHORT).show()
                ok                                   // false keeps the old value
            }
        }

        // Debug settings take effect at once (the change listener runs before the
        // value is saved, so the new value is passed explicitly).
        findPreference<SwitchPreferenceCompat>(Prefs.DEBUG_ENABLED)?.setOnPreferenceChangeListener { _, newValue ->
            DebugLog.configure(requireContext(), enabled = newValue as Boolean)
            true
        }
        findPreference<ListPreference>(Prefs.DEBUG_LOG_SIZE)?.setOnPreferenceChangeListener { _, newValue ->
            DebugLog.configure(requireContext(), size = (newValue as String).toInt())
            true
        }
        findPreference<Preference>(Prefs.DEBUG_VIEW)?.setOnPreferenceClickListener {
            startActivity(Intent(requireContext(), DebugLogActivity::class.java))
            true
        }
    }
}
