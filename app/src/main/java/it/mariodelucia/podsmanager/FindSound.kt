package it.mariodelucia.podsmanager

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import kotlin.math.PI
import kotlin.math.sin

/**
 * Suono di ricerca nelle cuffie collegate: sequenza di bip acuti (2,5–4 kHz) a volume massimo,
 * sul canale scelto. Il volume originale viene ripristinato alla fine.
 */
object FindSound {
    const val BOTH = 0
    const val LEFT = 1
    const val RIGHT = 2

    @Volatile
    private var track: AudioTrack? = null
    @Volatile
    var playing = false
        private set

    fun play(ctx: Context, channel: Int, seconds: Int = 12, onEnd: () -> Unit = {}) {
        stop()
        val audio = ctx.getSystemService(AudioManager::class.java)
        val oldVol = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC), 0)

        val rate = 44_100
        val pattern = buildPattern(rate, channel)
        val t = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(rate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                    .build()
            )
            .setTransferMode(AudioTrack.MODE_STATIC)
            .setBufferSizeInBytes(pattern.size * 2)
            .build()
        t.write(pattern, 0, pattern.size)
        val frames = pattern.size / 2
        t.setLoopPoints(0, frames, seconds - 1)
        track = t
        playing = true
        t.play()

        Thread {
            Thread.sleep(seconds * 1000L + 300)
            if (track === t) stop()
            try {
                audio.setStreamVolume(AudioManager.STREAM_MUSIC, oldVol, 0)
            } catch (_: Exception) {
            }
            onEnd()
        }.start()
    }

    fun stop() {
        val t = track ?: return
        track = null
        playing = false
        try {
            t.stop()
            t.release()
        } catch (_: Exception) {
        }
    }

    /** 1 secondo: tre bip che salgono di tono, poi pausa. */
    private fun buildPattern(rate: Int, channel: Int): ShortArray {
        val out = ShortArray(rate * 2)
        val beeps = floatArrayOf(2500f, 3200f, 4000f)
        val beepLen = (rate * 0.12).toInt()
        val gap = (rate * 0.06).toInt()
        var pos = 0
        for (f in beeps) {
            for (i in 0 until beepLen) {
                // Inviluppo morbido per evitare click
                val env = minOf(1f, i / 300f, (beepLen - i) / 300f)
                val v = (sin(2 * PI * f * i / rate) * env * 30_000).toInt().toShort()
                val idx = (pos + i) * 2
                out[idx] = if (channel == RIGHT) 0 else v
                out[idx + 1] = if (channel == LEFT) 0 else v
            }
            pos += beepLen + gap
        }
        return out
    }
}
