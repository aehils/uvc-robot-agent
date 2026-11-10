package com.expiation.robotagent.core

import com.expiation.robotagent.core.Json.bool
import com.expiation.robotagent.core.Json.int
import com.expiation.robotagent.core.Json.list
import com.expiation.robotagent.core.Json.long
import com.expiation.robotagent.core.Json.obj
import com.expiation.robotagent.core.Json.str

// Ported from the phone app (uvc-remote-beta2, Tasks.kt and RoutineSchedule.kt) for Phase 2 (R20).
// Same names, same rules, same JSON, so the phone can read what the robot keeps (R22). What
// changed: org.json became [Json], and a report also says how long the phone was away (R26).

/** One stop of a task: a saved point, and how long the UV lamps stay on there. */
data class TaskStop(val point: String, val minutes: Int)

/** What the robot does once the last stop of the last round is done. */
enum class WhenDone(val label: String) {
    CHARGER("Go to charger"),
    START("Back to first point"),
    STAY("Stay"),
}

enum class RepeatUnit { DAYS, WEEKS }

/**
 * How often a routine with a time of day comes round (the phone's). Kept so routines survive the
 * trip through the robot. **The robot never acts on it (R23):** the clock only reminds, on the phone.
 */
data class Repeat(
    val every: Int = 1,
    val unit: RepeatUnit = RepeatUnit.DAYS,
    val weekdays: Set<Int> = emptySet(),
    val startDay: Int = 0,
) {
    fun coerced(): Repeat {
        val n = every.coerceIn(1, if (unit == RepeatUnit.DAYS) MAX_DAYS else MAX_WEEKS)
        return if (unit == RepeatUnit.DAYS) copy(every = n, weekdays = emptySet())
        else copy(every = n, weekdays = weekdays.filter { it in 0..6 }.toSet().ifEmpty { setOf(weekday(startDay)) })
    }

    companion object {
        const val MAX_DAYS = 30
        const val MAX_WEEKS = 12

        /** 0 is Monday; days are local days since 1970, as on the phone. */
        fun weekday(day: Int): Int = Math.floorMod(day + 3, 7)
    }
}

/**
 * A saved disinfection task, as in the robot's own app: the robot goes to each stop in turn, the
 * lamps come on [delaySeconds] after it arrives and stay on for the stop's minutes, then go off
 * before it moves on; all of it [rounds] times, then [whenDone]. Points are saved by name, so a
 * task outlives a point being moved; a point no longer on the map stops the task from starting.
 */
