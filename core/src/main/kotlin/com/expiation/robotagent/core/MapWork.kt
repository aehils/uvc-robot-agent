package com.expiation.robotagent.core

/**
 * The navigation computer's web API, as the robot screen uses it. Each call answers the body, or
 * throws [IllegalStateException] with a message fit for the screen (unreachable, refused, or an
 * `error_code`/`error` reply). The app's version is `RobotShortcuts`; tests use a fake.
 */
interface NavHttp {
    fun get(path: String): String
    fun post(path: String, body: String): String
    fun delete(path: String, body: String): String
}

/** What the robot is doing with its map (`/reeman/get_mode`). */
enum class NavMode(val code: Int) {
    MAPPING(1), NAVIGATION(2), EXTENDING(3);
    companion object { fun of(code: Int?) = entries.firstOrNull { it.code == code } }
}

data class NavPose(val x: Double, val y: Double, val theta: Double)

/** A point saved on the map in use (`/reeman/position`). */
data class NavPoint(val name: String, val type: String, val pose: NavPose?) {
    val isPile: Boolean get() = name == MapWork.PILE || "charg" in type.lowercase()
}

data class NavPoints(val points: List<NavPoint>, val pile: NavPoint?)

data class NavMap(val id: String, val name: String)

/**
 * The map image (`/reeman/map`): a PNG, [resolution] metres per pixel, and the map-frame position of
 * its bottom-left corner (the ROS map_server convention: pixel row 0 is the top edge).
 */
class NavPicture(val width: Int, val height: Int, val resolution: Double, val originX: Double, val originY: Double, val pngBase64: String) {
    val placeable: Boolean get() = resolution > 0 && width > 0 && height > 0
    fun pixelX(x: Double) = (x - originX) / resolution
    fun pixelY(y: Double) = height - (y - originY) / resolution
}

/** What a new map started from: the maps saved before it, and the one in use. */
data class MappingStart(val before: Set<String>, val inUse: String?)

/** A saved new map: its id and name, and whether it is now the one in use. */
data class SavedNewMap(val id: String, val name: String, val inUse: Boolean)

/**
 * Making and keeping maps from the robot's own screen: the phone's flow (DriveController's
 * startMapping, saveMap, addPointHere, addChargingPileHere, deletePoint), on the same endpoints.
 * None of these move the robot except [leaveCharger] and [dock]; the caller holds the agent's
 * guards around them ([Agent.beginLocalMapChange], [Agent.screenDrive]).
 */
class MapWork(private val http: NavHttp) {

    private fun obj(text: String): Map<*, *> = Json.parseOrNull(text) as? Map<*, *> ?: error("Unexpected reply from the navigation computer.")

    fun mode(): NavMode? = NavMode.of((obj(http.get(MODE)).get("mode") as? Number)?.toInt())

    fun current(): NavMap? = obj(http.get(CURRENT_MAP)).let { m ->
        (m["name"] as? String)?.takeIf { it.isNotEmpty() }?.let { NavMap(it, (m["alias"] as? String).orEmpty().ifBlank { it }) }
    }

    fun maps(): List<NavMap> = (obj(http.get(HISTORY)).get("maps") as? List<*>).orEmpty().mapNotNull { v ->
        val m = v as? Map<*, *> ?: return@mapNotNull null
        val id = m["name"] as? String ?: return@mapNotNull null
        val alias = (m["alias"] as? String)?.takeIf { it.isNotBlank() } ?: ((m["map"] as? Map<*, *>)?.get("alias") as? String)?.takeIf { it.isNotBlank() }
        NavMap(id, alias ?: id)
    }.distinctBy { it.id }

    fun pose(): NavPose = parsePose(http.get(POSE)) ?: error("Couldn't read where the robot is. Try again.")

    fun picture(): NavPicture? = parsePicture(http.get(MAP))

    fun points(): NavPoints {
        val all = parsePoints(http.get(POINTS))
        return NavPoints(all.filterNot { it.isPile || it.name == APPROACH }.sortedBy { it.name.lowercase() }, all.firstOrNull { it.isPile })
    }

    /** Starts a new map from nothing. The robot doesn't move by itself: it is driven round by hand. */
    fun startMapping(): MappingStart {
        val start = MappingStart(maps().map { it.id }.toSet(), current()?.id)
        http.post(SET_MODE, "{\"mode\":${NavMode.MAPPING.code}}")
        check(mode() == NavMode.MAPPING) { "The robot didn't start mapping. Try again." }
        return start
    }

