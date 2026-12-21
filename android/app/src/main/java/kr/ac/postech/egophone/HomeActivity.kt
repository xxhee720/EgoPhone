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
 * First screen: choose who is checked (myself or my child), see the last result and the
 * trend, and start a check. The research recorder from v0.2 is one tap away.
 */
class HomeActivity : AppCompatActivity() {

    private lateinit var prefs: SharedPreferences
    private lateinit var history: HistoryStore
    private lateinit var cardSelf: View
    private lateinit var cardChild: View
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

        cardSelf = findViewById(R.id.cardSelf)
        cardChild = findViewById(R.id.cardChild)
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

        cardSelf.setOnClickListener { setProfile("self") }
        cardChild.setOnClickListener { setProfile("child") }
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
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun setProfile(p: String) {
        prefs.edit().putString("profile", p).apply()
        refresh()
    }

    /** Redraw everything from the saved history for the chosen person and site. */
    private fun refresh() {
        val profile = prefs.getString("profile", "self") ?: "self"
        cardSelf.setBackgroundResource(if (profile == "self") R.drawable.bg_card_selected else R.drawable.bg_card)
        cardChild.setBackgroundResource(if (profile == "child") R.drawable.bg_card_selected else R.drawable.bg_card)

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
