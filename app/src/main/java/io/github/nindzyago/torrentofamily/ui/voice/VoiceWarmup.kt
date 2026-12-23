package io.github.nindzyago.torrentofamily.ui.voice

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Log
import kotlin.concurrent.thread

/**
 * Workaround for a race on boxes with a voice remote (ATV Remote): the system remote service turns on the remote's
 * microphone and reroutes audio only ~200 ms after someone opens a recording. Google's recognizer manages to attach to the
 * built-in microphone in that window, and on some boxes its driver is broken, so it hears silence. So we open a recording
 * ourselves first, wait for the remote to switch on, and only then start recognition. From Torrento Drive.
 */
internal class VoiceWarmup {
    @Volatile private var record: AudioRecord? = null

    @SuppressLint("MissingPermission") // without the permission it fails here, and recognition is tried anyway
    fun start() {
        if (record != null) return
        val size = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (size <= 0) return
        val r = runCatching {
            AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, size * 2)
        }.getOrElse {
            Log.w(TAG, "warmup: AudioRecord failed", it)
            return
        }
        if (runCatching { r.startRecording() }.isFailure) {
            Log.w(TAG, "warmup: startRecording failed (no microphone permission?)")
            r.release()
            return
        }
        record = r
        // the recording must be read, otherwise some systems treat it as inactive
        thread(name = "voice-warmup", isDaemon = true) {
            val buffer = ShortArray(size)
            while (record === r) if (r.read(buffer, 0, buffer.size) < 0) break
        }
    }

    fun stop() {
        val r = record ?: return
        record = null
        runCatching { r.stop() }
        r.release()
    }

    private companion object {
        const val TAG = "TorrentoFamily"
        const val RATE = 16_000
    }
}
