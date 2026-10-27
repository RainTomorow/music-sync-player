package org.akanework.gramophone.plus

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioMixerAttributes
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.core.content.getSystemService
import androidx.media3.common.C
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.AudioOutputProvider
import androidx.media3.exoplayer.audio.ForwardingAudioOutputProvider
import androidx.preference.PreferenceManager
import java.util.Locale

/**
 * Bit-perfect playback to USB DACs (Android 14+): before each AudioTrack is created, asks the
 * platform to open the DAC with a mixer in exactly the track's sample rate, encoding and channel
 * layout, so the samples reach the DAC unchanged (no resampling, no mixing, no volume scaling).
 * If the DAC offers no bit-perfect mode for that format, it still asks for a mixer at the track's
 * own sample rate, which at least avoids resampling.
 */
object BitPerfect {
    const val PREF = "bit_perfect_usb"

    @Volatile
    var status: String = "Inactive"
        internal set

    fun isEnabled(context: Context): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
        PreferenceManager.getDefaultSharedPreferences(context).getBoolean(PREF, false)
}

@RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
class BitPerfectOutput private constructor(context: Context) {
    companion object {
        private const val TAG = "BitPerfectOutput"

        @Volatile
        private var instance: BitPerfectOutput? = null

        fun get(context: Context): BitPerfectOutput =
            instance ?: synchronized(this) { instance ?: BitPerfectOutput(context.applicationContext).also { instance = it } }

        private val USB_TYPES = setOf(AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET)

        fun describe(format: AudioFormat): String {
            val bits = when (format.encoding) {
                AudioFormat.ENCODING_PCM_16BIT -> "16-bit"
                AudioFormat.ENCODING_PCM_24BIT_PACKED -> "24-bit"
                AudioFormat.ENCODING_PCM_32BIT -> "32-bit"
                AudioFormat.ENCODING_PCM_FLOAT -> "32-bit float"
                else -> "encoding ${format.encoding}"
            }
            return String.format(Locale.ROOT, "%s / %.1f kHz / %d ch", bits, format.sampleRate / 1000.0, format.channelCount)
        }
    }

    private val context = context.applicationContext
    private val audioManager = context.getSystemService<AudioManager>()!!
    private val media = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
        .build()
    private var appliedDevice: AudioDeviceInfo? = null
    private var appliedKey: String? = null

    /** Called (on the main thread) when a USB DAC comes or goes, so the player can reopen its track. */
    @Volatile
    var onReopenNeeded: (() -> Unit)? = null

    init {
        audioManager.registerAudioDeviceCallback(object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) {
                if (addedDevices.any { it.isSink && it.type in USB_TYPES } && BitPerfect.isEnabled(context)) onReopenNeeded?.invoke()
            }

            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
                if (removedDevices.any { it.id == appliedDevice?.id }) {
                    appliedDevice = null
                    appliedKey = null
                    BitPerfect.status = "USB DAC disconnected"
                }
            }
        }, Handler(Looper.getMainLooper()))
    }

    private fun usbOutput(): AudioDeviceInfo? =
        audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull { it.type in USB_TYPES }

    private fun platformEncoding(encoding: Int): Int = when (encoding) {
        C.ENCODING_PCM_16BIT -> AudioFormat.ENCODING_PCM_16BIT
        C.ENCODING_PCM_24BIT -> AudioFormat.ENCODING_PCM_24BIT_PACKED
        C.ENCODING_PCM_32BIT -> AudioFormat.ENCODING_PCM_32BIT
        C.ENCODING_PCM_FLOAT -> AudioFormat.ENCODING_PCM_FLOAT
        else -> encoding
    }

    @Synchronized
    fun clear() {
        appliedDevice?.let {
            try {
                audioManager.clearPreferredMixerAttributes(media, it)
            } catch (e: Exception) {
                Log.w(TAG, "clearPreferredMixerAttributes failed", e)
            }
        }
        appliedDevice = null
        appliedKey = null
    }

    /** Chooses the USB mixer for a track that is about to be created with this format. */
    @Synchronized
    fun prepare(encoding: Int, sampleRate: Int, channelMask: Int) {
        if (!BitPerfect.isEnabled(context)) {
            clear()
            BitPerfect.status = "Off"
            return
        }
        val device = usbOutput()
        if (device == null) {
            clear()
            BitPerfect.status = "Waiting for a USB DAC"
            return
        }
        val wanted = platformEncoding(encoding)
        val channels = Integer.bitCount(channelMask)
        val supported = try {
            audioManager.getSupportedMixerAttributes(device)
        } catch (e: Exception) {
            Log.w(TAG, "getSupportedMixerAttributes failed", e)
            emptyList()
        }
        fun sameLayout(f: AudioFormat) = f.sampleRate == sampleRate &&
            (f.channelMask == channelMask || f.channelCount == channels)
        val exact = supported.firstOrNull {
            it.mixerBehavior == AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT && sameLayout(it.format) && it.format.encoding == wanted
        }
        val nativeRate = exact ?: supported.firstOrNull {
            it.mixerBehavior == AudioMixerAttributes.MIXER_BEHAVIOR_DEFAULT && sameLayout(it.format)
        }
        val trackFormat = AudioFormat.Builder().setEncoding(wanted).setSampleRate(sampleRate).setChannelMask(channelMask).build()
        if (nativeRate == null) {
            clear()
            val offered = supported.filter { it.mixerBehavior == AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT }
                .joinToString { describe(it.format) }.ifEmpty { "nothing" }
            BitPerfect.status = "${device.productName}: no mode for ${describe(trackFormat)} (bit-perfect modes: $offered)"
            return
        }
        val key = "${device.id}:${nativeRate.mixerBehavior}:${nativeRate.format}"
        if (key == appliedKey) return
        val ok = try {
            audioManager.setPreferredMixerAttributes(media, device, nativeRate)
        } catch (e: Exception) {
            Log.w(TAG, "setPreferredMixerAttributes failed", e)
            false
        }
        if (ok) {
            appliedDevice = device
            appliedKey = key
        }
        BitPerfect.status = when {
            !ok -> "${device.productName}: the system refused the mixer for ${describe(trackFormat)}"
            exact != null -> "Bit-perfect: ${describe(trackFormat)} to ${device.productName}"
            else -> "Native rate (not bit-perfect, format differs): ${describe(nativeRate.format)} to ${device.productName}"
        }
        Log.i(TAG, BitPerfect.status)
    }
}

/** Applies [BitPerfectOutput] right before the inner provider creates each AudioTrack. */
class BitPerfectAudioOutputProvider(private val context: Context, inner: AudioOutputProvider) :
    ForwardingAudioOutputProvider(inner) {
    override fun getAudioOutput(config: AudioOutputProvider.OutputConfig): AudioOutput {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && !config.isOffload && !config.isTunneling &&
            (config.encoding == C.ENCODING_PCM_16BIT || config.encoding == C.ENCODING_PCM_24BIT ||
                config.encoding == C.ENCODING_PCM_32BIT || config.encoding == C.ENCODING_PCM_FLOAT)
        ) {
            BitPerfectOutput.get(context).prepare(config.encoding, config.sampleRate, config.channelMask)
        }
        return super.getAudioOutput(config)
    }
}
