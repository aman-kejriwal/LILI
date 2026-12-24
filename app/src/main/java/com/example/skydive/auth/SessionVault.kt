package com.example.skydive.auth

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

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
    private val file = File(context.noBackupFilesDir, "skydive_session.enc")

    private fun getOrCreateKey(): SecretKey {
        val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        val existing = ks.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    fun read(): GlideSession? {
        return try {
            if (!file.exists()) return null
            val bytes = file.readBytes()
            if (bytes.size <= IV_SIZE + 1) return null
            val iv = bytes.copyOfRange(0, IV_SIZE)
            val ciphertext = bytes.copyOfRange(IV_SIZE, bytes.size)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(TAG_BITS, iv))
            val plaintext = cipher.doFinal(ciphertext).decodeToString()
            GlideSession.fromJson(JSONObject(plaintext))
        } catch (_: Exception) {
            null
        }
    }

    fun write(session: GlideSession) {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val iv = cipher.iv
        val ciphertext = cipher.doFinal(session.toJson().toString().encodeToByteArray())
        val temp = File(file.parentFile, "${file.name}.tmp")
        temp.outputStream().use { out ->
            out.write(iv)
            out.write(ciphertext)
        }
        if (!temp.renameTo(file)) {
            temp.copyTo(file, overwrite = true)
            temp.delete()
        }
    }

    fun clear() {
        if (file.exists() && !file.delete()) {
            throw GlideException("Couldn't remove the saved sign-in.")
        }
    }

    private companion object {
        const val KEYSTORE_PROVIDER = "AndroidKeyStore"
        const val KEY_ALIAS = "skydive_session_key_v1"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_SIZE = 12
        const val TAG_BITS = 128
    }
}
