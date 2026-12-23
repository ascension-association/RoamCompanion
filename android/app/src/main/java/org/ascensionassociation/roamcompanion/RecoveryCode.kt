package org.ascensionassociation.roamcompanion

import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * The code that opens a locked phone without a connection. The parent sees
 * it once, before the phone locks; [file] keeps only a salted hash of it.
 * 16 characters hold 80 random bits, far too many to guess, so there's no
 * limit on tries for a teenager to use up on purpose.
 */
class RecoveryCode(private val file: File) {
    val isSet get() = file.exists()

    fun set(code: String) {
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        file.writeText("${hex(salt)} ${hex(hash(clean(code), salt))}")
    }

    fun matches(code: String): Boolean {
        val typed = clean(code)
        if (!isSet || typed.length != LENGTH) return false
        val (salt, hash) = file.readText().split(' ').map(::bytes)
        return MessageDigest.isEqual(hash, hash(typed, salt))
    }

    fun clear() {
        file.delete()
    }

    companion object {
        // Without I, L, O and U, which are easy to misread.
        private const val ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"
        private const val LENGTH = 16

        /** A new code, such as 7K3M-Q0XT-9BWE-4HNA. */
        fun make(): String {
            val random = SecureRandom()
            return (1..LENGTH).map { ALPHABET[random.nextInt(ALPHABET.length)] }
                .chunked(4).joinToString("-") { it.joinToString("") }
        }

        /** What was meant: any case, with or without dashes, and look-alike letters read as digits. */
        internal fun clean(code: String) = code.uppercase()
            .replace('O', '0').replace('I', '1').replace('L', '1')
            .filter { it in ALPHABET }

        private fun hash(code: String, salt: ByteArray): ByteArray =
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                .generateSecret(PBEKeySpec(code.toCharArray(), salt, 10_000, 256)).encoded

        private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }

        private fun bytes(hex: String) = hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    }
}
