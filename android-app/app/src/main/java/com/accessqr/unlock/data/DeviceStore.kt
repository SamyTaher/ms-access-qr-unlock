package com.accessqr.unlock.data

import android.content.Context
import com.accessqr.unlock.crypto.CryptoUtils
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Stores paired PCs in SharedPreferences with each HMAC secret encrypted by Android Keystore AES-256-GCM.
 */
class DeviceStore(context: Context) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun getAll(): List<PairedPc> {
        val raw = prefs.getString(KEY_DEVICES, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            val result = mutableListOf<PairedPc>()
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val encSecret = obj.optString("secret_enc", "")
                val plainSecret = try {
                    CryptoUtils.decryptSecret(encSecret)
                } catch (_: Exception) {
                    continue
                }
                result.add(
                    PairedPc(
                        pcId = obj.getString("pc_id"),
                        pcLabel = obj.optString("pc_label", obj.getString("pc_id")),
                        baseUrl = obj.getString("base_url"),
                        deviceId = obj.getString("device_id"),
                        username = obj.optString("username", ""),
                        secretHex = plainSecret,
                        pairedAt = obj.optString("paired_at", ""),
                        lastLoginAt = if (obj.isNull("last_login_at")) null else obj.optString("last_login_at")
                    )
                )
            }
            result
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun findByPcId(pcId: String): PairedPc? = getAll().firstOrNull { it.pcId == pcId }

    fun saveOrUpdate(pc: PairedPc) {
        val current = getAll().toMutableList()
        current.removeAll { it.pcId == pc.pcId }
        current.add(0, pc)
        persist(current)
    }

    fun updateLastLogin(pcId: String, newBaseUrl: String) {
        val nowStr = nowFormatted()
        val updated = getAll().map {
            if (it.pcId == pcId) it.copy(lastLoginAt = nowStr, baseUrl = newBaseUrl) else it
        }
        persist(updated)
    }

    fun remove(pcId: String) {
        val filtered = getAll().filterNot { it.pcId == pcId }
        persist(filtered)
    }

    private fun persist(list: List<PairedPc>) {
        val arr = JSONArray()
        for (pc in list) {
            val obj = JSONObject().apply {
                put("pc_id", pc.pcId)
                put("pc_label", pc.pcLabel)
                put("base_url", pc.baseUrl)
                put("device_id", pc.deviceId)
                put("username", pc.username)
                put("secret_enc", CryptoUtils.encryptSecret(pc.secretHex))
                put("paired_at", pc.pairedAt)
                if (pc.lastLoginAt != null) put("last_login_at", pc.lastLoginAt) else put("last_login_at", JSONObject.NULL)
            }
            arr.put(obj)
        }
        prefs.edit().putString(KEY_DEVICES, arr.toString()).apply()
    }

    companion object {
        private const val PREFS_NAME = "access_qr_unlock_store"
        private const val KEY_DEVICES = "paired_pcs_v1"

        fun nowFormatted(): String =
            SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date())
    }
}
