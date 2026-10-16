package kr.ac.postech.egophone

import android.media.MediaRecorder

/** Measurement tasks. classId is written into the IMU CSV files. */
data class Task(val key: String, val classId: Int, val seconds: Int, val label: String, val instruction: String)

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
    )

    val positions = listOf("upper_chest", "lower_side", "lower_back", "abdomen", "trachea", "other")
    val sides = listOf("L", "R", "C")
    val rooms = listOf("quiet_room", "noisy_room")

    /** name to MediaRecorder.AudioSource constant */
    val sources = listOf(
        "UNPROCESSED" to MediaRecorder.AudioSource.UNPROCESSED,
        "VOICE_RECOGNITION" to MediaRecorder.AudioSource.VOICE_RECOGNITION,
        "CAMCORDER" to MediaRecorder.AudioSource.CAMCORDER,
        "MIC" to MediaRecorder.AudioSource.MIC,
    )

    const val SAMPLE_RATE = 48000
    const val COUNTDOWN_S = 3          // delayed start
    const val BEEP_DELAY_MS = 300L     // sync beep after audio starts (for two-phone alignment)
    const val TRIM_START_S = 1.0       // analysis ignores the first second (beep)
}
