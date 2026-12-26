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

import android.util.Base64
import java.io.ByteArrayOutputStream
import java.security.KeyFactory
import java.security.spec.PKCS8EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * The keys Mega wants, made from his password on this phone.
 *
 * Mega is end-to-end encrypted and it does not hand out a key: the account's master key is
 * encrypted with a key derived from the password, and everything below it hangs from that. So the
 * password itself has to be turned into a key here, with the same recipe Mega uses, and everything
 * after that is AES and RSA on the phone. Nothing leaves the device except what Mega already
 * expects to receive.
 *
 * No library: the platform has PBKDF2-HMAC-SHA512, AES and RSA, which is the whole of what this
 * needs, and a GPL-compatible crypto dependency would have to be justified for three primitives.
 */
object MegaCrypto {

    private const val ITERATIONS = 100_000
    private const val KEY_BITS = 128
    private const val KEY_BYTES = 16

    /** The key a password turns into: PBKDF2 over the password with Mega's own salt. */
    fun passwordKey(password: String): ByteArray {
        // Mega's salt is the string "mega_" followed by the password in base64, which is what makes
        // the same password produce the same key in every client.
        val salt = "mega_" + base64(password.toByteArray(Charsets.UTF_8))
        val spec = PBEKeySpec(password.toCharArray(), salt.toByteArray(Charsets.UTF_8), ITERATIONS, KEY_BITS)
        return try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA512").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    /** What the login request sends in `uh`: the key itself, base64. */
    fun userHash(password: String): String = base64(passwordKey(password))

    /**
     * The user handle a Mega sign-in carries, which is not the password in any form.
     *
     * Mega identifies the account in the sign-in request by the SHA-256 of the address it was
     * registered with, lowercased, written in base64url without padding. Sending the password key
     * there instead is why Mega answered the sign-in with -2, its "invalid arguments": the field
     * held a value that cannot be a user handle.
     */
    fun userHandle(email: String): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest(email.trim().lowercase().toByteArray(Charsets.UTF_8))
        return android.util.Base64.encodeToString(
            digest, android.util.Base64.NO_WRAP or android.util.Base64.URL_SAFE
        ).trimEnd('=')
    }

    /** The account's session key, read out of the two blobs the login answer carries. */
    fun sessionKey(k: String, privk: String, passwordKey: ByteArray): ByteArray {
        val privateKey = privateKeyOf(privk, passwordKey)
        // `k` is the session key, RSA-encrypted with the account's public key and then wrapped in
        // AES with the password key. The RSA blob is always 128 bytes, so it is unwrapped in
        // chunks of that size.
        val wrapped = decode(k)
        val out = ByteArrayOutputStream()
        var offset = 0
        while (offset < wrapped.size) {
            val end = minOf(offset + 128, wrapped.size)
            val chunk = wrapped.copyOfRange(offset, end)
            val cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding")
            cipher.init(Cipher.DECRYPT_MODE, privateKey)
            out.write(cipher.doFinal(chunk))
            offset = end
        }
        return out.toByteArray()
    }

