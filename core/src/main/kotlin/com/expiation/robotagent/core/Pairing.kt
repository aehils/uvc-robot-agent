package com.expiation.robotagent.core

import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom

/** Where paired phones' tokens are kept: SHA-256 hashes only, one per line. */
interface TokenStore {
    fun load(): List<String>
    fun save(hashes: List<String>)
}

class MemoryTokenStore : TokenStore {
    private var hashes = emptyList<String>()
    override fun load() = hashes
    override fun save(hashes: List<String>) { this.hashes = hashes }
}

class FileTokenStore(private val file: File) : TokenStore {
    override fun load(): List<String> = runCatching { file.readLines().map { it.trim() }.filter { it.length == 64 } }.getOrDefault(emptyList())
    override fun save(hashes: List<String>) {
        val tmp = File(file.path + ".tmp")
        tmp.writeText(hashes.joinToString("\n", postfix = if (hashes.isEmpty()) "" else "\n"))
        if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
    }
}

/**
 * Pairing (section 6, R30): the robot shows a short code on its screen when asked; a phone
 * that sends it back gets a token. Tokens are needed for lamp on, lease, sensor and settings,
 * never for STOP, OFF or reading state, and only while [required] says so (a file on the
 * robot, until the phone supports tokens).
 *
 * The code never leaves the robot except on its own screen: it isn't in the state JSON.
 * A code lasts [codeMs]; [maxTries] wrong answers kill it, and then no new code for [lockoutMs].
 * All methods are safe to call from any thread. [now] is monotonic ms.
 */
class Pairing(
    private val store: TokenStore,
    val required: () -> Boolean,
    private val now: () -> Long,
    private val random: SecureRandom = SecureRandom(),
    val codeMs: Long = 120_000,
    val maxTries: Int = 5,
    val lockoutMs: Long = 60_000,
    val maxTokens: Int = 20,
) {
    sealed interface Ask {
        data class Showing(val leftMs: Long) : Ask
        data class LockedOut(val leftMs: Long) : Ask
    }

    private var hashes: MutableList<String> = store.load().toMutableList()
    private var code: String? = null
    private var codeUntil = 0L
    private var tries = 0
    private var lockedUntil = Long.MIN_VALUE

    /** Put a code on the screen (or keep the one already there). */
    @Synchronized fun ask(): Ask {
        val t = now()
        if (t < lockedUntil) return Ask.LockedOut(lockedUntil - t)
        if (code == null || t >= codeUntil) {
            code = "%06d".format(random.nextInt(1_000_000))
            codeUntil = t + codeMs
            tries = 0
        }
        return Ask.Showing(codeUntil - t)
    }

    /** The code to draw on the robot's screen right now, or null. */
    @Synchronized fun shownCode(): String? = code?.takeIf { now() < codeUntil }

    /** Wrong, expired or no code: null. Right: a new token, and the code is used up. */
    @Synchronized fun pair(given: String): String? {
        val c = shownCode() ?: return null
        if (!MessageDigest.isEqual(c.toByteArray(), given.trim().toByteArray())) {
            if (++tries >= maxTries) { code = null; lockedUntil = now() + lockoutMs }
            return null
        }
        code = null
        val token = ByteArray(32).also { random.nextBytes(it) }.joinToString("") { "%02x".format(it) }
        hashes += hash(token)
        while (hashes.size > maxTokens) hashes.removeAt(0)
        store.save(hashes.toList())
        return token
    }

    @Synchronized fun valid(token: String?): Boolean {
        if (token.isNullOrBlank()) return false
        val h = hash(token.trim())
        return hashes.any { MessageDigest.isEqual(it.toByteArray(), h.toByteArray()) }
    }

    /** May this caller do something that needs a token? */
    fun allows(token: String?): Boolean = !required() || valid(token)

    @Synchronized fun paired(): Int = hashes.size

    /** Engineering view: forget every paired phone. */
    @Synchronized fun clear() {
        hashes.clear()
        code = null
        store.save(emptyList())
    }

    companion object {
        fun hash(token: String): String =
            MessageDigest.getInstance("SHA-256").digest(token.toByteArray()).joinToString("") { "%02x".format(it) }

        /** Never required, nothing stored: for tests and anything that doesn't pair. */
        fun off(now: () -> Long) = Pairing(MemoryTokenStore(), required = { false }, now = now)
    }
}
