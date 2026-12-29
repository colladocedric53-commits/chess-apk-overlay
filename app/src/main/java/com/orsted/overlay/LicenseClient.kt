package com.orsted.overlay

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

object LicenseClient {
    data class ValidationResult(
        val ok: Boolean,
        val statusMsg: String,
        val infoMsg: String,
        val expiresAt: String? = null
    )

    suspend fun validate(key: String, hwid: String): ValidationResult = withContext(Dispatchers.IO) {
        val urlStr = "${AppConstants.SERVER_URL}/api/validate" +
            "?key=${URLEncoder.encode(key, "UTF-8")}" +
            "&hwid=${URLEncoder.encode(hwid, "UTF-8")}" +
            "&ver=${URLEncoder.encode(AppConstants.CLIENT_VERSION, "UTF-8")}"

        for (attempt in 0..1) {
            var conn: HttpURLConnection? = null
            try {
                conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 15000
                    readTimeout = 15000
                    useCaches = false
                }
                val code = conn.responseCode
                val body = try {
                    (if (code in 200..299) conn.inputStream else conn.errorStream)
                        ?.bufferedReader()?.readText() ?: ""
                } catch (_: Exception) { "" }

                when (code) {
                    200 -> {
                        val exp = try { JSONObject(body).optString("expires_at", "") } catch (_: Exception) { "" }
                        return@withContext ValidationResult(true, "Key Validated.", "", exp.ifEmpty { null })
                    }
                    401 -> return@withContext ValidationResult(false, "Invalid or Expired.", "Check your key.")
                    403 -> return@withContext ValidationResult(false, "Locked to another device.", "Contact support to reset.")
                    426 -> return@withContext ValidationResult(false, "Update required.", "Update the app.")
                    in 500..599 -> {
                        if (attempt == 0) {
                            delay(1200L)
                            continue
                        }
                        return@withContext ValidationResult(false, "Server error ($code)", "Tap Go to retry.")
                    }
                    else -> return@withContext ValidationResult(false, "Server error ($code)", "")
                }
            } catch (_: Exception) {
                if (attempt == 0) {
                    delay(1200L)
                    continue
                }
                return@withContext ValidationResult(false, "Network error.", "Server waking up or offline.")
            } finally {
                try { conn?.disconnect() } catch (_: Exception) {}
            }
        }
        ValidationResult(false, "Network error.", "Server waking up or offline.")
    }
}
