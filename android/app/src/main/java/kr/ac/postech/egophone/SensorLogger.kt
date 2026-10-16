package kr.ac.postech.egophone

import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.HandlerThread
import java.io.BufferedWriter
import java.io.File
import java.io.FileWriter
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Logs IMU sensors to CSV in the course's Assignment #1 format:
 *   class,timestamp_us,x,y,z
 * onSensorChanged() runs on a dedicated HandlerThread, not the main thread.
 */
class SensorLogger(private val sm: SensorManager) : SensorEventListener {

    private val types = mapOf(
        Sensor.TYPE_LINEAR_ACCELERATION to "linear",
        Sensor.TYPE_GRAVITY to "gravity",
        Sensor.TYPE_GYROSCOPE to "gyro",
        Sensor.TYPE_ACCELEROMETER to "accel",
    )
    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    private val writers = HashMap<Int, BufferedWriter>()
    private val counts = HashMap<Int, Long>()
    private val firstTs = HashMap<Int, Long>()
    private val lastTs = HashMap<Int, Long>()
    private var classId = 0

    fun start(dir: File, classId: Int) {
        this.classId = classId
        val t = HandlerThread("SensorThread").also { it.start() }
        thread = t
        val h = Handler(t.looper)
        handler = h
        // Create all writers before registering any listener, so the sensor thread never
        // reads these HashMaps while the main thread is still modifying them.
        val found = types.keys.mapNotNull { type -> sm.getDefaultSensor(type) }
        for (s in found) {
            writers[s.type] = BufferedWriter(FileWriter(File(dir, "${types[s.type]}.csv")), 1 shl 16)
            counts[s.type] = 0
        }
        for (s in found) sm.registerListener(this, s, SensorManager.SENSOR_DELAY_FASTEST, h)
    }

    /** Unregisters, flushes on the sensor thread, and returns per-sensor sample rates (Hz). */
    fun stop(): Map<String, Double> {
        sm.unregisterListener(this)
        val h = handler ?: return emptyMap()
        val done = CountDownLatch(1)
        h.post {
            writers.values.forEach { it.flush(); it.close() }
            done.countDown()
        }
        done.await(2, TimeUnit.SECONDS)
        thread?.quitSafely()
        thread = null
        handler = null
        val rates = HashMap<String, Double>()
        for ((type, name) in types) {
            val n = counts[type] ?: continue
            val a = firstTs[type] ?: continue
            val b = lastTs[type] ?: continue
            if (n > 1 && b > a) rates[name] = (n - 1) * 1e9 / (b - a)
        }
        writers.clear(); counts.clear(); firstTs.clear(); lastTs.clear()
        return rates
    }

    override fun onSensorChanged(e: SensorEvent) {
        val w = writers[e.sensor.type] ?: return
        val type = e.sensor.type
        if (firstTs[type] == null) firstTs[type] = e.timestamp
        lastTs[type] = e.timestamp
        counts[type] = (counts[type] ?: 0) + 1
        // SensorEvent.timestamp is in nanoseconds (elapsedRealtimeNanos base); store microseconds
        w.write(String.format(Locale.US, "%d,%d,%.9e,%.9e,%.9e\n",
            classId, e.timestamp / 1000, e.values[0], e.values[1], e.values[2]))
    }

    override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) {}

    companion object {
        fun describe(sm: SensorManager): String = buildString {
            for (t in listOf(Sensor.TYPE_LINEAR_ACCELERATION, Sensor.TYPE_GRAVITY, Sensor.TYPE_GYROSCOPE, Sensor.TYPE_ACCELEROMETER)) {
                val s = sm.getDefaultSensor(t)
                if (s == null) appendLine("type $t: not available")
                else appendLine("${s.name}: max ${if (s.minDelay > 0) 1_000_000 / s.minDelay else 0} Hz")
            }
        }
    }
}