data class DisinfectionTask(
    val id: String,
    val name: String,
    val stops: List<TaskStop>,
    val delaySeconds: Int = MIN_UV_DELAY_S,
    val rounds: Int = 1,
    val whenDone: WhenDone = WhenDone.CHARGER,
    /** The time of day it is due, in minutes from midnight; null: when someone starts it. Never starts it (R23). */
    val startMinute: Int? = null,
    /** Which days that time comes round. */
    val repeat: Repeat = Repeat(),
    /** A route test (see [routeTest]): goes to the points with the lamps off the whole way. */
    val lampsOff: Boolean = false,
) {
    /** UV time over the whole task, every round. Travel and countdowns come on top. */
    val uvMinutes: Int get() = stops.sumOf { it.minutes } * rounds

    fun coerced() = copy(
        name = name.trim().take(MAX_NAME),
        stops = stops.take(MAX_STOPS).map { it.copy(minutes = it.minutes.coerceIn(1, MAX_UV_MINUTES)) },
        delaySeconds = delaySeconds.coerceIn(MIN_UV_DELAY_S, MAX_UV_DELAY_S),
        rounds = rounds.coerceIn(1, MAX_ROUNDS),
        startMinute = startMinute?.coerceIn(0, 24 * 60 - 1),
        repeat = repeat.coerced(),
    )

    companion object {
        const val MAX_NAME = 32
        const val MAX_STOPS = 20
        const val MAX_ROUNDS = 10
        const val ROUTE_ID = "route"
        const val ROUTE_TEST_ID = "route_test"
        /** The phone's DriveController.MAX_UV_MINUTES, MIN_UV_DELAY_S, MAX_UV_DELAY_S. */
        const val MAX_UV_MINUTES = 30
        const val MIN_UV_DELAY_S = 15
        const val MAX_UV_DELAY_S = 120

        /**
         * What START DISINFECTION runs, like the robot's own app: every point on the map, in the
         * map's order, each for the same UV time and countdown, then the charger.
         */
        fun route(points: List<TaskPoint>, minutes: Int, delaySeconds: Int) = DisinfectionTask(
            id = ROUTE_ID,
            name = "Disinfection",
            stops = points.map { TaskStop(it.name, minutes) },
            delaySeconds = delaySeconds,
            whenDone = WhenDone.CHARGER,
        ).coerced()

        /**
         * Checks a route with no UV, as the robot's own app does: every point on the map in turn,
         * no lamps and no waiting, then onto the charger. What it finds is in its report.
         */
        fun routeTest(points: List<TaskPoint>) = DisinfectionTask(
            id = ROUTE_TEST_ID,
            name = "Route test",
            stops = points.map { TaskStop(it.name, 1) },
            whenDone = WhenDone.STAY, // the charger is part of the test
            lampsOff = true,
        )

        fun listToJson(list: List<DisinfectionTask>): String = Json.arr(list.map { Json.Raw(toJson(it)) })

        fun toJson(t: DisinfectionTask): String = Json.obj(
            "id" to t.id,
            "name" to t.name,
            "stops" to Json.Raw(Json.arr(t.stops.map { Json.Raw(Json.obj("point" to it.point, "minutes" to it.minutes)) })),
            "delay_s" to t.delaySeconds,
            "rounds" to t.rounds,
            "when_done" to t.whenDone.name,
            "start_minute" to t.startMinute,
            "repeat" to Json.Raw(Json.obj(
                "every" to t.repeat.every,
                "unit" to t.repeat.unit.name,
                "weekdays" to t.repeat.weekdays.sorted(),
                "start_day" to t.repeat.startDay,
            )),
            "lamps_off" to t.lampsOff,
        )

        /** Throws on what can't be read; [listFromJson] drops those. */
        fun fromJson(o: Map<*, *>): DisinfectionTask {
            val stops = o.list("stops")!!.map {
                val s = it as Map<*, *>
                TaskStop(s.str("point")!!, s.int("minutes")!!)
            }
            return DisinfectionTask(
                id = o.str("id")!!,
                name = o.str("name")!!,
                stops = stops,
                delaySeconds = o.int("delay_s") ?: MIN_UV_DELAY_S,
                rounds = o.int("rounds") ?: 1,
                whenDone = runCatching { WhenDone.valueOf(o.str("when_done")!!) }.getOrDefault(WhenDone.CHARGER),
                startMinute = o.int("start_minute"),
                repeat = o.obj("repeat")?.let { r ->
                    Repeat(
                        every = r.int("every") ?: 1,
                        unit = runCatching { RepeatUnit.valueOf(r.str("unit")!!) }.getOrDefault(RepeatUnit.DAYS),
                        weekdays = r.list("weekdays").orEmpty().mapNotNull { (it as? Number)?.toInt() }.toSet(),
                        startDay = r.int("start_day") ?: 0,
                    )
                } ?: Repeat(),
                lampsOff = o.bool("lamps_off") ?: false,
            ).coerced()
        }

        fun fromJson(text: String): DisinfectionTask? = (Json.parseOrNull(text) as? Map<*, *>)?.let { runCatching { fromJson(it) }.getOrNull() }

        /** The saved tasks; whatever can't be read is dropped rather than failing the app. */
        fun listFromJson(json: String?): List<DisinfectionTask> {
            if (json.isNullOrBlank()) return emptyList()
            val arr = Json.parseOrNull(json) as? List<*> ?: return emptyList()
            return arr.mapNotNull { o -> runCatching { fromJson(o as Map<*, *>) }.getOrNull() }
        }
    }
}

/** A saved point on the map, as the phone has it (`/reeman/position`). No pose: the robot can't check it's there. */
data class TaskPoint(val name: String, val x: Double? = null, val y: Double? = null) {
    val pose: Pair<Double, Double>? get() = if (x != null && y != null) x to y else null
}

/** Where a running task is at its current stop (see [TaskEngine.start]). */
sealed interface TaskStage {
    /** Deciding whether the robot already stands on the stop's point. */
    data object Checking : TaskStage

    /** On its way to the stop (undocking first, if it was on its pile). */
    data object Travelling : TaskStage

    /** At the stop: the UV run (countdown, then lamps on) is the lamp controller's. */
    data object Disinfecting : TaskStage

    /** The stop's time is up: OFF is being repeated before moving on. */
    data object LampsOff : TaskStage

    /** Couldn't get to the stop, lamps off: tries again at [nextTryAt], until [TaskRun.retryUntil], then moves on. */
    data class Retrying(val problem: String, val nextTryAt: Long) : TaskStage

    /** Paused from the phone: robot stopped, lamps off, until [TaskEngine.resume]. */
    data object Paused : TaskStage

    /** A route test's last part: trying the charger. */
    data object Docking : TaskStage
}

