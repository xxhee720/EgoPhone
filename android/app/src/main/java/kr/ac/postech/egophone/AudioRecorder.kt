package kr.ac.postech.egophone

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTimestamp
import android.os.SystemClock
import java.io.File
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Records raw PCM from the phone's microphones on a background thread.
 * With a stereo channel mask most phones deliver two physical mics (typically the
 * bottom and the top one). Which channel is which differs by model, so the app has a
 * "mic check" to find the channel that touches the skin.
 */
class AudioRecorder {

    fun interface LevelListener {
        /** Called on the audio thread roughly every 100 ms with per-channel RMS in dBFS. */
        fun onLevels(db: FloatArray)
    }

    data class Result(
        val channels: Int,
        val sampleRate: Int,
        val frames: Long,
        val startElapsedNs: Long,       // SystemClock.elapsedRealtimeNanos() right after start
        val tsFramePosition: Long,      // AudioTimestamp (BOOTTIME) for audio/sensor alignment
        val tsNanoTime: Long,
        val error: String?
    )

    @Volatile private var running = false
    private var thread: Thread? = null
    @Volatile private var result: Result? = null

    val isRunning get() = running

    /** Start recording. If [outFile] is null, only levels are reported (mic check). */
    @SuppressLint("MissingPermission") // permission is checked in MainActivity before calling
    fun start(source: Int, sampleRate: Int, stereo: Boolean, outFile: File?, listener: LevelListener): String? {
        if (running) return "already running"
        val mask = if (stereo) AudioFormat.CHANNEL_IN_STEREO else AudioFormat.CHANNEL_IN_MONO
        val minBuf = AudioRecord.getMinBufferSize(sampleRate, mask, AudioFormat.ENCODING_PCM_16BIT)
        if (minBuf <= 0) return "unsupported format (sr=$sampleRate, stereo=$stereo)"
        val rec = try {
            AudioRecord(source, sampleRate, mask, AudioFormat.ENCODING_PCM_16BIT, max(minBuf * 4, sampleRate))
        } catch (e: Exception) {
            return "AudioRecord failed: ${e.message}"
        }
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            rec.release()
            return "AudioRecord not initialized (source=$source)"
        }
        running = true
        result = null
        thread = Thread({ loop(rec, sampleRate, outFile, listener) }, "AudioThread").also { it.start() }
        return null
    }

    /** Stop and wait for the file to be finalized. Returns the recording summary. */
    fun stop(): Result? {
        running = false
        thread?.join(3000)
        thread = null
        return result
    }

    private fun loop(rec: AudioRecord, sampleRate: Int, outFile: File?, listener: LevelListener) {
        val ch = rec.channelCount
        var wav: WavWriter? = null
        val buf = ShortArray(sampleRate / 20 * ch) // 50 ms
        val sumSq = DoubleArray(ch)
        var levelFrames = 0
        var frames = 0L
        var startNs = 0L
        var tsFrame = -1L
        var tsNano = -1L
        var error: String? = null
        try {
            wav = outFile?.let { WavWriter(it, sampleRate, ch) }
            rec.startRecording()
            startNs = SystemClock.elapsedRealtimeNanos()
            while (running) {
                val n = rec.read(buf, 0, buf.size)
                if (n < 0) { error = "read error $n"; break }
                if (n == 0) continue
                wav?.write(buf, n)
                val nf = n / ch
                frames += nf
                for (i in 0 until nf) for (c in 0 until ch) {
                    val v = buf[i * ch + c] / 32768.0
                    sumSq[c] += v * v
                }
                levelFrames += nf
                if (levelFrames >= sampleRate / 10) {
                    val db = FloatArray(ch) { c ->
                        (20 * log10(sqrt(sumSq[c] / levelFrames) + 1e-9)).toFloat()
                    }
                    listener.onLevels(db)
                    sumSq.fill(0.0)
                    levelFrames = 0
                }
                if (tsFrame < 0 && frames > sampleRate / 2) {
                    val ts = AudioTimestamp()
                    if (rec.getTimestamp(ts, AudioTimestamp.TIMEBASE_BOOTTIME) == AudioRecord.SUCCESS) {
                        tsFrame = ts.framePosition
                        tsNano = ts.nanoTime
                    }
                }
            }
        } catch (e: Exception) {
            error = e.message
        } finally {
            try { rec.stop() } catch (e: Exception) {}
            rec.release()
            try { wav?.close() } catch (e: Exception) { if (error == null) error = "wav close: ${e.message}" }
            result = Result(ch, sampleRate, frames, startNs, tsFrame, tsNano, error)
            running = false
        }
    }
}
