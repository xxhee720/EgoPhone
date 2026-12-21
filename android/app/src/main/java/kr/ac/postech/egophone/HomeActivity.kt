package kr.ac.postech.egophone

import android.app.AlertDialog
import android.content.Intent
import android.content.SharedPreferences
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Words and colours for a verdict, shared by the home screen and the result screen. */
object VerdictUi {
    const val TEAL = 0xFF1E6F5C.toInt()
    const val CORAL = 0xFFFC5230.toInt()
    const val MUTED = 0xFF6B7785.toInt()

    fun title(s: Baseline.State): Int = when (s) {
        Baseline.State.USUAL -> R.string.verdict_usual
        Baseline.State.DIFFERENT -> R.string.verdict_different
        Baseline.State.BUILDING -> R.string.verdict_building
    }

    fun color(s: Baseline.State): Int = when (s) {
        Baseline.State.USUAL -> TEAL
        Baseline.State.DIFFERENT -> CORAL
        Baseline.State.BUILDING -> MUTED
    }
}

/**
 * The page of one person (chosen on the first screen): the last result, the baseline, the
 * trend, and the button that starts a check. The research recorder from v0.2 is one tap away.
 */
class HomeActivity : AppCompatActivity() {

    private lateinit var prefs: SharedPreferences
    private lateinit var history: HistoryStore
    private lateinit var textProfile: TextView
    private lateinit var textDot: TextView
    private lateinit var textStatusTitle: TextView
    private lateinit var textStatusDetail: TextView
    private lateinit var progressBaseline: ProgressBar
    private lateinit var textBaseline: TextView
    private lateinit var textTrendTitle: TextView
    private lateinit var trend: TrendView
    private lateinit var btnImport: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_home)
        prefs = getSharedPreferences("egophone", MODE_PRIVATE)
        history = HistoryStore(this)

        textProfile = findViewById(R.id.textProfile)
        textDot = findViewById(R.id.textDot)
        textStatusTitle = findViewById(R.id.textStatusTitle)
        textStatusDetail = findViewById(R.id.textStatusDetail)
        progressBaseline = findViewById(R.id.progressBaseline)
        textBaseline = findViewById(R.id.textBaseline)
        textTrendTitle = findViewById(R.id.textTrendTitle)
        trend = findViewById(R.id.trend)
        btnImport = findViewById(R.id.btnImport)
        trend.emptyText = getString(R.string.home_trend_empty)
        progressBaseline.max = Baseline.MIN_CHECKS

        findViewById<Button>(R.id.btnChange).setOnClickListener { finish() }     // back to "who is being checked?"
        findViewById<Button>(R.id.btnStart).setOnClickListener {
            startActivity(Intent(this, FlipCheckActivity::class.java))
        }
        findViewById<Button>(R.id.btnResearch).setOnClickListener {
            startActivity(Intent(this, MainActivity::class.java))
        }
        findViewById<Button>(R.id.btnHow).setOnClickListener {
            AlertDialog.Builder(this).setTitle(R.string.home_how).setMessage(R.string.how_text)
                .setPositiveButton(R.string.ok, null).show()
        }
        btnImport.setOnClickListener { importRecordings() }
        findViewById<TextView>(R.id.textManage).setOnClickListener { manageChecks() }
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    /** Redraw everything from the saved history for the chosen person and site. */
    private fun refresh() {
        val profile = prefs.getString("profile", "self") ?: "self"
        textProfile.setText(if (profile == "child") R.string.profile_child else R.string.profile_self)

        // the back sites exist only in the caregiver mode
        val siteMax = if (profile == "child") Protocol.flipSites.size else Protocol.SELF_SITES
        val siteIdx = prefs.getInt("fc_site", 0).let { if (it in 0 until siteMax) it else 0 }
        val site = Protocol.flipSites[siteIdx].let { "${it.first}_${it.second}" }
        textTrendTitle.text = getString(R.string.home_trend_title, resources.getStringArray(R.array.site_labels)[siteIdx])

        val all = history.load()
        val mine = all.filter { it.profile == profile && it.site == site }
        val usualCount = mine.count { it.usual }
        progressBaseline.progress = minOf(usualCount, Baseline.MIN_CHECKS)
        textBaseline.text = if (usualCount >= Baseline.MIN_CHECKS) getString(R.string.home_baseline_ready, usualCount)
        else getString(R.string.home_baseline_progress, usualCount, Baseline.MIN_CHECKS)

        val last = mine.lastOrNull()
        if (last == null) {
            textDot.setTextColor(VerdictUi.MUTED)
            textStatusTitle.setText(R.string.home_last_none)
            textStatusDetail.setText(R.string.home_last_none_sub)
            trend.show(emptyList(), Double.NaN, Double.NaN, null)
            return
        }
        val v = Baseline.judge(all, last)
        textDot.setTextColor(VerdictUi.color(v.state))
        textStatusTitle.setText(VerdictUi.title(v.state))
        val time = SimpleDateFormat("M/d HH:mm", Locale.getDefault()).format(Date(last.wallMs))
        val numbers = if (v.state == Baseline.State.BUILDING) getString(R.string.numbers_building, last.index)
        else getString(R.string.numbers, last.index, v.mean, v.limit)
        textStatusDetail.text = "$time\n$numbers"
        trend.show(mine, v.mean, v.limit, last.id)
    }

    /** Delete the last check, or start this person's baseline again (after asking). */
    private fun manageChecks() {
        val profile = prefs.getString("profile", "self") ?: "self"
        val siteMax = if (profile == "child") Protocol.flipSites.size else Protocol.SELF_SITES
        val siteIdx = prefs.getInt("fc_site", 0).let { if (it in 0 until siteMax) it else 0 }
        val site = Protocol.flipSites[siteIdx].let { "${it.first}_${it.second}" }
        val items = arrayOf(getString(R.string.manage_delete_last), getString(R.string.manage_reset))
        AlertDialog.Builder(this).setTitle(R.string.home_manage).setItems(items) { _, which ->
            if (which == 0) {
                if (history.removeLast(profile, site)) Toast.makeText(this, R.string.deleted_last, Toast.LENGTH_SHORT).show()
                refresh()
            } else {
                val n = history.load().count { it.profile == profile }
                AlertDialog.Builder(this).setTitle(R.string.manage_reset)
                    .setMessage(getString(R.string.reset_confirm, n))
                    .setNegativeButton(R.string.btn_cancel, null)
                    .setPositiveButton(R.string.btn_reset) { _, _ ->
                        history.reset(profile)
                        Toast.makeText(this, R.string.reset_done, Toast.LENGTH_SHORT).show()
                        refresh()
                    }.show()
            }
        }.show()
    }

    /** Analyse the saved recordings on a background thread and add them to the history. */
    private fun importRecordings() {
        btnImport.isEnabled = false
        Toast.makeText(this, R.string.home_import_running, Toast.LENGTH_SHORT).show()
        Thread {
            val n = try { history.importRecordings(SessionStore(this)) } catch (e: Exception) { 0 }
            runOnUiThread {
                btnImport.isEnabled = true
                Toast.makeText(this, getString(R.string.home_import_done, n), Toast.LENGTH_LONG).show()
                refresh()
            }
        }.start()
    }
}
