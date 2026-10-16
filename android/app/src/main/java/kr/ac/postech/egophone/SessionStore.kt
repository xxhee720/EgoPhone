package kr.ac.postech.egophone

import android.content.Context
import android.media.AudioManager
import android.media.MicrophoneInfo
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Session folders live in <external files>/sessions and can be zipped for export. */
class SessionStore(private val ctx: Context) {

    val root: File get() = File(ctx.getExternalFilesDir(null), "sessions").also { it.mkdirs() }

    fun newSessionDir(participant: String, position: String, side: String, task: String): File {
        val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val safe = participant.ifBlank { "p00" }.replace(Regex("[^A-Za-z0-9_-]"), "_")
        return File(root, "${ts}_${safe}_${position}_${side}_${task}").also { it.mkdirs() }
    }

    fun list(): List<File> = root.listFiles { f -> f.isDirectory }?.sortedBy { it.name } ?: emptyList()

    fun writeMeta(dir: File, meta: JSONObject) {
        File(dir, "meta.json").writeText(meta.toString(2))
    }

    /** Zip every session folder into exports/ and return the zip file. */
    fun exportAll(): File {
        val outDir = File(ctx.getExternalFilesDir(null), "exports").also { it.mkdirs() }
        val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val zip = File(outDir, "egophone_${Build.MODEL.replace(' ', '_')}_$ts.zip")
        ZipOutputStream(FileOutputStream(zip)).use { zos ->
            for (dir in list()) {
                dir.listFiles()?.forEach { f ->
                    zos.putNextEntry(ZipEntry("${dir.name}/${f.name}"))
                    FileInputStream(f).use { it.copyTo(zos) }
                    zos.closeEntry()
                }
            }
        }
        return zip
    }

    companion object {
        fun unprocessedSupported(am: AudioManager): Boolean =
            am.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) == "true"

        /** Physical microphones reported by the OS (API 28+). */
        fun microphones(am: AudioManager): JSONArray {
            val arr = JSONArray()
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return arr
            try {
                for (m in am.microphones) {
                    val p = m.position
                    arr.put(JSONObject().apply {
                        put("id", m.id)
                        put("description", m.description)
                        put("address", m.address)
                        put("location", when (m.location) {
                            MicrophoneInfo.LOCATION_MAINBODY -> "mainbody"
                            MicrophoneInfo.LOCATION_MAINBODY_MOVABLE -> "mainbody_movable"
                            MicrophoneInfo.LOCATION_PERIPHERAL -> "peripheral"
                            else -> "unknown"
                        })
                        if (p != MicrophoneInfo.POSITION_UNKNOWN) {
                            put("position_xyz_m", JSONArray(listOf(p.x, p.y, p.z)))
                        }
                    })
                }
            } catch (e: Exception) {
                arr.put(JSONObject().put("error", e.message))
            }
            return arr
        }
    }
}
