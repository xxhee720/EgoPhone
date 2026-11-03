package kr.ac.postech.egophone

import android.Manifest
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.hardware.SensorManager
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.WindowManager
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ProgressBar
import android.widget.RadioGroup
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity() {

    private lateinit var audioManager: AudioManager
    private lateinit var sensorManager: SensorManager
    private lateinit var store: SessionStore
    private val recorder = AudioRecorder()
    private var sensors: SensorLogger? = null
    private val main = Handler(Looper.getMainLooper())
    private var tone: ToneGenerator? = null

    private lateinit var editParticipant: EditText
    private lateinit var spinPosition: Spinner
    private lateinit var spinSide: Spinner
    private lateinit var spinTask: Spinner
    private lateinit var spinRoom: Spinner
    private lateinit var spinSource: Spinner
    private lateinit var editDuration: EditText
    private lateinit var textInstruction: TextView
    private lateinit var textCountdown: TextView
    private lateinit var textStatus: TextView
    private lateinit var textDevice: TextView
    private lateinit var textLevel0: TextView
    private lateinit var textLevel1: TextView
    private lateinit var bar0: ProgressBar
    private lateinit var bar1: ProgressBar
    private lateinit var radioChest: RadioGroup
    private lateinit var btnMicCheck: Button
    private lateinit var btnStart: Button
    private lateinit var btnStop: Button
    private lateinit var btnDiscard: Button
    private lateinit var btnExport: Button
    private lateinit var checkWell: CheckBox
    private lateinit var textExamStep: TextView
    private lateinit var btnExam: Button
    private lateinit var btnExamBack: Button
    private lateinit var btnExamEnd: Button
    private lateinit var prefs: SharedPreferences

    /** Everything needed to record one session, fixed when the countdown starts. */
    private data class Spec(val position: String, val side: String, val task: Task, val seconds: Int, val examStep: Int?)
    private var spec: Spec? = null

    // Daily exam state: examId is null when no guided exam is running.
    private var examId: String? = null
    private var examIndex = 0
    private var lastExamStep: Int? = null

    private enum class Mode { IDLE, MIC_CHECK, COUNTDOWN, RECORDING }
    private var mode = Mode.IDLE
    private var currentDir: File? = null
    private var lastDir: File? = null
    private var recordStartWallMs = 0L
    private var earlyStop = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        audioManager = getSystemService(AUDIO_SERVICE) as AudioManager
        sensorManager = getSystemService(SENSOR_SERVICE) as SensorManager
        store = SessionStore(this)
        tone = try { ToneGenerator(AudioManager.STREAM_MUSIC, 80) } catch (e: Exception) { null }

        editParticipant = findViewById(R.id.editParticipant)
        spinPosition = findViewById(R.id.spinPosition)
        spinSide = findViewById(R.id.spinSide)
        spinTask = findViewById(R.id.spinTask)
        spinRoom = findViewById(R.id.spinRoom)
        spinSource = findViewById(R.id.spinSource)
        editDuration = findViewById(R.id.editDuration)
        textInstruction = findViewById(R.id.textInstruction)
        textCountdown = findViewById(R.id.textCountdown)
        textStatus = findViewById(R.id.textStatus)
        textDevice = findViewById(R.id.textDevice)
        textLevel0 = findViewById(R.id.textLevel0)
        textLevel1 = findViewById(R.id.textLevel1)
        bar0 = findViewById(R.id.bar0)
        bar1 = findViewById(R.id.bar1)
        radioChest = findViewById(R.id.radioChest)
        btnMicCheck = findViewById(R.id.btnMicCheck)
        btnStart = findViewById(R.id.btnStart)
        btnStop = findViewById(R.id.btnStop)
        btnDiscard = findViewById(R.id.btnDiscard)
        btnExport = findViewById(R.id.btnExport)
        checkWell = findViewById(R.id.checkWell)
        textExamStep = findViewById(R.id.textExamStep)
        btnExam = findViewById(R.id.btnExam)
        btnExamBack = findViewById(R.id.btnExamBack)
        btnExamEnd = findViewById(R.id.btnExamEnd)
        prefs = getSharedPreferences("egophone", MODE_PRIVATE)

        spinPosition.adapter = adapter(Protocol.positions)
        spinSide.adapter = adapter(Protocol.sides)
        spinRoom.adapter = adapter(Protocol.rooms)
        spinTask.adapter = adapter(Protocol.tasks.map { it.label })
        spinSource.adapter = adapter(Protocol.sources.map { it.first })
        loadPrefs()

        spinTask.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                val t = Protocol.tasks[pos]
                textInstruction.text = t.instruction
                editDuration.setText(t.seconds.toString())
            }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }

        btnMicCheck.setOnClickListener { toggleMicCheck() }
        btnStart.setOnClickListener { startManual() }
        btnStop.setOnClickListener { earlyStop = true; finishRecording() }
        btnDiscard.setOnClickListener { discardLast() }
        btnExport.setOnClickListener { exportAll() }
        btnExam.setOnClickListener { onExamButton() }
        btnExamBack.setOnClickListener { if (examIndex > 0) { examIndex -= 1; showExamStep() } }
        btnExamEnd.setOnClickListener { endExam("Daily exam ended early at step ${examIndex + 1}.") }
        radioChest.setOnCheckedChangeListener { _, _ -> savePrefs() }

        textDevice.text = deviceInfo()
        updateStatus("Sessions saved: ${store.list().size}")
        setMode(Mode.IDLE)
        ensureMicPermission()
    }

    // ---------- Saved settings ----------
    // The phone-specific choices (audio source, which channel is the chest mic) are found once
    // with Mic check and then remembered, so a daily exam needs no setup.

    private fun loadPrefs() {
        editParticipant.setText(prefs.getString("participant", "p01"))
        // Default source: UNPROCESSED if the phone supports it, otherwise CAMCORDER
        // (CAMCORDER gave two separate mics on the Galaxy S10 5G).
        val defaultSource = if (SessionStore.unprocessedSupported(audioManager)) 0 else 2
        spinSource.setSelection(prefs.getInt("source", defaultSource))
        radioChest.check(if (prefs.getInt("chest", 0) == 1) R.id.radioCh1 else R.id.radioCh0)
        spinRoom.setSelection(prefs.getInt("room", 0))
    }

    private fun savePrefs() {
        prefs.edit()
            .putString("participant", editParticipant.text.toString())
            .putInt("source", spinSource.selectedItemPosition)
            .putInt("chest", chestChannel())
            .putInt("room", spinRoom.selectedItemPosition)
            .apply()
    }

    // ---------- Daily exam ----------

    private fun onExamButton() {
        if (examId == null) {
            examId = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            examIndex = 0
            showExamStep()
            setMode(Mode.IDLE)
            return
        }
        val st = Protocol.dailyExam[examIndex]
        val task = Protocol.task(st.task)
        // Show the step in the manual fields too, so the screen always says what is being recorded.
        spinPosition.setSelection(Protocol.positions.indexOf(st.position))
        spinSide.setSelection(Protocol.sides.indexOf(st.side))
        spinTask.setSelection(Protocol.tasks.indexOf(task))
        startCountdown(Spec(st.position, st.side, task, st.seconds, examIndex))
    }

    private fun showExamStep() {
        val n = Protocol.dailyExam.size
        val st = Protocol.dailyExam[examIndex]
        val task = Protocol.task(st.task)
        textExamStep.text = "Step ${examIndex + 1}/$n: ${st.position} ${st.side} - ${task.label} (${st.seconds} s)\n${task.instruction}"
        btnExam.text = "Record step ${examIndex + 1}/$n"
    }

    private fun endExam(message: String) {
        examId = null
        examIndex = 0
        lastExamStep = null
        btnExam.text = "Start daily exam"
        textExamStep.text = message
        setMode(Mode.IDLE)
    }

    override fun onStop() {
        super.onStop()
        // Do not keep recording in the background; a half-finished session is discarded.
        if (mode == Mode.MIC_CHECK) toggleMicCheck()
        if (mode == Mode.COUNTDOWN || mode == Mode.RECORDING) {
            main.removeCallbacksAndMessages(null)
            if (mode == Mode.RECORDING) { recorder.stop(); sensors?.stop() }
            currentDir?.deleteRecursively()
            currentDir = null
            setMode(Mode.IDLE)
            updateStatus("Recording interrupted (app left the screen) and discarded.")
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        tone?.release()
    }

    // ---------- UI helpers ----------

    private fun adapter(items: List<String>) =
        ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, items)

    private fun updateStatus(s: String) { textStatus.text = s }

    private fun chestChannel() = if (radioChest.checkedRadioButtonId == R.id.radioCh1) 1 else 0

    private fun selectedSource() = Protocol.sources[spinSource.selectedItemPosition]

    private fun setMode(m: Mode) {
        mode = m
        val busy = m == Mode.COUNTDOWN || m == Mode.RECORDING
        btnStart.isEnabled = m == Mode.IDLE
        btnStop.isEnabled = m == Mode.RECORDING
        btnMicCheck.isEnabled = !busy
        btnDiscard.isEnabled = m == Mode.IDLE
        btnExport.isEnabled = m == Mode.IDLE
        btnExam.isEnabled = m == Mode.IDLE
        btnExamBack.isEnabled = m == Mode.IDLE && examId != null
        btnExamEnd.isEnabled = m == Mode.IDLE && examId != null
        btnMicCheck.text = if (m == Mode.MIC_CHECK) "Mic check: stop" else "Mic check: start"
        if (busy) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (m == Mode.IDLE) textCountdown.text = "Ready"
    }

    private val levelListener = AudioRecorder.LevelListener { db ->
        runOnUiThread {
            val l0 = db.getOrElse(0) { -120f }
            textLevel0.text = "ch0: %.1f dBFS".format(l0)
            bar0.progress = ((l0 + 90f) / 90f * 100f).roundToInt().coerceIn(0, 100)
            if (db.size > 1) {
                textLevel1.text = "ch1: %.1f dBFS".format(db[1])
                bar1.progress = ((db[1] + 90f) / 90f * 100f).roundToInt().coerceIn(0, 100)
            } else {
                textLevel1.text = "ch1: (mono - this source gives only one channel)"
                bar1.progress = 0
            }
        }
    }

    // ---------- Permissions ----------

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 1) {
            val ok = grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED
            updateStatus(if (ok) "Microphone permission granted. Tap Mic check or Start." else "Microphone permission is required to record.")
        }
    }

    private fun ensureMicPermission(): Boolean {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) return true
        ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.RECORD_AUDIO), 1)
        return false
    }

    // ---------- Mic check ----------

    private fun toggleMicCheck() {
        if (mode == Mode.MIC_CHECK) {
            recorder.stop()
            setMode(Mode.IDLE)
            return
        }
        if (!ensureMicPermission()) return
        val err = recorder.start(selectedSource().second, Protocol.SAMPLE_RATE, true, null, levelListener)
        if (err != null) { updateStatus("Mic check failed: $err"); return }
        setMode(Mode.MIC_CHECK)
        updateStatus("Mic check running with ${selectedSource().first}")
    }

    // ---------- Recording ----------

    /** Manual recording: take position, side, task and duration from the fields. */
    private fun startManual() {
        val seconds = editDuration.text.toString().toIntOrNull()
        if (seconds == null || seconds !in 2..600) { updateStatus("Duration must be 2-600 s"); return }
        startCountdown(Spec(
            Protocol.positions[spinPosition.selectedItemPosition],
            Protocol.sides[spinSide.selectedItemPosition],
            Protocol.tasks[spinTask.selectedItemPosition],
            seconds, null))
    }

    private fun startCountdown(s: Spec) {
        if (!ensureMicPermission()) return
        if (mode == Mode.MIC_CHECK) toggleMicCheck()
        savePrefs()
        spec = s
        textInstruction.text = s.task.instruction
        val seconds = s.seconds
        earlyStop = false
        setMode(Mode.COUNTDOWN)
        var left = Protocol.COUNTDOWN_S
        val tick = object : Runnable {
            override fun run() {
                if (mode != Mode.COUNTDOWN) return
                if (left > 0) {
                    textCountdown.text = left.toString()
                    left -= 1
                    main.postDelayed(this, 1000)
                } else {
                    beginRecording(seconds)
                }
            }
        }
        main.post(tick)
    }

    private fun beginRecording(seconds: Int) {
        val sp = spec ?: return
        val task = sp.task
        val dir = store.newSessionDir(editParticipant.text.toString(), sp.position, sp.side, task.key)
        val err = recorder.start(selectedSource().second, Protocol.SAMPLE_RATE, true, File(dir, "audio.wav"), levelListener)
        if (err != null) {
            dir.deleteRecursively()
            setMode(Mode.IDLE)
            updateStatus("Could not start audio: $err")
            return
        }
        sensors = SensorLogger(sensorManager).also { it.start(dir, task.classId) }
        currentDir = dir
        recordStartWallMs = System.currentTimeMillis()
        setMode(Mode.RECORDING)
        main.postDelayed({ tone?.startTone(ToneGenerator.TONE_PROP_BEEP, 150) }, Protocol.BEEP_DELAY_MS)
        var left = seconds
        val tick = object : Runnable {
            override fun run() {
                if (mode != Mode.RECORDING) return
                if (left > 0) {
                    textCountdown.text = "● $left s"
                    left -= 1
                    main.postDelayed(this, 1000)
                } else {
                    finishRecording()
                }
            }
        }
        main.post(tick)
    }

    private fun finishRecording() {
        if (mode != Mode.RECORDING) return
        main.removeCallbacksAndMessages(null)
        val res = recorder.stop()
        val rates = sensors?.stop() ?: emptyMap()
        sensors = null
        tone?.startTone(ToneGenerator.TONE_PROP_ACK, 200)
        val dir = currentDir ?: return
        val sp = spec ?: return
        val task = sp.task
        val meta = JSONObject().apply {
            put("participant", editParticipant.text.toString())
            put("position", sp.position)
            put("side", sp.side)
            put("task", task.key)
            put("class_id", task.classId)
            put("room", Protocol.rooms[spinRoom.selectedItemPosition])
            put("planned_duration_s", sp.seconds)
            // "usual" days build the personal baseline; "unwell" days are compared against it.
            put("condition", if (checkWell.isChecked) "usual" else "unwell")
            put("exam_id", if (sp.examStep != null) examId ?: "" else "")
            put("exam_step", sp.examStep ?: -1)
            put("early_stop", earlyStop)
            put("start_wall_ms", recordStartWallMs)
            put("sample_rate", res?.sampleRate ?: Protocol.SAMPLE_RATE)
            put("channels", res?.channels ?: 0)
            put("frames", res?.frames ?: 0)
            put("chest_channel", chestChannel())
            put("audio_source", selectedSource().first)
            put("unprocessed_supported", SessionStore.unprocessedSupported(audioManager))
            put("audio_start_elapsed_ns", res?.startElapsedNs ?: 0)
            put("audio_ts_frame", res?.tsFramePosition ?: -1)
            put("audio_ts_boottime_ns", res?.tsNanoTime ?: -1)
            put("beep_delay_ms", Protocol.BEEP_DELAY_MS)
            put("trim_start_s", Protocol.TRIM_START_S)
            put("sensor_rates_hz", JSONObject(rates.mapValues { (it.value * 10).roundToInt() / 10.0 }))
            put("device", "${Build.MANUFACTURER} ${Build.MODEL}")
            put("android_sdk", Build.VERSION.SDK_INT)
            put("microphones", SessionStore.microphones(audioManager))
            put("app_version", "0.2.0")
            res?.error?.let { put("audio_error", it) }
        }
        store.writeMeta(dir, meta)
        lastDir = dir
        currentDir = null
        lastExamStep = sp.examStep
        spec = null
        setMode(Mode.IDLE)
        // Guided exam: move on to the next step, or finish.
        if (sp.examStep != null && examId != null) {
            examIndex = sp.examStep + 1
            if (examIndex >= Protocol.dailyExam.size) endExam("Daily exam done: ${Protocol.dailyExam.size} recordings saved. Export when convenient.")
            else showExamStep()
        }
        val rateText = rates.entries.joinToString { "${it.key} ${it.value.roundToInt()} Hz" }
        updateStatus("Saved ${dir.name}\nchannels=${res?.channels}, ${(res?.frames ?: 0) / Protocol.SAMPLE_RATE.toDouble()} s" +
            (if (rateText.isNotEmpty()) "\nIMU: $rateText" else "") +
            (res?.error?.let { "\nAudio error: $it" } ?: "") +
            "\nSessions saved: ${store.list().size}")
    }

    private fun discardLast() {
        val d = lastDir
        if (d == null) { updateStatus("Nothing to discard in this run."); return }
        d.deleteRecursively()
        lastDir = null
        // In a guided exam, discarding the last step means "redo it".
        val step = lastExamStep
        if (step != null && examId != null) { examIndex = step; showExamStep() }
        lastExamStep = null
        updateStatus("Discarded ${d.name}\nSessions saved: ${store.list().size}")
    }

    private fun exportAll() {
        if (store.list().isEmpty()) { updateStatus("No sessions yet."); return }
        btnExport.isEnabled = false
        updateStatus("Zipping sessions...")
        // Zip on a background thread so the UI does not freeze with many sessions.
        Thread {
            val zip = try { store.exportAll() } catch (e: Exception) { null }
            runOnUiThread {
                btnExport.isEnabled = mode == Mode.IDLE
                if (zip == null) { updateStatus("Export failed."); return@runOnUiThread }
                val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", zip)
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "application/zip"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                startActivity(Intent.createChooser(send, "Export sessions"))
                Toast.makeText(this, "Exported ${zip.name}", Toast.LENGTH_SHORT).show()
                updateStatus("Exported ${zip.name}")
            }
        }.start()
    }

    private fun deviceInfo(): String = buildString {
        appendLine("${Build.MANUFACTURER} ${Build.MODEL}, Android SDK ${Build.VERSION.SDK_INT}")
        appendLine("UNPROCESSED source supported: ${SessionStore.unprocessedSupported(audioManager)}")
        appendLine("Native sample rate: ${audioManager.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)}")
        val mics = SessionStore.microphones(audioManager)
        appendLine("Microphones (${mics.length()}):")
        for (i in 0 until mics.length()) appendLine("  ${mics.getJSONObject(i)}")
        append(SensorLogger.describe(sensorManager))
        appendLine("Sessions folder: ${store.root.absolutePath}")
    }
}