    /** Leaves mapping without saving: the scan is dropped and the map in use is unchanged. */
    fun cancelMapping() {
        http.post(SET_MODE, "{\"mode\":${NavMode.NAVIGATION.code}}")
    }

    /**
     * Saves the scan, goes back to navigating (as the API asks), finds the new map among the saved
     * ones, names it [name] and makes it the map in use. Without [start] (the app restarted while
     * mapping) the new map can't be told from the old ones, so it is saved but left for Maps.
     */
    fun saveMapping(name: String, start: MappingStart?): SavedNewMap {
        val clean = name.trim()
        mapNameProblem(clean)?.let { throw IllegalArgumentException(it) }
        http.post(SAVE_MAP, "{}")
        http.post(SET_MODE, "{\"mode\":${NavMode.NAVIGATION.code}}")
        checkNotNull(start) { "The map was saved. Open Maps to name it and use it." }
        val inUse = current()?.id
        val fresh = maps().map { it.id }.filter { it !in start.before }
        val id = when {
            fresh.size == 1 -> fresh.single()
            inUse != null && inUse in fresh -> inUse
            // The robot switched to the new map before listing it.
            fresh.isEmpty() && inUse != null && inUse != start.inUse -> inUse
            else -> error("The map was saved but couldn't be found. Open Maps to name it and use it.")
        }
        http.post(RENAME_MAP, Json.obj("name" to id, "alias" to clean))
        if (inUse != id) http.post(APPLY_MAP, Json.obj("name" to id))
        return SavedNewMap(id, clean, current()?.id == id)
    }

    /** Saves the spot the robot stands on as a disinfection point. [taken]: the names already on the map. */
    fun addPointHere(name: String, taken: Collection<String>): NavPoint {
        val clean = name.trim()
        pointNameProblem(clean, taken)?.let { throw IllegalArgumentException(it) }
        return savePoint(NavPoint(clean, POINT_TYPE, pose()))
    }

    /** Marks the charging pile where the robot stands, docked. Replaces any pile already marked. */
    fun markPileHere(): NavPoint = savePoint(NavPoint(PILE, PILE_TYPE, pose()))

    /** The API has no rename: the point is saved again under [name] at the same spot, then the old one deleted. */
    fun renamePoint(point: NavPoint, name: String, taken: Collection<String>): NavPoint {
        val clean = name.trim()
        if (clean == point.name) return point
        pointNameProblem(clean, taken - point.name)?.let { throw IllegalArgumentException(it) }
        val pose = point.pose ?: error("This point has no saved position. Delete it and add it again.")
        val renamed = savePoint(NavPoint(clean, point.type.ifBlank { POINT_TYPE }, pose))
        deletePoint(point.name)
        return renamed
    }

    /**
     * Deletes a point for good: the robot has no bin for points. The body is a JSON array of names
     * (tried on the robot 2026-10-30, v5.1.20). Routines that use it then show it as missing.
     */
    fun deletePoint(name: String) { http.delete(POSITION, Json.arr(listOf(name))) }

    private fun savePoint(p: NavPoint): NavPoint {
        val pose = p.pose ?: error("Couldn't read where the robot is. Try again.")
        http.post(POSITION, "{\"name\":${Json.str(p.name)},\"type\":${Json.str(p.type)},\"pose\":{\"x\":${r3(pose.x)},\"y\":${r3(pose.y)},\"theta\":${r3(pose.theta)}}}")
        return p
    }

    /** Ends charging (`/cmd/charge` type 1), so the robot can be driven off its pile. */
    fun endCharging() { http.post(CHARGE, "{\"type\":1,\"point\":\"$PILE\"}") }

    /** A short fixed step forward, off the pile. MOVES THE ROBOT: behind [Agent.screenDrive]. */
    fun stepOffPile() { http.post(MOVE, "{\"distance\":$UNDOCK_CM,\"direction\":1,\"speed\":$UNDOCK_SPEED}") }

    /** The firmware's docking routine: finds the pile nearby and reverses onto it. MOVES THE ROBOT. */
    fun dock() { http.post(CHARGE, "{\"type\":0,\"point\":\"$PILE\"}") }

    /**
     * Every way the robot could be moving, stopped: speed, a fixed step, a trip, and docking unless
     * [cancelDocking] is false (the robot is charging: cancelling would only end the charge). Best effort.
     */
    fun stopAll(cancelDocking: Boolean = true) {
        listOfNotNull(SPEED to Velocity.ZERO.json(), MOVE to MOVE_STOP, TURN to TURN_STOP, CANCEL to "{}",
            (CHARGE to "{\"type\":1,\"point\":\"$PILE\"}").takeIf { cancelDocking })
            .forEach { (path, body) -> runCatching { http.post(path, body) } }
    }

