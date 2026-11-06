package com.expiation.robotagent.core

/**
 * Serial framing, the same in both directions [TESTED 2026-11-05]:
 * `0xAA 0x54 <n> <n ASCII bytes> <checksum>`, checksum = n XOR every text byte.
 * Reeman's parser also accepts `AA 56` frames and drops them; so do we.
 */
object Frame {
    const val HEAD = 0xAA
    const val TYPE_TEXT = 0x54
    const val TYPE_OTHER = 0x56

    fun encode(text: String): ByteArray {
        val body = text.toByteArray(Charsets.US_ASCII)
        require(body.size in 1..255) { "frame text must be 1..255 bytes" }
        var ck = body.size
        for (b in body) ck = ck xor (b.toInt() and 0xFF)
        val out = ByteArray(body.size + 4)
        out[0] = HEAD.toByte()
        out[1] = TYPE_TEXT.toByte()
        out[2] = body.size.toByte()
        body.copyInto(out, 3)
        out[out.size - 1] = ck.toByte()
        return out
    }
}

/**
 * Turns a byte stream into frame texts. Keeps counts, because a rising bad-checksum
 * rate is how a wrongly configured port shows itself (day 1: istrip, ixon, inlcr).
 */
class FrameDecoder {
    private var buf = ByteArray(4096)
    private var len = 0

    var good = 0L; private set
    var badChecksum = 0L; private set
    var junkBytes = 0L; private set

    fun feed(data: ByteArray, off: Int = 0, n: Int = data.size): List<String> {
        ensure(len + n)
        data.copyInto(buf, len, off, off + n)
        len += n
        val out = ArrayList<String>()
        var i = 0
        while (true) {
            // find a header
            var h = i
            while (h + 1 < len && !(u(h) == Frame.HEAD && (u(h + 1) == Frame.TYPE_TEXT || u(h + 1) == Frame.TYPE_OTHER))) h++
            if (h + 1 >= len) {
                // keep a trailing 0xAA, it may be the start of the next header
                val keep = if (len > 0 && u(len - 1) == Frame.HEAD) len - 1 else len
                junkBytes += (keep - i).coerceAtLeast(0)
                i = keep
                break
            }
            junkBytes += h - i
            i = h
            if (len - i < 3) break
            val size = u(i + 2)
            val end = i + 3 + size
            if (end >= len) break // checksum byte not here yet
            var ck = size
            for (k in i + 3 until end) ck = ck xor u(k)
            if (ck != u(end)) {
                badChecksum++
                i += 1 // skip this 0xAA and search again
                continue
            }
            if (u(i + 1) == Frame.TYPE_TEXT) {
                out += String(buf, i + 3, size, Charsets.ISO_8859_1)
                good++
            }
            i = end + 1
        }
        if (i > 0) {
            buf.copyInto(buf, 0, i, len)
            len -= i
        }
        return out
    }

    private fun u(k: Int) = buf[k].toInt() and 0xFF

    private fun ensure(cap: Int) {
        if (cap > buf.size) buf = buf.copyOf(maxOf(cap, buf.size * 2))
        // A port spewing garbage must not grow memory without limit.
        if (len > 64 * 1024) { junkBytes += len; len = 0 }
    }
}
