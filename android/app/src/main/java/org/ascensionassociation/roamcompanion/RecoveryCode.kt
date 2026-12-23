package org.ascensionassociation.roamcompanion

import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * The code that opens a locked phone without a connection. The parent sees
 * it once, before the phone locks; [file] keeps only a salted hash of it.
 * Six digits are few enough to remember while typing them, and safe because
 * wrong ones soon mean an hour's wait each: a year of trying finds under 1% of codes.
 */
class RecoveryCode(private val file: File, private val now: () -> Moment) {
    /** A time that changing the phone's clock can't move: which start of the phone this is, and how long ago it was. */
    data class Moment(val boot: Int, val sinceBoot: Long)

    private class Tries(val wrong: Int, val last: Moment)

    private val triesFile = File(file.path + "-tries")

    val isSet get() = file.exists()

    fun set(code: String) {
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        write(file, "${hex(salt)} ${hex(hash(code, salt))}")
        triesFile.delete()
    }

    /** Whether [typed] is the code. Always false during a wait, which it neither ends nor extends. */
    fun matches(typed: String): Boolean {
        val code = clean(typed)
        if (!isSet || code.length != LENGTH || waitLeft() > 0) return false
        // Counted as wrong before it's checked, so ending the app meanwhile doesn't win a try.
        write(triesFile, now().let { "${wrong() + 1} ${it.boot} ${it.sinceBoot}" })
        val (salt, hash) = file.readText().split(' ').map(::bytes)
        return MessageDigest.isEqual(hash, hash(code, salt)).also { if (it) triesFile.delete() }
    }

    /** Milliseconds until another code can be tried. A restart starts the wait over, as nothing tells how long the phone was off. */
    fun waitLeft(): Long {
        val tries = tries() ?: return 0
        val now = now()
        val from = if (tries.last.boot == now.boot) tries.last.sinceBoot else 0
        return (from + waitAfter(tries.wrong) - now.sinceBoot).coerceAtLeast(0)
    }

    /** How many more codes can be tried before the first wait. */
    fun freeTriesLeft() = (FREE_TRIES - wrong()).coerceAtLeast(0)

    fun clear() {
        file.delete()
        triesFile.delete()
    }

    private fun wrong() = tries()?.wrong ?: 0

    private fun tries(): Tries? {
        if (!triesFile.exists()) return null
        val (wrong, boot, sinceBoot) = triesFile.readText().split(' ')
        return Tries(wrong.toInt(), Moment(boot.toInt(), sinceBoot.toLong()))
    }

    /** Replaces [to] whole, and on the disk itself, so that cutting the power can't undo or damage it. */
    private fun write(to: File, text: String) {
        val new = File(to.path + ".new")
        FileOutputStream(new).use {
            it.write(text.toByteArray())
            it.fd.sync()
        }
        check(new.renameTo(to)) { "can't write ${to.name}" }
    }

    companion object {
        private const val LENGTH = 6
        private const val FREE_TRIES = 5
        private const val MINUTE = 60_000L

        /** A new code, such as 482719. */
        fun make(): String = SecureRandom().let { random -> (1..LENGTH).joinToString("") { "${random.nextInt(10)}" } }

        /** The digits alone, however they were spaced. */
        private fun clean(code: String) = code.filter { it in '0'..'9' }

        internal fun waitAfter(wrong: Int): Long = when (wrong - FREE_TRIES) {
            in Int.MIN_VALUE..-1 -> 0
            0 -> 1 * MINUTE
            1 -> 5 * MINUTE
            2 -> 15 * MINUTE
            else -> 60 * MINUTE
        }

        private fun hash(code: String, salt: ByteArray): ByteArray =
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                .generateSecret(PBEKeySpec(code.toCharArray(), salt, 10_000, 256)).encoded

        private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }

        private fun bytes(hex: String) = hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    }
}
