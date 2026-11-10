package com.expiation.robotagent.core

import java.io.OutputStream
import java.util.concurrent.LinkedBlockingDeque
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * E4: the queue in front of the serial port. Commands are written one at a time, 50 ms apart,
 * and lamp OFF jumps the queue (R5). Without a check, an ON queued just before an OFF would be
 * written after it, lighting lamps the agent had just switched off; a slow port makes that wider.
 *
 * So each command that lights the lamps or moves the robot is queued with a run number, and the
 * number is checked again right before the write. If it has moved on, the command is dropped:
 * - `LAMP_ON` is overtaken by any `LAMP_OFF` and by [stopped].
 * - A trip (`nav_point[..]`, `dock:start`) is overtaken by `nav_cancel`, `dock:stop` and [stopped]
 *   (STOP, `POST /v1/lamp/off`). Not by a lamp OFF alone: the charge trip sends OFF just before it
 *   sets off, and OFF repeats after it, so a slow port would drop every trip.
 * Everything else goes out as it came.
 *
 * The agent thread calls [offer] and [stopped]; the writer thread calls [writeNext]. A STOP that
 * lands while a command is already being written can't take it back: its OFF goes right after.
 */
class WriteQueue {
    private class Item(val cmd: Out, val lampRun: Long?, val tripRun: Long?)

    private val q = LinkedBlockingDeque<Item>()
    private val lampRun = AtomicLong()
    private val tripRun = AtomicLong()
    private val droppedCount = AtomicLong()

    /** Commands dropped because an OFF or STOP overtook them. */
    val dropped: Long get() = droppedCount.get()
    val size: Int get() = q.size

    fun offer(cmd: Out) {
        if (Cmd.forbidden(cmd.text)) return
        when {
            cmd == Cmd.LAMP_OFF -> { lampRun.incrementAndGet(); q.offerFirst(Item(cmd, null, null)) }
            cmd == Cmd.NAV_CANCEL || cmd == Cmd.DOCK_STOP -> { tripRun.incrementAndGet(); q.offerLast(Item(cmd, null, null)) }
            cmd == Cmd.LAMP_ON -> q.offerLast(Item(cmd, lampRun.get(), null))
            cmd.moves -> q.offerLast(Item(cmd, null, tripRun.get()))
            else -> q.offerLast(Item(cmd, null, null))
        }
    }

    /** STOP: nothing queued before now that lights the lamps or moves the robot may still go out. */
    fun stopped() {
        lampRun.incrementAndGet()
        tripRun.incrementAndGet()
    }

    enum class Result { IDLE, WRITTEN, DROPPED, NO_PORT, FAILED }

    /**
     * Takes the next command (waiting up to [waitMs]) and writes it to [out]. The run number is
     * checked here, after the wait and just before the write. With no port, OFF is kept for when
     * there is one and everything else is dropped; an OFF whose write fails is kept too.
     */
    fun writeNext(out: OutputStream?, waitMs: Long): Result {
        val item = q.pollFirst(waitMs, TimeUnit.MILLISECONDS) ?: return Result.IDLE
        val cmd = item.cmd
        if (item.lampRun.let { it != null && it != lampRun.get() } || item.tripRun.let { it != null && it != tripRun.get() }) {
            droppedCount.incrementAndGet()
            return Result.DROPPED
        }
        if (out == null) {
            if (cmd == Cmd.LAMP_OFF && q.none { it.cmd == Cmd.LAMP_OFF }) q.offerFirst(item)
            return Result.NO_PORT
        }
        return try {
            out.write(cmd.bytes)
            out.flush()
            Result.WRITTEN
        } catch (_: Throwable) {
            if (cmd == Cmd.LAMP_OFF) q.offerFirst(item)
            Result.FAILED
        }
    }
}
