package kr.ac.postech.egophone

import android.media.MediaRecorder

/** Measurement tasks. classId is written into the IMU CSV files. */
data class Task(val key: String, val classId: Int, val seconds: Int, val label: String, val instruction: String)

/** One step of the guided daily exam: where to put the phone, what to do, for how long. */
data class ExamStep(val position: String, val side: String, val task: String, val seconds: Int)

object Protocol {
    val tasks = listOf(
        Task("ee", 3, 10, "Say \"ee\" (egophony)",
            "삐 소리 후 \"이—\"를 약 1초씩, 0.5초 쉬며 반복하세요. 같은 높이와 크기로."),
        Task("ah", 4, 10, "Say \"ah\" (reference vowel)",
            "삐 소리 후 \"아—\"를 약 1초씩, 0.5초 쉬며 반복하세요."),
        Task("hum", 5, 10, "Hum (low tone)",
            "삐 소리 후 입을 다물고 낮은 \"음—\"을 1초씩 반복하세요."),
        Task("deep", 2, 15, "Deep breathing (crackles)",
            "삐 소리 후 입을 벌리고 크고 깊게 숨쉬세요. 말은 하지 마세요."),
        Task("quiet", 6, 20, "Quiet breathing",
            "삐 소리 후 평소처럼 조용히 숨쉬세요."),
        Task("rr", 1, 30, "Respiratory rate (phone on abdomen)",
            "누워서 휴대폰을 배 위에 평평하게 올려두고 평소처럼 숨쉬세요. 휴대폰을 잡지 마세요."),
        Task("background", 0, 10, "Background noise (silent)",
            "휴대폰을 측정 위치에 댄 채로 숨을 참지 말고 조용히 있으세요. 소리 내지 마세요."),
        Task("cough", 7, 12, "Voluntary cough",
            "삐 소리 후 3초 간격으로 기침을 3번 하세요. 휴대폰은 가슴에 댄 채로 두세요."),
        Task("blow", 8, 8, "Forced exhale (SpiroSmart-style)",
            "휴대폰을 팔 길이만큼 떨어뜨려 화면을 입 쪽으로 드세요. 삐 소리 후 숨을 최대로 들이쉬고, 화면을 향해 세게 끝까지 내쉬세요."),
    )

    fun task(key: String): Task = tasks.first { it.key == key }

    val positions = listOf("upper_chest", "lower_side", "lower_back", "abdomen", "trachea", "mouth", "other")
    val sides = listOf("L", "R", "C")
    val rooms = listOf("quiet_room", "noisy_room")

    /** name to MediaRecorder.AudioSource constant */
    val sources = listOf(
        "UNPROCESSED" to MediaRecorder.AudioSource.UNPROCESSED,
        "VOICE_RECOGNITION" to MediaRecorder.AudioSource.VOICE_RECOGNITION,
        "CAMCORDER" to MediaRecorder.AudioSource.CAMCORDER,
        "MIC" to MediaRecorder.AudioSource.MIC,
    )

    /**
     * One guided "daily exam" (about 5 min). Each step is recorded as its own session folder,
     * and all steps share one exam_id so the analysis can group them by day.
     * Order: signal check on the trachea, then symmetric sites, then cough, breathing rate, blow.
     */
    val dailyExam = listOf(
        ExamStep("trachea", "C", "ee", 8),
        ExamStep("lower_side", "L", "ee", 8),
        ExamStep("lower_side", "L", "deep", 15),
        ExamStep("lower_side", "R", "ee", 8),
        ExamStep("lower_side", "R", "deep", 15),
        ExamStep("upper_chest", "L", "ee", 8),
        ExamStep("upper_chest", "R", "ee", 8),
        ExamStep("lower_side", "L", "cough", 12),
        ExamStep("lower_side", "R", "cough", 12),
        ExamStep("abdomen", "C", "rr", 30),
        ExamStep("mouth", "C", "blow", 8),
    )

    /** Sites offered in the flip check (position to side), in the order of R.array.site_labels. */
    val flipSites = listOf("upper_chest" to "L", "upper_chest" to "R", "lower_side" to "L", "lower_side" to "R",
        "lower_back" to "L", "lower_back" to "R")

    /** The first four sites can be reached alone; the back needs a second person (caregiver mode). */
    const val SELF_SITES = 4

    /** Research test conditions, in the order of R.array.test_labels ("" = none). */
    val testConditions = listOf("", "IN", "EX", "NL", "LD")

    /** Length of one "ee" in the flip check. Children cannot hold a tone as long as adults. */
    const val FLIP_SECONDS_ADULT = 8
    const val FLIP_SECONDS_CHILD = 5

    const val SAMPLE_RATE = 48000
    const val COUNTDOWN_S = 3          // delayed start
    const val BEEP_DELAY_MS = 300L     // sync beep after audio starts (for two-phone alignment)
    const val TRIM_START_S = 1.0       // analysis ignores the first second (beep)
}