/** For the phone: `checking`, `travelling`, `disinfecting`, `lamps_off`, `retrying`, `paused`, `docking`. */
val TaskStage.word: String get() = when (this) {
    TaskStage.Checking -> "checking"
    TaskStage.Travelling -> "travelling"
    TaskStage.Disinfecting -> "disinfecting"
    TaskStage.LampsOff -> "lamps_off"
    is TaskStage.Retrying -> "retrying"
    TaskStage.Paused -> "paused"
    TaskStage.Docking -> "docking"
}

/** SKIPPED: reached, but movement kept the UV off there for [Tuning.uvBlockedLimitMs], so the routine went on without it (2026-11-10). */
enum class StopOutcome { DONE, SKIPPED, NOT_REACHED, INTERRUPTED }

/**
 * What became of one stop in one round. [uvMs] is how long the lamps were on there; [personPauses]
 * how many times the lamps were paused there because something moved.
 */
data class StopResult(val round: Int, val point: String, val outcome: StopOutcome, val uvMs: Long = 0, val personPauses: Int = 0)

/** A task under way. [round] counts from 1, [index] is the stop in [task]'s list. */
data class TaskRun(
    val task: DisinfectionTask,
    val round: Int,
    val index: Int,
    val stage: TaskStage,
    val results: List<StopResult>,
    /** When this stop is given up on; set by its first failed trip. */
    val retryUntil: Long? = null,
    /** UV time still to run at this stop, once a pause has interrupted it; null: all of it. */
    val uvLeftMs: Long? = null,
    /** UV time this stop has already had before a pause. */
    val uvDoneMs: Long = 0,
    /** Times the lamps have paused at this stop because something moved. */
    val personPauses: Int = 0,
) {
    val stop: TaskStop get() = task.stops[index]

    /** Stops in the whole task, every round, and this one's place among them (from 1). */
    val total: Int get() = task.stops.size * task.rounds
    val number: Int get() = (round - 1) * task.stops.size + index + 1
}

/** How a task ended, kept on the robot (R22) and shown on the phone until the next task starts. */
data class TaskReport(
    val task: DisinfectionTask,
    /** Went through to its last stop (some may have been skipped: see [results]). */
    val completed: Boolean,
    /** Why it ended, when it didn't finish ("STOP pressed", "battery low (14%)"). */
    val reason: String?,
    val results: List<StopResult>,
    /** When it ended, ms since 1970 on the robot's clock. */
    val at: Long = 0,
    /** R26: how long, in all, no phone held the lease while it ran. */
    val phoneAwayMs: Long = 0,
) {
    val done: Int get() = results.count { it.outcome == StopOutcome.DONE }
    val total: Int get() = task.stops.size * task.rounds

    /** Every stop of every round disinfected, or for a route test, reached and the charger docked on. */
    val good: Boolean get() = completed && done == total && reason == null

    /** "Ward A finished" */
    val title: String
        get() = when {
            !task.lampsOff -> "${task.name} ${if (good) "finished" else "ended incomplete"}"
            good -> "Route test passed"
            completed -> "Route test found a problem"
            else -> "Route test ended"
        }

    /** The points the robot never got to, each once however many rounds missed it. */
    val notReached: List<String>
        get() = results.filter { it.outcome == StopOutcome.NOT_REACHED }.map { it.point }.distinct()

    /** Reached, but skipped because movement kept the UV off too long. */
    val skipped: List<String>
        get() = results.filter { it.outcome == StopOutcome.SKIPPED }.map { it.point }.distinct()

    /** "2 of 3 points done · not reached: Bed 2 · battery low (14%) · phone away 1:20" */
    val detail: String
        get() = "$done of $total point${if (total == 1) "" else "s"} ${if (task.lampsOff) "reached" else "done"}" +
            (if (notReached.isEmpty()) "" else " · not reached: ${notReached.joinToString()}") +
            (if (skipped.isEmpty()) "" else " · skipped, kept moving: ${skipped.joinToString()}") +
            (reason?.let { " · " + if (it.startsWith("ON ")) "the lamps didn't come on" else it } ?: "") +
            (if (phoneAwayMs >= 1_000) " · phone away ${Signage.clock(phoneAwayMs)}" else "")

    /** What to do about how it went, for whoever is holding the phone; null when there's nothing to do. */
    val nextStep: String?
        get() {
            val r = reason.orEmpty()
            return when {
                r.startsWith("battery low") -> "Charge the robot, then run it again."
                r.startsWith("e-stop") -> "Release the e-stop when it's safe, then run it again."
                r == "lost connection" || r.startsWith("ON ") -> "Check the phone is on the robot's Wi-Fi, then run it again."
                r.startsWith("Lost the phone") -> "Keep the phone on the robot's Wi-Fi while the lamps are on, then run it again."
                r.startsWith("refused: ") -> "Sort out what the robot reported, then run it again."
                r == "the robot moved" -> "Make sure nothing moves the robot while the lamps are on, then run it again."
                r == NO_PILE -> "Dock the robot by hand, then mark the charging pile on the Map page."
                r == NOT_DOCKED -> "Drive it in front of its charger and press GO TO CHARGER. If its screen asks, press Confirm."
                notReached.isNotEmpty() -> "Clear the way to ${notReached.joinToString()}, then run it again."
                skipped.isNotEmpty() -> "Something kept moving at ${skipped.joinToString()}. Check the room, then run it again."
                else -> null
            }
        }

    companion object {
        const val MAX_HISTORY = 50
        const val NO_PILE = "no charging pile on the map"
        const val NOT_DOCKED = "didn't dock on its charger"

        fun toJson(r: TaskReport): String = Json.obj(
            "task" to Json.Raw(DisinfectionTask.toJson(r.task)),
            "completed" to r.completed,
            "reason" to r.reason,
            "at" to r.at,
            "results" to Json.Raw(Json.arr(r.results.map {
                Json.Raw(Json.obj("round" to it.round, "point" to it.point, "outcome" to it.outcome.name, "uv_ms" to it.uvMs,
                    "person_pauses" to it.personPauses))
            })),
            "phone_away_ms" to r.phoneAwayMs,
            // Read-only extras for a phone that doesn't word reports itself.
            "title" to r.title,
            "detail" to r.detail,
            "next_step" to r.nextStep,
        )

        fun listToJson(list: List<TaskReport>): String = Json.arr(list.map { Json.Raw(toJson(it)) })

        /** The saved reports; whatever can't be read is dropped rather than failing the app. */
        fun listFromJson(json: String?): List<TaskReport> {
            if (json.isNullOrBlank()) return emptyList()
            val arr = Json.parseOrNull(json) as? List<*> ?: return emptyList()
            return arr.mapNotNull { e ->
                runCatching {
                    val o = e as Map<*, *>
                    TaskReport(
                        task = DisinfectionTask.fromJson(o.obj("task")!!),
                        completed = o.bool("completed")!!,
                        reason = o.str("reason"),
                        results = o.list("results")!!.map {
                            val r = it as Map<*, *>
                            StopResult(r.int("round")!!, r.str("point")!!, StopOutcome.valueOf(r.str("outcome")!!), r.long("uv_ms")!!,
                                r.int("person_pauses") ?: 0)
                        },
                        at = o.long("at")!!,
                        phoneAwayMs = o.long("phone_away_ms") ?: 0,
                    )
                }.getOrNull()
            }
        }
    }
}

