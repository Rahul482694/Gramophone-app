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
import android.util.Log
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import java.io.IOException
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Plays a Mega file straight from Mega, decrypting it as it arrives.
 *
 * Mega stores every file AES-CTR encrypted with a key that only the account's listing can hand out,
 * so the bytes cannot be played as they come off the network. This source asks the account for the
 * file's link, opens it, and decrypts each read in place. A seek is handled by starting the counter
 * at the block the byte position falls in, which is what makes seeking inside a track work without
 * downloading what came before it.
 */
class MegaDataSource(private val upstream: DataSource) : DataSource {

    private var currentUri: Uri? = null
    private var cipher: Cipher? = null

    override fun addTransferListener(transferListener: TransferListener) {
        upstream.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        currentUri = dataSpec.uri
        // Everything that is not a Mega file goes straight through: this sits in front of every
        // stream the player opens, and a plain https link must not be touched by it.
        if (!isMega(dataSpec.uri.toString())) {
            cipher = null
            return upstream.open(dataSpec)
        }
        val handle = handleOf(dataSpec.uri)
            ?: throw IOException("not a mega file: ${dataSpec.uri}")
        val fileKey = MegaKeys.forHandle(handle)
            ?: throw IOException("no key remembered for $handle")
        // A file from a share link needs no account: the link itself carries its key.
        val url = if (fileKey.accountId.startsWith("share:")) {
            MegaShare.downloadUrl(handle)
        } else {
            val client = MegaSessions.forAccount(fileKey.accountId)
                ?: throw IOException("no mega account signed in for $handle")
            client.downloadUrl(handle)
        }
        val resolved = dataSpec.withUri(Uri.parse(url))
        val opened = upstream.open(resolved)
        // A fresh cipher at the byte the player asked for: CTR is a stream, so the counter has to
        // be moved to the right block and the rest of that block skipped.
        cipher = cipherAt(fileKey, dataSpec.position)
        return opened
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val read = upstream.read(buffer, offset, length)
        if (read <= 0) return read
        val active = cipher ?: return read
        val plain = active.update(buffer, offset, read)
        if (plain != null && plain.isNotEmpty()) {
            System.arraycopy(plain, 0, buffer, offset, plain.size)
            if (plain.size != read) return plain.size
        }
        return read
    }

    override fun getUri(): Uri? = upstream.uri ?: currentUri

    override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders

    override fun close() {
        cipher = null
        upstream.close()
    }

    /** Builds the sources the player uses, with Mega's decryption in front of the network. */
    class Factory(private val upstream: DataSource.Factory) : DataSource.Factory {
        override fun createDataSource(): DataSource = MegaDataSource(upstream.createDataSource())
    }

    companion object {
        private const val TAG = "MegaSource"
        private const val SCHEME = "mega"

        /** True when this URL is one of Mega's files rather than a plain link. */
        fun isMega(url: String?): Boolean = url?.startsWith("$SCHEME://") == true

        fun uri(handle: String): String = "$SCHEME://$handle"

        fun handleOf(uri: Uri?): String? {
            val text = uri?.toString() ?: return null
            if (!text.startsWith("$SCHEME://")) return null
            return text.removePrefix("$SCHEME://").substringBefore('/').substringBefore('?')
                .takeIf { it.isNotEmpty() }
        }

        /**
         * A cipher placed at [position] bytes into the file.
         *
         * Mega's counter is the file's nonce, with the number of the 16-byte block added to its low
         * eight bytes. The bytes before the position inside its own block are thrown away, because
         * a stream cipher has to run to reach them.
         */
        fun cipherAt(fileKey: MegaKeys.FileKey, position: Long): Cipher {
            val block = position / 16
            val inside = (position % 16).toInt()
            val counter = fileKey.nonce.copyOf(16)
            var carry = block
            var index = 15
            while (index >= 8 && carry > 0) {
                val sum = (counter[index].toLong() and 0xFF) + (carry and 0xFF)
                counter[index] = (sum and 0xFF).toByte()
                carry = (carry shr 8) + (sum shr 8)
                index--
            }
            val cipher = Cipher.getInstance("AES/CTR/NoPadding")
            cipher.init(
                Cipher.DECRYPT_MODE,
                SecretKeySpec(fileKey.key, "AES"),
                IvParameterSpec(counter)
            )
            if (inside > 0) {
                cipher.update(ByteArray(inside))
            }
            return cipher
        }

        fun log(message: String) = Log.i(TAG, message)
    }
}
