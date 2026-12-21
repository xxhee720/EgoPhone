package kr.ac.postech.egophone

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The list of finished flip checks (history.json next to the session folders).
 * The raw recordings stay the source of truth: [importRecordings] can rebuild the
 * entries from the session folders at any time, for example after the index changes.
 */
class HistoryStore(private val ctx: Context) {

    private val file: File get() = File(ctx.getExternalFilesDir(null), "history.json")

    fun load(): MutableList<Entry> {
        val out = ArrayList<Entry>()
        if (!file.exists()) return out
        try {
            val arr = JSONArray(file.readText())
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                out.add(Entry(o.getString("id"), o.getLong("wall_ms"), o.optString("profile", "self"),
                    o.getString("site"), o.optString("condition", "usual"), o.getDouble("index"),
                    o.optDouble("index_naive", 0.0), o.optDouble("mismatch", 0.0), o.optString("source", "app")))
            }
        } catch (e: Exception) {
            // an unreadable file is treated as empty; the recordings can be imported again
        }
        out.sortBy { it.wallMs }
        return out
    }

    private fun save(list: List<Entry>) {
        val arr = JSONArray()
        for (e in list) arr.put(JSONObject().apply {
            put("id", e.id); put("wall_ms", e.wallMs); put("profile", e.profile); put("site", e.site)
            put("condition", e.condition); put("index", e.index); put("index_naive", e.indexNaive)
            put("mismatch", e.mismatch); put("source", e.source)
        })
        file.writeText(arr.toString(1))
    }

    /** Add or replace one entry and return the whole history, oldest first. */
    fun add(e: Entry): MutableList<Entry> = addAll(listOf(e))

    fun addAll(items: List<Entry>): MutableList<Entry> {
        val list = load()
        val ids = items.map { it.id }.toSet()
        list.removeAll { it.id in ids }
        list.addAll(items)
        list.sortBy { it.wallMs }
        save(list)
        return list
    }

    private val prefs get() = ctx.getSharedPreferences("egophone", Context.MODE_PRIVATE)

    /**
     * Start one person's baseline again: all of that person's checks leave the history.
     * The recordings stay on the phone for research; the time of the reset is remembered so
     * that "Import recordings" does not bring the old checks back. Returns how many were removed.
     */
    fun reset(profile: String): Int {
        val list = load()
        val n = list.count { it.profile == profile }
        list.removeAll { it.profile == profile }
        save(list)
        prefs.edit().putLong("reset_ms_$profile", System.currentTimeMillis()).apply()
        return n
    }

    /** Remove the newest check of one person at one site (for a check that went wrong). */
    fun removeLast(profile: String, site: String): Boolean {
        val list = load()
        val last = list.lastOrNull { it.profile == profile && it.site == site } ?: return false
        list.remove(last)
        save(list)
        val gone = HashSet(prefs.getStringSet("deleted_ids", emptySet()) ?: emptySet())
        gone.add(last.id)
        prefs.edit().putStringSet("deleted_ids", gone).apply()
        return true
    }

    private class Rec(val dir: File, val flipped: Boolean, val rep: Int, val wallMs: Long, val bottomCh: Int, val trim: Double)

    /**
     * Turn saved recordings into history entries. Two kinds of folders are understood:
     *  - flip checks made by this app (meta.json has flip_id and orientation), and
     *  - study recordings made with the recorder, labelled s<session>-N<rep> / -F<rep>.
     * A normal and a flipped "ee" of the same session, site and repeat make one entry.
     * Returns the number of entries written. Runs for a while: call it off the main thread.
     */
    fun importRecordings(store: SessionStore): Int {
        val groups = LinkedHashMap<String, MutableList<Rec>>()
        val dayFmt = SimpleDateFormat("yyyyMMdd", Locale.US)
        for (dir in store.list()) {
            val mf = File(dir, "meta.json")
            if (!mf.exists() || !File(dir, "audio.wav").exists()) continue
            val m = try { JSONObject(mf.readText()) } catch (e: Exception) { continue }
            if (m.optString("task") != "ee" || m.optInt("channels", 2) < 2) continue
            val site = "${m.optString("position")}_${m.optString("side")}"
            val wall = m.optLong("start_wall_ms", dir.lastModified())
            val bottom = m.optInt("chest_channel", 0)
            val trim = m.optDouble("trim_start_s", FlipAnalyzer.TRIM_START_S)
            val key: String; val flipped: Boolean; val rep: Int
            val who = if (m.has("flip_id")) m.optString("profile", "self") else "self"
            if (wall <= prefs.getLong("reset_ms_$who", 0L)) continue        // recorded before that person's reset
            if (m.has("flip_id")) {
                flipped = m.optString("orientation") == "flipped"
                rep = 1
                key = listOf("app", m.optString("profile", "self"), site, m.optString("condition", "usual"), m.getString("flip_id")).joinToString("|")
            } else {
                val lab = Labels.parse(m.optString("participant")) ?: continue
                if (lab.kind != "repeat") continue
                flipped = lab.flipped
                rep = lab.rep
                key = listOf("import", "self", site, "usual", dayFmt.format(Date(wall)) + "-s" + lab.study).joinToString("|")
            }
            groups.getOrPut(key) { ArrayList() }.add(Rec(dir, flipped, rep, wall, bottom, trim))
        }
        val out = ArrayList<Entry>()
        val deleted = prefs.getStringSet("deleted_ids", emptySet()) ?: emptySet()
        for ((key, recs) in groups) {
            val p = key.split("|")
            val child = p[1] == "child"
            val normal = recs.filter { !it.flipped }.sortedBy { it.rep }
            val flip = recs.filter { it.flipped }.sortedBy { it.rep }
            for (i in 0 until minOf(normal.size, flip.size)) {
                val id = if (p[0] == "app") p[4] else "$key|$i"
                if (id in deleted) continue                                 // removed by hand: do not bring it back
                val a = analyse(normal[i]) ?: continue
                val b = analyse(flip[i]) ?: continue
                val r = FlipAnalyzer.combine(a, b, child)
                out.add(Entry(id, normal[i].wallMs, p[1], p[2], p[3], r.index, r.indexNaive, r.indexMismatch, p[0]))
            }
        }
        if (out.isNotEmpty()) addAll(out)
        return out.size
    }

    private fun analyse(r: Rec): ClipResult? = try {
        val w = WavReader.read(File(r.dir, "audio.wav"))
        FlipAnalyzer.analyseClip(w.channels, w.sampleRate, r.bottomCh, r.flipped, r.trim)
    } catch (e: Exception) {
        null
    }
}
