package com.example.skydive.auth

import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID

/**
 * Short-lived loopback redirect listener for the Codex OAuth PKCE flow.
 * Matches skydive-ios BrowserLogin behavior: listens on 127.0.0.1:1455/auth/callback,
 * verifies Host header and state, and never logs URLs or request bytes.
 */
class BrowserLogin {
    private val state = UUID.randomUUID().toString()
    val verifier: String = generateVerifier()

    fun authorizeUrl(clientId: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(verifier.encodeToByteArray())
        val challenge = Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
        return Uri.parse("https://auth.openai.com/oauth/authorize")
            .buildUpon()
            .appendQueryParameter("response_type", "code")
            .appendQueryParameter("client_id", clientId)
            .appendQueryParameter("redirect_uri", REDIRECT_URI)
            .appendQueryParameter("scope", "openid profile email offline_access")
            .appendQueryParameter("state", state)
            .appendQueryParameter("code_challenge", challenge)
            .appendQueryParameter("code_challenge_method", "S256")
            .appendQueryParameter("id_token_add_organizations", "true")
            .appendQueryParameter("codex_cli_simplified_flow", "true")
            .appendQueryParameter("originator", "glide")
            .build()
            .toString()
    }

    suspend fun waitForCode(onReady: suspend (String) -> Unit, clientId: String): String {
        return withContext(Dispatchers.IO) {
            val server = try {
                ServerSocket().apply {
                    reuseAddress = true
                    bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), PORT), 8)
                }
            } catch (_: Exception) {
                throw GlideException("Browser sign-in unavailable. Try the code option.")
            }
            try {
                withTimeout(300_000L) {
                    val url = authorizeUrl(clientId)
                    withContext(Dispatchers.Main) { onReady(url) }
                    server.soTimeout = 1000
                    while (true) {
                        val socket = try {
                            server.accept()
                        } catch (_: java.net.SocketTimeoutException) {
                            continue
                        }
                        val result = handleClient(socket)
                        if (result != null) {
                            return@withTimeout result
                        }
                    }
                    @Suppress("UNREACHABLE_CODE")
                    throw GlideException("Sign-in cancelled.")
                }
            } catch (_: kotlinx.coroutines.TimeoutCancellationException) {
                throw GlideException("Sign-in timed out. Try again.")
            } finally {
                runCatching { server.close() }
            }
        }
    }

    private fun handleClient(socket: Socket): String? {
        socket.use { client ->
            return try {
                client.soTimeout = 5000
                val input = client.getInputStream()
                val buf = ByteArrayOutputStream()
                val chunk = ByteArray(1024)
                var headerEnd = -1
                while (buf.size() < 16384) {
                    val read = input.read(chunk)
                    if (read <= 0) break
                    buf.write(chunk, 0, read)
                    val bytes = buf.toByteArray()
                    headerEnd = findHeaderEnd(bytes)
                    if (headerEnd >= 0) break
                }
                if (headerEnd < 0) return null
                val headerText = buf.toByteArray().copyOfRange(0, headerEnd).decodeToString()
                val lines = headerText.split("\r\n")
                val requestParts = lines.firstOrNull()?.split(" ") ?: return null
                if (requestParts.size != 3 || requestParts[0] != "GET") return null
                val hostOk = lines.any { it.equals("host: 127.0.0.1:$PORT", ignoreCase = true) }
                if (!hostOk) return null
                val uri = Uri.parse("http://127.0.0.1:$PORT${requestParts[1]}")
                if (uri.path != "/auth/callback") return null
                val states = uri.getQueryParameters("state")
                if (states.size != 1 || states[0] != state) return null
                val code = uri.getQueryParameter("code")
                val html = """
                    <!doctype html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
                    <title>Skydive</title></head>
                    <body style="font-family:system-ui,sans-serif;text-align:center;padding:48px 24px;background:#eef6ff;color:#172942;">
                    <h2>You're signed in</h2><p>Return to Skydive to finish.</p>
                    <script>setTimeout(function(){window.close();},400);</script>
                    </body></html>
                """.trimIndent()
                val body = html.encodeToByteArray()
                val response = buildString {
                    append("HTTP/1.1 200 OK\r\n")
                    append("Cache-Control: no-store\r\n")
                    append("Referrer-Policy: no-referrer\r\n")
                    append("Content-Type: text/html; charset=utf-8\r\n")
                    append("Content-Length: ${body.size}\r\n")
                    append("Connection: close\r\n\r\n")
                }.encodeToByteArray()
                client.getOutputStream().apply {
                    write(response)
                    write(body)
                    flush()
                }
                if (!code.isNullOrEmpty()) code
                else throw GlideException("Sign-in wasn't approved.")
            } catch (e: GlideException) {
                throw e
            } catch (_: Exception) {
                null
            }
        }
    }

    private fun findHeaderEnd(bytes: ByteArray): Int {
        for (i in 0..bytes.size - 4) {
            if (bytes[i] == '\r'.code.toByte() &&
                bytes[i + 1] == '\n'.code.toByte() &&
                bytes[i + 2] == '\r'.code.toByte() &&
                bytes[i + 3] == '\n'.code.toByte()
            ) {
                return i
            }
        }
        return -1
    }

    companion object {
        const val PORT = 1455
        const val REDIRECT_URI = "http://127.0.0.1:$PORT/auth/callback"

        private fun generateVerifier(): String {
            val bytes = ByteArray(48)
            SecureRandom().nextBytes(bytes)
            return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        }
    }
}
