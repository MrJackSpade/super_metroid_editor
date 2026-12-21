package com.supermetroid.editor.rebirth

import com.supermetroid.editor.rom.RomParser
import kotlinx.serialization.json.*
import java.security.MessageDigest
import java.util.IdentityHashMap

/** What an export goes by of Rebirth's own content (`tools/rebirth/make_tables.py`). */
internal class RebirthTables {
    private val all = Json.parseToJsonElement(requireNotNull(javaClass.getResourceAsStream("/rebirth/tables.json")) { "The Rebirth tables are missing." }
        .use { it.readBytes().decodeToString() }).jsonObject
    val originalRom = all.getValue("rom").jsonPrimitive.content
    val rooms = table("rooms")
    val tiles = all.getValue("tiles").jsonArray
    val held = names("held")
    val colours = names("colours")

    fun table(name: String) = all.getValue(name).jsonObject
    fun text(table: String, key: String) = table(table)[key]?.jsonPrimitive?.content
    /** What Rebirth draws with a tileset. The red Crateria, which no room of the original is in, is the upper one in colours of its own. */
    fun graphics(tileset: Int) = table("sets")[(if (tileset == RED_CRATERIA) 0 else tileset).toString()]?.jsonObject
    fun room(id: Int) = rooms["%04X".format(id)]?.jsonObject

    companion object { const val RED_CRATERIA = 1 }

    private fun names(name: String) = all.getValue(name).jsonArray.mapTo(hashSetOf()) { it.jsonPrimitive.content }
}

/** One doorway of a room: its blocks' rectangle, in blocks, and the door of the room's list it is. */
internal class RebirthDoor(val index: Int, val entry: RomParser.DoorEntry, val x: Int, val y: Int, val width: Int, val height: Int) {
    val way get() = listOf("right", "left", "down", "up")[entry.direction and 3]
}

/** A room as Rebirth has it, converted from a ROM. */
internal class RebirthRoom(
    val settings: LinkedHashMap<String, Any?>, val versions: LinkedHashMap<String, LinkedHashMap<String, Any?>>,
    val things: List<RebirthThing>, val notCarried: Set<String>,
)

