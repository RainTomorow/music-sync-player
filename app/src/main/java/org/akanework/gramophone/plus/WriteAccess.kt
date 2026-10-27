package org.akanework.gramophone.plus

import android.app.Activity
import androidx.activity.ComponentActivity
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.media3.common.MediaItem
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Asks the system once for write access to a batch of songs (Android 11+ shows a single
 * "allow this app to modify N audio files" dialog). Create it as an activity field.
 */
class WriteAccess(private val activity: ComponentActivity) {
    private var pending: CompletableDeferred<Boolean>? = null
    private val launcher = activity.registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
        pending?.complete(it.resultCode == Activity.RESULT_OK)
        pending = null
    }

    suspend fun request(items: List<MediaItem>): Boolean {
        val tokens = withContext(Dispatchers.IO) { SongFiles.writeTokens(activity, items) }
        if (tokens.isEmpty()) return true
        val intent = withContext(Dispatchers.IO) { SongFiles.writeRequest(activity, tokens) }
        val result = CompletableDeferred<Boolean>()
        pending = result
        launcher.launch(IntentSenderRequest.Builder(intent.intentSender).build())
        return result.await()
    }
}
