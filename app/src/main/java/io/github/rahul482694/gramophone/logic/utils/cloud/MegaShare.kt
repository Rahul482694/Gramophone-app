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

import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicInteger

/** What a Mega link points at: one file, or a folder with everything in it. */
data class MegaLink(
    val kind: Kind,
    val handle: String,
    val key: ByteArray
) {
    enum class Kind { FILE, FOLDER }
}

/**
 * A Mega link, read without signing in.
 *
 * Mega's share links carry the key in the link itself: everything after the `#` is the key that
 * decrypts the file, or the folder key that decrypts every key inside it. That is why a link works
 * with no account and no application key, and why the same AES-CTR path that plays an account's
 * files plays these too.
 *
 * The link's key is base64url without padding, which is not the same alphabet as the rest of Mega's
 * API, so it is decoded here rather than with the standard decoder.
 */
object MegaShare {

    private const val TAG = "MegaShare"
    private const val BASE = "https://g.api.mega.co.nz"
    private val sequence = AtomicInteger(0)

    /** Reads `https://mega.nz/file/<handle>#<key>` or `https://mega.nz/folder/<handle>#<key>`. */
    fun parse(link: String): MegaLink? {
        val text = link.trim()
        if (text.isEmpty()) return null
        val kind = when {
            text.contains("/file/") -> MegaLink.Kind.FILE
            text.contains("/folder/") -> MegaLink.Kind.FOLDER
            else -> return null
        }
        val afterMarker = text.substringAfter(if (kind == MegaLink.Kind.FILE) "/file/" else "/folder/")
        val handle = afterMarker.substringBefore('#').substringBefore('?').substringBefore('/')
        if (handle.length < 6) return null
        val keyText = afterMarker.substringAfter('#', "").substringBefore('/').substringBefore('?')
        if (keyText.length < 16) return null
        val key = decodeKey(keyText) ?: return null
        return MegaLink(kind, handle, key)
    }

    /** base64url, unpadded, which is what a Mega link carries. */
    fun decodeKey(text: String): ByteArray? {
        val padded = text.replace('-', '+').replace('_', '/')
            .let { if (it.length % 4 == 0) it else it + "=".repeat(4 - it.length % 4) }
        return runCatching { android.util.Base64.decode(padded, android.util.Base64.DEFAULT) }.getOrNull()
    }

    /**
     * Everything inside a folder link.
     *
     * Each node's key comes back wrapped with the link's own key, so it is unwrapped here and the
     * name decrypted with it: a folder's contents are named only in the link holder's key.
     */
    fun folderEntries(link: MegaLink): List<CloudFile> {
        if (link.kind != MegaLink.Kind.FOLDER) throw IOException("that link is not a folder")
        val folderKey = link.key.copyOf(16)
        val payload = JSONArray().put(
            JSONObject()
                .put("a", "f")
                .put("c", 1)
                .put("r", 1)
                .put("ca", 1)
                .put("p", link.handle)
        ).toString()
        val answer = post(payload)
        val root = runCatching { JSONArray(answer).getJSONObject(0) }.getOrNull()
            ?: throw IOException("mega did not answer the folder: ${answer.take(200)}")
        val array = root.optJSONArray("f") ?: return emptyList()
        val out = ArrayList<CloudFile>(array.length())
        for (index in 0 until array.length()) {
            val node = array.optJSONObject(index) ?: continue
            val handle = node.optString("h")
            if (handle.isEmpty()) continue
            val type = node.optInt("t", MegaNode.TYPE_FILE)
            val rawKey = runCatching { MegaCrypto.decode(node.optString("k").substringAfter(':')) }
                .getOrNull()
            val nodeKey = rawKey?.let {
                runCatching { MegaCrypto.aesDecrypt(it, folderKey) }.getOrNull()
            }
            val name = runCatching {
                MegaClient.nodeName(node.optString("a"), nodeKey?.copyOfRange(0, 16))
            }.getOrDefault("")
            val file = CloudFile(
                id = handle,
                name = name.ifEmpty { handle },
                size = node.optLong("s", 0L),
                mimeType = "",
                isFolder = type == MegaNode.TYPE_FOLDER
            )
            if (nodeKey != null && nodeKey.size >= 32) {
                MegaKeys.remember(handle, nodeKey.copyOfRange(0, 16), nodeKey.copyOfRange(16, 32), "share:${link.handle}")
            }
            out.add(file)
        }
        MegaShares.remember(link.handle, linkText(link))
        Log.i(TAG, "the folder link holds ${out.size} node(s)")
        return out
    }

    /** The link in the form the player needs it again: handle and key, nothing else. */
    fun linkText(link: MegaLink): String =
        "mega:" + (if (link.kind == MegaLink.Kind.FOLDER) "folder" else "file") + ":" +
                link.handle + ":" + android.util.Base64.encodeToString(
            link.key, android.util.Base64.NO_WRAP or android.util.Base64.URL_SAFE
        ).trimEnd('=')

    /** One file link, as a single entry with its own name and size. */
    fun fileEntry(link: MegaLink): CloudFile {
        if (link.kind != MegaLink.Kind.FILE) throw IOException("that link is not a file")
        val payload = JSONArray()
            .put(JSONObject().put("a", "g").put("g", 1).put("p", link.handle))
            .toString()
        val answer = post(payload)
        val object0 = runCatching { JSONArray(answer).getJSONObject(0) }.getOrNull()
            ?: throw IOException("mega did not answer the file: ${answer.take(200)}")
        // A file link's key is the file's own key and nonce, so it is remembered as it is.
        val key = link.key.copyOfRange(0, 16)
        val nonce = if (link.key.size >= 32) link.key.copyOfRange(16, 32) else ByteArray(16)
        MegaKeys.remember(link.handle, key, nonce, "share:${link.handle}")
        MegaShares.remember(link.handle, linkText(link))
        val name = runCatching {
            MegaClient.nodeName(object0.optString("at"), key)
        }.getOrDefault("")
        return CloudFile(
            id = link.handle,
            name = name.ifEmpty { link.handle },
            size = object0.optLong("s", 0L),
            mimeType = ""
        )
    }

    /** The URL a shared file's bytes come from. A public file needs no session to ask for it. */
    fun downloadUrl(handle: String): String {
        val payload = JSONArray()
            .put(JSONObject().put("a", "g").put("g", 1).put("p", handle))
            .toString()
        val answer = post(payload)
        val object0 = runCatching { JSONArray(answer).getJSONObject(0) }.getOrNull()
            ?: throw IOException("mega gave no link for $handle: ${answer.take(200)}")
        val url = object0.optString("g")
        if (url.isEmpty()) throw IOException("mega gave no link for $handle")
        return url
    }

    private fun post(payload: String): String {
        val id = sequence.incrementAndGet()
        val connection = URL("$BASE/cs?id=$id").openConnection() as HttpURLConnection
        connection.connectTimeout = 20_000
        connection.readTimeout = 30_000
        connection.requestMethod = "POST"
        connection.doOutput = true
        connection.setRequestProperty("Content-Type", "application/json")
        try {
            connection.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code !in 200..299 && text.isEmpty()) throw IOException("mega answered $code")
            return text
        } finally {
            connection.disconnect()
        }
    }
}