/** Where the robot keeps routines and reports (R22): the app's files on the robot, memory in tests. */
interface TaskStore {
    fun loadDeletedRoutineIds(): Set<String> = emptySet()
    fun saveDeletedRoutineIds(ids: Set<String>) {}
    fun loadRoutines(): List<DisinfectionTask>
    fun saveRoutines(list: List<DisinfectionTask>)
    fun loadReports(): List<TaskReport>
    fun saveReports(list: List<TaskReport>)
}

class MemoryTaskStore(
    private var routines: List<DisinfectionTask> = emptyList(),
    private var reports: List<TaskReport> = emptyList(),
) : TaskStore {
    private var deletedIds: Set<String> = emptySet()
    override fun loadDeletedRoutineIds() = deletedIds
    override fun saveDeletedRoutineIds(ids: Set<String>) { deletedIds = ids }
    override fun loadRoutines() = routines
    override fun saveRoutines(list: List<DisinfectionTask>) { routines = list }
    override fun loadReports() = reports
    override fun saveReports(list: List<TaskReport>) { reports = list }
}

/** `routines.json` and `reports.json` in [dir], each written whole and renamed into place. */
class FileTaskStore(private val dir: java.io.File) : TaskStore {
    private fun read(name: String) = runCatching { java.io.File(dir, name).readText() }.getOrNull()
    private fun write(name: String, text: String) {
        dir.mkdirs()
        val tmp = java.io.File(dir, "$name.tmp")
        tmp.writeText(text)
        tmp.renameTo(java.io.File(dir, name))
    }
    override fun loadDeletedRoutineIds(): Set<String> = (Json.parseOrNull(read("deleted-routines.json") ?: "[]") as? List<*>)?.filterIsInstance<String>()?.toSet() ?: emptySet()
    override fun saveDeletedRoutineIds(ids: Set<String>) = write("deleted-routines.json", Json.arr(ids.toList()))
    override fun loadRoutines() = DisinfectionTask.listFromJson(read("routines.json"))
    override fun saveRoutines(list: List<DisinfectionTask>) = write("routines.json", DisinfectionTask.listToJson(list))
    override fun loadReports() = TaskReport.listFromJson(read("reports.json"))
    override fun saveReports(list: List<TaskReport>) = write("reports.json", TaskReport.listToJson(list))
}
