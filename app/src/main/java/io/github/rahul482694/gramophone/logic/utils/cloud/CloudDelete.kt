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
import android.util.Base64
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Deleting one file from a drive, on the drive and nowhere else.
 *
 * This is the only destructive thing the app does to something that is not on the phone, so it is
 * built to be narrow: one file at a time, only for the drives whose API is proven here (Pixeldrain
 * and Google Drive), and every answer - deleted, refused, unsupported - comes back as a sentence the
 * screen can show. Nothing local is touched: the phone's own files are not looked at, and the row
 * only disappears because the library is read again from the drive afterwards.
 */
object CloudDelete {

    private const val TAG = "CloudDelete"
    private const val PIXELDRAIN = "https://pixeldrain.com"
    private const val DRIVE = "https://www.googleapis.com"

    /** What a cloud row points at: the account that owns it and the file's id on the drive. */
    data class Target(val accountId: String, val fileId: String)

    /** The two things a delete can come to, in terms the screen can say out loud. */
    sealed class Result {
        object Deleted : Result()

        /** The drive said no, and this is what it said. */
        data class Refused(val reason: String) : Result()
    }

    /**
     * Reads a row's media id back into an account and a file.
     *
     * A cloud row's id is `cloud:<account>:<file>`, and a file id may itself contain colons (a
     * document id on a Drive folder does), so only the first two parts are split off.
     */
    fun targetOf(mediaId: String?): Target? {
        val text = mediaId?.trim().orEmpty()
        if (!text.startsWith("cloud:")) return null
        val rest = text.removePrefix("cloud:")
        val separator = rest.indexOf(':')
        if (separator <= 0 || separator == rest.length - 1) return null
        return Target(rest.substring(0, separator), rest.substring(separator + 1))
    }

    /** Deletes one file on the drive that owns it. Never touches the phone. */
    suspend fun delete(context: Context, account: DriveAccount, fileId: String): Result =
        withContext(Dispatchers.IO) {
            when (account.provider) {
                CloudProvider.PIXELDRAIN -> deleteOnPixeldrain(account, fileId)
                CloudProvider.GOOGLE_DRIVE -> deleteOnDrive(context, account, fileId)
                else -> Result.Refused("this drive does not support deleting from the app yet")
            }
        }

    private fun deleteOnPixeldrain(account: DriveAccount, fileId: String): Result {
        val key = account.apiKey.orEmpty()
        if (key.isEmpty()) return Result.Refused("the Pixeldrain key is missing")
        val credentials = Base64.encodeToString(":$key".toByteArray(), Base64.NO_WRAP)
        return request(
            url = "$PIXELDRAIN/api/file/$fileId",
            headers = mapOf("Authorization" to "Basic $credentials")
        )
    }

    private fun deleteOnDrive(context: Context, account: DriveAccount, fileId: String): Result {
        var token = account.accessToken.orEmpty()
        if (token.isEmpty()) {
            token = DriveSession.refresh(context, account.id)?.secret.orEmpty()
        }
        if (token.isEmpty()) return Result.Refused("the Google account is not signed in")
        var result = request(
            url = "$DRIVE/drive/v3/files/$fileId",
            headers = mapOf("Authorization" to "Bearer $token")
        )
        // A token that has run out is not a refusal; it is renewed once and the delete retried.
        if (result is Result.Refused && result.reason.startsWith("401")) {
            val renewed = DriveSession.refresh(context, account.id)?.secret
            if (renewed != null) {
                result = request(
                    url = "$DRIVE/drive/v3/files/$fileId",
                    headers = mapOf("Authorization" to "Bearer $renewed")
                )
            }
        }
        return result
    }

    /**
     * One DELETE, and the answer as a sentence.
     *
     * The status code is kept in the reason for the refusals the code cannot explain better, so a
     * person reading the dialog can say something useful to whoever runs the drive.
     */
    private fun request(url: String, headers: Map<String, String>): Result {
        val connection = try {
            URL(url).openConnection() as HttpURLConnection
        } catch (e: Exception) {
            Log.w(TAG, "could not open $url", e)
            return Result.Refused(e.message ?: "the request could not be made")
        }
        connection.connectTimeout = 20_000
        connection.readTimeout = 30_000
        connection.requestMethod = "DELETE"
        headers.forEach { (name, value) -> connection.setRequestProperty(name, value) }
        return try {
            val code = connection.responseCode
            val body = (if (code in 200..299) connection.inputStream else connection.errorStream)
                ?.bufferedReader()?.use { it.readText() }.orEmpty()
            when {
                code in 200..299 -> Result.Deleted
                code == 401 -> Result.Refused("401 the key or token was refused")
                code == 403 -> Result.Refused("403 this key is not allowed to delete")
                code == 404 -> Result.Refused("404 the file is no longer on the drive")
                else -> Result.Refused(
                    "$code " + body.take(200).ifEmpty { "the drive refused the request" }
                )
            }
        } catch (e: IOException) {
            Log.w(TAG, "delete failed for $url", e)
            Result.Refused(e.message ?: "the drive did not answer")
        } finally {
            connection.disconnect()
        }
    }
}
