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

/** Why a Mega link cannot be used, in terms a person can be shown. */
enum class MegaProblem { NOT_A_LINK, NO_KEY, BAD_KEY }

/** What reading a Mega link came to: the link, or the part of it that is missing. */
sealed class MegaRead {
    data class Ok(val link: MegaLink) : MegaRead()
    data class Bad(val problem: MegaProblem) : MegaRead()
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

    private val HANDLE = Regex("[A-Za-z0-9_-]{8}")
    private val MODERN = Regex("^/?(file|folder)/([A-Za-z0-9_-]+)")
    private val LEGACY = Regex("^/?#(F?)!([A-Za-z0-9_-]+)!([A-Za-z0-9_+/=-]+)")
    private val KEY_IN_QUERY = Regex("[?&]key=([A-Za-z0-9_+/=-]+)")

    /**
     * A Mega link in any of the forms Mega hands out, read without asking Mega anything.
     *
     * Mega has changed the shape of a share link more than once, and a link that is not read here
     * is a request Mega answers with -2 (its "invalid arguments"), which says nothing to the person
     * holding the link. So every form is read, and a link that cannot be read says which part is
     * missing instead of being sent.
     *
     * The forms:
     *  - `mega.nz/file/<handle>#<key>` and `mega.nz/folder/<handle>#<key>`, the current ones;
     *  - `mega.nz/#!<handle>!<key>` (file) and `mega.nz/#F!<handle>!<key>` (folder), the old ones;
     *  - any of those with a subfolder path after the key, a trailing slash before the `#`, the
     *    key given as `?key=<key>`, `www.` or no scheme at all, and `mega.io` or `mega.co.nz`.
     */
    fun read(text: String): MegaRead {
        val raw = text.trim()
        if (raw.isEmpty()) return MegaRead.Bad(MegaProblem.NOT_A_LINK)
        val tail = tail(raw) ?: return MegaRead.Bad(MegaProblem.NOT_A_LINK)

        LEGACY.find(tail)?.let { match ->
            val kind = if (match.groupValues[1] == "F") MegaLink.Kind.FOLDER else MegaLink.Kind.FILE
            return keyed(kind, match.groupValues[2], match.groupValues[3])
        }
        val modern = MODERN.find(tail) ?: return MegaRead.Bad(MegaProblem.NOT_A_LINK)
        val kind = if (modern.groupValues[1] == "folder") MegaLink.Kind.FOLDER else MegaLink.Kind.FILE
        val afterHash = if (tail.contains('#')) tail.substringAfter('#') else ""
        val keyText = if (afterHash.isNotEmpty()) {
            afterHash.substringBefore('/').substringBefore('?')
        } else {
            KEY_IN_QUERY.find(tail)?.groupValues?.get(1).orEmpty()
        }
        return keyed(kind, modern.groupValues[2], keyText)
    }

    /** Everything after the site name, so a link reads the same with or without its scheme. */
    private fun tail(raw: String): String? {
        for (host in listOf("mega.nz/", "mega.io/", "mega.co.nz/")) {
            if (raw.contains(host)) return raw.substringAfter(host)
        }
        // Something on another site is not a Mega link, whatever its path looks like.
        if (raw.contains("://") || raw.startsWith("www.")) return null
        // A link copied without its site: the path on its own is still the same link.
        return raw.removePrefix("/")
    }

    private fun keyed(kind: MegaLink.Kind, handleText: String, keyText: String): MegaRead {
        val handle = handleText.trim()
        // A Mega handle is always eight characters of base64url. Anything else is not a handle, and
        // sending it is what earns a -2.
        if (!HANDLE.matches(handle)) return MegaRead.Bad(MegaProblem.NOT_A_LINK)
        val keyBody = keyText.trim().substringBefore('?').substringBefore('/')
        if (keyBody.isEmpty()) return MegaRead.Bad(MegaProblem.NO_KEY)
        val key = decodeKey(keyBody) ?: return MegaRead.Bad(MegaProblem.BAD_KEY)
        // A folder key is 16 bytes and a file key 32. A key of another size is a link with a piece
        // cut off, which is also a -2 if it is sent.
        if (key.size != 16 && key.size != 32) return MegaRead.Bad(MegaProblem.BAD_KEY)
        return MegaRead.Ok(MegaLink(kind, handle, key))
    }

    /** The link, or null when it cannot be read; [problem] says why. */
    fun parse(link: String): MegaLink? = (read(link) as? MegaRead.Ok)?.link

    /** Why a link cannot be read, or null when it can. */
    fun problem(link: String): MegaProblem? = (read(link) as? MegaRead.Bad)?.problem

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
