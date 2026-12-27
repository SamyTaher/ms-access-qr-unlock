package com.accessqr.unlock.data

import org.json.JSONObject

sealed class QrPayload {
    data class Login(
        val baseUrl: String,
        val pcId: String,
        val sid: String,
        val nonce: String,
        val expiresAtSec: Long
    ) : QrPayload()

    data class Pair(
        val baseUrl: String,
        val pcId: String,
        val pcLabel: String,
        val pairId: String,
        val deviceId: String,
        val secretHex: String,
        val username: String,
        val expiresAtSec: Long
    ) : QrPayload()

    data class Invalid(val reason: String) : QrPayload()
}

data class PairedPc(
    val pcId: String,
    val pcLabel: String,
    val baseUrl: String,
    val deviceId: String,
    val username: String,
    val secretHex: String,
    val pairedAt: String,
    val lastLoginAt: String? = null
)

data class ApiResult(
    val ok: Boolean,
    val message: String,
    val username: String? = null,
    val pcLabel: String? = null
)

object QrPayloadParser {
    fun parse(raw: String): QrPayload {
        return try {
            val obj = JSONObject(raw.trim())
            val version = obj.optInt("v", 0)
            if (version != 1) {
                return QrPayload.Invalid("صيغة الـ QR غير مدعومة (الإصدار غير متوافق)")
            }
            val type = obj.optString("t", "")
            val url = obj.optString("u", "").trimEnd('/')
            val pcId = obj.optString("pc", "")
            val exp = obj.optLong("e", 0L)

            if (url.isBlank() || pcId.isBlank()) {
                return QrPayload.Invalid("بيانات الـ QR ناقصة")
            }

            when (type) {
                "l" -> {
                    val sid = obj.optString("s", "")
                    val nonce = obj.optString("n", "")
                    if (sid.isBlank() || nonce.isBlank()) {
                        QrPayload.Invalid("كود تسجيل الدخول غير صالح")
                    } else {
                        QrPayload.Login(url, pcId, sid, nonce, exp)
                    }
                }
                "p" -> {
                    val pairId = obj.optString("p", "")
                    val deviceId = obj.optString("d", "")
                    val secretHex = obj.optString("k", "")
                    val username = obj.optString("usr", "")
                    val pcLabel = obj.optString("pn", pcId)
                    if (pairId.isBlank() || deviceId.isBlank() || secretHex.length < 32 || username.isBlank()) {
                        QrPayload.Invalid("كود ربط الموبايل غير صالح")
                    } else {
                        QrPayload.Pair(url, pcId, pcLabel, pairId, deviceId, secretHex, username, exp)
                    }
                }
                else -> QrPayload.Invalid("هذا الكود لا يخص برنامج MS Access QR Unlock")
            }
        } catch (_: Exception) {
            QrPayload.Invalid("هذا الكود ليس QR صالحاً لبرنامج MS Access")
        }
    }
}
