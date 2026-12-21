package kr.ac.postech.egophone

import android.Manifest
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.view.View
import android.view.WindowManager
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.ProgressBar
import android.widget.Spinner
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.acos
import kotlin.math.roundToInt

/**
 * The guided check, from "Start" to the result on one screen:
 *
 *   SETUP -> record "ee" with the bottom edge on the chest (normal)
 *         -> the phone notices by itself that it was turned upside down
 *         -> record "ee" with the top edge on the chest (flipped)
 *         -> analyse both on the phone, compare with the personal baseline -> DONE
 *
 * Each recording is checked right away (long enough? loud enough? not distorted?) and
 * repeated if needed. Both recordings are saved as normal session folders, so the Python
 * pipeline can analyse exactly the same data.
 */
class FlipCheckActivity : AppCompatActivity(), SensorEventListener {

    private enum class St { SETUP, COUNT_N, REC_N, CHECK_N, RETRY_N, TURN, COUNT_F, REC_F, CHECK_F, RETRY_F, DONE }

    private lateinit var prefs: SharedPreferences
    private lateinit var sensorManager: SensorManager
    private lateinit var audioManager: AudioManager
    private lateinit var store: SessionStore
    private lateinit var history: HistoryStore
    private val recorder = AudioRecorder()
    private var imu: SensorLogger? = null
    private val main = Handler(Looper.getMainLooper())
    private var tone: ToneGenerator? = null

    // spoken guide: in self mode the screen is hard to see while the phone is on the chest
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var afterSpeech: Runnable? = null
    private val speechTimeout = Runnable { runAfterSpeech() }

    // flip detection from the rotation sensor
    private var rotationSensor: Sensor? = null
    private val rot = FloatArray(9)
    private val lastY = FloatArray(3)          // where the phone's long axis (bottom -> top) points, world frame
    private var haveQ = false
    private var refY: FloatArray? = null       // long axis during the normal recording
    private var recStartY: FloatArray? = null  // long axis when the current recording started
    private var movedDeg = 0f                  // largest change of direction during the current recording
    private var movedMax = 0f                  // ... over both recordings of this check
    private var steadySince = 0L
    private var alignErr = 180                 // degrees away from the exact flip

    private companion object {
        const val ALIGN_TOL_DEG = 12f      // "exactly flipped" means within this angle of the opposite direction
        const val ALIGN_FULL_DEG = 30f     // error shown at the edge of the bubble level
        const val MOVED_WARN_DEG = 10f     // moving more than this during a recording is reported
    }

    private var st = St.SETUP
    private var child = false
    private var profile = "self"
    private var bottomCh = 0
    private var source = Protocol.sources[2]
    private var seconds = Protocol.FLIP_SECONDS_ADULT
    private var flipId = ""
    private var currentDir: File? = null       // last recording, not yet accepted
    private var dirN: File? = null
    private var dirF: File? = null
    private var clipN: ClipResult? = null
    private var clipF: ClipResult? = null
    private var pendingClip: ClipResult? = null
    private var issueText = ""
    private var startWallN = 0L
    private var recordStartWallMs = 0L

