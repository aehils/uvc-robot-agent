package com.expiation.robotagent.core

import java.util.UUID

/**
 * The routines of the phones connected now (decided 2026-11-10): the robot's screen lists them
 * under "On <phone>", beside the ones saved on the robot, and can start them like those. Held in
 * memory only, never saved, and never mixed into [TaskEngine.routines].
 *
 * A phone hands its whole list over with `POST /v1/routines/replace`; a phone that sends again
 * replaces only its own. Each phone is told apart by [key]: its pairing token (hashed), or its
 * address when it has none. Any call from it (the state is read 5 times a second) keeps its list
 * here; none for [keepMs] and the list goes. A phone that comes back sends it again, since the
 * state then shows no `rev` for it. At most [MAX_PHONES], the quietest going first.
 *
 * Not thread-safe: the agent thread only, like the rest of [TaskEngine].
 */
class PhoneRoutines(private val keepMs: Long) {
    /** One phone's list. [name]: what the phone calls itself, for the screen; [controller]: its id in the lease. */
    data class Phone(
        val key: String,
        val name: String?,
        val controller: String?,
        val routines: List<DisinfectionTask>,
        val rev: String?,
        val seenAt: Long,
    ) {
        /** "On <name>", or a plain label when the phone gave none. */
        val label: String get() = "On " + (name?.takeIf { it.isNotBlank() } ?: "the connected phone")
    }

    private val phones = LinkedHashMap<String, Phone>()

    /** Newest list first. */
    val lists: List<Phone> get() = phones.values.sortedByDescending { it.seenAt }

    /**
     * [list] in place of this phone's last one. Lists with no name or no stops are left out, as
     * are repeats of an id. A blank id gets one, so the screen can tell them apart.
     */
    fun replace(key: String, name: String?, controller: String?, list: List<DisinfectionTask>, rev: String?, now: Long): Phone {
        val clean = list.map { t -> t.coerced().let { if (it.id.isBlank()) it.copy(id = UUID.randomUUID().toString()) else it } }
            .filter { it.name.isNotEmpty() && it.stops.isNotEmpty() }
            .distinctBy { it.id }
        val old = phones[key]
        val p = Phone(key, name?.trim()?.take(MAX_NAME)?.takeIf { it.isNotEmpty() } ?: old?.name,
            controller?.takeIf { it.isNotBlank() } ?: old?.controller, clean, rev, now)
        phones.remove(key)
        phones[key] = p
        while (phones.size > MAX_PHONES) phones.remove(phones.values.minBy { it.seenAt }.key)
        return p
    }

    /** A call from the phone with [key]: its list stays. */
    fun seen(key: String?, now: Long) {
        val p = key?.let { phones[it] } ?: return
        phones[key] = p.copy(seenAt = now)
    }

    /** Lists whose phone has been quiet for [keepMs] go. Returns the ones that went. */
    fun dropQuiet(now: Long): List<Phone> {
        val gone = phones.values.filter { now - it.seenAt >= keepMs }
        gone.forEach { phones.remove(it.key) }
        return gone
    }

    fun of(key: String?): Phone? = key?.let { phones[it] }

    /** The routine [id] from the phone with [key], or, with no key, from whichever phone has it (newest first). */
    fun find(id: String, key: String? = null): DisinfectionTask? =
        (if (key != null) listOfNotNull(phones[key]) else lists).firstNotNullOfOrNull { p -> p.routines.firstOrNull { it.id == id } }

    fun clear() = phones.clear()

    companion object {
        const val MAX_PHONES = 4
        const val MAX_NAME = 40

        /** The key for a caller: its token, hashed, or else its address; null when there's neither. */
        fun keyOf(token: String?, from: String?): String? =
            token?.trim()?.takeIf { it.isNotEmpty() }?.let { "t:" + Pairing.hash(it).take(16) } ?: from?.let { "a:$it" }
    }
}
