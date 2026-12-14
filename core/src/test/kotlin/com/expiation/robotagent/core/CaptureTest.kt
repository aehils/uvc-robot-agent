package com.expiation.robotagent.core

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files
import kotlin.random.Random

/** The agent's raw recording stays small and bounded however long the robot runs without a restart. */
class CaptureTest {
    private val dir: File = Files.createTempDirectory("cap").toFile()
    private var mono = 0L
    private var wall = 1_796_000_000_000L
    private var free = 10L * 1024 * 1024 * 1024
    private fun capture(limits: Capture.Limits = Capture.Limits()) = Capture(dir, limits, { mono }, { wall }, { free })

    /** A second of serial text like the robot's: frames, mostly repeating. */
    private fun secondOfFrames(i: Int) = buildString {
        repeat(10) { k -> append("nav:time_pose[1.%03d,2.%03d,0.1,%d.%d]\n".format(i % 1000, k, 1796000000 + i, k)) }
        append("core_data{0 0 1 87 1}\n")
    }.toByteArray()

    private fun feed(c: Capture, seconds: Int) {
        repeat(seconds) { i -> val b = secondOfFrames(i); c.write(b, b.size); mono += 1_000; wall += 1_000 }
    }

    @Test fun whatIsWrittenReadsBackTheSameEvenBeforeItIsClosed() {
        val c = capture()
        val all = java.io.ByteArrayOutputStream()
        repeat(30) { i -> val b = secondOfFrames(i); all.write(b); c.write(b, b.size); mono += 1_000; wall += 1_000 }
        val f = c.current!!
        assertTrue(f.name.endsWith(".bin.gz"))
        val flushed = Capture.read(f)
        assertTrue("flushed every 5 s, so a crash loses seconds", flushed.size >= all.size() - 6 * secondOfFrames(0).size)
        c.close()
        assertArrayEquals(all.toByteArray(), Capture.read(f))
        assertTrue("compressed well", f.length() * 5 < all.size())
    }

    @Test fun aNewFileEveryHourAndTheTotalStaysUnderItsLimitWithoutARestart() {
        val limits = Capture.Limits(maxTotalBytes = 300_000)
        val c = capture(limits)
        feed(c, 30 * 3600) // 30 hours, never restarted
        val files = Capture.recordings(dir)
        assertTrue("rotated: ${files.size}", files.size >= 2)
        assertTrue("pruned at each rotation: ${files.sumOf { it.length() }}",
            files.sumOf { it.length() } <= limits.maxTotalBytes + c.current!!.length())
        assertEquals("every recording keeps its .meta, no orphans",
            files.map { it.name.removeSuffix(".bin.gz") }.toSet(),
            dir.listFiles { f -> f.name.endsWith(".meta") }!!.map { it.name.removeSuffix(".meta") }.toSet())
    }

    @Test fun recordingsOlderThanAWeekGo() {
        val old = File(dir, "cap-20261101-000000.bin.gz").apply { writeBytes(ByteArray(10)); setLastModified(wall - 8 * 86_400_000L) }
        File(dir, "cap-20261101-000000.meta").writeText("x")
        val recent = File(dir, "cap-20261110-000000.bin.gz").apply { writeBytes(ByteArray(10)); setLastModified(wall - 86_400_000L) }
        capture()
        assertFalse(old.exists())
        assertFalse(File(dir, "cap-20261101-000000.meta").exists())
        assertTrue(recent.exists())
    }

    @Test fun theOldBuildsRawFilesAreClearedToo() {
        // The delivered build kept raw .bin files, one per start, which could grow for as long as it ran.
        val big = File(dir, "cap-20261110-150935.bin").apply { writeBytes(Random(1).nextBytes(70 * 1024 * 1024)) }
        capture()
        assertFalse("over the 64 MB limit on its own", big.exists())
    }

    @Test fun nothingIsRecordedWhileStorageIsNearlyFullAndItResumesWhenThereIsRoom() {
        File(dir, "cap-20261110-000000.bin.gz").writeBytes(ByteArray(1000))
        free = 100L * 1024 * 1024
        val c = capture()
        assertNull(c.current)
        assertTrue("ours deleted first", Capture.recordings(dir).isEmpty())
        feed(c, 60)
        assertNull("not retried every write", c.current)
        free = 10L * 1024 * 1024 * 1024
        feed(c, 3600)
        assertNotNull("tried again after an hour", c.current)
    }

    @Test fun anUnwritableFolderNeverThrows() {
        val notADir = File(dir, "file").apply { writeText("x") }
        val c = Capture(File(notADir, "capture"), Capture.Limits(), { mono }, { wall }, { free })
        val b = secondOfFrames(0)
        c.write(b, b.size)
        c.close()
        assertNull(c.current)
    }
}
