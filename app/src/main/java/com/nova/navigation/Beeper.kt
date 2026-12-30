package com.nova.navigation

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.sin

/** Build 131: 1, 2 or 3 short beeps (information, warning, urgent) played as navigation sound, never together with the voice. */
object Beeper {
    private const val RATE = 22050
    @Volatile private var playing = false

    fun play(c: Context, level: Int) {
        val n = level.coerceIn(1, 3)
        val app = c.applicationContext
        thread(isDaemon = true, name = "NovaBeep") {
            if (playing) return@thread
            playing = true
            var track: AudioTrack? = null
            val am = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            var focus: AudioFocusRequest? = null
            try {
                val freq = when (n) { 1 -> 880.0; 2 -> 988.0; else -> 1175.0 }
                val beepN = RATE * 130 / 1000
                val gapN = RATE * 110 / 1000
                val total = n * beepN + (n - 1) * gapN
                val pcm = ShortArray(total)
                var pos = 0
                for (b in 0 until n) {
                    for (i in 0 until beepN) {
                        val ramp = minOf(1.0, i / (RATE * 0.008), (beepN - i) / (RATE * 0.008))
                        pcm[pos + i] = (sin(2 * PI * freq * i / RATE) * 0.85 * ramp * 32767).toInt().toShort()
                    }
                    pos += beepN + gapN
                }
                val attrs = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
                if (android.os.Build.VERSION.SDK_INT >= 26) {
                    focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK).setAudioAttributes(attrs).build()
                    am.requestAudioFocus(focus!!)
                }
                track = if (android.os.Build.VERSION.SDK_INT >= 23) AudioTrack.Builder()
                    .setAudioAttributes(attrs)
                    .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(RATE).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                    .setBufferSizeInBytes(total * 2)
                    .setTransferMode(AudioTrack.MODE_STATIC).build()
                else @Suppress("DEPRECATION") AudioTrack(AudioManager.STREAM_MUSIC, RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT, total * 2, AudioTrack.MODE_STATIC)
                track.write(pcm, 0, total)
                track.play()
                Thread.sleep(total * 1000L / RATE + 150)
            } catch (e: Throwable) {
                NovaLog.warn("VOICE", "Beep not played: ${e.message}")
            } finally {
                try { track?.release() } catch (_: Throwable) {}
                try { if (android.os.Build.VERSION.SDK_INT >= 26) focus?.let { am.abandonAudioFocusRequest(it) } } catch (_: Throwable) {}
                playing = false
            }
        }
    }
}
