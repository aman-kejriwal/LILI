package com.example.skydive.auth

import android.content.Context
import org.json.JSONObject
import java.io.File

data class GlideSession(
    val access: String,
    val refresh: String?,
    val accountId: String?,
    val expiresAtMs: Long?,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("access", access)
        if (!refresh.isNullOrEmpty()) put("refresh", refresh)
        if (!accountId.isNullOrEmpty()) put("account_id", accountId)
        if (expiresAtMs != null) put("expires_at_ms", expiresAtMs)
    }

    companion object {
        fun fromJson(obj: JSONObject): GlideSession? {
            val access = obj.optString("access", "").takeIf { it.isNotEmpty() } ?: return null
            return GlideSession(
                access = access,
                refresh = obj.optString("refresh", "").takeIf { it.isNotEmpty() },
                accountId = obj.optString("account_id", "").takeIf { it.isNotEmpty() },
                expiresAtMs = if (obj.has("expires_at_ms") && !obj.isNull("expires_at_ms")) {
                    obj.optLong("expires_at_ms")
                } else null,
            )
        }
    }
}

/**
 * Encrypts the ChatGPT session using an Android Keystore AES-256-GCM key and
 * stores it in noBackupFilesDir so it never leaves the device via backup.
 */
class SessionVault(context: Context) {
    private val file = KeystoreFile(File(context.noBackupFilesDir, "skydive_session.enc"), "skydive_session_key_v1")

    fun read(): GlideSession? = try {
        file.read()?.let { GlideSession.fromJson(JSONObject(it)) }
    } catch (_: Exception) {
        null
    }

    fun write(session: GlideSession) = file.write(session.toJson().toString())

    fun clear() {
        if (!file.clear()) throw GlideException("Couldn't remove the saved sign-in.")
    }
}
