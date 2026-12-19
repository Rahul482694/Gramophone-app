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

import android.net.Uri
import android.util.Base64
import android.util.Log
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import java.io.IOException

/**
 * Gives each drive the credential it wants when the player streams one of its files.
 *
 * The player asks for bytes by URL and knows nothing about accounts. This sits in front of the
 * ordinary network source: for a Drive file it adds the account's token, for a GoFile file the
 * account's cookie, and for a Pixeldrain file the key, which is only sent after the plain request
 * is refused, because a public Pixeldrain file streams without it and should keep doing so.
 *
 * A refusal that a credential can fix is retried once, with a renewed credential where the drive
 * can renew one: that is what keeps Drive playing after its hour is up instead of stopping with a
 * 401 in the middle of a track. Everything else, his own files and any other URL, is passed
 * through untouched.
 */
class CloudAuthDataSource(private val upstream: DataSource) : DataSource {

    private var currentUri: Uri? = null

    override fun addTransferListener(transferListener: TransferListener) {
        upstream.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        currentUri = dataSpec.uri
        val url = dataSpec.uri.toString()
        val credential = CloudAuth.forUrl(url)
        // Pixeldrain serves a public file to anyone, so its key is a fallback rather than a
        // requirement; Google and GoFile will not answer at all without theirs.
        val first = when {
            credential == null -> dataSpec
            credential.scheme == CloudAuth.Scheme.BASIC -> dataSpec
            else -> withCredential(dataSpec, credential)
        }
        return try {
            upstream.open(first)
        } catch (e: IOException) {
            val code = (e as? HttpDataSource.InvalidResponseCodeException)?.responseCode ?: -1
            if (code != 401 && code != 403) throw e
            val retry = retrySpec(dataSpec, url, credential) ?: throw e
            Log.i(TAG, "the drive refused the request ($code), asking again with its own credential")
            runCatching { upstream.close() }
            upstream.open(retry)
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
        upstream.read(buffer, offset, length)

    override fun getUri(): Uri? = upstream.uri ?: currentUri

    override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders

    override fun close() = upstream.close()

    /**
     * The same request with a credential the drive should accept: the one already known when it
     * simply was not sent, or a renewed one when the old one has died.
     */
    private fun retrySpec(dataSpec: DataSpec, url: String, known: CloudAuth.Credential?): DataSpec? {
        if (known != null) {
            val renewed = if (known.scheme == CloudAuth.Scheme.BEARER) {
                CloudAuth.refresh(url) ?: known
            } else {
                known
            }
            return withCredential(dataSpec, renewed)
        }
        return CloudAuth.refresh(url)?.let { withCredential(dataSpec, it) }
    }

    private fun withCredential(dataSpec: DataSpec, credential: CloudAuth.Credential): DataSpec {
        val header = when (credential.scheme) {
            CloudAuth.Scheme.BEARER -> "Authorization" to "Bearer ${credential.secret}"
            CloudAuth.Scheme.BASIC -> "Authorization" to
                    "Basic " + Base64.encodeToString(
                        ":${credential.secret}".toByteArray(),
                        Base64.NO_WRAP
                    )
            CloudAuth.Scheme.COOKIE -> "Cookie" to "accountToken=${credential.secret}"
        }
        return dataSpec.withRequestHeaders(dataSpec.httpRequestHeaders + header)
    }

    /** Builds the sources the player uses, with each drive's credential added where it is needed. */
    class Factory(private val upstream: DataSource.Factory) : DataSource.Factory {
        override fun createDataSource(): DataSource = CloudAuthDataSource(upstream.createDataSource())
    }

    private companion object {
        const val TAG = "CloudAuth"
    }
}
