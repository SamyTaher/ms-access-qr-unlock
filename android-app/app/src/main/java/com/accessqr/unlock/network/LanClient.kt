package com.accessqr.unlock.network

import android.os.Build
import com.accessqr.unlock.crypto.CryptoUtils
import com.accessqr.unlock.data.ApiResult
import com.accessqr.unlock.data.PairedPc
import com.accessqr.unlock.data.QrPayload
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL

/**
 * Local-network HTTP client with strict RFC1918 private IPv4 validation
 * so malicious QR codes cannot direct requests to public internet hosts.
 */
object LanClient {
    private const val CONNECT_TIMEOUT_MS = 4500
    private const val READ_TIMEOUT_MS = 6000

    fun isAllowedLanUrl(urlString: String): Boolean {
        return try {
            val uri = URI(urlString)
            if (uri.scheme != "http" && uri.scheme != "https") return false
            val host = uri.host ?: return false
            val parts = host.split(".")
            if (parts.size != 4) return false
            val octets = parts.map { it.toIntOrNull() ?: return false }
            if (octets.any { it < 0 || it > 255 }) return false
            val (a, b) = octets
            // Allow RFC1918 private LAN ranges + loopback (for testing)
            (a == 192 && b == 168) ||
                (a == 10) ||
                (a == 172 && b in 16..31) ||
                (a == 127)
        } catch (_: Exception) {
            false
        }
    }

    fun getDeviceFriendlyName(): String {
        val mfg = Build.MANUFACTURER.replaceFirstChar { it.uppercase() }
        val model = Build.MODEL
        return if (model.startsWith(mfg, ignoreCase = true)) model else "$mfg $model"
    }

    suspend fun ping(baseUrl: String): ApiResult = withContext(Dispatchers.IO) {
        if (!isAllowedLanUrl(baseUrl)) {
            return@withContext ApiResult(false, "العنوان ليس على الشبكة المحلية (LAN)")
        }
        try {
            val conn = (URL("${baseUrl.trimEnd('/')}/api/ping").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
            }
            val code = conn.responseCode
            val text = readStream(conn, code)
            conn.disconnect()
            if (code in 200..299) {
                val obj = JSONObject(text)
                val label = obj.optString("pc_label", "PC")
                ApiResult(true, "متصل بنجاح بجهاز: $label", pcLabel = label)
            } else {
                ApiResult(false, "الخادم غير متاح (HTTP $code)")
            }
        } catch (_: Exception) {
            ApiResult(false, "تعذر الوصول للكمبيوتر — تأكد إن الموبايل على نفس الواي فاي")
        }
    }

    suspend fun completePair(payload: QrPayload.Pair): ApiResult = withContext(Dispatchers.IO) {
        if (!isAllowedLanUrl(payload.baseUrl)) {
            return@withContext ApiResult(false, "رابط الربط ليس على نفس الشبكة المحلية")
        }
        val ts = System.currentTimeMillis() / 1000L
        val sigMsg = "pair|${payload.pairId}|${payload.deviceId}|$ts"
        val sig = CryptoUtils.hmacSha256Hex(payload.secretHex, sigMsg)

        val body = JSONObject().apply {
            put("pair_id", payload.pairId)
            put("device_id", payload.deviceId)
            put("device_name", getDeviceFriendlyName())
            put("ts", ts)
            put("sig", sig)
        }

        postJson("${payload.baseUrl}/api/pair/complete", body)
    }

    suspend fun approveLogin(payload: QrPayload.Login, pc: PairedPc): ApiResult = withContext(Dispatchers.IO) {
        if (!isAllowedLanUrl(payload.baseUrl)) {
            return@withContext ApiResult(false, "عنوان الكمبيوتر في الكود ليس على الشبكة المحلية")
        }
        val ts = System.currentTimeMillis() / 1000L
        val sigMsg = "login|${payload.sid}|${payload.nonce}|${pc.deviceId}|$ts"
        val sig = CryptoUtils.hmacSha256Hex(pc.secretHex, sigMsg)

        val body = JSONObject().apply {
            put("sid", payload.sid)
            put("device_id", pc.deviceId)
            put("ts", ts)
            put("sig", sig)
        }

        postJson("${payload.baseUrl}/api/login/approve", body)
    }

    private fun postJson(urlStr: String, body: JSONObject): ApiResult {
        return try {
            val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
            }
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { writer ->
                writer.write(body.toString())
                writer.flush()
            }
            val code = conn.responseCode
            val text = readStream(conn, code)
            conn.disconnect()

            val obj = try {
                JSONObject(text)
            } catch (_: Exception) {
                JSONObject()
            }
            val ok = obj.optBoolean("ok", code in 200..299)
            val msg = obj.optString(
                "message",
                if (ok) "تم التنفيذ بنجاح" else "فشل الطلب (HTTP $code)"
            )
            val user = if (obj.has("username") && !obj.isNull("username")) obj.optString("username") else null
            val pcLabel = if (obj.has("pc_label") && !obj.isNull("pc_label")) obj.optString("pc_label") else null
            ApiResult(ok, msg, username = user, pcLabel = pcLabel)
        } catch (_: Exception) {
            ApiResult(false, "تعذر الاتصال بالكمبيوتر على نفس الشبكة — تأكد من تشغيل الخادم والواي فاي")
        }
    }

    private fun readStream(conn: HttpURLConnection, code: Int): String {
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        if (stream == null) return ""
        return BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { it.readText() }
    }
}
