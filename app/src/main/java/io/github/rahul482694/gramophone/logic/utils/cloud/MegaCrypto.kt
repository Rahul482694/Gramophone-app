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
        val der = trimZeros(aesDecrypt(decode(privk), passwordKey))
        val pkcs8 = wrapPkcs1InPkcs8(der)
        return KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(pkcs8))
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
     * `privk` is not a key file. It is the account's RSA key written as four of Mega's own
     * integers, p, q, d and u, each a two-byte bit length followed by the number, and the whole
     * thing AES-encrypted with the master key. `csid` is the session id, one more of those
     * integers, encrypted with that RSA key. So: decrypt `privk` with the master key, read the
     * integers out of it, rebuild the key from n = p*q and d, and decrypt `csid` with it.
     */
    fun sessionIdOf(csid: String, privk: String, masterKey: ByteArray): String {
        val raw = aesDecrypt(decode(privk), masterKey)
        var offset = 0
        val values = ArrayList<java.math.BigInteger>(4)
        repeat(4) {
            val (value, next) = mpi(raw, offset)
            values.add(value)
            offset = next
        }
        val p = values[0]
        val q = values[1]
        val d = values[2]
        val n = p.multiply(q)
        val key = KeyFactory.getInstance("RSA")
            .generatePrivate(java.security.spec.RSAPrivateKeySpec(n, d))
        val (wrapped, _) = mpi(decodeUrl(csid), 0)
        val width = (n.bitLength() + 7) / 8
        val unsigned = wrapped.toByteArray().let { bytes ->
            if (bytes.size > 1 && bytes[0] == 0.toByte()) bytes.copyOfRange(1, bytes.size) else bytes
        }
        if (unsigned.size > width) throw java.io.IOException("mega's session id is too wide")
        val block = ByteArray(width).also { unsigned.copyInto(it, width - unsigned.size) }
        val cipher = Cipher.getInstance("RSA/ECB/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key)
        val plain = cipher.doFinal(block)
        var start = 0
        while (start < plain.size && plain[start] == 0.toByte()) start++
        if (plain.size - start < SESSION_ID_CHARS) {
            throw java.io.IOException("mega gave a session id it could not unwrap")
        }
        return urlSafeRaw(plain.copyOfRange(start, start + SESSION_ID_CHARS))
    }

    /** One of Mega's integers: a two-byte bit length, then the number itself. */
    private fun mpi(bytes: ByteArray, offset: Int): Pair<java.math.BigInteger, Int> {
        if (offset + 2 > bytes.size) throw java.io.IOException("mega's key ended early")
        val bits = ((bytes[offset].toInt() and 0xFF) shl 8) or (bytes[offset + 1].toInt() and 0xFF)
        val length = (bits + 7) / 8
        val start = offset + 2
        if (start + length > bytes.size) throw java.io.IOException("mega's key ended early")
        return java.math.BigInteger(1, bytes.copyOfRange(start, start + length)) to (start + length)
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