    /**
     * The account's private key, which Mega stores encrypted with the password key.
     *
     * What comes back is a PKCS#1 RSA private key. Java only loads PKCS#8, so the short header that
     * wraps one in the other is put in front of it here rather than pulling in a DER parser.
     */
    fun privateKeyOf(privk: String, passwordKey: ByteArray): java.security.PrivateKey {
        val raw = decode(privk)
        val plain = aesDecrypt(raw, passwordKey)
        val der = trimZeros(plain)
        // TEMPORARY diagnostics, removed once the sign-in passes.
        println(
            "mega debug: privk blob=${raw.size} plain=${plain.size} der=${der.size} " +
                "head=" + der.take(8).joinToString("") { "%02x".format(it) } +
                " keyLen=${passwordKey.size}"
        )
        val pkcs8 = wrapPkcs1InPkcs8(der)
        return try {
            KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(pkcs8))
        } catch (e: Exception) {
            // The lengths and the first bytes say which half is wrong: a DER header means the key
            // came out right and the wrapper is wrong, anything else means the AES key was wrong.
            // Nothing here is key material, only sizes and the header.
            throw java.io.IOException(
                "the private key did not parse: blob=${raw.size} plain=${plain.size} der=${der.size} " +
                    "head=${der.take(8).joinToString("") { "%02x".format(it) }} " +
                    "tail=${der.takeLast(4).joinToString("") { "%02x".format(it) }} " +
                    "aesKey=${passwordKey.size}",
                e
            )
        }
    }

    /**
     * AES in ECB mode with no padding, which is the shape Mega uses for these blobs: every block is
     * decrypted on its own, and what it encrypts is padded with zeros rather than to a padding
     * scheme. A chained mode would only ever get the first block of a multi-block blob right, and
     * asking for padding checks fails on blobs that have none.
     */
    fun aesDecrypt(data: ByteArray, key: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/ECB/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, aesKey(key))
        return cipher.doFinal(data)
    }

    /** An AES key of whatever length it came in: Mega's master key is 32 bytes, its password key 16. */
    private fun aesKey(key: ByteArray): SecretKeySpec = when (key.size) {
        16, 24, 32 -> SecretKeySpec(key, "AES")
        else -> SecretKeySpec(key.copyOf(KEY_BYTES), "AES")
    }

    /**
     * TEMPORARY diagnostic: what a blob looks like when it is decrypted with each candidate key,
     * as sizes and the first bytes only, which say whether a key is the right one without printing
     * the key itself. Removed once the sign-in passes.
     */
    fun describeUnwrap(blob: String, vararg keys: Pair<String, ByteArray>): String {
        val raw = decode(blob)
        val out = StringBuilder("blob=").append(raw.size)
        for ((name, key) in keys) {
            val plain = runCatching { aesDecrypt(raw, key) }.getOrNull()
            out.append(" | ").append(name).append("(").append(key.size).append(")=")
            if (plain == null) {
                out.append("failed")
            } else {
                out.append(plain.take(6).joinToString("") { "%02x".format(it) })
                out.append("..").append(plain.size)
            }
        }
        return out.toString()
    }

    /**
     * TEMPORARY diagnostic: the first bytes of a blob decrypted three ways, so one run says whether
     * the shape is a plain block decrypt, a chained decrypt with a zero IV, or a chained decrypt
     * whose first block is the IV. Headers only.
     */
    fun describePrivk(raw: ByteArray, key: ByteArray): String {
        fun head(bytes: ByteArray): String =
            bytes.take(6).joinToString("") { "%02x".format(it) }
        val ecb = runCatching { aesDecrypt(raw, key) }.getOrNull()
        val cbc = runCatching {
            val cipher = Cipher.getInstance("AES/CBC/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, aesKey(key), IvParameterSpec(ByteArray(16)))
            cipher.doFinal(raw)
        }.getOrNull()
        val ivFirst = runCatching {
            val cipher = Cipher.getInstance("AES/CBC/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, aesKey(key), IvParameterSpec(raw.copyOfRange(0, 16)))
            cipher.doFinal(raw.copyOfRange(16, raw.size))
        }.getOrNull()
        return "ecb=" + (ecb?.let { head(it) } ?: "-") +
            " cbc0=" + (cbc?.let { head(it) } ?: "-") +
            " ivFirst=" + (ivFirst?.let { head(it) } ?: "-") +
            " at16=" + (cbc?.let { head(it.copyOfRange(16, it.size)) } ?: "-")
    }

    /** Drops the zero padding Mega leaves at the end of a decrypted blob. */
    fun trimZeros(bytes: ByteArray): ByteArray {
        var end = bytes.size
        while (end > 0 && bytes[end - 1] == 0.toByte()) end--
        return if (end == bytes.size) bytes else bytes.copyOfRange(0, end)
    }

    fun aesEncrypt(data: ByteArray, key: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/ECB/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, aesKey(key))
        return cipher.doFinal(data)
    }

    /** The PKCS#8 header that a PKCS#1 RSA private key needs in front of it. */
    private fun wrapPkcs1InPkcs8(pkcs1: ByteArray): ByteArray {
        val length = pkcs1.size
        val lengthBytes = derLength(length)
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0x30))                       // SEQUENCE
        out.write(derLength(2 + 13 + 4 + lengthBytes.size + length))
        out.write(byteArrayOf(0x02, 0x01, 0x00))           // version 0
        out.write(
            byteArrayOf(
                0x30, 0x0d, 0x06, 0x09, 0x2a, 0x86.toByte(), 0x48, 0x86.toByte(), 0xf7.toByte(),
                0x0d, 0x01, 0x01, 0x01, 0x05, 0x00
            )
        )                                                   // rsaEncryption
        out.write(byteArrayOf(0x04))                        // OCTET STRING
        out.write(lengthBytes)
        out.write(pkcs1)
        return out.toByteArray()
    }

    private fun derLength(length: Int): ByteArray = when {
        length < 0x80 -> byteArrayOf(length.toByte())
        length <= 0xFF -> byteArrayOf(0x81.toByte(), length.toByte())
        else -> byteArrayOf(0x82.toByte(), (length shr 8).toByte(), (length and 0xFF).toByte())
    }

    /**
     * The password stretched with the account's own salt, which is what a version 2 sign-in wants.
     *
     * Mega no longer derives the sign-in key from the password alone: the pre-login answers with a
     * salt that belongs to the account, and the client stretches the password with it into 32
     * bytes. The first half decrypts the master key and the second half is what the sign-in sends.
     */
    fun stretchPassword(password: String, salt: ByteArray): ByteArray {
        val spec = PBEKeySpec(password.toCharArray(), salt, ITERATIONS, 256)
        return try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA512").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    /** Base64 with the URL-safe alphabet, which is how Mega sends keys, tokens and ids. */
    fun urlSafe(bytes: ByteArray): String =
        Base64.encodeToString(bytes, Base64.NO_WRAP or Base64.URL_SAFE)

    /** The same, without the padding: Mega writes its keys and tokens that way. */
    fun urlSafeRaw(bytes: ByteArray): String =
        Base64.encodeToString(bytes, Base64.NO_WRAP or Base64.URL_SAFE or Base64.NO_PADDING)

    /** Decodes Mega's URL-safe base64. */
    fun decodeUrl(text: String): ByteArray = Base64.decode(text, Base64.URL_SAFE or Base64.NO_WRAP)

    /**
     * The session id, unwrapped out of the answer to a sign-in.
     *
     * `privk` is the account's RSA private key encrypted with the master key, and `csid` is the
     * session id encrypted with that private key. So: decrypt `privk` with the master key, then
     * decrypt `csid` with the private key, and what is left is the id every later call carries.
     */
    fun sessionIdOf(csid: String, privk: String, masterKey: ByteArray): String {
        val privateKey = privateKeyOf(privk, masterKey)
        val cipher = Cipher.getInstance("RSA/ECB/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, privateKey)
        val block = cipher.doFinal(decodeUrl(csid))
        // The block is the number right-aligned, and the number itself is the id written out as
        // text: 43 characters of base64. So drop the padding and read the first 43.
        var start = 0
        while (start < block.size && block[start] == 0.toByte()) start++
        if (block.size - start < SESSION_ID_CHARS) {
            throw java.io.IOException("mega gave a session id it could not unwrap")
        }
        return String(block, start, SESSION_ID_CHARS, Charsets.US_ASCII)
    }

    private const val SESSION_ID_CHARS = 43

    fun base64(bytes: ByteArray): String = Base64.encodeToString(bytes, Base64.NO_WRAP)

    /**
     * Every blob Mega sends is base64 with the URL-safe alphabet, and the default decoder drops the
     * two characters that differ, which silently shortens the array: an AES decrypt of that then
     * fails with a wrong block length rather than a wrong key.
     */
    fun decode(text: String): ByteArray = Base64.decode(text, Base64.URL_SAFE or Base64.NO_WRAP)
}
