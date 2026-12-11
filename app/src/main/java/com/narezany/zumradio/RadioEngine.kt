package com.narezany.zumradio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Рация: микрофон → фильтр → кадры по 20 мс → транспорт (Wi-Fi или Bluetooth).
 * Приём: транспорт → буфер → фильтр и шум эфира → динамик.
 *
 * Это не глушилка: приложение передаёт только свой голос внутри
 * вашей локальной сети или Bluetooth-канала.
 */
class RadioEngine(context: Context) {

    companion object {
        const val SAMPLE_RATE = 16000
        const val FRAME = 320              // 20 мс при 16 кГц
        const val HEADER = 10
        const val PACKET_SIZE = HEADER + FRAME * 2
        const val CHANNELS = 16
        const val PORT = 47820

        private const val MAGIC = 0x5A52   // "ZR"
    }

    @Volatile var micGain: Float = 1.0f
    @Volatile var noiseLevel: Float = 0.18f
    @Volatile var squelch: Float = 0.03f
    @Volatile var channel: Int = 1

    /** true, когда сейчас принимаем чужую передачу. */
    @Volatile var receiving: Boolean = false
        private set

    /** Уровень сигнала 0..1 для индикатора. */
    @Volatile var level: Float = 0f
        private set

    @Volatile var mode: LinkMode = LinkMode.WIFI
        private set

    internal val bluetooth = BluetoothLink(context.applicationContext) { data, len ->
        onRawPacket(data, len)
    }

    private val appContext = context.applicationContext
    private val running = AtomicBoolean(false)
    private val transmitting = AtomicBoolean(false)
    private val sessionId = Random.nextInt(1, Int.MAX_VALUE)

    private var link: Link? = null
    private var track: AudioTrack? = null

    private val queue = ArrayDeque<ShortArray>()
    private val queueLock = Object()
    private val trackLock = Object()

    private val txFilter = Bandpass(SAMPLE_RATE, 1500.0, 0.85)
    private val rxFilter = Bandpass(SAMPLE_RATE, 1200.0, 0.7)
    private val txHiss = Hiss(11)
    private val rxHiss = Hiss(29)

    fun isTransmitting(): Boolean = transmitting.get()

    fun setTransmitting(on: Boolean) {
        if (transmitting.get() == on) return
        transmitting.set(on)
        if (on) {
            txFilter.reset()
            beep(1180.0, 50)
        } else {
            beep(700.0, 70)
        }
    }

    fun setChannel(ch: Int) {
        channel = ch
        synchronized(queueLock) {
            queue.clear()
            queueLock.notifyAll()
        }
        receiving = false
    }

    /** Переключает транспорт: Wi-Fi (мультикаст) или Bluetooth (RFCOMM). */
    fun setMode(newMode: LinkMode) {
        if (running.get() && link != null && mode == newMode) return
        mode = newMode

        try {
            link?.stop()
        } catch (_: Exception) {
        }
        link = null

        if (!running.get()) return

        link = when (newMode) {
            LinkMode.WIFI ->
                WifiLink(appContext) { data, len -> onRawPacket(data, len) }.also { it.start() }

            LinkMode.BLUETOOTH ->
                bluetooth.also { it.start() }
        }
    }

    fun start() {
        if (!running.compareAndSet(false, true)) return
        setMode(mode)
        startThread("zum-play") { playLoop() }
        startThread("zum-mic") { micLoop() }
    }

    fun stop() {
        if (!running.compareAndSet(true, false)) return
        transmitting.set(false)
        synchronized(queueLock) {
            queue.clear()
            queueLock.notifyAll()
        }
        try {
            link?.stop()
        } catch (_: Exception) {
        }
        link = null
        try {
            bluetooth.stop()
        } catch (_: Exception) {
        }
        synchronized(trackLock) {
            try {
                track?.stop()
            } catch (_: Exception) {
            }
            try {
                track?.release()
            } catch (_: Exception) {
            }
            track = null
        }
    }

    // ---------------------------------------------------------------- микрофон

    private fun micLoop() {
        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        val bufferSize = maxOf(minBuf, FRAME * 2 * 8)
        val rec = try {
            AudioRecord(
                MediaRecorder.AudioSource.MIC,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufferSize
            )
        } catch (_: Exception) {
            null
        } ?: return

        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            rec.release()
            return
        }
        try {
            rec.startRecording()
        } catch (_: Exception) {
            rec.release()
            return
        }

        val input = ShortArray(FRAME)
        val packet = ByteArray(PACKET_SIZE)

