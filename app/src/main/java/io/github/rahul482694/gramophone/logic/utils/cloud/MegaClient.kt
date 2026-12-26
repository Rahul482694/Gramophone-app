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
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger

/** One thing in the account's drive: a folder or a file, with the name Mega encrypted. */
data class MegaNode(
    val handle: String,
    val parent: String,
    val type: Int,
    val size: Long,
    val name: String,
    /** The file's own key and nonce, which is what its bytes are encrypted with. */
    val key: ByteArray?,
    val nonce: ByteArray?
) {
    val isFolder: Boolean get() = type == TYPE_FOLDER
    val isFile: Boolean get() = type == TYPE_FILE

    companion object {
        const val TYPE_FILE = 0
        const val TYPE_FOLDER = 1
        const val TYPE_ROOT = 2
    }
}

/** A signed-in Mega account: the session id every call carries and the key the nodes hang from. */
data class MegaSession(
    val sessionId: String,
    val masterKey: ByteArray
)

/**
 * Talks to Mega's own API.
 *
 * Mega has no key that can read an account's files: the whole drive is encrypted with a key that
 * only exists after the password has been turned into one, and the listing comes back with every
 * name and every file key encrypted. So this does what the official client does: derive the key,
 * sign in, unwrap the account's master key, and decrypt the names and the file keys here.
 *
 * Nothing of his is sent anywhere except the login and the listing requests, and no key ever leaves
 * the phone.
 */
