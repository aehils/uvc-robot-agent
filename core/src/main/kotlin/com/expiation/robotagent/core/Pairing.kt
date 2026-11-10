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
 * robot).
 *
 * Meant to be easy (2026-11-09): a code lasts [codeMs] (5 min), wrong answers are unlimited and
 * a new code can be had at once, no lockout. Once a code runs out the screen says so, with a
 * button for a new one, for [expiredShowMs]. The one brake is invisible to a person: tries
 * closer together than [minTryGapMs] from the same caller are turned away unchecked, and all
 * callers together get at most [maxTriesPerSecond]. So a program on the Wi-Fi can't run through
 * the million codes in a code's five minutes, and a program spamming can't keep a person's own
 * tries out (the gap is each caller's).
 *
 * The code never leaves the robot except on its own screen: it isn't in the state JSON.
 * All methods are safe to call from any thread. [now] is monotonic ms.
 */
class Pairing(
    private val store: TokenStore,
    val required: () -> Boolean,
    private val now: () -> Long,
    private val random: SecureRandom = SecureRandom(),
    val codeMs: Long = 300_000,
    val expiredShowMs: Long = 120_000,
    val minTryGapMs: Long = 200,
    val maxTokens: Int = 20,
    val maxTriesPerSecond: Int = 10,
) {
    /** What the robot's screen shows for pairing. */
    sealed interface Screen {
        data class Code(val code: String, val leftMs: Long) : Screen
        /** "This code has expired", with a button for a new one. */
        data object Expired : Screen
    }

    sealed interface Result {
        data class Paired(val token: String) : Result
        data object Wrong : Result
        /** The code ran out, or none is on the screen: the phone offers a new one. */
        data object Expired : Result
        data object TooFast : Result
    }

    private var hashes: MutableList<String> = store.load().toMutableList()
    private var code: String? = null
    private var codeUntil = 0L
    private var expiredAt: Long? = null
    /** Each caller's last try. */
    private val callers = LinkedHashMap<String, Long>()
    /** Every caller's tries in the last second. */
    private val recent = ArrayDeque<Long>()

    /** Put a code on the screen (or keep the one already there). Returns the ms it has left. */
    @Synchronized fun ask(): Long {
        val t = now()
        expireIfDue(t)
        if (code == null) {
            code = "%06d".format(random.nextInt(1_000_000))
            codeUntil = t + codeMs
            expiredAt = null
        }
        return codeUntil - t
    }

    /** The code to draw on the robot's screen right now, or null. */
    @Synchronized fun shownCode(): String? = (screen() as? Screen.Code)?.code

    @Synchronized fun screen(): Screen? {
        val t = now()
        expireIfDue(t)
        code?.let { return Screen.Code(it, codeUntil - t) }
        val e = expiredAt ?: return null
        if (t - e < expiredShowMs) return Screen.Expired
        expiredAt = null
        return null
    }

    /** Right: a new token, and the code is used up. Wrong answers cost nothing but [minTryGapMs]. */
    @Synchronized fun pair(given: String, from: String? = null): Result {
        val t = now()
        expireIfDue(t)
        val who = from ?: "?"
        callers[who]?.let { if (t - it < minTryGapMs) return Result.TooFast }
        while (recent.isNotEmpty() && t - recent.first() >= 1_000) recent.removeFirst()
        if (recent.size >= maxTriesPerSecond) return Result.TooFast
        callers.remove(who); callers[who] = t
        while (callers.size > 64) callers.remove(callers.keys.first())
        recent.addLast(t)
        val c = code ?: return Result.Expired
        if (!MessageDigest.isEqual(c.toByteArray(), given.trim().toByteArray())) return Result.Wrong
        code = null
        expiredAt = null
        val token = ByteArray(32).also { random.nextBytes(it) }.joinToString("") { "%02x".format(it) }
        hashes += hash(token)
        while (hashes.size > maxTokens) hashes.removeAt(0)
        store.save(hashes.toList())
        return Result.Paired(token)
    }

    private fun expireIfDue(t: Long) {
        if (code != null && t >= codeUntil) { code = null; expiredAt = codeUntil }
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
        expiredAt = null
        store.save(emptyList())
    }

    companion object {
        fun hash(token: String): String =
            MessageDigest.getInstance("SHA-256").digest(token.toByteArray()).joinToString("") { "%02x".format(it) }

        /** Never required, nothing stored: for tests and anything that doesn't pair. */
        fun off(now: () -> Long) = Pairing(MemoryTokenStore(), required = { false }, now = now)
    }
}
