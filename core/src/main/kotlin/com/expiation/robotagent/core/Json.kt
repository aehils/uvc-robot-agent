package com.expiation.robotagent.core

/** Just enough JSON for the phone link, so the core needs no libraries. */
object Json {
    class Raw(val json: String)

    fun obj(vararg pairs: Pair<String, Any?>): String =
        pairs.joinToString(",", "{", "}") { (k, v) -> "${str(k)}:${value(v)}" }

    fun arr(items: List<Any?>): String = items.joinToString(",", "[", "]") { value(it) }

    fun value(v: Any?): String = when (v) {
        null -> "null"
        is Raw -> v.json
        is Boolean, is Int, is Long -> v.toString()
        is Double -> if (v.isFinite()) v.toString() else "null"
        is String -> str(v)
        is List<*> -> arr(v)
        else -> str(v.toString())
    }

    fun str(s: String): String {
        val b = StringBuilder("\"")
        for (c in s) when {
            c == '"' -> b.append("\\\"")
            c == '\\' -> b.append("\\\\")
            c == '\n' -> b.append("\\n")
            c < ' ' -> b.append(String.format("\\u%04x", c.code))
            else -> b.append(c)
        }
        return b.append('"').toString()
    }

    /**
     * Reads a whole JSON text, for nested bodies (routines, reports): objects are maps (in
     * order), arrays lists, numbers Long when whole and Double otherwise. Null if it isn't JSON.
     */
    fun parse(text: String): Any? = runCatching { Reader(text).run { val v = value(); ws(); require(i == s.length); v } }
        .getOrElse { throw IllegalArgumentException("not JSON") }

    fun parseOrNull(text: String?): Any? = text?.let { runCatching { parse(it) }.getOrNull() }

    private class Reader(val s: String) {
        var i = 0
        fun ws() { while (i < s.length && s[i] in " \t\r\n") i++ }
        fun value(): Any? {
            ws()
            require(i < s.length)
            return when (s[i]) {
                '{' -> obj()
                '[' -> arr()
                '"' -> string()
                't' -> word("true", true)
                'f' -> word("false", false)
                'n' -> word("null", null)
                else -> number()
            }
        }
        fun obj(): Map<String, Any?> {
            i++
            val m = LinkedHashMap<String, Any?>()
            ws()
            if (s[i] == '}') { i++; return m }
            while (true) {
                ws(); val k = string(); ws(); require(s[i++] == ':')
                m[k] = value(); ws()
                if (s[i] == ',') { i++; continue }
                require(s[i++] == '}'); return m
            }
        }
        fun arr(): List<Any?> {
            i++
            val l = ArrayList<Any?>()
            ws()
            if (s[i] == ']') { i++; return l }
            while (true) {
                l += value(); ws()
                if (s[i] == ',') { i++; continue }
                require(s[i++] == ']'); return l
            }
        }
        fun word(w: String, v: Any?): Any? { require(s.startsWith(w, i)); i += w.length; return v }
        fun number(): Any {
            val start = i
            while (i < s.length && s[i] in "-+.eE0123456789") i++
            val t = s.substring(start, i)
            require(t.isNotEmpty())
            return if (t.any { it in ".eE" }) t.toDouble() else t.toLong()
        }
        fun string(): String {
            require(s[i++] == '"')
            val b = StringBuilder()
            while (true) {
                val c = s[i++]
                when (c) {
                    '"' -> return b.toString()
                    '\\' -> when (val e = s[i++]) {
                        'n' -> b.append('\n'); 't' -> b.append('\t'); 'r' -> b.append('\r')
                        'b' -> b.append('\b'); 'f' -> b.append('\u000c')
                        'u' -> { b.append(s.substring(i, i + 4).toInt(16).toChar()); i += 4 }
                        else -> b.append(e)
                    }
                    else -> b.append(c)
                }
            }
        }
    }

    /** Typed reads from [parse]'s maps; each null when missing or of the wrong kind. */
    fun Map<*, *>.str(k: String) = this[k] as? String
    fun Map<*, *>.int(k: String) = (this[k] as? Number)?.toInt()
    fun Map<*, *>.long(k: String) = (this[k] as? Number)?.toLong()
    fun Map<*, *>.dbl(k: String) = (this[k] as? Number)?.toDouble()
    fun Map<*, *>.bool(k: String) = this[k] as? Boolean
    fun Map<*, *>.obj(k: String) = this[k] as? Map<*, *>
    fun Map<*, *>.list(k: String) = this[k] as? List<*>

    /** Reads flat fields from a small request body: strings, numbers, booleans. */
    fun field(body: String, name: String): String? {
        val m = Regex("\"" + Regex.escape(name) + "\"\\s*:\\s*(\"((?:[^\"\\\\]|\\\\.)*)\"|[-0-9.eE]+|true|false|null)").find(body)
            ?: return null
        val raw = m.groupValues[1]
        return if (raw.startsWith("\"")) m.groupValues[2] else raw.takeIf { it != "null" }
    }
}
