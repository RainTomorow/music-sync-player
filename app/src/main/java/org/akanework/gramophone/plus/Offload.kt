package org.akanework.gramophone.plus

import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.TrackSelectionParameters.AudioOffloadPreferences
import androidx.preference.PreferenceManager

/**
 * Automatic audio offload: songs the phone's audio DSP can decode (MP3, AAC, Opus) are handed to it
 * whole, and ExoPlayer drops its wake lock while the DSP plays from its large buffer, so the CPU
 * can sleep. Media3 can't offload FLAC, ALAC or WAV (Android has no offload encoding for them),
 * so those always play through the app as before.
 *
 * Only used while nothing changes the sound (ReplayGain, volume boost, speed or pitch) and no other
 * output path is wanted (direct output, bit-perfect USB). Gapless offload support is required, so
 * gapless albums never get gaps; if the phone lacks it, songs simply play the normal way.
 */
object Offload {
    const val PREF = "audio_offload"
    private const val SPEED = "Not used while the playback speed or pitch is changed"

    // Set by the playback service.
    @Volatile
    var speedChanged = false

    /** Whether the song that started last was offloaded; null before any song started. */
    @Volatile
    var lastTrackOffloaded: Boolean? = null

    @Volatile
    var lastTrackEncoding: Int = C.ENCODING_INVALID

    private fun settingsBlocker(context: Context): String? {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        return when {
            !prefs.getBoolean(PREF, true) -> "Off"
            BitPerfect.isEnabled(context) -> "Not used while bit-perfect USB output is on"
            DirectOutput.isEnabled(context) -> "Not used while direct output to headphones is on"
            prefs.getString("rg_mode", "0") != "0" -> "Not used while ReplayGain is on"
            prefs.getInt("rg_boost_gain", 0) != 0 -> "Not used while the volume boost is on"
            else -> null
        }
    }

    fun isAllowed(context: Context, parameters: PlaybackParameters): Boolean =
        settingsBlocker(context) == null && parameters.speed == 1f && parameters.pitch == 1f

    fun preferences(allowed: Boolean): AudioOffloadPreferences =
        AudioOffloadPreferences.Builder().apply {
            if (allowed) {
                setAudioOffloadMode(AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_ENABLED)
                setIsGaplessSupportRequired(true)
            }
        }.build()

    fun status(context: Context): String =
        settingsBlocker(context) ?: (if (speedChanged) SPEED else null) ?: when (lastTrackOffloaded) {
            true -> "Active: the phone's audio chip is decoding this ${encodingName(lastTrackEncoding)} song"
            false -> "On, but the current song plays through the app. Only MP3, AAC and Opus can be " +
                "offloaded, and only when the phone supports gapless offload for them; FLAC, ALAC " +
                "and WAV always play through the app."
            null -> "On: used for MP3, AAC and Opus songs when the phone supports it"
        }

    private fun encodingName(encoding: Int) = when (encoding) {
        C.ENCODING_MP3 -> "MP3"
        C.ENCODING_OPUS -> "Opus"
        C.ENCODING_AAC_LC, C.ENCODING_AAC_HE_V1, C.ENCODING_AAC_HE_V2, C.ENCODING_AAC_XHE,
        C.ENCODING_AAC_ELD, C.ENCODING_AAC_ER_BSAC -> "AAC"
        else -> "compressed"
    }
}
