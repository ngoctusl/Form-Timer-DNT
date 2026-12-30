package com.dnt.autoform

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import kotlin.math.roundToInt

object VoiceAnnouncer {
    private const val PREFS = "autoform_dnt_native"
    private const val KEY_VOICE_SETTINGS = "voice_settings_json"

    fun saveVoiceSettings(context: Context, json: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_VOICE_SETTINGS, json).apply()
    }

    fun loadVoiceSettings(context: Context): JSONObject {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_VOICE_SETTINGS, null)
        return if (!raw.isNullOrBlank()) {
            try {
                JSONObject(raw)
            } catch (_: Exception) {
                defaultSettings()
            }
        } else {
            defaultSettings()
        }
    }

    private fun defaultSettings(): JSONObject = JSONObject().apply {
        put("enabled", true)
        put("voiceName", "")
        put("volumePercent", 85)
        put("restoreVolume", true)
        put("speechRate", 1.0)
        put("successMessage", "Đã điểm danh thành công")
        put("failureMessage", "Cảnh báo, gửi biểu mẫu thất bại, vui lòng kiểm tra lại")
    }

    fun listVietnameseVoices(context: Context, onResult: (String) -> Unit) {
        var tts: TextToSpeech? = null
        tts = TextToSpeech(context.applicationContext) { status ->
            val arr = JSONArray()
            if (status == TextToSpeech.SUCCESS) {
                try {
                    val voices = tts?.voices?.filter { v ->
                        v.locale.language.equals("vi", ignoreCase = true)
                    }?.sortedBy { it.name } ?: emptyList()

                    for ((idx, v) in voices.withIndex()) {
                        val raw = v.name.lowercase(Locale.ROOT)
                        val modeTag = if (v.isNetworkConnectionRequired || raw.contains("network")) {
                            "Trực tuyến - Tự nhiên"
                        } else {
                            "Ngoại tuyến"
                        }
                        val friendly = when {
                            raw.contains("gft") -> "Giọng Nữ miền Bắc 1 ($modeTag)"
                            raw.contains("vie") -> "Giọng Nữ miền Bắc 2 ($modeTag)"
                            raw.contains("vic") -> "Giọng Nữ miền Nam 1 ($modeTag)"
                            raw.contains("vid") -> "Giọng Nam miền Bắc ($modeTag)"
                            raw.contains("vif") -> "Giọng Nam miền Nam ($modeTag)"
                            raw == "vi-vn-language" -> "Giọng Việt tiêu chuẩn ($modeTag)"
                            else -> "Giọng Việt #${idx + 1} ($modeTag)"
                        }
                        arr.put(JSONObject().apply {
                            put("name", v.name)
                            put("label", friendly)
                        })
                    }
                } catch (e: Exception) {
                    SystemLogger.log(context, "ERROR", "VoiceAnnouncer", "Lỗi đọc danh sách giọng TTS", e.toString())
                }
            } else {
                SystemLogger.log(context, "WARNING", "VoiceAnnouncer", "Không khởi tạo được bộ đọc TTS", "status=$status")
            }
            try {
                tts?.shutdown()
            } catch (_: Exception) {
            }
            onResult(arr.toString())
        }
    }

    fun announceResult(context: Context, success: Boolean, onComplete: () -> Unit = {}) {
        val cfg = loadVoiceSettings(context)
        if (!cfg.optBoolean("enabled", true)) {
            onComplete()
            return
        }
        val text = if (success) {
            cfg.optString("successMessage", "Đã điểm danh thành công")
        } else {
            cfg.optString("failureMessage", "Cảnh báo, gửi biểu mẫu thất bại")
        }
        if (text.isBlank()) {
            onComplete()
            return
        }
        speak(
            context = context,
            text = text,
            voiceName = cfg.optString("voiceName", ""),
            volumePercent = cfg.optInt("volumePercent", 85),
            restoreVolume = cfg.optBoolean("restoreVolume", true),
            speechRate = cfg.optDouble("speechRate", 1.0).toFloat(),
            onComplete = onComplete
        )
    }

    fun speak(
        context: Context,
        text: String,
        voiceName: String,
        volumePercent: Int,
        restoreVolume: Boolean,
        speechRate: Float,
        onComplete: () -> Unit = {}
    ) {
        val appCtx = context.applicationContext
        val am = appCtx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val stream = AudioManager.STREAM_MUSIC
        val prevVol = am.getStreamVolume(stream)
        val maxVol = am.getStreamMaxVolume(stream).coerceAtLeast(1)
        val targetVol = ((volumePercent.coerceIn(0, 100) / 100.0) * maxVol).roundToInt().coerceIn(0, maxVol)

        try {
            am.setStreamVolume(stream, targetVol, 0)
        } catch (e: Exception) {
            SystemLogger.log(appCtx, "WARNING", "VoiceAnnouncer", "Không chỉnh được âm lượng TTS", e.toString())
        }

        val mainHandler = Handler(Looper.getMainLooper())
        var finished = false
        var tts: TextToSpeech? = null

        fun cleanup(ok: Boolean, errDetail: String = "") {
            if (finished) return
            finished = true
            if (restoreVolume) {
                try {
                    am.setStreamVolume(stream, prevVol, 0)
                } catch (_: Exception) {
                }
            }
            try {
                tts?.stop()
                tts?.shutdown()
            } catch (_: Exception) {
            }
            if (ok) {
                SystemLogger.log(
                    appCtx,
                    "SUCCESS",
                    "VoiceAnnouncer",
                    "Đã đọc thông báo tiếng Việt",
                    "Nội dung: \"$text\" | Âm lượng: $volumePercent% | Trả âm lượng cũ: $restoreVolume"
                )
            } else if (errDetail.isNotEmpty()) {
                SystemLogger.log(appCtx, "ERROR", "VoiceAnnouncer", "Lỗi phát giọng đọc tiếng Việt", errDetail)
            }
            onComplete()
        }

        mainHandler.postDelayed({ cleanup(false, "Hết thời gian chờ bộ đọc TTS (18s)") }, 18_000L)

        tts = TextToSpeech(appCtx) { status ->
            if (status != TextToSpeech.SUCCESS) {
                cleanup(false, "TextToSpeech init failed with status=$status")
                return@TextToSpeech
            }
            try {
                tts?.setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                tts?.language = Locale("vi", "VN")
                if (voiceName.isNotBlank()) {
                    val matched = tts?.voices?.firstOrNull { it.name == voiceName }
                    if (matched != null) {
                        tts?.voice = matched
                    }
                }
                tts?.setSpeechRate(speechRate.coerceIn(0.6f, 1.6f))
                tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {}
                    override fun onDone(utteranceId: String?) {
                        mainHandler.postDelayed({ cleanup(true) }, 350L)
                    }
                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        mainHandler.post { cleanup(false, "TTS utterance error: $utteranceId") }
                    }
                })
                val uid = "autoform_tts_${System.currentTimeMillis()}"
                tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, uid)
            } catch (e: Exception) {
                cleanup(false, e.stackTraceToString().take(500))
            }
        }
    }
}
