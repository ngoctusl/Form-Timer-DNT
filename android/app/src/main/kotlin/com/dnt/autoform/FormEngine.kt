package com.dnt.autoform

import android.content.Context
import android.webkit.CookieManager
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class SubmitResult(
    val status: String,
    val httpCode: Int,
    val serverMessage: String,
    val formTitle: String,
    val htmlSnippet: String,
    val timestamp: String
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("status", status)
        put("httpCode", httpCode)
        put("serverMessage", serverMessage)
        put("formTitle", formTitle)
        put("htmlSnippet", htmlSnippet)
        put("timestamp", timestamp)
    }
}

object FormEngine {
    private const val PREFS = "autoform_dnt_native"
    private const val KEY_CONFIG = "form_config_json"
    private const val KEY_SCHEDULES = "schedules_json"
    private const val KEY_LOGS = "submit_logs_json"
    private const val UA = "Mozilla/5.0 (Linux; Android 14; Redmi K70) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"

    fun saveConfig(context: Context, json: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_CONFIG, json).apply()
    }

    fun loadConfig(context: Context): String? {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_CONFIG, null)
    }

    fun saveSchedules(context: Context, json: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_SCHEDULES, json).apply()
    }

    fun loadSchedules(context: Context): String {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_SCHEDULES, "[]") ?: "[]"
    }

    fun loadLogs(context: Context): String {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_LOGS, "[]") ?: "[]"
    }

    fun clearLogs(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_LOGS, "[]").apply()
    }

    fun saveGoogleEmail(context: Context, email: String) {
        if (email.isBlank()) return
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString("google_account_email", email.trim()).apply()
    }

    fun getGoogleEmail(context: Context): String {
        return context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString("google_account_email", "") ?: ""
    }

    fun getGoogleCookies(url: String): String? {
        return try {
            val cm = CookieManager.getInstance()
            val c1 = cm.getCookie(url)
            val c2 = cm.getCookie("https://docs.google.com")
            val c3 = cm.getCookie("https://google.com")
            when {
                !c1.isNullOrBlank() -> c1
                !c2.isNullOrBlank() -> c2
                !c3.isNullOrBlank() -> c3
                else -> null
            }
        } catch (_: Exception) {
            null
        }
    }

    fun isGoogleLoggedIn(): Boolean {
        return try {
            val cm = CookieManager.getInstance()
            val combined = listOf(
                cm.getCookie("https://docs.google.com") ?: "",
                cm.getCookie("https://docs.google.com/forms/") ?: "",
                cm.getCookie("https://accounts.google.com") ?: "",
                cm.getCookie("https://google.com") ?: ""
            ).joinToString("; ")
            val markers = listOf("SID=", "SSID=", "SAPISID=", "HSID=", "LSID=", "__Secure-1PSID=", "__Secure-3PSID=", "OSID=")
            markers.any { combined.contains(it) }
        } catch (_: Exception) {
            false
        }
    }

    fun clearGoogleSession(context: Context? = null) {
        try {
            val cm = CookieManager.getInstance()
            cm.removeAllCookies(null)
            cm.flush()
            context?.applicationContext?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                ?.edit()?.remove("google_account_email")?.apply()
        } catch (_: Exception) {
        }
    }

    fun appendLog(context: Context, scheduleLabel: String, result: SubmitResult) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val existing = JSONArray(prefs.getString(KEY_LOGS, "[]") ?: "[]")
        val entry = result.toJson().apply {
            put("scheduleLabel", scheduleLabel)
        }
        val updated = JSONArray()
        updated.put(entry)
        val limit = minOf(existing.length(), 99)
        for (i in 0 until limit) {
            updated.put(existing.get(i))
        }
        prefs.edit().putString(KEY_LOGS, updated.toString()).apply()
    }

    fun normalizeViewUrl(rawUrl: String): String {
        var u = rawUrl.trim()
        if (u.contains("/formResponse")) {
            u = u.replace("/formResponse", "/viewform")
        }
        return u
    }

    fun toResponseUrl(viewUrl: String): String {
        val clean = viewUrl.trim().substringBefore("?")
        return if (clean.endsWith("/viewform")) {
            clean.removeSuffix("/viewform") + "/formResponse"
        } else if (clean.endsWith("/formResponse")) {
            clean
        } else {
            clean.trimEnd('/') + "/formResponse"
        }
    }

    private fun fetchHtml(urlStr: String, includeCookies: Boolean = true): Pair<Int, Pair<String, String>> {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 15000
            readTimeout = 20000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", UA)
            setRequestProperty("Accept-Language", "vi-VN,vi;q=0.9,en;q=0.8")
            if (includeCookies) {
                val cookie = getGoogleCookies(urlStr)
                if (!cookie.isNullOrBlank()) {
                    setRequestProperty("Cookie", cookie)
                }
            }
        }
        val code = conn.responseCode
        val finalUrl = conn.url.toString()
        val stream = if (code in 200..399) conn.inputStream else conn.errorStream
        val body = stream?.let { BufferedReader(InputStreamReader(it, Charsets.UTF_8)).readText() } ?: ""
        conn.disconnect()
        return code to (finalUrl to body)
    }

    fun parseFormHtml(context: Context, viewUrl: String): JSONObject {
        val out = JSONObject()
        val normUrl = normalizeViewUrl(viewUrl)
        var requiresGoogleLogin = false
        var (code, pair) = fetchHtml(normUrl, includeCookies = false)
        var (finalUrl, html) = pair
        if (finalUrl.contains("accounts.google.com")) {
            requiresGoogleLogin = true
            val authResp = fetchHtml(normUrl, includeCookies = true)
            code = authResp.first
            finalUrl = authResp.second.first
            html = authResp.second.second
            if (finalUrl.contains("accounts.google.com")) {
                val msg = "Biểu mẫu yêu cầu đăng nhập tài khoản Google. Hãy đăng nhập ở tab Cài đặt trước."
                SystemLogger.log(context, "WARNING", "FormParser", "Form yêu cầu đăng nhập", "$normUrl -> $finalUrl")
                throw Exception(msg)
            }
        }
        if (code != 200) {
            SystemLogger.log(context, "ERROR", "FormParser", "Lỗi tải biểu mẫu HTTP $code", normUrl)
            throw Exception("Không thể tải biểu mẫu (HTTP $code).")
        }
        val match = Regex("var\\s+FB_PUBLIC_LOAD_DATA_\\s*=\\s*(\\[.*?\\]);\\s*</script>", RegexOption.DOT_MATCHES_ALL)
            .find(html)
            ?: run {
                SystemLogger.log(context, "ERROR", "FormParser", "Không thấy FB_PUBLIC_LOAD_DATA_", "URL: $normUrl | HTML len=${html.length}")
                throw Exception("Không đọc được cấu trúc Google Form (có thể Form đã đóng hoặc sai link).")
            }

        val data = JSONArray(match.groupValues[1])
        val body = data.getJSONArray(1)
        val title = if (body.length() > 8 && !body.isNull(8)) body.getString(8) else "Google Form"
        var confirmMsg = ""
        if (body.length() > 2 && !body.isNull(2)) {
            val cArr = body.optJSONArray(2)
            if (cArr != null && cArr.length() > 0 && !cArr.isNull(0)) {
                confirmMsg = cArr.getString(0)
            }
        }

        val fieldsOut = JSONArray()
        val sectionPages = JSONObject()
        var currentPage = 0
        val questions = body.optJSONArray(1)
        if (questions != null) {
            for (i in 0 until questions.length()) {
                val q = questions.optJSONArray(i) ?: continue
                val qType = q.optInt(3, 0)
                if (qType == 8) {
                    currentPage += 1
                    val secId = q.optString(0, "")
                    if (secId.isNotEmpty()) {
                        sectionPages.put(secId, currentPage)
                    }
                    continue
                }
                if (q.length() < 5) continue
                val qTitle = q.optString(1, "")
                val entries = q.optJSONArray(4) ?: continue
                if (entries.length() == 0) continue
                val firstEntry = entries.optJSONArray(0) ?: continue
                val entryId = firstEntry.optString(0, "")
                if (entryId.isEmpty()) continue
                val isReq = firstEntry.length() > 2 && firstEntry.optInt(2, 0) == 1
                val optsOut = JSONArray()
                val optRoutes = JSONObject()
                val rawOpts = firstEntry.optJSONArray(1)
                if (rawOpts != null) {
                    for (j in 0 until rawOpts.length()) {
                        val optArr = rawOpts.optJSONArray(j)
                        if (optArr != null && optArr.length() > 0 && !optArr.isNull(0)) {
                            val label = optArr.optString(0, "")
                            if (label.isNotEmpty()) {
                                optsOut.put(label)
                                if (optArr.length() > 2 && !optArr.isNull(2)) {
                                    val navTarget = optArr.optString(2, "")
                                    if (navTarget.isNotEmpty() && navTarget != "-1") {
                                        optRoutes.put(label, navTarget)
                                    }
                                }
                            }
                        }
                    }
                }
                fieldsOut.put(JSONObject().apply {
                    put("entryId", entryId)
                    put("title", qTitle)
                    put("type", qType)
                    put("requiredField", isReq)
                    put("options", optsOut)
                    put("value", if (optsOut.length() > 0) optsOut.getString(0) else "")
                    put("pageIndex", currentPage)
                    if (optRoutes.length() > 0) {
                        put("optionRoutes", optRoutes)
                    }
                })
            }
        }

        out.put("formUrl", normUrl)
        out.put("title", title)
        out.put("expectedConfirmation", confirmMsg)
        out.put("requiresGoogleLogin", requiresGoogleLogin)
        out.put("anonymousSubmit", false)
        out.put("totalPages", currentPage + 1)
        out.put("sectionPages", sectionPages)
        out.put("fields", fieldsOut)
        SystemLogger.log(
            context,
            "SUCCESS",
            "FormParser",
            "Đã tải & giả lập Form (${fieldsOut.length()} câu hỏi)",
            "Tiêu đề: $title"
        )
        return out
    }

    fun checkFormStatus(context: Context, viewUrl: String): JSONObject {
        val out = JSONObject()
        try {
            val (code, pair) = fetchHtml(normalizeViewUrl(viewUrl))
            val (finalUrl, html) = pair
            out.put("httpCode", code)
            out.put("finalUrl", finalUrl)
            if (finalUrl.contains("accounts.google.com")) {
                out.put("status", "AUTH_REQUIRED")
                out.put("message", "Form yêu cầu đăng nhập tài khoản Google (vào Cài đặt để đăng nhập).")
                SystemLogger.log(context, "WARNING", "FormCheck", "Form yêu cầu đăng nhập", finalUrl)
                return out
            }
            val closedMarkers = listOf(
                "không còn chấp nhận phản hồi",
                "no longer accepting responses",
                "freebirdFormviewerViewResponseClosedMessage"
            )
            if (closedMarkers.any { html.contains(it, ignoreCase = true) }) {
                out.put("status", "FORM_CLOSED")
                out.put("message", "Form hiện đã đóng, không nhận phản hồi.")
                SystemLogger.log(context, "WARNING", "FormCheck", "Form hiện đã đóng", viewUrl)
                return out
            }
            val fbzx = Regex("name=\"fbzx\"\\s+value=\"([^\"]+)\"").find(html)?.groupValues?.get(1) ?: ""
            val titleMatch = Regex("<title>(.*?)</title>", RegexOption.DOT_MATCHES_ALL).find(html)
            val title = titleMatch?.groupValues?.get(1)?.trim() ?: "Google Form"
            out.put("status", "OPEN")
            out.put("title", title)
            out.put("fbzx", fbzx)
            out.put("message", "Form đang mở và sẵn sàng nhận phản hồi.")
            SystemLogger.log(context, "SUCCESS", "FormCheck", "Kiểm tra Form: Đang MỞ (HTTP $code)", title)
        } catch (e: Exception) {
            out.put("status", "NETWORK_ERROR")
            out.put("message", "Lỗi kết nối: ${e.message}")
            SystemLogger.log(context, "ERROR", "FormCheck", "Lỗi kiểm tra Form", e.stackTraceToString().take(500))
        }
        return out
    }

    fun submitNow(context: Context, configJsonStr: String, scheduleLabel: String): SubmitResult {
        val nowStr = SimpleDateFormat("dd/MM/yyyy HH:mm:ss", Locale.getDefault()).format(Date())
        try {
            val cfg = JSONObject(configJsonStr)
            val viewUrl = normalizeViewUrl(cfg.optString("formUrl", ""))
            val responseUrl = toResponseUrl(viewUrl)
            val fields = cfg.optJSONArray("fields") ?: JSONArray()
            val expectedConfirm = cfg.optString("expectedConfirmation", "")
            val requiresLogin = cfg.optBoolean("requiresGoogleLogin", false)
            val anonymousSubmit = !requiresLogin && cfg.optBoolean("anonymousSubmit", false)
            val useCookies = !anonymousSubmit

            val (getCode, getPair) = fetchHtml(viewUrl, includeCookies = useCookies)
            val (getFinalUrl, getHtml) = getPair
            if (getFinalUrl.contains("accounts.google.com")) {
                val res = SubmitResult(
                    status = "AUTH_REQUIRED",
                    httpCode = getCode,
                    serverMessage = "Biểu mẫu yêu cầu đăng nhập Google. Vào tab Cài đặt -> Đăng nhập Google để lưu phiên.",
                    formTitle = cfg.optString("title", "Google Form"),
                    htmlSnippet = getFinalUrl,
                    timestamp = nowStr
                )
                appendLog(context, scheduleLabel, res)
                SystemLogger.log(context, "WARNING", "FormSubmit", "Bị chặn do yêu cầu đăng nhập ($scheduleLabel)", getFinalUrl)
                return res
            }

            val closedMarkers = listOf(
                "không còn chấp nhận phản hồi",
                "no longer accepting responses",
                "freebirdFormviewerViewResponseClosedMessage"
            )
            if (closedMarkers.any { getHtml.contains(it, ignoreCase = true) }) {
                val res = SubmitResult(
                    status = "FORM_CLOSED",
                    httpCode = getCode,
                    serverMessage = "Biểu mẫu đã đóng, máy chủ Google không nhận thêm phản hồi.",
                    formTitle = cfg.optString("title", "Google Form"),
                    htmlSnippet = extractTextSnippet(getHtml),
                    timestamp = nowStr
                )
                appendLog(context, scheduleLabel, res)
                SystemLogger.log(context, "WARNING", "FormSubmit", "Form đã đóng ($scheduleLabel)", res.serverMessage)
                return res
            }

            val liveTitle = Regex("<title>(.*?)</title>", RegexOption.DOT_MATCHES_ALL)
                .find(getHtml)?.groupValues?.get(1)?.trim()
                ?: cfg.optString("title", "Google Form")

            val fbzx = Regex("name=\"fbzx\"\\s+value=\"([^\"]+)\"").find(getHtml)?.groupValues?.get(1) ?: ""
            val basePageHistory = Regex("name=\"pageHistory\"\\s+value=\"([^\"]*)\"").find(getHtml)?.groupValues?.get(1) ?: "0"
            val totalPages = cfg.optInt("totalPages", 1)
            val sectionPages = cfg.optJSONObject("sectionPages") ?: JSONObject()

            val visitedPages = mutableListOf(0)
            if (totalPages > 1) {
                var currPage = 0
                var guard = 0
                while (guard < totalPages) {
                    guard += 1
                    var nextTarget: String? = null
                    for (i in 0 until fields.length()) {
                        val f = fields.getJSONObject(i)
                        if (f.optInt("pageIndex", 0) == currPage) {
                            val routes = f.optJSONObject("optionRoutes")
                            val sel = f.optString("value", "")
                            if (routes != null && sel.isNotEmpty() && routes.has(sel)) {
                                nextTarget = routes.optString(sel, "")
                                break
                            }
                        }
                    }
                    if (nextTarget == "-2") {
                        break
                    }
                    val nextPage = if (!nextTarget.isNullOrEmpty() && sectionPages.has(nextTarget)) {
                        sectionPages.optInt(nextTarget, currPage + 1)
                    } else {
                        currPage + 1
                    }
                    if (nextPage in 0 until totalPages && !visitedPages.contains(nextPage)) {
                        visitedPages.add(nextPage)
                        currPage = nextPage
                    } else {
                        break
                    }
                }
            }
            val pageHistory = if (totalPages > 1) visitedPages.joinToString(",") else basePageHistory

            val params = mutableListOf<Pair<String, String>>()
            for (i in 0 until fields.length()) {
                val f = fields.getJSONObject(i)
                val fPage = f.optInt("pageIndex", 0)
                if (totalPages > 1 && !visitedPages.contains(fPage)) continue
                val entryId = f.optString("entryId", "").trim()
                val value = f.optString("value", "")
                val type = f.optInt("type", 0)
                if (entryId.isNotEmpty()) {
                    if (type == 4 && value.contains("||")) {
                        for (part in value.split("||")) {
                            if (part.isNotBlank()) params.add("entry.$entryId" to part)
                        }
                    } else if (value.isNotEmpty()) {
                        params.add("entry.$entryId" to value)
                    }
                    if (type == 2 || type == 4) {
                        params.add("entry.${entryId}_sentinel" to "")
                    }
                }
            }
            params.add("fvv" to "1")
            params.add("pageHistory" to pageHistory)
            if (fbzx.isNotEmpty()) {
                params.add("fbzx" to fbzx)
                params.add("partialResponse" to "[null,null,\"$fbzx\"]")
            }
            params.add("submissionTimestamp" to "-1")

            val encodedBody = params.joinToString("&") { (k, v) ->
                "${URLEncoder.encode(k, "UTF-8")}=${URLEncoder.encode(v, "UTF-8")}"
            }

            val conn = (URL(responseUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 15000
                readTimeout = 20000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", UA)
                setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
                setRequestProperty("Origin", "https://docs.google.com")
                setRequestProperty("Referer", viewUrl)
                setRequestProperty("Accept-Language", "vi-VN,vi;q=0.9,en;q=0.8")
                if (useCookies) {
                    val cookie = getGoogleCookies(responseUrl)
                    if (!cookie.isNullOrBlank()) {
                        setRequestProperty("Cookie", cookie)
                    }
                }
            }

            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { writer ->
                writer.write(encodedBody)
                writer.flush()
            }

            val postCode = conn.responseCode
            val postFinalUrl = conn.url.toString()
            val stream = if (postCode in 200..399) conn.inputStream else conn.errorStream
            val postHtml = stream?.let { BufferedReader(InputStreamReader(it, Charsets.UTF_8)).readText() } ?: ""
            conn.disconnect()

            val result = verifyServerResponse(postCode, postFinalUrl, postHtml, liveTitle, expectedConfirm, nowStr)
            appendLog(context, scheduleLabel, result)
            SystemLogger.log(
                context,
                if (result.status == "CONFIRMED") "SUCCESS" else "ERROR",
                "FormSubmit",
                if (result.status == "CONFIRMED") "Gửi Form thành công ($scheduleLabel)" else "Gửi Form thất bại: ${result.status}",
                "HTTP ${result.httpCode} | ${result.serverMessage}"
            )
            return result
        } catch (e: Exception) {
            val res = SubmitResult(
                status = "NETWORK_ERROR",
                httpCode = 0,
                serverMessage = "Lỗi kết nối mạng: ${e.message ?: "Không xác định"}",
                formTitle = "Google Form",
                htmlSnippet = "",
                timestamp = nowStr
            )
            appendLog(context, scheduleLabel, res)
            SystemLogger.log(
                context,
                "ERROR",
                "FormSubmit",
                "Ngoại lệ khi gửi Form ($scheduleLabel)",
                e.stackTraceToString().take(600)
            )
            return res
        }
    }

    private fun verifyServerResponse(
        httpCode: Int,
        finalUrl: String,
        html: String,
        formTitle: String,
        expectedConfirm: String,
        timestamp: String
    ): SubmitResult {
        if (finalUrl.contains("accounts.google.com")) {
            return SubmitResult(
                status = "AUTH_REQUIRED",
                httpCode = httpCode,
                serverMessage = "Bị chuyển hướng sang đăng nhập Google.",
                formTitle = formTitle,
                htmlSnippet = finalUrl,
                timestamp = timestamp
            )
        }

        val closedMarkers = listOf(
            "không còn chấp nhận phản hồi",
            "no longer accepting responses",
            "freebirdFormviewerViewResponseClosedMessage"
        )
        if (closedMarkers.any { html.contains(it, ignoreCase = true) }) {
            return SubmitResult(
                status = "FORM_CLOSED",
                httpCode = httpCode,
                serverMessage = "Form đã đóng tại thời điểm gửi.",
                formTitle = formTitle,
                htmlSnippet = extractTextSnippet(html),
                timestamp = timestamp
            )
        }

        val errorMarkers = listOf(
            "Đây là một câu hỏi bắt buộc",
            "This is a required question",
            "freebirdFormviewerComponentsQuestionBaseValidationError"
        )
        if (httpCode != 200 || errorMarkers.any { html.contains(it, ignoreCase = true) }) {
            return SubmitResult(
                status = "VALIDATION_ERROR",
                httpCode = httpCode,
                serverMessage = "Máy chủ từ chối (HTTP $httpCode): Thiếu câu hỏi bắt buộc hoặc giá trị lựa chọn không khớp.",
                formTitle = formTitle,
                htmlSnippet = extractTextSnippet(html),
                timestamp = timestamp
            )
        }

        val confirmDivMatch = Regex(
            "class=\"[^\"]*(?:freebirdFormviewerViewResponseConfirmationMessage|vHW8K)[^\"]*\"[^>]*>(.*?)</div>",
            RegexOption.DOT_MATCHES_ALL
        ).find(html)
        val extractedConfirm = confirmDivMatch?.groupValues?.get(1)
            ?.replace(Regex("<[^>]+>"), " ")
            ?.replace(Regex("\\s+"), " ")
            ?.trim() ?: ""

        val standardConfirmMarkers = listOf(
            "freebirdFormviewerViewResponseConfirmationMessage",
            "vHW8K",
            "Câu trả lời của bạn đã được ghi lại",
            "Your response has been recorded",
            "Gửi ý kiến phản hồi khác",
            "Submit another response"
        )

        val stillHasUnfinishedForm = html.contains("FB_PUBLIC_LOAD_DATA_", ignoreCase = true) ||
            html.contains("/formResponse\"", ignoreCase = true) ||
            html.contains("freebirdFormviewerViewFormContentWrapper", ignoreCase = true)
        if (stillHasUnfinishedForm) {
            return SubmitResult(
                status = "VALIDATION_ERROR",
                httpCode = httpCode,
                serverMessage = "Máy chủ trả lại trang biểu mẫu chưa nộp (có thể câu hỏi hoặc lựa chọn trên Google Form đã thay đổi). Hãy tải lại biểu mẫu ở tab Cài đặt.",
                formTitle = formTitle,
                htmlSnippet = extractTextSnippet(html),
                timestamp = timestamp
            )
        }

        val visibleHtml = html.replace(Regex("<script[^>]*>.*?</script>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)), "")
        val matchedExpected = expectedConfirm.isNotBlank() && (
            extractedConfirm.contains(expectedConfirm, ignoreCase = true) ||
            visibleHtml.contains(expectedConfirm, ignoreCase = true)
        )
        val matchedStandard = standardConfirmMarkers.any { visibleHtml.contains(it, ignoreCase = true) }

        return if (matchedExpected || matchedStandard) {
            val proofMsg = when {
                extractedConfirm.isNotEmpty() -> "Server Google xác nhận: \"$extractedConfirm\""
                matchedExpected -> "Server Google xác nhận: \"$expectedConfirm\""
                else -> "Server Google đã ghi nhận phản hồi (HTTP 200 + trang xác nhận hợp lệ)."
            }
            SubmitResult(
                status = "CONFIRMED",
                httpCode = httpCode,
                serverMessage = proofMsg,
                formTitle = formTitle,
                htmlSnippet = if (extractedConfirm.isNotEmpty()) extractedConfirm else extractTextSnippet(html),
                timestamp = timestamp
            )
        } else {
            SubmitResult(
                status = "VALIDATION_ERROR",
                httpCode = httpCode,
                serverMessage = "Nhận HTTP 200 nhưng không thấy trang xác nhận của Google Forms. Hãy kiểm tra lại các trường.",
                formTitle = formTitle,
                htmlSnippet = extractTextSnippet(html),
                timestamp = timestamp
            )
        }
    }

    private fun extractTextSnippet(html: String): String {
        val noScript = html
            .replace(Regex("<script[^>]*>.*?</script>", RegexOption.DOT_MATCHES_ALL), " ")
            .replace(Regex("<style[^>]*>.*?</style>", RegexOption.DOT_MATCHES_ALL), " ")
            .replace(Regex("<[^>]+>"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        return if (noScript.length > 360) noScript.substring(0, 360) + "..." else noScript
    }
}
