package io.github.channelramble.multiappaudio

import android.app.Activity
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Bundle
import android.widget.TextView

/**
 * Debug builds only: an app that plays silence as media, for trying App volume on a phone
 * without touching the phone's own apps or making a sound. The installed (release) app lists
 * this debug copy like any other app, so a level can be put on it, and it can be paused, stopped
 * and killed at will:
 *
 *     adb shell am start -n io.github.channelramble.multiappaudio.dev/io.github.channelramble.multiappaudio.SilentPlayerActivity
 *     adb shell am start -n ...SilentPlayerActivity --es do pause     (also: play, release, touch, idle)
 *     adb shell am force-stop io.github.channelramble.multiappaudio.dev
 */
class SilentPlayerActivity : Activity() {

    private var track: AudioTrack? = null
    private lateinit var label: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        label = TextView(this).apply {
            textSize = 20f
            setPadding(64, 256, 64, 64)
        }
        setContentView(label)
        handle(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    private fun handle(intent: Intent) {
        when (intent.getStringExtra("do")) {
            "pause" -> track?.pause()
            "release" -> {
                track?.release()
                track = null
            }
            // Uses audio without a player: enough to be listed among AudioFlinger's clients?
            "touch" -> AudioTrack.getNativeOutputSampleRate(AudioManager.STREAM_MUSIC)
            "idle" -> Unit
            else -> play()
        }
        label.text = "Silent player: ${intent.getStringExtra("do") ?: "play"}"
    }

    /** One second of silence, looped by Android itself. */
    private fun play() {
        val existing = track
        if (existing != null) {
            existing.play()
            return
        }
        val frames = RATE
        val silence = ShortArray(frames * 2)
        track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
            )
            .setAudioFormat(
                AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build()
            )
            .setTransferMode(AudioTrack.MODE_STATIC)
            .setBufferSizeInBytes(silence.size * 2)
            .build().also {
                it.write(silence, 0, silence.size)
                it.setLoopPoints(0, frames, -1)
                it.play()
            }
    }

    override fun onDestroy() {
        track?.release()
        track = null
        super.onDestroy()
    }

    private companion object {
        const val RATE = 48_000
    }
}