/** Converts the rooms of one ROM into Rebirth's. */
internal class RebirthRoomConverter(
    private val rom: RomParser, private val tables: RebirthTables, private val prefix: String,
    /** The name of each room, by its ID, in lower case with underscores. */
    private val names: Map<Int, String>,
    /** The path of each room, by its ID. */
    private val paths: Map<Int, String>,
    private val layoutFile: (room: Int, state: Int, level: RebirthLevel, area: Int) -> String,
    private val backdropFile: (state: RomParser.StateData, level: RebirthLevel, name: String) -> String?,
) {
    private val doorsOf = hashMapOf<Int, List<RebirthDoor>>()

    /** Every doorway that leads somewhere, with the room it is in. */
    private val leading by lazy { names.keys.flatMap { room -> doors(room).filter { it.entry.isConnection }.map { room to it } } }

    fun level(state: RomParser.StateData, room: Int): RebirthLevel {
        val header = requireNotNull(rom.readRoomHeader(room)) { "There is no room ${room.toString(16)}." }
        return RebirthLevel(rom.decompressLZ2(state.levelDataPtr), header.width * 16, header.height * 16, state.tileset, names[room] ?: room.toString(16))
    }

    /** The doorways of a room, by the blocks its level has for them; of one door's that lie apart, the one furthest the way it leads first. */
    fun doors(room: Int): List<RebirthDoor> = doorsOf.getOrPut(room) {
        val header = requireNotNull(rom.readRoomHeader(room)) { "There is no room ${room.toString(16)}." }
        val level = level(rom.parseRoomStatesWithData(room).last(), room)
        val cells = sortedMapOf<Int, LinkedHashSet<Pair<Int, Int>>>()
        for (y in 0 until level.rows) for (x in 0 until level.columns) if (level.type(x, y) == 9) cells.getOrPut(level.bts(x, y) and 0x7F) { linkedSetOf() } += x to y
        cells.flatMap { (index, left) ->
            val entry = rom.parseDoorEntry(header.doorOut, index) ?: return@flatMap emptyList()
            val groups = mutableListOf<RebirthDoor>()
            while (left.isNotEmpty()) {
                val group = mutableListOf(left.first().also { left.remove(it) })
                var next = 0
                while (next < group.size) {
                    val (x, y) = group[next++]
                    for (beside in listOf(x + 1 to y, x - 1 to y, x to y + 1, x to y - 1)) if (left.remove(beside)) group += beside
                }
                val (x, y) = group.minOf { it.first } to group.minOf { it.second }
                groups += RebirthDoor(index, entry, x, y, group.maxOf { it.first } - x + 1, group.maxOf { it.second } - y + 1)
            }
            groups.sortedBy { when (it.way) { "right" -> -it.x; "left" -> it.x; "down" -> -it.y; else -> it.y } }
        }
    }

    private fun arrivesAt(door: RebirthDoor): RebirthDoor? {
        val facing = doors(door.entry.destRoomPtr).filter { it.entry.isConnection && it.way == OPPOSITE[door.way] }.distinctBy { it.index }
        val (left, top) = door.entry.screenX * 16 to door.entry.screenY * 16
        return facing.firstOrNull { it.x in left until left + 16 && it.y in top until top + 16 }
            ?: facing.minByOrNull { Math.abs(it.x - left) + Math.abs(it.y - top) }
    }

    private fun step(door: RebirthDoor) = when {
        door.entry.distFromDoor < 0x8000 -> door.entry.distFromDoor / 256.0
        door.way == "left" || door.way == "right" -> 25 / 32.0
        else -> 1.5
    }

    /** The name of a doorway: for one of the original's, Rebirth's own. */
    private fun exitName(room: Int, door: RebirthDoor): String {
        val at = JsonArray(listOf(JsonPrimitive(door.x * 16), JsonPrimitive(door.y * 16)))
        tables.room(room)?.getValue("things")?.jsonObject?.entries
            ?.firstOrNull { (_, t) -> t.jsonObject["kind"]?.jsonPrimitive?.content == "door" && (t.jsonObject["at"] ?: ORIGIN) == at && "leads_to_room" in t.jsonObject }
            ?.let { return it.key }
        val target = "To" + camel(names[door.entry.destRoomPtr] ?: "nowhere")
        val alike = doors(room).filter { it.entry.destRoomPtr == door.entry.destRoomPtr }
        val taken = tables.room(room)?.getValue("things")?.jsonObject?.containsKey(target) == true
        return if (alike.size == 1 && !taken) target else target + "At${door.x}x${door.y}"
    }

    private fun wayIn(from: Int, door: RebirthDoor): String {
        // Where Rebirth has the passage already, the way in has its name.
        val own = tables.room(from)?.getValue("things")?.jsonObject?.get(exitName(from, door))?.jsonObject
        val named = own?.get("leads_to_exit")?.jsonPrimitive?.content?.takeIf { own["leads_to_room"]?.jsonPrimitive?.content == paths[door.entry.destRoomPtr] }
        return named?.takeIf { it.startsWith("From") } ?: "From${camel(names.getValue(from))}By${door.index}"
    }

    private fun arrivalName(from: Int, door: RebirthDoor) = arrivesAt(door)?.let { exitName(door.entry.destRoomPtr, it) } ?: wayIn(from, door)

    fun convert(room: Int): RebirthRoom {
        val header = requireNotNull(rom.readRoomHeader(room))
        val area = AREAS[header.area]
        val states = rom.parseRoomStatesWithData(room)
        val doors = doors(room)
        val arriving = leading.filter { it.second.entry.destRoomPtr == room }
        val notCarried = linkedSetOf<String>()
        val things = mutableListOf<RebirthThing>()

        for (door in doors.filter { it.entry.isConnection }) {
            val (w, h) = door.width * 16 to door.height * 16
            val isFirst = doors.first { it.index == door.index } === door
            val offset = if (!isFirst) listOf(w / 2, h / 2) else when (door.way) {
                "right" -> listOf(-24, h - 24)
                "left" -> listOf(40, h - 24)
                "down" -> listOf(w / 2, -24)
                else -> listOf(w / 2, 40)
            }
            val name = exitName(room, door)
            things += RebirthThing(name, kindOf("door", "at" to listOf(door.x * 16, door.y * 16)).apply {
                if (w != 16 || h != 64) put("size", listOf(w, h))
                if (door.way != "right") put("travel", door.way)
                arriving.firstOrNull { (from, other) -> arrivalName(from, other) == exitName(room, doors.first { it.index == door.index }) }?.let { put("samus_step", step(it.second)) }
                put("leads_to_room", paths.getValue(door.entry.destRoomPtr))
                put("leads_to_exit", arrivalName(room, door))
                put("arrival_offset", offset)
            })
        }
        // A way in alone, where a passage arrives and no door faces it.
        for ((from, door) in arriving.distinctBy { it.first to it.second.index }) if (arrivesAt(door) == null) things += RebirthThing(wayIn(from, door),
            kindOf("door", "at" to listOf(door.entry.screenX * 256 + 128, door.entry.screenY * 256 + 128), "size" to listOf(0, 0),
                "travel" to OPPOSITE.getValue(door.way), "samus_step" to step(door)))
        things.forEach { it.versions += states.indices }

        val versions = linkedMapOf<String, LinkedHashMap<String, Any?>>()
        val conditions = arrayOfNulls<JsonObject>(states.size)
        val merged = hashMapOf<String, RebirthThing>()
        val sameAs = IdentityHashMap<RebirthThing, RebirthThing>()
        for (index in states.indices) {
            val state = states[index]
            val settings = linkedMapOf<String, Any?>()
            val name = if (index == states.lastIndex) "otherwise" else {
                val condition = condition(area, state.stateInfo, arriving)
                if (condition == null) { notCarried += "its state ${index + 1}, on a condition of its own"; continue }
                conditions[index] = condition
                settings["when"] = condition
                "state_${index + 1}"
            }
            val level = level(state, room)
            settings["layout_file"] = layoutFile(room, index, level, header.area)
            val music = tables.table("music")["${state.musicData}:${state.musicTrack}"]?.jsonObject
            if (music != null) settings.putAll(music) else {
                settings["keeps_music"] = true
                // The theme of whatever set is loaded is what is playing already.
                if (state.musicData != 0 || state.musicTrack != 5) notCarried += "its music (${state.musicData.toString(16)}, ${state.musicTrack.toString(16)})"
            }
            val screens = screens(state.scrollPtr, header.width, header.height)
            settings["screens"] = screens
            versions[name] = settings
            // Two alike in one version are two things; two alike in two versions are one thing in both.
            val counts = hashMapOf<String, Int>()
            for (thing in inState(room, area, header.width, state, level, screens, arriving, notCarried)) {
                val alike = signature(thing)
                val key = "$alike#${counts.merge(alike, 1, Int::plus)}"
                val same = merged[key]
                if (same == null) { merged[key] = thing; things += thing }
                sameAs[thing] = same ?: thing
                (same ?: thing).versions += index
            }
        }
        for (thing in things) {
            thing.settings.replaceAll { _, value -> when (value) { is RebirthThing -> sameAs[value] ?: value; is List<*> -> value.map { sameAs[it] ?: it }; else -> value } }
            if (thing.versions.size < versions.size) {
                val ways = thing.versions.map { version ->
                    val earlier = conditions.take(version).filterNotNull()
                    Conditions.all(listOfNotNull(conditions[version], earlier.takeIf { it.isNotEmpty() }?.let { Conditions.of("none", it) }))
                }
                val present = ways.singleOrNull() ?: Conditions.of("any", ways)
                thing.onlyWhen = thing.onlyWhen?.let { Conditions.all(listOf(present, it)) } ?: present
            }
            thing.onlyWhen?.let { thing.settings["present_when"] = it }
        }
        things.add(0, RebirthThing("Terrain", kindOf("terrain", "layout_file" to versions.getValue("otherwise")["layout_file"])))

        val settings = linkedMapOf<String, Any?>("area" to area, "map_cell" to listOf(header.mapX, header.mapY + 1),
            "map_cells" to (0 until header.width).flatMap { x -> (0 until header.height).map { y -> listOf(x, y) } })
        if (area == "norfair") settings["status_updates"] = mapOf("frozen" to 300)
        settings["player_in_view"] = listOf(96, 160)
        settings["view_above_while_rising"] = 160
        if (header.upScroller != 0x70) settings["view_above_otherwise"] = header.upScroller
        return RebirthRoom(settings, versions, things, notCarried)
    }

    private fun signature(thing: RebirthThing) = thing.name + json(thing.settings) { it.name + it.at } + thing.onlyWhen

    private fun condition(area: String, state: RomParser.RoomStateInfo, arriving: List<Pair<Int, RebirthDoor>>): JsonObject? = when (state.conditionCode) {
        0xE5EB -> arriving.firstOrNull { it.second.entry.doorDefPtr == state.conditionArg }?.let { Conditions.ask("entered_at", arrivalName(it.first, it.second)) }
        0xE5FF -> Conditions.fact("mother_brain_defeated")
        0xE612 -> EVENTS[state.conditionArg]?.let(Conditions::fact)
        0xE629 -> BOSSES[area to state.conditionArg]?.let { Conditions.fact(it + "_defeated") }
        0xE640 -> Conditions.ask("player_collected", "morph_ball")
        0xE652 -> Conditions.of("all", listOf(Conditions.ask("player_collected", "morph_ball"), Conditions.ask("player_carries", "missiles")))
        0xE669 -> Conditions.ask("player_carries", "power_bombs")
        0xE678 -> Conditions.ask("player_collected", "speed_booster")
        else -> null
    }

    private fun screens(pointer: Int, width: Int, height: Int) = List(width * height) { screen ->
        when {
            pointer >= 0x8000 -> scroll(rom.readByteAt(rom.snesToPc(0x8F0000 or pointer) + screen))
            screen >= width * (height - 1) -> scroll(pointer + 1)
            else -> 1
        }
    }

    private fun scroll(value: Int) = when (value) { 0 -> 0; 1 -> 2; else -> 1 }

    /** What one state of the room places. */
    private fun inState(
        room: Int, area: String, width: Int, state: RomParser.StateData, level: RebirthLevel, screens: List<Int>,
        arriving: List<Pair<Int, RebirthDoor>>, notCarried: MutableSet<String>,
    ): List<RebirthThing> {
        val things = mutableListOf<RebirthThing>()
        val (enemies, unplaced) = RebirthEnemies(rom) { tables.text("looks", "$it:${state.tileset}") ?: tables.text("looks", "$it") }.place(rom.parseEnemyPopulation(state.enemySetPtr))
        notCarried += unplaced
        val rests = doors(room).firstOrNull { it.entry.isElevatorPlaceholder }
        for (thing in enemies) {
            if (thing.kind == "objects/elevator.json") {
                if (rests == null) { notCarried += "its elevator, which has no blocks to rest on"; continue }
                thing.settings["rests_on"] = listOf(rests.x * 16, rests.y * 16, rests.width * 16, rests.height * 16)
            }
            things += thing
        }
        val plms = rom.parsePlmSet(state.plmSetPtr)
        things += RebirthObjects(tables, room, area, "${prefix}_${names.getValue(room)}", quota(state.enemySetPtr))
            .things(plms, level, arriving.map { (from, door) -> arrivalName(from, door) to door }, notCarried)
        things += RebirthCamera(rom, width, screens, ::scroll).things(plms, arriving.map { (from, door) -> arrivalName(from, door) to door.entry.entryCode }) {
            notCarried += "the routine ${it.toString(16)} a door into it runs"
        }
        things += RebirthEffects(rom, tables, area, state.tileset).things(state.fxPtr,
            { door -> arriving.firstOrNull { it.second.entry.doorDefPtr == door }?.let { arrivalName(it.first, it.second) } }, notCarried)
        // A Fireflea lights the dark of its room, and every room of Brinstar has its plants.
        things.firstOrNull { it.kind == "fireflea_darkness" }?.let { dark -> for (thing in things) if (thing.kind == "enemies/fireflea.json") thing.settings["darkens"] = dark }
        backdrop(room, state, level)?.let { things += it }
        if (area == "brinstar") things += RebirthThing("Plants", kindOf("samus_eaters", "data_file" to "objects/samus_eater.json", "starts_when" to Conditions.of("all", emptyList())))
        if (tables.room(room) == null && (state.mainAsmPtr != 0 || state.setupAsmPtr !in PLAIN_SETUPS))
            notCarried += "its own routines (setup ${state.setupAsmPtr.toString(16)}, main ${state.mainAsmPtr.toString(16)})"
        return things
    }

    /** How many enemies the room's list asks to be killed, which stands after it. */
    private fun quota(pointer: Int): Int {
        if (pointer == 0) return 0
        var at = rom.snesToPc(0xA10000 or pointer)
        while (rom.readUInt16At(at) != 0xFFFF) at += 16
        return rom.readByteAt(at + 2)
    }

    private fun backdrop(room: Int, state: RomParser.StateData, level: RebirthLevel): RebirthThing? {
        val graphics = tables.graphics(state.tileset)?.getValue("graphics")?.jsonPrimitive?.content ?: return null
        fun share(value: Int) = when (value) { 0 -> 1.0; 1 -> 0.0; else -> (value and 0xFE) / 256.0 }
        val known = if (state.bgDataPtr != 0) tables.text("library", "%04X".format(state.bgDataPtr)) else level.background?.let {
            tables.text("level_backdrops", sha1(byteArrayOf(state.tileset.toByte(), (level.columns / 16).toByte(), (level.rows / 16).toByte()) + it))
        }
        val picture = known?.takeIf { state.tileset != RebirthTables.RED_CRATERIA && "backdrops/$graphics/$it" in tables.held }?.let { "backdrops/{graphics}/$it" }
            ?: backdropFile(state, level, "backdrops/$prefix/${names.getValue(room)}") ?: return null
        val shares = listOf(share(state.bgScrolling and 0xFF), share(state.bgScrolling shr 8))
        return RebirthThing("Backdrop", kindOf("backdrop", "picture" to picture).apply { if (shares != listOf(1.0, 1.0)) put("scroll_share", shares) })
    }

    companion object {
        val AREAS = listOf("crateria", "brinstar", "norfair", "wrecked_ship", "maridia", "tourian", "ceres", "debug")
        val ORIGIN = JsonArray(listOf(JsonPrimitive(0), JsonPrimitive(0)))
        val OPPOSITE = mapOf("right" to "left", "left" to "right", "up" to "down", "down" to "up")

        /** The boss each of an area's three marks of a beaten boss is for. */
        val BOSSES = mapOf(
            ("crateria" to 4) to "bomb_torizo", ("brinstar" to 1) to "kraid", ("brinstar" to 2) to "spore_spawn", ("norfair" to 1) to "ridley",
            ("norfair" to 2) to "crocomire", ("norfair" to 4) to "golden_torizo", ("wrecked_ship" to 1) to "phantoon", ("maridia" to 1) to "draygon",
            ("maridia" to 2) to "botwoon", ("tourian" to 1) to "mother_brain", ("ceres" to 1) to "ceres_ridley",
        )
        val EVENTS = mapOf(
            0 to "zebes_awake", 2 to "mother_brain_glass_destroyed", 11 to "maridia_tube_broken", 13 to "shaktool_cleared_path", 14 to "escape_started",
            15 to "animals_escaped", 16 to "first_metroid_hall_cleared", 17 to "first_metroid_shaft_cleared", 18 to "second_metroid_hall_cleared",
            19 to "second_metroid_shaft_cleared", 20 to "baby_metroid_music_skipped", 21 to "outran_lava_quake",
        )

        /** Setups that do nothing: each is a routine that only returns. */
        val PLAIN_SETUPS = setOf(0, 0x91D4, 0x91D5, 0x91D6, 0x91D7)

        fun sha1(bytes: ByteArray) = MessageDigest.getInstance("SHA-1").digest(bytes).joinToString("") { "%02x".format(it) }
    }
}

/** One decompressed level: its blocks, and the background its data holds, if any. */
internal class RebirthLevel(val data: ByteArray, val columns: Int, val rows: Int, val tileset: Int, name: String) {
    private val words = at(0) or (at(1) shl 8)

    init {
        require(words >= columns * rows * 2 && data.size >= 2 + words + columns * rows) { "The level of $name holds fewer blocks than the room's header gives it." }
    }

    val background: ByteArray? = (2 + words + words / 2).let { start -> if (data.size >= start + columns * rows * 2) data.copyOfRange(start, start + columns * rows * 2) else null }

    private fun at(index: Int) = data[index].toInt() and 0xFF
    fun word(index: Int) = at(2 + index * 2) or (at(3 + index * 2) shl 8)
    fun bts(index: Int) = at(2 + words + index)
    fun type(x: Int, y: Int) = word(y * columns + x) shr 12
    fun bts(x: Int, y: Int) = bts(y * columns + x)
}
