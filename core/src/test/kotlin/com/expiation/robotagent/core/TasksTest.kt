package com.expiation.robotagent.core

import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files

/** The phone's TasksTest, ported: routines and reports through JSON, as kept on the robot (R22). */
class TasksTest {

    @Test fun reportsSurviveTheRoundTrip() {
        val task = DisinfectionTask("a", "Ward A", listOf(TaskStop("Bed 1", 5)), startMinute = 480)
        val reports = listOf(
            TaskReport(task, true, null, listOf(StopResult(1, "Bed 1", StopOutcome.DONE, 300_000, personPauses = 2)), at = 1000),
            TaskReport(task, false, "battery low", listOf(StopResult(1, "Bed 1", StopOutcome.NOT_REACHED)), at = 2000, phoneAwayMs = 61_000),
        )
        assertEquals(reports, TaskReport.listFromJson(TaskReport.listToJson(reports)))
        assertTrue(TaskReport.listFromJson("not json").isEmpty())
    }

    @Test fun aReportReadsPlainly() {
        val task = DisinfectionTask("a", "Ward A", listOf(TaskStop("Bed 1", 5), TaskStop("Bed 2", 5)))
        val r = TaskReport(task, false, "battery low", listOf(StopResult(1, "Bed 1", StopOutcome.DONE)))
        assertEquals("Ward A ended incomplete", r.title)
        assertEquals("1 of 2 points done · battery low", r.detail)
        assertFalse(r.good)
        assertEquals("1 of 2 points done · battery low · phone away 1:05", r.copy(phoneAwayMs = 65_000).detail)
    }

    @Test fun tasksSurviveTheRoundTrip() {
        val tasks = listOf(
            DisinfectionTask("a", "Ward A", listOf(TaskStop("Bed 1", 5), TaskStop("Bed 2", 10)), 30, 2, WhenDone.CHARGER),
            DisinfectionTask("b", "Sink", listOf(TaskStop("Sink area", 1)), 60, 1, WhenDone.STAY, startMinute = 8 * 60 + 5,
                repeat = Repeat(2, RepeatUnit.WEEKS, setOf(0, 3), 20_000)),
        )
        assertEquals(tasks, DisinfectionTask.listFromJson(DisinfectionTask.listToJson(tasks)))
    }

    @Test fun thePhonesJsonReadsTheSame() {
        // As the phone's org.json writes it (DisinfectionTask.toJson), key order and all.
        val phone = """[{"id":"b","name":"Sink","stops":[{"point":"Sink area","minutes":1}],"delay_s":60,"rounds":1,
            "when_done":"STAY","start_minute":485,"repeat":{"every":2,"unit":"WEEKS","weekdays":[0,3],"start_day":20000},
            "lamps_off":false}]"""
        val t = DisinfectionTask.listFromJson(phone).single()
        assertEquals(DisinfectionTask("b", "Sink", listOf(TaskStop("Sink area", 1)), 60, 1, WhenDone.STAY, startMinute = 485,
            repeat = Repeat(2, RepeatUnit.WEEKS, setOf(0, 3), 20_000)), t)
    }

    @Test fun whatCantBeReadIsDropped() {
        assertTrue(DisinfectionTask.listFromJson(null).isEmpty())
        assertTrue(DisinfectionTask.listFromJson("not json").isEmpty())
        val json = """[{"id":"a"},{"id":"b","name":"Ok","stops":[{"point":"Bed 1","minutes":5}],"when_done":"FLY"}]"""
        val read = DisinfectionTask.listFromJson(json)
        assertEquals(listOf("Ok"), read.map { it.name })
        assertEquals(WhenDone.CHARGER, read.single().whenDone)
    }

    @Test fun valuesAreKeptInRange() {
        val t = DisinfectionTask("a", "x".repeat(50), listOf(TaskStop("Bed 1", 0)), delaySeconds = 0, rounds = 99).coerced()
        assertEquals(DisinfectionTask.MAX_NAME, t.name.length)
        assertEquals(1, t.stops.single().minutes)
        assertEquals(DisinfectionTask.MIN_UV_DELAY_S, t.delaySeconds)
        assertEquals(DisinfectionTask.MAX_ROUNDS, t.rounds)
    }

    @Test fun uvMinutesCountEveryRound() {
        val t = DisinfectionTask("a", "A", listOf(TaskStop("Bed 1", 5), TaskStop("Bed 2", 10)), rounds = 3)
        assertEquals(45, t.uvMinutes)
    }

    @Test fun theFileStoreKeepsBoth() {
        val dir = Files.createTempDirectory("tasks").toFile()
        try {
            val task = DisinfectionTask("a", "Ward A", listOf(TaskStop("Bed 1", 5)))
            FileTaskStore(dir).saveRoutines(listOf(task))
            FileTaskStore(dir).saveReports(listOf(TaskReport(task, true, null, emptyList(), at = 5)))
            val again = FileTaskStore(dir)
            assertEquals(listOf(task), again.loadRoutines())
            assertEquals(5L, again.loadReports().single().at)
            java.io.File(dir, "routines.json").writeText("{broken")
            assertTrue("a bad file gives none, not a crash", FileTaskStore(dir).loadRoutines().isEmpty())
        } finally { dir.deleteRecursively() }
    }

    @Test fun jsonIsReadWhole() {
        val v = Json.parse("""{"a":[1,2.5,"x\"yé",true,null,{}],"b":-3e2}""") as Map<*, *>
        assertEquals(listOf(1L, 2.5, "x\"yé", true, null, emptyMap<String, Any?>()), v["a"])
        assertEquals(-300.0, v["b"])
        assertNull(Json.parseOrNull("{\"a\":1} trailing"))
        assertNull(Json.parseOrNull("[1,"))
        assertNull(Json.parseOrNull(""))
    }

    @Test fun navResultsAreRead() {
        assertEquals(Msg.NavResult(3, 0, "Bed 1", 0.0, 12.5), Messages.parse("nav_result{3 0 Bed 1 0 12.5}"))
        val refused = Messages.parse("nav_result{6 -3 Bed9 0 0}") as Msg.NavResult
        assertTrue(refused.refused)
        assertTrue((Messages.parse("nav_result{4 0 Bed 2 1.2 3}") as Msg.NavResult).cancelled)
        assertTrue(Messages.parse("nav_result{nonsense}") is Msg.Other)
    }
}
