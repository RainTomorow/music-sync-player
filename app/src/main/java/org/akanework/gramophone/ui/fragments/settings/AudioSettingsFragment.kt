/*
 *     Copyright (C) 2024 Akane Foundation
 *
 *     Gramophone is free software: you can redistribute it and/or modify
 *     it under the terms of the GNU General Public License as published by
 *     the Free Software Foundation, either version 3 of the License, or
 *     (at your option) any later version.
 *
 *     Gramophone is distributed in the hope that it will be useful,
 *     but WITHOUT ANY WARRANTY; without even the implied warranty of
 *     MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *     GNU General Public License for more details.
 *
 *     You should have received a copy of the GNU General Public License
 *     along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package org.akanework.gramophone.ui.fragments.settings

import android.content.SharedPreferences
import android.os.Bundle
import androidx.preference.Preference
import org.akanework.gramophone.R
import org.akanework.gramophone.logic.utils.PostAmpAudioOutputProvider
import org.akanework.gramophone.ui.fragments.BasePreferenceFragment
import org.akanework.gramophone.ui.fragments.BaseSettingsActivity

class AudioSettingsActivity : BaseSettingsActivity(
    R.string.settings_player_options,
    { AudioSettingsFragment() })

class AudioSettingsFragment : BasePreferenceFragment() {
    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        setPreferencesFromResource(R.xml.settings_audio, rootKey)
        findPreference<Preference>("rg_boost_gain_category")!!.isVisible =
            PostAmpAudioOutputProvider.isVolumeAvailable || PostAmpAudioOutputProvider.isDpeAvailable
        val usb = android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.UPSIDE_DOWN_CAKE
        findPreference<Preference>("bit_perfect_usb")!!.isVisible = usb
        findPreference<Preference>("bit_perfect_status")!!.isVisible = usb
    }

    override fun onResume() {
        super.onResume()
        updateOffloadStatus()
        findPreference<Preference>("bit_perfect_status")?.summary =
            org.akanework.gramophone.plus.BitPerfect.status
        findPreference<Preference>("direct_output_status")?.summary =
            org.akanework.gramophone.plus.DirectOutput.status
    }

    override fun onSharedPreferenceChanged(sharedPreferences: SharedPreferences?, key: String?) {
        updateOffloadStatus()
    }

    private fun updateOffloadStatus() {
        findPreference<Preference>("audio_offload_status")?.summary =
            org.akanework.gramophone.plus.Offload.status(requireContext())
    }

    override fun onPreferenceTreeClick(preference: Preference): Boolean {
        when (preference.key) {
            "replaygain" -> {
                startActivity(ReplayGainSettingsActivity::class.java)
            }
        }
        return super.onPreferenceTreeClick(preference)
    }
}
