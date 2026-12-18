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
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener

/**
 * Gives Google's servers the account's token when the player streams a Drive file.
 *
 * The player asks for bytes by URL and knows nothing about accounts. This sits in front of the
 * ordinary network source: for a Drive URL it adds the one header Google needs, and for every other
 * URL, the phone's own files and the other drives, it does nothing at all.
 */
class DriveAuthDataSource(private val upstream: DataSource) : DataSource {

    private var currentUri: Uri? = null

    override fun addTransferListener(transferListener: TransferListener) {
        upstream.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        currentUri = dataSpec.uri
        val token = DriveTokens.forUrl(dataSpec.uri.toString())
        val spec = if (token == null) {
            dataSpec
        } else {
            dataSpec.withRequestHeaders(
                dataSpec.httpRequestHeaders + ("Authorization" to "Bearer $token")
            )
        }
        return upstream.open(spec)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
        upstream.read(buffer, offset, length)

    override fun getUri(): Uri? = upstream.uri ?: currentUri

    override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders

    override fun close() = upstream.close()

    /** Builds the sources the player uses, with the Drive header added where it is needed. */
    class Factory(private val upstream: DataSource.Factory) : DataSource.Factory {
        override fun createDataSource(): DataSource = DriveAuthDataSource(upstream.createDataSource())
    }
}