    private lateinit var textStepLabel: TextView
    private lateinit var progressSteps: ProgressBar
    private lateinit var guide: GuideView
    private lateinit var textTitle: TextView
    private lateinit var textBody: TextView
    private lateinit var panelSetup: View
    private lateinit var spinSite: Spinner
    private lateinit var body: BodyView
    private lateinit var textSiteName: TextView
    private lateinit var textSiteHint: TextView
    private lateinit var checkUsual: CheckBox
    private lateinit var spinTest: Spinner
    private lateinit var panelLive: View
    private lateinit var textCountdown: TextView
    private lateinit var progressTime: ProgressBar
    private lateinit var textLevel: TextView
    private lateinit var barLevel: ProgressBar
    private lateinit var panelTurn: View
    private lateinit var textAngle: TextView
    private lateinit var barAngle: ProgressBar
    private lateinit var align: AlignView
    private lateinit var panelResult: View
    private lateinit var textDot: TextView
    private lateinit var textVerdict: TextView
    private lateinit var textExplain: TextView
    private lateinit var trend: TrendView
    private lateinit var textNumbers: TextView
    private lateinit var textNotes: TextView
    private lateinit var btnPrimary: Button
    private lateinit var btnSecondary: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_flip)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        prefs = getSharedPreferences("egophone", MODE_PRIVATE)
        audioManager = getSystemService(AUDIO_SERVICE) as AudioManager
        sensorManager = getSystemService(SENSOR_SERVICE) as SensorManager
        store = SessionStore(this)
        history = HistoryStore(this)
        tone = try { ToneGenerator(AudioManager.STREAM_MUSIC, 80) } catch (e: Exception) { null }

        // Settings found once with Mic check in the research recorder: audio source and bottom-mic channel.
        profile = prefs.getString("profile", "self") ?: "self"
        child = profile == "child"
        seconds = if (child) Protocol.FLIP_SECONDS_CHILD else Protocol.FLIP_SECONDS_ADULT
        bottomCh = prefs.getInt("chest", 0)
        val defaultSource = if (SessionStore.unprocessedSupported(audioManager)) 0 else 2
        source = Protocol.sources[prefs.getInt("source", defaultSource).coerceIn(0, Protocol.sources.size - 1)]

        textStepLabel = findViewById(R.id.textStepLabel)
        progressSteps = findViewById(R.id.progressSteps)
        guide = findViewById(R.id.guide)
        textTitle = findViewById(R.id.textTitle)
        textBody = findViewById(R.id.textBody)
        panelSetup = findViewById(R.id.panelSetup)
        spinSite = findViewById(R.id.spinSite)
        body = findViewById(R.id.body)
        textSiteName = findViewById(R.id.textSiteName)
        textSiteHint = findViewById(R.id.textSiteHint)
        checkUsual = findViewById(R.id.checkUsual)
        spinTest = findViewById(R.id.spinTest)
        panelLive = findViewById(R.id.panelLive)
        textCountdown = findViewById(R.id.textCountdown)
        progressTime = findViewById(R.id.progressTime)
        textLevel = findViewById(R.id.textLevel)
        barLevel = findViewById(R.id.barLevel)
        panelTurn = findViewById(R.id.panelTurn)
        textAngle = findViewById(R.id.textAngle)
        barAngle = findViewById(R.id.barAngle)
        align = findViewById(R.id.align)
        align.tolerance = ALIGN_TOL_DEG / ALIGN_FULL_DEG
        panelResult = findViewById(R.id.panelResult)
        textDot = findViewById(R.id.textDot)
        textVerdict = findViewById(R.id.textVerdict)
        textExplain = findViewById(R.id.textExplain)
        trend = findViewById(R.id.trend)
        textNumbers = findViewById(R.id.textNumbers)
        textNotes = findViewById(R.id.textNotes)
        btnPrimary = findViewById(R.id.btnPrimary)
        btnSecondary = findViewById(R.id.btnSecondary)

        spinSite.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item,
            resources.getStringArray(R.array.site_labels))
        // The body picture is how the place is chosen. A person checking themselves sees it as in a
        // mirror; a caregiver sees the child from the front.
        body.mirrored = !child
        body.showBack = child                    // a caregiver can also reach the child's back
        body.frontLabel = getString(R.string.body_front)
        body.backLabel = getString(R.string.body_back)
        body.leftLabel = getString(R.string.side_left)
        body.rightLabel = getString(R.string.side_right)
        body.selected = prefs.getInt("fc_site", 0).let { if (it in 0 until body.siteCount) it else 0 }
        body.onSelect = { i -> showSite(i) }
        showSite(body.selected)
        spinTest.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item,
            resources.getStringArray(R.array.test_labels))
        checkUsual.setText(if (child) R.string.check_usual_child else R.string.check_usual_self)
        findViewById<TextView>(R.id.textAdvanced).setOnClickListener {
            spinTest.visibility = if (spinTest.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        }
        guide.chestLabel = getString(R.string.guide_chest)
        guide.skinLabel = getString(R.string.guide_skin)
        guide.airLabel = getString(R.string.guide_air)
        guide.bottomLabel = getString(R.string.edge_bottom)
        guide.topLabel = getString(R.string.edge_top)

        btnPrimary.setOnClickListener { onPrimary() }
        btnSecondary.setOnClickListener { onSecondary() }
        findViewById<Button>(R.id.btnCancel).setOnClickListener { cancel() }

        rotationSensor = sensorManager.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
            ?: sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
        tts = TextToSpeech(this) { status ->
            ttsReady = status == TextToSpeech.SUCCESS
            if (ttsReady) tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {}
                override fun onDone(utteranceId: String?) { main.post { runAfterSpeech() } }
                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) { main.post { runAfterSpeech() } }
            })
        }
        render()
        ensureMicPermission()
    }

    override fun onResume() {
        super.onResume()
        rotationSensor?.let { sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
    }

    override fun onPause() {
        super.onPause()
        sensorManager.unregisterListener(this)
        // Leaving the screen in the middle of a check ends that check; nothing half-done is kept.
        if (st != St.SETUP && st != St.DONE) resetToSetup()
    }

    override fun onDestroy() {
        super.onDestroy()
        tone?.release()
        tts?.shutdown()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        cancel()
    }

    // ---------- buttons ----------

    private fun onPrimary() {
        when (st) {
            St.SETUP -> begin()
            St.RETRY_N -> startStep(false)
            St.TURN, St.RETRY_F -> startStep(true)
            St.DONE -> finish()
            else -> {}
        }
    }

    private fun onSecondary() {
        when (st) {
            St.RETRY_N -> pendingClip?.let { accept(false, it) }
            St.RETRY_F -> pendingClip?.let { accept(true, it) }
            St.DONE -> resetToSetup()
            else -> {}
        }
    }

    private fun cancel() {
        if (st != St.DONE) resetToSetup()
        finish()
    }

    /** Stop whatever is running, delete unfinished recordings, and show the first screen again. */
    private fun resetToSetup() {
        main.removeCallbacksAndMessages(null)
        afterSpeech = null
        tts?.stop()
        if (recorder.isRunning) { recorder.stop(); imu?.stop(); imu = null }
        if (st != St.DONE) {
            currentDir?.deleteRecursively()
            dirN?.deleteRecursively()
            dirF?.deleteRecursively()
        }
        currentDir = null; dirN = null; dirF = null; clipN = null; clipF = null; pendingClip = null; refY = null
        st = St.SETUP
        render()
    }

    private fun ensureMicPermission(): Boolean {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) return true
        ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.RECORD_AUDIO), 1)
        return false
    }

    // ---------- the check ----------

    private fun begin() {
        if (!ensureMicPermission()) { textBody.setText(R.string.need_mic); return }
        prefs.edit().putInt("fc_site", siteIndex()).apply()
        flipId = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        movedMax = 0f
        startStep(false)
    }

    /** Speak the instruction, count down, then record. [flipped] = second recording. */
    private fun startStep(flipped: Boolean) {
        currentDir?.deleteRecursively()         // a recording that was not accepted is replaced
        currentDir = null
        pendingClip = null
        st = if (flipped) St.COUNT_F else St.COUNT_N
        textCountdown.text = ""
        progressTime.progress = 0
        render()
        val line = if (flipped) getString(R.string.tts_f) else if (child) getString(R.string.tts_n_child, place()) else getString(R.string.tts_n_self)
        sayThen(line) { countdown(flipped) }
    }

    private fun countdown(flipped: Boolean) {
        var left = Protocol.COUNTDOWN_S
        val tick = object : Runnable {
            override fun run() {
                if (st != St.COUNT_N && st != St.COUNT_F) return
                if (left > 0) {
                    textCountdown.text = left.toString()
                    left -= 1
                    main.postDelayed(this, 1000)
                } else {
                    record(flipped)
                }
            }
        }
        main.post(tick)
    }

    private fun record(flipped: Boolean) {
        val site = Protocol.flipSites[siteIndex()]
        val dir = store.newSessionDir("$profile-${if (flipped) "F" else "N"}", site.first, site.second, "ee")
        val err = recorder.start(source.second, Protocol.SAMPLE_RATE, true, File(dir, "audio.wav"), levelListener(flipped))
        if (err != null) {
            dir.deleteRecursively()
            resetToSetup()
            textBody.text = getString(R.string.err_audio, err)
            return
        }
        imu = SensorLogger(sensorManager).also { it.start(dir, Protocol.task("ee").classId) }
        currentDir = dir
        recStartY = null; movedDeg = 0f
        recordStartWallMs = System.currentTimeMillis()
        if (!flipped) startWallN = recordStartWallMs
        st = if (flipped) St.REC_F else St.REC_N
        render()
        main.postDelayed({ tone?.startTone(ToneGenerator.TONE_PROP_BEEP, 150) }, Protocol.BEEP_DELAY_MS)
        val total = seconds * 10                 // progress in tenths of a second
        var t = 0
        val tick = object : Runnable {
            override fun run() {
                if (st != St.REC_N && st != St.REC_F) return
                if (t < total) {
                    progressTime.progress = t * 100 / total
                    textCountdown.text = ((total - t + 9) / 10).toString()
                    t += 1
                    main.postDelayed(this, 100)
                } else {
                    finishRecording(flipped)
                }
            }
        }
        main.post(tick)
    }

    private fun levelListener(flipped: Boolean) = AudioRecorder.LevelListener { db ->
        // show the level of the mic that is in the air: that is the voice itself
        val airCh = if (flipped) bottomCh else 1 - bottomCh
        val level = db.getOrElse(airCh) { -120f }
        runOnUiThread {
            barLevel.progress = ((level + 70f) / 60f * 100f).roundToInt().coerceIn(0, 100)
            textLevel.setText(if (level > -45f) R.string.level_good else R.string.level_low)
        }
    }

    private fun finishRecording(flipped: Boolean) {
        val res = recorder.stop()
        val rates = imu?.stop() ?: emptyMap()
        imu = null
        tone?.startTone(ToneGenerator.TONE_PROP_ACK, 200)
        val dir = currentDir ?: return
        if (!flipped) refY = if (haveQ) lastY.clone() else null
        movedMax = maxOf(movedMax, movedDeg)
        writeMeta(dir, flipped, res, rates)
        st = if (flipped) St.CHECK_F else St.CHECK_N
        render()
        // Analysis takes a moment, so it runs off the main thread.
        Thread {
            val clip = try { FlipAnalyzer.analyseFile(File(dir, "audio.wav"), bottomCh, flipped) } catch (e: Exception) { null }
            runOnUiThread { onClip(flipped, dir, clip) }
        }.start()
    }

    /** Quality gate: repeat the recording when it cannot be trusted. */
    private fun onClip(flipped: Boolean, dir: File, clip: ClipResult?) {
        if (isFinishing || currentDir != dir) return
        if (st != St.CHECK_N && st != St.CHECK_F) return
        val blocking = FlipAnalyzer.issues(clip, child).filter { it != FlipAnalyzer.Issue.MICS_DISAGREE }
        if (blocking.isNotEmpty()) {
            pendingClip = clip
            issueText = getString(when (blocking[0]) {
                FlipAnalyzer.Issue.TOO_QUIET -> R.string.issue_quiet
                FlipAnalyzer.Issue.CLIPPED -> R.string.issue_clipped
                else -> R.string.issue_short
            })
            st = if (flipped) St.RETRY_F else St.RETRY_N
            render()
            say(issueText)
            return
        }
        accept(flipped, clip ?: return)
    }

    private fun accept(flipped: Boolean, clip: ClipResult) {
        pendingClip = null
        if (!flipped) {
            clipN = clip; dirN = currentDir; currentDir = null
            steadySince = 0L; alignErr = 180
            st = St.TURN
            render()
            say(getString(R.string.tts_turn))
        } else {
            clipF = clip; dirF = currentDir; currentDir = null
            finishCheck()
        }
    }

    private fun condition(): String {
        val test = Protocol.testConditions[spinTest.selectedItemPosition.coerceIn(0, Protocol.testConditions.size - 1)]
        return if (test.isNotEmpty()) test else if (checkUsual.isChecked) "usual" else "unwell"
    }

    /** Combine the two recordings, compare with the baseline, save, and show the result. */
    private fun finishCheck() {
        val n = clipN ?: return
        val f = clipF ?: return
        val r = FlipAnalyzer.combine(n, f, child)
        val site = Protocol.flipSites[siteIndex()].let { "${it.first}_${it.second}" }
        val entry = Entry(flipId, startWallN, profile, site, condition(), r.index, r.indexNaive, r.indexMismatch, "app")
        val all = history.add(entry)
        val v = Baseline.judge(all, entry)
        dirF?.let { d -> addResultToMeta(d, r, v) }
        st = St.DONE
        render()

        textDot.setTextColor(VerdictUi.color(v.state))
        textVerdict.setText(VerdictUi.title(v.state))
        textExplain.text = when (v.state) {
            Baseline.State.USUAL -> getString(R.string.explain_usual)
            Baseline.State.DIFFERENT -> getString(R.string.explain_different)
            Baseline.State.BUILDING ->
                if (entry.usual) getString(R.string.explain_building, minOf(v.n + 1, Baseline.MIN_CHECKS), Baseline.MIN_CHECKS)
                else getString(R.string.explain_not_usual)
        }
        val numbers = if (v.state == Baseline.State.BUILDING) getString(R.string.numbers_building, r.index)
        else getString(R.string.numbers, r.index, v.mean, v.limit)
        textNumbers.text = numbers + "\n" + getString(R.string.numbers_k, r.indexMismatch)
        val notes = ArrayList<String>()
        if (v.mismatchUnusual) notes.add(getString(R.string.note_k_odd))
        if (movedMax > MOVED_WARN_DEG) notes.add(getString(R.string.note_moved, movedMax.roundToInt()))
        if (refY != null && alignErr > ALIGN_TOL_DEG) notes.add(getString(R.string.note_align, alignErr))
        val disagree = FlipAnalyzer.Issue.MICS_DISAGREE
        if (disagree in FlipAnalyzer.issues(n, child) || disagree in FlipAnalyzer.issues(f, child)) notes.add(getString(R.string.note_coherence))
        notes.add(getString(R.string.disclaimer))
        textNotes.text = notes.joinToString("\n\n")
        trend.show(all.filter { it.profile == profile && it.site == site }, v.mean, v.limit, entry.id)
        say(getString(VerdictUi.title(v.state)))
    }

    // ---------- flip detection ----------

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    /** Angle in degrees between two unit vectors. */
    private fun angleDeg(a: FloatArray, b: FloatArray): Float {
        val dot = (a[0] * b[0] + a[1] * b[1] + a[2] * b[2]).toDouble()
        return Math.toDegrees(acos(dot.coerceIn(-1.0, 1.0))).toFloat()
    }

    /**
     * Flip guidance. The rotation sensor tells where the phone's long axis (bottom edge ->
     * top edge) points. An exact flip means: the axis now points exactly the opposite way to
     * the first recording, so the top mic sits where the bottom mic was and nothing else changed.
     *
     *  - alignErr: angle between the current axis and that target direction.
     *  - The error is also split into two sideways components to move the dot of the bubble level.
     *  - Within ALIGN_TOL_DEG for 0.8 s -> the second recording starts by itself.
     *  - During a recording, the largest change of direction is kept as "moved".
     */
    override fun onSensorChanged(event: SensorEvent) {
        val v = event.values
        SensorManager.getRotationMatrixFromVector(rot, if (v.size > 4) v.copyOf(4) else v)
        lastY[0] = rot[1]; lastY[1] = rot[4]; lastY[2] = rot[7]   // second column = device y axis in the world
        haveQ = true
        if (st == St.REC_N || st == St.REC_F) {
            val start = recStartY
            if (start == null) recStartY = lastY.clone() else movedDeg = maxOf(movedDeg, angleDeg(start, lastY))
            return
        }
        if (st != St.TURN) return
        val ref = refY ?: return
        val t = floatArrayOf(-ref[0], -ref[1], -ref[2])           // target direction
        alignErr = angleDeg(t, lastY).roundToInt()
        // two directions at right angles to the target: "sideways" (u) and "up/down" (w)
        var ux = t[1]; var uy = -t[0]; var uz = 0f                 // u = t x up, with up = (0, 0, 1)
        var un = Math.sqrt((ux * ux + uy * uy).toDouble()).toFloat()
        if (un < 0.2f) { ux = 0f; uy = t[2]; uz = -t[1]; un = Math.sqrt((uy * uy + uz * uz).toDouble()).toFloat() }  // phone held vertically: use up = (1, 0, 0)
        ux /= un; uy /= un; uz /= un
        // w = u x t, so that pointing the phone too far up moves the dot up
        val wx = uy * t[2] - uz * t[1]; val wy = uz * t[0] - ux * t[2]; val wz = ux * t[1] - uy * t[0]
        val scale = Math.sin(Math.toRadians(ALIGN_FULL_DEG.toDouble())).toFloat()
        val ex = (lastY[0] * ux + lastY[1] * uy + lastY[2] * uz) / scale
        val ey = (lastY[0] * wx + lastY[1] * wy + lastY[2] * wz) / scale
        val near = alignErr < 90
        val ok = alignErr <= ALIGN_TOL_DEG
        align.set(ex, ey, ok, near)
        barAngle.progress = 180 - alignErr
        textAngle.text = if (near) getString(R.string.turn_angle, alignErr) else getString(R.string.turn_far)
        val now = System.currentTimeMillis()
        if (ok) {
            if (steadySince == 0L) steadySince = now
            else if (now - steadySince > 800) {
                steadySince = 0L
                tone?.startTone(ToneGenerator.TONE_PROP_BEEP, 100)
                textAngle.setText(R.string.turn_detected)
                startStep(true)
            }
        } else {
            steadySince = 0L
        }
    }

    // ---------- spoken guide ----------

    private fun say(text: String) {
        afterSpeech = null
        main.removeCallbacks(speechTimeout)
        if (ttsReady) tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "ego")
    }

    /** Speak, then continue. Without a speech engine, or if it stalls, continue anyway. */
    private fun sayThen(text: String, then: () -> Unit) {
        main.removeCallbacks(speechTimeout)
        afterSpeech = Runnable { then() }
        if (ttsReady) {
            tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "ego")
            main.postDelayed(speechTimeout, 8000)
        } else {
            runAfterSpeech()
        }
    }

    private fun runAfterSpeech() {
        val r = afterSpeech ?: return
        afterSpeech = null
        main.removeCallbacks(speechTimeout)
        r.run()
    }

    // ---------- screen ----------

    private fun show(v: View, on: Boolean) { v.visibility = if (on) View.VISIBLE else View.GONE }

    private fun siteIndex() = body.selected.coerceIn(0, body.siteCount - 1)

    /** "chest" or "back", for the instructions. */
    private fun place() = getString(if (siteIndex() >= Protocol.SELF_SITES) R.string.place_back else R.string.place_chest)

    /** Name of the chosen place and how to find it on the body. */
    private fun showSite(i: Int) {
        textSiteName.text = resources.getStringArray(R.array.site_labels)[i]
        val how = resources.getStringArray(R.array.site_hints)[i]
        textSiteHint.text = how + "\n" + getString(if (child) R.string.body_facing else R.string.body_mirror)
    }

    private fun render() {
        val step = when (st) {
            St.SETUP -> 0
            St.COUNT_N, St.REC_N, St.CHECK_N, St.RETRY_N -> 1
            St.TURN -> 2
            St.COUNT_F, St.REC_F, St.CHECK_F, St.RETRY_F -> 3
            St.DONE -> 4
        }
        progressSteps.progress = step
        textStepLabel.text = if (st == St.SETUP || st == St.DONE) ""
        else getString(R.string.step_label_site, if (step <= 1) 1 else 2, 2, resources.getStringArray(R.array.site_labels)[siteIndex()])
        guide.flipped = step == 2 || step == 3
        guide.showTurn = st == St.TURN
        show(guide, st != St.DONE && st != St.SETUP)   // first screen: the body picture; then: how to hold the phone
        show(textTitle, st != St.DONE)
        show(textBody, st != St.DONE)
        show(panelSetup, st == St.SETUP)
        show(panelLive, st == St.COUNT_N || st == St.REC_N || st == St.CHECK_N || st == St.COUNT_F || st == St.REC_F || st == St.CHECK_F)
        show(panelTurn, st == St.TURN)
        show(panelResult, st == St.DONE)

        val bodyN = if (child) R.string.n_body_child else R.string.n_body_self
        val bodyTurn = if (child) getString(R.string.turn_body_child, place()) else getString(R.string.turn_body_self)
        guide.chestLabel = if (siteIndex() >= Protocol.SELF_SITES) getString(R.string.guide_back) else getString(R.string.guide_chest)
        val recTitle = if (child) R.string.rec_title_child else R.string.rec_title_self
        when (st) {
            St.SETUP -> { textTitle.setText(R.string.setup_title); textBody.setText(if (child) R.string.setup_body_child else R.string.setup_body_self) }
            St.COUNT_N -> { textTitle.text = if (child) getString(R.string.n_title_child, place()) else getString(R.string.n_title_self); textBody.setText(bodyN) }
            St.REC_N -> { textTitle.setText(recTitle); textBody.setText(bodyN) }
            St.COUNT_F -> { textTitle.setText(R.string.count_title); textBody.text = bodyTurn }
            St.REC_F -> { textTitle.setText(recTitle); textBody.text = bodyTurn }
            St.CHECK_N, St.CHECK_F -> { textTitle.setText(R.string.analysing); textBody.text = "" }
            St.RETRY_N, St.RETRY_F -> { textTitle.setText(R.string.issue_title); textBody.text = issueText }
            St.TURN -> {
                textTitle.setText(R.string.turn_title)
                textBody.text = bodyTurn
                barAngle.progress = 0
                align.set(0f, 0f, false, false)
                textAngle.text = if (rotationSensor == null || refY == null) getString(R.string.turn_no_sensor) else getString(R.string.turn_far)
            }
            St.DONE -> {}
        }

        val (primary, secondary) = when (st) {
            St.SETUP -> R.string.btn_start to 0
            St.RETRY_N, St.RETRY_F -> R.string.btn_retry to (if (pendingClip != null) R.string.btn_use_anyway else 0)
            St.TURN -> R.string.btn_turned to 0
            St.DONE -> R.string.btn_done to R.string.btn_again
            else -> 0 to 0
        }
        show(btnPrimary, primary != 0)
        if (primary != 0) btnPrimary.setText(primary)
        show(btnSecondary, secondary != 0)
        if (secondary != 0) btnSecondary.setText(secondary)
    }

    // ---------- files ----------

    /** Same meta.json fields as the research recorder, plus the flip-check fields. */
    private fun writeMeta(dir: File, flipped: Boolean, res: AudioRecorder.Result?, rates: Map<String, Double>) {
        val site = Protocol.flipSites[siteIndex()]
        val meta = JSONObject().apply {
            put("participant", "$profile-${if (flipped) "F" else "N"}")
            put("profile", profile)
            put("position", site.first)
            put("side", site.second)
            put("task", "ee")
            put("class_id", Protocol.task("ee").classId)
            put("planned_duration_s", seconds)
            put("condition", condition())
            put("orientation", if (flipped) "flipped" else "normal")
            put("flip_id", flipId)
            put("study_session", flipId)
            put("rep", 1)
            // orientation log, to test later whether alignment and stillness matter for the result
            if (flipped) put("flip_axis_error_deg", alignErr)
            put("moved_deg", Math.round(movedDeg * 10f) / 10.0)
            if (haveQ) put("tilt_deg", Math.round(Math.toDegrees(acos(lastY[2].toDouble().coerceIn(-1.0, 1.0))) * 10.0) / 10.0)
            put("start_wall_ms", recordStartWallMs)
            put("sample_rate", res?.sampleRate ?: Protocol.SAMPLE_RATE)
            put("channels", res?.channels ?: 0)
            put("frames", res?.frames ?: 0)
            put("chest_channel", bottomCh)        // channel of the bottom mic, also when flipped
            put("audio_source", source.first)
            put("audio_start_elapsed_ns", res?.startElapsedNs ?: 0)
            put("beep_delay_ms", Protocol.BEEP_DELAY_MS)
            put("trim_start_s", Protocol.TRIM_START_S)
            put("sensor_rates_hz", JSONObject(rates.mapValues { (it.value * 10).roundToInt() / 10.0 }))
            put("device", "${Build.MANUFACTURER} ${Build.MODEL}")
            put("android_sdk", Build.VERSION.SDK_INT)
            put("app_version", "0.3.0")
            res?.error?.let { put("audio_error", it) }
        }
        store.writeMeta(dir, meta)
    }

    /** Keep the numbers the phone computed next to the audio, so they can be compared with Python. */
    private fun addResultToMeta(dir: File, r: FlipResult, v: Baseline.Verdict) {
        try {
            val f = File(dir, "meta.json")
            val meta = JSONObject(f.readText())
            meta.put("flip_result", JSONObject().apply {
                put("index", r.index)
                put("index_naive", r.indexNaive)
                put("index_mismatch", r.indexMismatch)
                put("body_path_db", JSONArray(r.bodyPath.toList()))
                put("mismatch_db", JSONArray(r.mismatch.toList()))
                put("verdict", v.state.name)
                put("baseline_n", v.n)
            })
            store.writeMeta(dir, meta)
        } catch (e: Exception) {
            // the result is also in history.json; a failed note here does not matter
        }
    }
}
