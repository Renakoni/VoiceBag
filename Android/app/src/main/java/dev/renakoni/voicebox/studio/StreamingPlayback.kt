package dev.renakoni.voicebox.studio

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTimestamp
import android.media.AudioTrack
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import java.io.File
import java.nio.ByteBuffer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class StreamPlayback(val elapsedMs: Long = 0, val paused: Boolean = false, val playing: Boolean = false)

internal class StreamingPlayback(
    private val context: Context,
    private val scope: CoroutineScope,
    private val update: (StreamPlayback?) -> Unit,
    private val onError: (Exception) -> Unit,
) : AutoCloseable {
    private val audioManager = context.getSystemService(AudioManager::class.java)
    private val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        .setAudioAttributes(attributes).setWillPauseWhenDucked(true)
        .setOnAudioFocusChangeListener({ if (it < 0) pause() }, Handler(Looper.getMainLooper())).build()
    private val noisy = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) = pause()
    }
    private var directory: File? = null
    private var job: Job? = null
    private var track: AudioTrack? = null
    private var state = StreamPlayback()
    private var complete = false

    init {
        ContextCompat.registerReceiver(context, noisy,
            IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY), ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    fun start(target: File, sampleRate: Int, patchStreamStart: Long? = null, prebufferFragments: Int = 1) {
        val started = System.nanoTime()
        check(directory == null && target.mkdirs())
        directory = target
        complete = false
        state = StreamPlayback()
        update(state)
        job = scope.launch {
            try {
                play(target, sampleRate, patchStreamStart, prebufferFragments, started)
                stop()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                onError(error)
                stop()
            }
        }
    }

    fun finishSynthesis() { complete = true }

    fun togglePause() {
        if (directory == null) return
        if (state.paused) publish(state.copy(paused = false)) else pause()
    }

    private fun pause() {
        if (directory == null || state.paused) return
        track?.pause()
        audioManager.abandonAudioFocusRequest(focus)
        publish(state.copy(paused = true, playing = false))
    }

    private suspend fun play(directory: File, sampleRate: Int, patchStreamStart: Long?,
        prebufferFragments: Int, started: Long) {
        var next = 0
        var acknowledged = 0
        var written = 0L
        var clip: ByteBuffer? = null
        var endOfInput = false
        val clipEnds = ArrayDeque<Long>()
        var firstHead = true
        var timestamp = if (prebufferFragments > 1) AudioTimestamp() else null
        while (true) {
            var player = track
            timestamp?.let {
                if (player?.getTimestamp(it) == true) {
                    val firstMs = (it.nanoTime - started) / 1e6 - it.framePosition * 1000.0 / sampleRate
                    Log.i("VoiceBoxStream", "request=${directory.name} first_playback_ms=$firstMs")
                    timestamp = null
                }
            }
            val played = player?.playbackHeadPosition?.toLong()?.and(0xffffffffL) ?: 0L
            if (patchStreamStart != null && firstHead && played > 0) {
                firstHead = false
                Log.i("VoxCPM", "tap_to_first_head_ms=${(System.nanoTime() - patchStreamStart) / 1e6}")
            }
            val firstAcknowledgement = acknowledged
            while (clipEnds.firstOrNull()?.let { played >= it } == true) {
                acknowledged++
                clipEnds.removeFirst()
            }
            if (acknowledged > firstAcknowledgement) withContext(Dispatchers.IO) {
                for (index in firstAcknowledgement until acknowledged) {
                    File(directory, "played-$index").createNewFile()
                }
            }
            val synthesisFinished = complete
            if (clip == null && !endOfInput && (!state.paused || (synthesisFinished && played >= written))) {
                clip = withContext(Dispatchers.IO) {
                    val buffered = next > 0 || synthesisFinished || prebufferFragments <= 1 ||
                        File(directory, "${prebufferFragments - 1}.pcm").isFile
                    if (buffered) File(directory, "$next.pcm").takeIf(File::isFile)?.readBytes()?.let(ByteBuffer::wrap)
                    else null
                }
                endOfInput = synthesisFinished && clip == null
            }
            if (endOfInput && played >= written) {
                if (patchStreamStart != null && player != null) {
                    Log.i("VoxCPM", "played_frames=$played underruns=${player.underrunCount}")
                }
                return
            }
            val buffer = clip
            if (patchStreamStart != null && !state.paused && player == null) {
                player = openTrack(sampleRate).also { track = it }
            }
            if (!state.paused && (buffer != null || played < written)) {
                if (player == null) player = openTrack(sampleRate).also { track = it }
                if (patchStreamStart != null && written == 0L && buffer != null && Build.VERSION.SDK_INT >= 31) {
                    player.setStartThresholdInFrames(buffer.remaining() / 2)
                }
                var startAfterWrite = false
                if (player.playState != AudioTrack.PLAYSTATE_PLAYING) {
                    if (audioManager.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                        startAfterWrite = (patchStreamStart != null || prebufferFragments > 1) && written == 0L
                        if (!startAfterWrite) player.play()
                    } else pause()
                }
                if (!state.paused && buffer != null) {
                    val count = player.write(buffer, buffer.remaining(), AudioTrack.WRITE_NON_BLOCKING)
                    check(count >= 0 && count % 2 == 0) { "AudioTrack write failed ($count)" }
                    written += count / 2
                    if (!buffer.hasRemaining()) {
                        if (patchStreamStart == null) clipEnds.addLast(written)
                        next++
                        clip = null
                    }
                }
                if (startAfterWrite && written > 0) player.play()
            }
            publish(state.copy(elapsedMs = played * 1000 / sampleRate, playing = !state.paused && played < written))
            delay(if (patchStreamStart != null && firstHead && written > 0 && !state.paused) 5 else 20)
        }
    }

    private fun openTrack(sampleRate: Int): AudioTrack {
        val minimum = AudioTrack.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        check(minimum > 0) { "PCM playback is unavailable" }
        return AudioTrack.Builder().setAudioAttributes(attributes).setAudioFormat(AudioFormat.Builder()
            .setSampleRate(sampleRate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
            .setTransferMode(AudioTrack.MODE_STREAM).setBufferSizeInBytes(maxOf(minimum, sampleRate * 2 / 5)).build()
    }

    private fun publish(next: StreamPlayback) {
        if (next == state) return
        state = next
        update(next)
    }

    fun stop() {
        release()?.let { previous -> scope.launch(Dispatchers.IO) { previous.deleteRecursively() } }
    }

    private fun release(): File? {
        val previous = directory ?: return null
        directory = null
        job?.cancel()
        job = null
        track?.release()
        track = null
        audioManager.abandonAudioFocusRequest(focus)
        update(null)
        return previous
    }

    override fun close() {
        release()?.deleteRecursively()
        context.unregisterReceiver(noisy)
    }

}