        while (running.get()) {
            val n = try {
                rec.read(input, 0, FRAME)
            } catch (_: Exception) {
                -1
            }
            if (n <= 0) continue
            if (!transmitting.get()) continue

            fillHeader(packet)
            for (i in 0 until FRAME) {
                val sample = if (i < n) {
                    var s = input[i] / 32768.0
                    s = txFilter.process(s) * 2.4 * micGain
                    s += txHiss.next(noiseLevel * 0.5f)
                    s = s / (1.0 + abs(s)) * 1.35
                    (s * 30000.0).toInt().coerceIn(-32768, 32767)
                } else {
                    0
                }
                packet[HEADER + i * 2] = (sample and 0xFF).toByte()
                packet[HEADER + i * 2 + 1] = ((sample shr 8) and 0xFF).toByte()
            }
            link?.send(packet, PACKET_SIZE)
        }

        try {
            rec.stop()
        } catch (_: Exception) {
        }
        rec.release()
    }

    private fun fillHeader(buf: ByteArray) {
        buf[0] = (MAGIC and 0xFF).toByte()
        buf[1] = ((MAGIC shr 8) and 0xFF).toByte()
        buf[2] = (sessionId and 0xFF).toByte()
        buf[3] = ((sessionId shr 8) and 0xFF).toByte()
        buf[4] = ((sessionId shr 16) and 0xFF).toByte()
        buf[5] = ((sessionId shr 24) and 0xFF).toByte()
        val ch = channel
        buf[6] = (ch and 0xFF).toByte()
        buf[7] = ((ch shr 8) and 0xFF).toByte()
        buf[8] = 0
        buf[9] = 0
    }

    // ------------------------------------------------------------------- приём

    private fun onRawPacket(buf: ByteArray, len: Int) {
        if (len <= HEADER) return

        val magic = (buf[0].toInt() and 0xFF) or ((buf[1].toInt() and 0xFF) shl 8)
        if (magic != MAGIC) return

        val sid = (buf[2].toInt() and 0xFF) or
                ((buf[3].toInt() and 0xFF) shl 8) or
                ((buf[4].toInt() and 0xFF) shl 16) or
                ((buf[5].toInt() and 0xFF) shl 24)
        if (sid == sessionId) return

        val ch = (buf[6].toInt() and 0xFF) or ((buf[7].toInt() and 0xFF) shl 8)
        if (ch != channel) return

        val count = (len - HEADER) / 2
        if (count <= 0) return

        val pcm = ShortArray(count)
        for (i in 0 until count) {
            val v = (buf[HEADER + i * 2].toInt() and 0xFF) or
                    ((buf[HEADER + i * 2 + 1].toInt() and 0xFF) shl 8)
            pcm[i] = v.toShort()
        }

        synchronized(queueLock) {
            if (queue.size > 24) queue.pollFirst()
            queue.addLast(pcm)
            queueLock.notifyAll()
        }
    }

    // ---------------------------------------------------------------- динамик

    private fun playLoop() {
        val minBuf = AudioTrack.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        val tr = try {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(maxOf(minBuf, FRAME * 2 * 6))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
        } catch (_: Exception) {
            null
        } ?: return

        synchronized(trackLock) { track = tr }
        try {
            tr.play()
        } catch (_: Exception) {
            return
        }

        val out = ShortArray(FRAME)
        while (running.get()) {
            val frame = synchronized(queueLock) { queue.pollFirst() }
            render(frame, out)
            try {
                tr.write(out, 0, FRAME)
            } catch (_: Exception) {
                break
            }
        }

        try {
            tr.stop()
        } catch (_: Exception) {
        }
    }

    private fun render(frame: ShortArray?, out: ShortArray) {
        var rms = 0.0
        if (frame != null && frame.isNotEmpty()) {
            for (v in frame) {
                val s = v / 32768.0
                rms += s * s
            }
            rms = sqrt(rms / frame.size)
        }

        val open = frame != null && rms > squelch
        val noise = noiseLevel

        for (i in 0 until FRAME) {
            val s = if (open && frame != null && i < frame.size) {
                rxFilter.process(frame[i] / 32768.0) * 2.6 + rxHiss.next(noise * 0.35f)
            } else {
                rxHiss.next(noise * 0.7f)
            }
            val clipped = s / (1.0 + abs(s)) * 1.3
            out[i] = (clipped * 28000.0).toInt().coerceIn(-32768, 32767).toShort()
        }

        receiving = open
        level = if (open) min(1f, (rms * 9.0).toFloat()) else min(1f, noise * 0.35f)
    }

    // ------------------------------------------------------------------ сервис

    private fun beep(freq: Double, ms: Int) {
        val tr = track ?: return
        val n = SAMPLE_RATE * ms / 1000
        if (n <= 0) return
        val buf = ShortArray(n)
        for (i in 0 until n) {
            val env = 1.0 - i.toDouble() / n
            buf[i] = (sin(2.0 * PI * freq * i / SAMPLE_RATE) * env * 9000).toInt().toShort()
        }
        synchronized(trackLock) {
            try {
                tr.write(buf, 0, n)
            } catch (_: Exception) {
            }
        }
    }

    private fun startThread(name: String, body: () -> Unit) {
        Thread({ body() }, name).apply {
            isDaemon = true
            start()
        }
    }
}
