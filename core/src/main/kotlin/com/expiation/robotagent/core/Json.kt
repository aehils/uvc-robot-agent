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

    /** Reads flat fields from a small request body: strings, numbers, booleans. */
    fun field(body: String, name: String): String? {
        val m = Regex("\"" + Regex.escape(name) + "\"\\s*:\\s*(\"((?:[^\"\\\\]|\\\\.)*)\"|[-0-9.eE]+|true|false|null)").find(body)
            ?: return null
        val raw = m.groupValues[1]
        return if (raw.startsWith("\"")) m.groupValues[2] else raw.takeIf { it != "null" }
    }
}
