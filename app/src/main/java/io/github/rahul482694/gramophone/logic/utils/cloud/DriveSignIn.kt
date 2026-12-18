/*
 *     Copyright (C) 2026 Rahul Bishnoi
 *
 *     Gramophone is free software: you can redistribute it and/or modify
 *     it under the terms of the GNU General Public License as published by
 *     the Free Software Foundation, either version 3 of the License, or
 *     (at your option) any later version.
 *
 *     Gramophone is distributed in the hope that it will be useful,
 *     but WITHOUT ANY WARRANTY; without even the implied warranty of
 *     MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *     GNU General Public License for more details.
 *
 *     You should have received a copy of the GNU General Public License
 *     along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */
package io.github.rahul482694.gramophone.logic.utils.cloud

import android.content.Context
import android.content.Intent
import android.net.Uri
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.ServerSocket
import java.net.URL
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * Signs the app in to Google, the way an installed app is meant to.
 *
 * There is no key to type for a Google account, and Google will not let an app read a person's own
 * Drive without that person agreeing to it in Google's own page. So the app opens that page in the
 * browser and waits for Google to send the answer back to a port on the phone itself. The exchange
 * is protected by PKCE: the app makes a one-time secret, sends only its hash to Google, and proves
 * it knew the secret when it swaps the code for tokens. That is what makes it safe for an installed
 * app, whose "secret" is not a secret at all.
 */
object DriveSignIn {

    /** The address Google sends the answer back to. Registered on the OAuth client. */
    const val REDIRECT_URI = "http://localhost:8765"

    private const val AUTH_ENDPOINT = "https://accounts.google.com/o/oauth2/v2/auth"
    private const val TOKEN_ENDPOINT = "https://oauth2.googleapis.com/token"

    /** What a finished sign-in produced. */
    data class Tokens(val accessToken: String, val refreshToken: String?)

    private fun randomVerifier(): String {
        val bytes = ByteArray(64)
        SecureRandom().nextBytes(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    private fun challengeFor(verifier: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII))
        return Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
    }

    /**
     * Runs the whole sign-in and returns the tokens, or null if it did not finish.
     *
     * The browser is opened on the main thread and the answer is waited for on this one; the caller
     * runs it off the main thread.
     */
    fun signIn(context: Context, clientId: String, clientSecret: String): Tokens? {
        if (clientId.isBlank()) return null
        val verifier = randomVerifier()
        val challenge = challengeFor(verifier)
        val authUrl = Uri.parse(AUTH_ENDPOINT).buildUpon()
            .appendQueryParameter("client_id", clientId)
            .appendQueryParameter("redirect_uri", REDIRECT_URI)
            .appendQueryParameter("response_type", "code")
            .appendQueryParameter("scope", GoogleDriveClient.SCOPE)
            .appendQueryParameter("code_challenge", challenge)
            .appendQueryParameter("code_challenge_method", "S256")
            .appendQueryParameter("access_type", "offline")
            .appendQueryParameter("prompt", "consent")
            .build()

        val server = ServerSocket(8765, 1, java.net.InetAddress.getByName("127.0.0.1"))
        try {
            val intent = Intent(Intent.ACTION_VIEW, authUrl)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)

            val socket = server.accept()
            val request = socket.getInputStream().bufferedReader().use { reader: BufferedReader ->
                reader.readLine().orEmpty()
            }
            val code = Uri.parse("http://localhost" + request.substringAfter(' ', "").substringBefore(' '))
                .getQueryParameter("code")
            val page = "<html><body style='font-family:sans-serif;padding:2em'>" +
                    "<h3>Gramophone is signed in.</h3><p>You can close this page and go back to the app.</p>" +
                    "</body></html>"
            socket.getOutputStream().write(
                ("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\n" +
                        "Content-Length: ${page.toByteArray().size}\r\nConnection: close\r\n\r\n$page")
                    .toByteArray()
            )
            socket.close()
            if (code.isNullOrEmpty()) return null
            return exchange(code, verifier, clientId, clientSecret)
        } finally {
            runCatching { server.close() }
        }
    }

    private fun exchange(code: String, verifier: String, clientId: String, clientSecret: String): Tokens? {
        val body = StringBuilder()
            .append("client_id=").append(Uri.encode(clientId))
            .append("&redirect_uri=").append(Uri.encode(REDIRECT_URI))
            .append("&grant_type=authorization_code")
            .append("&code=").append(Uri.encode(code))
            .append("&code_verifier=").append(Uri.encode(verifier))
        if (clientSecret.isNotBlank()) {
            body.append("&client_secret=").append(Uri.encode(clientSecret))
        }
        val connection = URL(TOKEN_ENDPOINT).openConnection() as HttpURLConnection
        connection.requestMethod = "POST"
        connection.doOutput = true
        connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
        connection.connectTimeout = 20_000
        connection.readTimeout = 30_000
        connection.outputStream.use { it.write(body.toString().toByteArray()) }
        val text = try {
            val code_ = connection.responseCode
            val stream = if (code_ in 200..299) connection.inputStream else connection.errorStream
            stream?.bufferedReader()?.use { it.readText() }.orEmpty()
        } finally {
            connection.disconnect()
        }
        return parseTokens(text)
    }

    /** Uses the refresh token to get a fresh access token when the old one has run out. */
    fun refresh(refreshToken: String, clientId: String, clientSecret: String): Tokens? {
        if (refreshToken.isBlank() || clientId.isBlank()) return null
        val body = StringBuilder()
            .append("client_id=").append(Uri.encode(clientId))
            .append("&grant_type=refresh_token")
            .append("&refresh_token=").append(Uri.encode(refreshToken))
        if (clientSecret.isNotBlank()) {
            body.append("&client_secret=").append(Uri.encode(clientSecret))
        }
        val connection = URL(TOKEN_ENDPOINT).openConnection() as HttpURLConnection
        connection.requestMethod = "POST"
        connection.doOutput = true
        connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
        connection.connectTimeout = 20_000
        connection.readTimeout = 30_000
        connection.outputStream.use { it.write(body.toString().toByteArray()) }
        val text = try {
            connection.inputStream.bufferedReader().use { it.readText() }
        } catch (e: Exception) {
            return null
        } finally {
            connection.disconnect()
        }
        return parseTokens(text)
    }

    private fun parseTokens(json: String): Tokens? {
        val root = runCatching { JSONObject(json) }.getOrNull() ?: return null
        val access = root.optString("access_token")
        if (access.isEmpty()) return null
        val refresh = root.optString("refresh_token").takeIf { it.isNotEmpty() }
        return Tokens(access, refresh)
    }
}