class MegaClient(
    private val email: String,
    private val password: String,
    private val baseUrl: String = "https://g.api.mega.co.nz",
    private val connectTimeoutMs: Int = 20_000,
    private val readTimeoutMs: Int = 30_000
) {

    companion object {
        private const val TAG = "MegaClient"

        /** Mega answers a failure as a negative number in place of the answer object. */
        fun errorOf(json: String): Int? {
            val text = json.trim()
            if (!text.startsWith("[")) return null
            val array = runCatching { JSONArray(text) }.getOrNull() ?: return null
            if (array.length() == 0) return null
            val first = array.opt(0)
            return when {
                first is Int && first < 0 -> first
                first is JSONObject && first.has("e") -> first.optInt("e").takeIf { it < 0 }
                else -> null
            }
        }

        /**
         * A node's name, which Mega keeps as encrypted JSON attributes.
         *
         * Shared by the account path and the share-link path: both get the same blob and the same
         * kind of key.
         */
        fun nodeName(attributes: String, fileKey: ByteArray?): String {
            if (attributes.isEmpty() || fileKey == null) return ""
            val raw = runCatching { MegaCrypto.decode(attributes) }.getOrNull() ?: return ""
            val plain = runCatching { MegaCrypto.aesDecrypt(raw, fileKey) }.getOrNull() ?: return ""
            val text = String(plain, Charsets.UTF_8).trim { it <= ' ' || it == '\u0000' }
            return runCatching { JSONObject(text).optString("n") }.getOrNull().orEmpty()
        }

        /** What a Mega error number means, in a line a person can read. */
        fun describeError(code: Int): String = when (code) {
            -1 -> "the request was not understood"
            -2 -> "Mega refused the request"
            -3 -> "that is not the right password"
            -4 -> "the request was rate limited"
            -9 -> "the file does not exist any more"
            -11 -> "the account was blocked"
            -16 -> "the account is blocked for too many failed sign-ins"
            else -> "Mega answered $code"
        }
    }

    private val slots = 262144
    private val slotBytes = 48
    private val counterBytes = 4
    private val maxTries = 8_000_000

    private val sequence = AtomicInteger(0)
    private var session: MegaSession? = null

    private fun request(payload: String, sid: String? = null, extraQuery: String = ""): String {
        val id = sequence.incrementAndGet()
        val suffix = if (sid.isNullOrEmpty()) "" else "&sid=$sid"
        var cash: String? = null
        var attempt = 0
        while (true) {
            attempt++
            val connection =
                URL("$baseUrl/cs?id=$id$suffix$extraQuery").openConnection() as HttpURLConnection
            connection.connectTimeout = connectTimeoutMs
            connection.readTimeout = readTimeoutMs
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json")
            cash?.let { connection.setRequestProperty("X-Hashcash", it) }
            try {
                connection.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
                val code = connection.responseCode
                if (code == 402 && attempt == 1) {
                    // Mega charges a sign-in with a proof of work: the 402 carries a challenge in
                    // X-Hashcash and the request goes again with the answer to it. Without the
                    // answer the API looks like it refused the request shape, which is what this
                    // used to read as.
                    val challenge = connection.getHeaderField("X-Hashcash").orEmpty()
                    cash = solveHashCash(challenge)
                        ?: throw IOException("mega asked for a proof of work it did not describe")
                    continue
                }
                val stream = if (code in 200..299) connection.inputStream else connection.errorStream
                val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
                if (code !in 200..299 && text.isEmpty()) {
                    throw IOException("mega answered $code")
                }
                errorOf(text)?.let { throw IOException(describeError(it)) }
                return text
            } finally {
                connection.disconnect()
            }
        }
    }

    /**
     * The answer to a Mega hashcash challenge, which the API wants before it will sign anyone in.
     *
     * The challenge names an easiness and a token. The token is written into every slot of a fixed
     * buffer, a counter is counted up in the four bytes in front of it, and the buffer is hashed
     * until the first four bytes of the hash come out under the threshold the easiness sets. The
     * counter that got there, base64url, is the answer, and the header that goes back is
     * `1:<token>:<answer>`. It is a few hundred hashes of 12 MB, so a couple of seconds of work,
     * and it is done here rather than shipped to a server.
     */
    private fun solveHashCash(challenge: String): String? {
        val parts = challenge.split(":")
        if (parts.size != 4 || parts[0] != "1") return null
        val easiness = parts[1].toIntOrNull() ?: return null
        val token = MegaCrypto.decodeUrl(parts[3])
        if (token.isEmpty()) return null
        val threshold = ((((easiness and 63) shl 1) + 1).toLong()) shl (((easiness shr 6) * 7) + 3)
        val slot = ByteArray(slotBytes)
        System.arraycopy(token, 0, slot, 0, minOf(token.size, slotBytes))
        val buffer = ByteBuffer.allocate(counterBytes + slots * slotBytes)
            .order(ByteOrder.LITTLE_ENDIAN)
        for (index in 0 until slots) {
            buffer.position(counterBytes + index * slotBytes)
            buffer.put(slot)
        }
        val bytes = buffer.array()
        val digest = MessageDigest.getInstance("SHA-256")
        val counter = ByteArray(counterBytes)
        val cash = ByteArray(counterBytes)
        var tries = 0
        while (tries < maxTries) {
            tries++
            var carry = 1
            for (index in 0 until counterBytes) {
                val value = (cash[index].toInt() and 0xFF) + carry
                cash[index] = value.toByte()
                carry = if (value > 0xFF) 1 else 0
                if (carry == 0) break
            }
            System.arraycopy(cash, 0, bytes, 0, counterBytes)
            digest.update(bytes, 0, bytes.size)
            val hash = digest.digest()
            val value = ((hash[0].toLong() and 0xFF) shl 24) or
                ((hash[1].toLong() and 0xFF) shl 16) or
                ((hash[2].toLong() and 0xFF) shl 8) or
                (hash[3].toLong() and 0xFF)
            if (value <= threshold) {
                System.arraycopy(cash, 0, counter, 0, counterBytes)
                return "1:" + parts[3] + ":" + MegaCrypto.urlSafeRaw(counter)
            }
        }
        return null
    }

    /** What Mega says about the account before a sign-in: the version and the salt. */
    private fun prelogin(address: String): JSONObject? {
        val payload = JSONArray().put(JSONObject().put("a", "us0").put("user", address)).toString()
        val answer = runCatching { request(payload) }.getOrNull() ?: return null
        return runCatching { JSONArray(answer).getJSONObject(0) }.getOrNull()
    }

    /** Signs in and keeps the session, so the calls after it carry the same id. */
    fun login(): MegaSession {
        session?.let { return it }
        val address = email.trim().lowercase()
        // The pre-login says which version of the password recipe the account uses and, for a
        // version 2 account, the salt the password is stretched with. A version 1 account has no
        // salt and keeps the old recipe.
        val pre = prelogin(address)
        val version = pre?.optInt("v", 1) ?: 1
        val saltText = pre?.optString("s").orEmpty()
        val passwordKey: ByteArray
        val handle: String
        var stretched: ByteArray? = null
        if (version >= 2 && saltText.isNotEmpty()) {
            stretched = MegaCrypto.stretchPassword(password, MegaCrypto.decodeUrl(saltText))
            passwordKey = stretched.copyOfRange(0, 16)
            handle = MegaCrypto.urlSafeRaw(stretched.copyOfRange(16, 32))
        } else {
            passwordKey = MegaCrypto.passwordKey(password)
            handle = MegaCrypto.userHandle(address)
        }
        // `sek` is a random session key the answer's `k` may come back encrypted with; Mega wants
        // it on every sign-in even when the account is still on the old shape.
        val sek = ByteArray(16).also { java.security.SecureRandom().nextBytes(it) }
        val payload = JSONArray().put(
            JSONObject()
                .put("a", "us")
                .put("user", address)
                .put("uh", handle)
                .put("sek", MegaCrypto.urlSafeRaw(sek))
        ).toString()
        val answer = request(payload)
        val object0 = runCatching { JSONArray(answer).getJSONObject(0) }.getOrNull()
            ?: throw IOException("mega did not answer the sign-in: ${answer.take(200)}")
        val masterKey = if (version >= 2 && saltText.isNotEmpty()) {
            // A version 2 answer carries the master key wrapped in AES with the stretched password,
            // which is the whole of it: the private key that opens the session id is itself
            // encrypted with this key, so it cannot be opened before it.
            MegaCrypto.aesDecrypt(MegaCrypto.decode(object0.optString("k")), passwordKey)
                .let { if (it.size > 32) it.copyOfRange(0, 32) else it }
        } else {
            MegaCrypto.sessionKey(
                k = object0.optString("k"),
                privk = object0.optString("privk"),
                passwordKey = passwordKey
            )
        }
        // TEMPORARY diagnostics: what Mega actually sent, so the next run says which step is wrong
        // instead of only that the key did not parse. Removed once the sign-in passes.
        println(
            "mega debug: v=$version salt=${saltText.length} k=${object0.optString("k").length} " +
                "mk=${masterKey.size} privk=${object0.optString("privk").length} " +
                "csid=${object0.optString("csid").length} keys=" + object0.keys().asSequence().toList()
        )
        val sid = object0.optString("tsid").ifEmpty {
            try {
                MegaCrypto.sessionIdOf(
                    csid = object0.optString("csid"),
                    privk = object0.optString("privk"),
                    masterKey = masterKey
                )
            } catch (e: Exception) {
                // TEMPORARY: which key opens the private key, and how big everything is.
                // TEMPORARY: every key this flow could plausibly use, so one run names the right
                // one instead of one candidate per run. Sizes and heads only, never key material.
                val kText = object0.optString("k")
                val privkText = object0.optString("privk")
                val rawK = runCatching { MegaCrypto.decode(kText) }.getOrNull() ?: ByteArray(16)
                val str = stretched
                val candidates = listOf(
                    "rawK" to rawK,
                    "aesKpass" to masterKey,
                    "aesKsek" to runCatching { MegaCrypto.aesDecrypt(rawK, sek) }.getOrDefault(ByteArray(16)),
                    "aesKstr32" to (str?.let { runCatching { MegaCrypto.aesDecrypt(rawK, it) }.getOrNull() } ?: ByteArray(16)),
                    "str32" to (str ?: ByteArray(32)),
                    "str16" to passwordKey,
                    "pass32" to (passwordKey + passwordKey)
                )
                throw IOException(
                    "${e.message} | k=${kText.length} mk=${masterKey.size} " +
                        "csid=${object0.optString("csid").length} privk=${privkText.length} " +
                        "rawPrivk=" + (MegaCrypto.decode(privkText).take(6).joinToString("") { "%02x".format(it) }) +
                        " | master: " + MegaCrypto.describePrivk(MegaCrypto.decode(privkText), masterKey) +
                        " | sek: " + MegaCrypto.describePrivk(MegaCrypto.decode(privkText), sek) +
                        " fields=" + object0.keys().asSequence().joinToString(",") { name ->
                            val value = object0.opt(name)
                            if (value is String) "$name:${value.length}" else "$name:$value"
                        } +
                        " | privk: " + MegaCrypto.describeUnwrap(privkText, *candidates.toTypedArray()),
                    e
                )
            }
        }
        val created = MegaSession(sessionId = sid, masterKey = masterKey)
        session = created
        Log.i(TAG, "signed in to Mega, the master key is ${masterKey.size} bytes")
        return created
    }

    /** Every node in the account, names and file keys decrypted. */
    fun nodes(): List<MegaNode> {
        val current = login()
        val payload = JSONArray().put(JSONObject().put("a", "f").put("c", 1).put("r", 1)).toString()
        val answer = request(payload, current.sessionId)
        val root = runCatching { JSONArray(answer).getJSONObject(0) }.getOrNull()
            ?: throw IOException("mega did not answer the listing")
        val array = root.optJSONArray("f") ?: return emptyList()
        val out = ArrayList<MegaNode>(array.length())
        for (index in 0 until array.length()) {
            val node = array.optJSONObject(index) ?: continue
            val handle = node.optString("h")
            if (handle.isEmpty()) continue
            val keyText = node.optString("k")
            val (fileKey, nonce) = nodeKey(keyText, current.masterKey)
            out.add(
                MegaNode(
                    handle = handle,
                    parent = node.optString("p"),
                    type = node.optInt("t", MegaNode.TYPE_FILE),
                    size = node.optLong("s", 0L),
                    name = nodeName(node.optString("a"), fileKey),
                    key = fileKey,
                    nonce = nonce
                )
            )
        }
        Log.i(TAG, "the account holds ${out.size} node(s)")
        return out
    }

    /**
     * The URL a file's bytes come from, which Mega mints per request and per session.
     *
     * It is short-lived, so it is asked for when the stream is opened rather than kept from the
     * listing.
     */
    fun downloadUrl(handle: String): String {
        val current = login()
        val payload = JSONArray()
            .put(JSONObject().put("a", "g").put("g", 1).put("n", handle))
            .toString()
        val answer = request(payload, current.sessionId)
        val object0 = runCatching { JSONArray(answer).getJSONObject(0) }.getOrNull()
            ?: throw IOException("mega gave no download link")
        val url = object0.optString("g")
        if (url.isEmpty()) throw IOException("mega gave no download link")
        return url
    }

    /** The audio files anywhere in the account, folders skipped. */
    fun audioFiles(): List<MegaNode> = nodes().filter {
        it.isFile && PixeldrainClient.isAudio(it.name, "")
    }

    /**
     * A node's key and nonce.
     *
     * Mega sends `ownerHandle:key`, both base64. The key part is 32 bytes encrypted with the
     * account's master key: sixteen for the file's own AES key, sixteen for its nonce.
     */
    fun nodeKey(text: String, masterKey: ByteArray): Pair<ByteArray?, ByteArray?> {
        if (text.isEmpty()) return null to null
        val encoded = text.substringAfter(':', text)
        val raw = runCatching { MegaCrypto.decode(encoded) }.getOrNull() ?: return null to null
        val unwrapped = runCatching { MegaCrypto.aesDecrypt(raw, masterKey) }.getOrNull()
            ?: return null to null
        if (unwrapped.size < 32) return null to null
        return unwrapped.copyOfRange(0, 16) to unwrapped.copyOfRange(16, 32)
    }

    /** A node's name, read with the companion's helper. */
    fun nodeName(attributes: String, fileKey: ByteArray?): String =
        MegaClient.nodeName(attributes, fileKey)
}
