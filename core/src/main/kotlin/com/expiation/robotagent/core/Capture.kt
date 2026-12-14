package com.expiation.robotagent.core

import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * Raw copy of every byte read from the navigation computer, so `:core:replay` and the phase 0
 * tools work on the agent's own recordings.
 *
 * The stream is about 4.5 MB an hour whatever the robot does (measured on our robot, 2026-11-09/10),
 * so it is compressed as it is written: about 13 times smaller, so a day is about 8 MB. A new file
 * every [Limits.rotateMs] (or past [Limits.maxFileBytes]), flushed every [Limits.flushMs] so a
 * crash loses only seconds. The limits hold at every rotation, not only at start (a robot can run
 * for weeks without a restart): oldest files go first past [Limits.maxTotalBytes] or
 * [Limits.maxAgeMs], and nothing is recorded while the storage has under [Limits.minFreeBytes] free.
 * A failure never reaches the serial link: recording just stops.
 */
class Capture(
    private val dir: File,
    val limits: Limits = Limits(),
    private val monoMs: () -> Long = { System.nanoTime() / 1_000_000 },
    private val wallMs: () -> Long = System::currentTimeMillis,
    private val freeBytes: (File) -> Long = { it.usableSpace },
) {
    data class Limits(
        val rotateMs: Long = 60 * 60_000L,
        val flushMs: Long = 5_000L,
        val maxFileBytes: Long = 8L * 1024 * 1024,
        val maxTotalBytes: Long = 64L * 1024 * 1024,
        val maxAgeMs: Long = 7 * 24 * 60 * 60_000L,
        val minFreeBytes: Long = 512L * 1024 * 1024,
    )

    private var out: GZIPOutputStream? = null
    private var file: File? = null
    private var openedAt = 0L
    private var flushedAt = 0L
    private var triedAt: Long? = null

    /** The file being written, or null while not recording (storage low, or it failed). */
    val current: File? get() = file

    init { rotate() }

    fun write(b: ByteArray, n: Int) {
        val now = monoMs()
        val o = out
        if (o == null) {
            // Not recording: try again once a rotation's time has passed (space may have been freed).
            if (triedAt.let { it == null || now - it >= limits.rotateMs }) rotate()
            return
        }
        try {
            o.write(b, 0, n)
            if (now - flushedAt >= limits.flushMs) {
                o.flush(); flushedAt = now
                // The size on disk, checked only after a flush: a file call per write isn't needed.
                if ((file?.length() ?: 0) >= limits.maxFileBytes) return rotate()
            }
            if (now - openedAt >= limits.rotateMs) rotate()
        } catch (_: Throwable) { closeQuietly() }
    }

    fun close() = closeQuietly()

    private fun closeQuietly() {
        try { out?.close() } catch (_: Throwable) {}
        out = null; file = null
    }

    private fun rotate() {
        closeQuietly()
        val now = monoMs()
        triedAt = now
        try {
            dir.mkdirs()
            prune(dir, limits, wallMs())
            if (freeBytes(dir) < limits.minFreeBytes) {
                // Nearly full: our recordings are the first thing to give up. Delete them, record nothing.
                prune(dir, limits.copy(maxTotalBytes = 0), wallMs())
                return
            }
            val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date(wallMs()))
            var name = "cap-$stamp"
            var n = 2
            while (File(dir, "$name.bin.gz").exists()) name = "cap-$stamp-${n++}"
            File(dir, "$name.meta").writeText("mac_start=${wallMs() / 1000.0}\nclock=head unit\n")
            val f = File(dir, "$name.bin.gz")
            out = GZIPOutputStream(FileOutputStream(f), 64 * 1024, true)
            file = f
            openedAt = now; flushedAt = now
        } catch (_: Throwable) { closeQuietly() }
    }

    companion object {
        /** Recordings in [dir]: compressed ones, and raw `.bin` ones from builds before 2026-12. */
        fun recordings(dir: File): List<File> =
            dir.listFiles { f -> f.name.startsWith("cap-") && (f.name.endsWith(".bin.gz") || f.name.endsWith(".bin")) }
                ?.sortedBy { it.name } ?: emptyList()

        /**
         * Deletes the oldest recordings (and their `.meta`) until the rest fit [Limits.maxTotalBytes]
         * and none is older than [Limits.maxAgeMs]. A file dated in the future (the head unit's clock
         * moved) is judged by size only.
         */
        fun prune(dir: File, limits: Limits, wallMs: Long) {
            val files = recordings(dir)
            var total = files.sumOf { it.length() }
            for (f in files) {
                val old = wallMs - f.lastModified() > limits.maxAgeMs
                if (total <= limits.maxTotalBytes && !old) continue
                total -= f.length()
                f.delete()
                File(dir, f.name.removeSuffix(".gz").removeSuffix(".bin") + ".meta").delete()
            }
            // A .meta left from a recording that is gone.
            dir.listFiles { f -> f.name.endsWith(".meta") }?.forEach { m ->
                val base = m.name.removeSuffix(".meta")
                if (!File(dir, "$base.bin.gz").exists() && !File(dir, "$base.bin").exists()) m.delete()
            }
        }

        /** A recording's bytes, `.gz` or raw. A compressed file cut short (the agent stopped) gives what was flushed. */
        fun read(f: File): ByteArray {
            if (!f.name.endsWith(".gz")) return f.readBytes()
            val out = java.io.ByteArrayOutputStream()
            try {
                GZIPInputStream(f.inputStream()).use { input ->
                    val buf = ByteArray(64 * 1024)
                    while (true) { val n = input.read(buf); if (n < 0) break; out.write(buf, 0, n) }
                }
            } catch (_: java.io.EOFException) { /* no trailer yet: still being written, or the agent stopped */ }
            return out.toByteArray()
        }
    }
}
