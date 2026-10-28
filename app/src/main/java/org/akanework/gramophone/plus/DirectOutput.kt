package org.akanework.gramophone.plus

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.os.Build
import android.util.Log
import androidx.core.content.getSystemService
import androidx.media3.common.C
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.AudioOutputProvider
import androidx.media3.exoplayer.audio.ForwardingAudioOutputProvider
import androidx.preference.PreferenceManager
import org.akanework.gramophone.logic.utils.exoplayer.NativeTrackAudioOutputProvider
import java.util.Locale

object DirectOutput {
    const val PREF = "direct_output_wired"

    @Volatile
    var status: String = "Off"
        internal set

    fun isEnabled(context: Context): Boolean =
        PreferenceManager.getDefaultSharedPreferences(context).getBoolean(PREF, false)
}

/**
 * Direct PCM output to wired headphones: asks the audio HAL for a direct (unmixed) output, the
 * path phones with a hi-res headphone DAC (Xperia, most Qualcomm devices) give their own players.
 * Samples then skip Android's mixer: no resampling to the mixer rate, no 16-bit mixdown, and the
 * HAL/DSP applies the volume. Uses Gramophone's NativeTrack (hidden libaudioclient API) because
 * AudioTrack can't request a direct PCM output; falls back to the regular AudioTrack whenever the
 * phone has no direct output for the track's format or anything fails.
 */
class DirectAudioOutputProvider(private val context: Context, inner: AudioOutputProvider) :
    ForwardingAudioOutputProvider(inner) {
    companion object {
        private const val TAG = "DirectOutput"
        private val PCM = setOf(C.ENCODING_PCM_16BIT, C.ENCODING_PCM_24BIT, C.ENCODING_PCM_32BIT)
        private val PROFILE_BITS = mapOf(
            AudioFormat.ENCODING_PCM_16BIT to "16", AudioFormat.ENCODING_PCM_24BIT_PACKED to "24",
            AudioFormat.ENCODING_PCM_32BIT to "32", AudioFormat.ENCODING_PCM_FLOAT to "32 float",
        )
        private val WIRED = setOf(AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET)
        // Media goes to these instead of the jack while they are connected.
        private val PREFERRED = setOf(
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_HDMI, AudioDeviceInfo.TYPE_HEARING_AID, 26 /* BLE_HEADSET */, 27 /* BLE_SPEAKER */,
        )
    }

    private val audioManager = context.getSystemService<AudioManager>()!!
    private val native by lazy { NativeTrackAudioOutputProvider.Builder(context).setMaxPlaybackSpeed(4f).build() }

    private fun headphonesOnly(): Boolean {
        val types = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).map { it.type }
        return types.any { it in WIRED } && types.none { it in PREFERRED }
    }

    /** Direct (unmixed) PCM formats the audio policy offers for music on the current route. */
    private fun directProfiles(): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return ""
        val attributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
            .build()
        val pcm = audioManager.getDirectProfilesForAttributes(attributes)
            .mapNotNull { p -> PROFILE_BITS[p.format]?.let { it to p.sampleRates } }
        if (pcm.isEmpty()) return "The phone lists no direct PCM output for music on this route."
        return "The phone lists direct PCM: " + pcm.joinToString("; ") { (bits, rates) ->
            "$bits-bit at " + rates.sorted().joinToString("/") {
                String.format(Locale.ROOT, "%.1f", it / 1000.0)
            } + " kHz"
        }
    }

    private fun describe(config: AudioOutputProvider.OutputConfig): String {
        val bits = when (config.encoding) {
            C.ENCODING_PCM_16BIT -> 16
            C.ENCODING_PCM_24BIT -> 24
            else -> 32
        }
        return String.format(Locale.ROOT, "%d-bit / %.1f kHz", bits, config.sampleRate / 1000.0)
    }

    override fun getAudioOutput(config: AudioOutputProvider.OutputConfig): AudioOutput {
        DirectOutput.status = when {
            !DirectOutput.isEnabled(context) -> "Off"
            config.isOffload || config.isTunneling || config.encoding !in PCM ||
                Integer.bitCount(config.channelMask) != 2 -> "Not used for this track: needs 16/24/32-bit stereo PCM (ReplayGain's limiter outputs float)"
            !headphonesOnly() -> "Waiting for wired headphones"
            else -> try {
                val output = native.getAudioOutput(config)
                DirectOutput.status = "Direct: ${describe(config)} to the headphone jack"
                Log.i(TAG, DirectOutput.status)
                return output
            } catch (e: Exception) {
                Log.w(TAG, "no direct output for ${describe(config)}", e)
                // Any failure lands here, so say why and what the phone's audio policy offers
                // instead of claiming there is no direct output.
                "Direct output refused for ${describe(config)} " +
                    "(${e.message ?: e.javaClass.simpleName}); using the mixer. ${directProfiles()}"
            } catch (e: LinkageError) {
                Log.w(TAG, "native audio library unavailable", e)
                "Not supported on this Android version; using the mixer"
            }
        }
        return super.getAudioOutput(config)
    }
}