    companion object {
        const val MODE = "/reeman/get_mode"
        const val CURRENT_MAP = "/reeman/current_map"
        const val HISTORY = "/reeman/history_map"
        const val MAP = "/reeman/map"
        const val POSE = "/reeman/pose"
        const val POINTS = "/reeman/position"
        const val SET_MODE = "/cmd/set_mode"
        const val SAVE_MAP = "/cmd/save_map"
        const val APPLY_MAP = "/cmd/apply_map"
        const val RENAME_MAP = "/cmd/rename_map"
        const val POSITION = "/cmd/position"
        const val CHARGE = "/cmd/charge"
        const val MOVE = "/cmd/move"
        const val TURN = "/cmd/turn"
        const val CANCEL = "/cmd/cancel_goal"
        const val SPEED = "/cmd/speed"
        const val PILE = "charging_pile"
        const val PILE_TYPE = "charge"
        const val APPROACH = "charging_approach"
        const val POINT_TYPE = "delivery"
        const val MAX_NAME = 32
        const val UNDOCK_CM = 15
        const val UNDOCK_SPEED = 0.15
        const val UNDOCK_SETTLE_MS = 1_500L
        private const val MOVE_STOP = "{\"distance\":0,\"direction\":1,\"speed\":0}"
        private const val TURN_STOP = "{\"direction\":1,\"angle\":0,\"speed\":0}"
        private const val BASE64_MARK = "base64,"

        fun mapNameProblem(name: String): String? = when {
            name.isBlank() -> "Give the map a name."
            name.trim().length > MAX_NAME -> "Use $MAX_NAME characters or fewer."
            else -> null
        }

        /**
         * Why [name] can't be a new point, or null. Routines drive to points by name over the serial
         * line (`nav_point[...]`), so a name must fit there too ([NavToPoint.validPoint]).
         */
        fun pointNameProblem(name: String, taken: Collection<String>): String? {
            val clean = name.trim()
            return when {
                clean.isEmpty() -> "Give the point a name."
                clean.length > MAX_NAME -> "Use $MAX_NAME characters or fewer."
                clean == PILE || clean == APPROACH -> "That name is kept for the charger."
                !NavToPoint.validPoint(clean) -> "Use letters, numbers and spaces only."
                taken.any { it.equals(clean, ignoreCase = true) } -> "\"$clean\" is already on this map."
                else -> null
            }
        }

        /** "Point 3": the first free name of that shape, for the add dialog. */
        fun suggestName(taken: Collection<String>): String =
            generateSequence(taken.size + 1) { it + 1 }.map { "Point $it" }.first { n -> taken.none { it.equals(n, ignoreCase = true) } }

        fun parsePose(text: String): NavPose? = poseOf(Json.parseOrNull(text) as? Map<*, *>)

        private fun poseOf(m: Map<*, *>?): NavPose? {
            val x = (m?.get("x") as? Number)?.toDouble() ?: return null
            val y = (m["y"] as? Number)?.toDouble() ?: return null
            return NavPose(x, y, (m["theta"] as? Number)?.toDouble() ?: 0.0)
        }

        /** `{"waypoints":[{name,type,pose{x,y,theta}}]}`; none saved may come as null. */
        fun parsePoints(text: String): List<NavPoint> {
            val m = Json.parseOrNull(text) as? Map<*, *> ?: error("Unexpected reply from the navigation computer.")
            return (m["waypoints"] as? List<*>).orEmpty().mapNotNull { v ->
                val p = v as? Map<*, *> ?: return@mapNotNull null
                val name = p["name"] as? String ?: return@mapNotNull null
                NavPoint(name, (p["type"] as? String).orEmpty(), poseOf(p["pose"] as? Map<*, *>))
            }
        }

        /** `{"width","height","resolution","origin_x","origin_y","image_url":"data:image/png;base64,..."}`, or null. */
        fun parsePicture(text: String): NavPicture? {
            val m = Json.parseOrNull(text) as? Map<*, *> ?: return null
            val url = m["image_url"] as? String ?: return null
            val at = url.indexOf(BASE64_MARK).takeIf { it >= 0 } ?: return null
            fun num(k: String) = (m[k] as? Number)?.toDouble() ?: 0.0
            return NavPicture(num("width").toInt(), num("height").toInt(), num("resolution"), num("origin_x"), num("origin_y"),
                url.substring(at + BASE64_MARK.length))
        }

        private fun r3(v: Double) = (Math.round(v * 1000) / 1000.0).toString()
    }
}
