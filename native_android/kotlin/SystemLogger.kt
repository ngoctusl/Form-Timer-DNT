package com.dnt.autoform

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object SystemLogger {
    private const val PREFS = "autoform_dnt_native"
    private const val KEY_EVENTS = "system_events_json"
    private const val MAX_EVENTS = 200

    @Synchronized
    fun log(
        context: Context,
        level: String,
        source: String,
        title: String,
        detail: String = ""
    ) {
        try {
            val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val existing = JSONArray(prefs.getString(KEY_EVENTS, "[]") ?: "[]")
            val nowStr = SimpleDateFormat("dd/MM/yyyy HH:mm:ss", Locale.getDefault()).format(Date())
            val obj = JSONObject().apply {
                put("level", level.uppercase(Locale.ROOT))
                put("source", source)
                put("title", title)
                put("detail", detail)
                put("timestamp", nowStr)
            }
            val updated = JSONArray()
            updated.put(obj)
            val limit = minOf(existing.length(), MAX_EVENTS - 1)
            for (i in 0 until limit) {
                updated.put(existing.get(i))
            }
            prefs.edit().putString(KEY_EVENTS, updated.toString()).apply()
        } catch (_: Exception) {
        }
    }

    @Synchronized
    fun loadAll(context: Context): String {
        return try {
            context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY_EVENTS, "[]") ?: "[]"
        } catch (_: Exception) {
            "[]"
        }
    }

    @Synchronized
    fun clear(context: Context) {
        try {
            context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY_EVENTS, "[]").apply()
        } catch (_: Exception) {
        }
    }
}
