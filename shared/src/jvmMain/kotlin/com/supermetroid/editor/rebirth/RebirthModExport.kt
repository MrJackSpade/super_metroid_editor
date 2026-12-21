package com.supermetroid.editor.rebirth

import com.supermetroid.editor.rom.RomParser
import kotlinx.serialization.json.*
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.IdentityHashMap
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Makes a mod of Super Metroid: Rebirth of what an edited ROM changes of the original's world.
 *
 * A room of the project's own is converted whole. Of an original's room the original and the edited are both converted, and the mod gives
 * only what differs between them, to Rebirth's own room by the names of its own things, so that what Rebirth has of the room beside stays.
 */
class RebirthModExport(private val base: RomParser, private val edited: RomParser, roomNames: Map<Int, String>, private val id: String, private val name: String) {
    class Mod(val files: Map<String, ByteArray>, val rooms: List<String>, val notCarried: List<String>, val carriedTiles: Int) {
        /** What the mod holds, and what of the project it does not. */
        fun report() = buildString {
            appendLine("Rooms in the mod: ${rooms.size}")
            rooms.forEach { appendLine("  $it") }
            if (carriedTiles > 0) appendLine("Tiles Rebirth has no picture of, which the mod carries: $carriedTiles")
            appendLine()
            appendLine(if (notCarried.isEmpty()) "Everything of these rooms is in the mod." else "Not in the mod:")
            notCarried.forEach { appendLine("  $it") }
            appendLine("Patches, assembly code, Samus's and enemies' drawings, sound and text are no part of a room, and are not in the mod.")
        }
    }

    private val tables = RebirthTables()
    private val prefix = id.replace('-', '_')
    private val pictures = RebirthPictures(base, edited, tables, prefix)
    private val names = linkedMapOf<Int, String>()
    private val paths = linkedMapOf<Int, String>()
    private val layouts = linkedMapOf<String, JsonObject>()
    private val blocks = linkedMapOf<String, JsonObject>()
    private val levels = hashMapOf<String, RebirthLevel>()

    init {
        require(RebirthRoomConverter.sha1(base.getRomData().let { it.copyOfRange(it.size % 1024, it.size) }) == tables.originalRom) {
            "A Rebirth mod is made of a project whose base ROM is the original Super Metroid (Japan, USA). This one's is another."
        }
        require(id.matches(Regex("[a-z0-9][a-z0-9_-]*"))) { "A mod's id is lower-case letters, figures, - and _, beginning with a letter or figure: $id is not." }
        for ((key, room) in tables.rooms) {
            val path = room.jsonObject.getValue("room").jsonPrimitive.content
            paths[key.toInt(16)] = path
            names[key.toInt(16)] = path.substringAfterLast('/').removeSuffix(".room")
        }
        // The project's own rooms are those it names, and every one a door leads to.
        val taken = names.values.toMutableSet()
        val waiting = ArrayDeque(names.keys)
        fun found(target: Int) {
            if (target in names) return
            val header = requireNotNull(edited.readRoomHeader(target)) { "A door leads to a room that is not there: ${target.toString(16)}." }
            val plain = (roomNames[target] ?: "room ${target.toString(16)}").lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_').ifEmpty { "room_${target.toString(16)}" }
            val own = if (taken.add(plain)) plain else "${plain}_${target.toString(16)}".also { taken += it }
            names[target] = own
            paths[target] = "rooms/${RebirthRoomConverter.AREAS[header.area]}/${prefix}_$own.room"
            waiting += target
        }
        roomNames.keys.forEach(::found)
        while (waiting.isNotEmpty()) targets(waiting.removeFirst()).forEach(::found)
    }

    private fun targets(room: Int): List<Int> {
        val header = requireNotNull(edited.readRoomHeader(room)) { "The edited ROM has no room ${room.toString(16)}." }
        val state = edited.parseRoomStatesWithData(room).last()
        val level = RebirthLevel(edited.decompressLZ2(state.levelDataPtr), header.width * 16, header.height * 16, state.tileset, names[room] ?: room.toString(16))
        val used = (0 until level.columns * level.rows).filter { level.word(it) shr 12 == 9 }.map { level.bts(it) and 0x7F }.toSet()
        return used.mapNotNull { edited.parseDoorEntry(header.doorOut, it) }.filter { it.isConnection }.map { it.destRoomPtr }
    }

    /** The mod. With [everything], every room of the original is converted whole too, for a comparison with Rebirth's own. */
    fun make(everything: Boolean = false): Mod {
        pictures.replaceEdited()
        val originals = names.filterKeys { tables.room(it) != null }
        val was = RebirthRoomConverter(base, tables, prefix, originals, paths, ::layout.partially(base)) { state, level, file -> pictures.backdrop(base, state, level, file) }
        val now = RebirthRoomConverter(edited, tables, prefix, names, paths, ::layout.partially(edited)) { state, level, file -> pictures.backdrop(edited, state, level, file) }
        val rooms = linkedMapOf<String, JsonObject>()
        val notCarried = mutableListOf<String>()
        for ((room, path) in paths) {
            val after = now.convert(room)
            // Whatever glows in the room glows with the room's own tiles.
            val moving = after.things.filter { it.kind == "heat_glow" }.flatMap { it.settings["glows_with"] as List<*> }.map { (it as RebirthThing).settings["effect_name"] as String } + ownGlows(room)
            for (layout in after.versions.values.mapNotNull { it["layout_file"] as? String }.distinct()) levels[layout]?.let { level -> moving.distinct().forEach { pictures.glow(layout, level, it) } }
            val own = tables.room(room)
            if (own == null || everything) {
                rooms[path] = whole(after)
                if (after.notCarried.isNotEmpty()) notCarried += "$path: ${after.notCarried.joinToString("; ")}"
            } else {
                val before = was.convert(room)
                val lost = (after.notCarried - before.notCarried).toMutableSet()
                differences(own, before, after, lost)?.let { rooms[path] = it }
                if (lost.isNotEmpty()) notCarried += "$path: ${lost.joinToString("; ")}"
            }
        }
        val written = rooms.values.joinToString("\n")
        rooms.keys.flatMapTo(sortedSetOf()) { path -> edited.parseRoomStatesWithData(paths.entries.first { it.value == path }.key).map { it.tileset } }
            .filter { tables.graphics(it) != null }.forEach(pictures::borrow)
        val files = linkedMapOf("mod.json" to buildJsonObject { put("id", id); put("name", name) }.toString().encodeToByteArray())
        for ((path, room) in rooms) files[path] = room.toString().encodeToByteArray()
        for ((path, block) in blocks) files[path] = block.toString().encodeToByteArray()
        for ((path, layout) in layouts) if ("\"$path\"" in written) files[path] = layout.toString().encodeToByteArray()
        files += pictures.files { "\"$it\"" in written }
        files += maps(notCarried)
        return Mod(files, rooms.keys.toList(), notCarried, pictures.carried.size)
    }

    /** The moving colours something of Rebirth's own room glows with. */
    private fun ownGlows(room: Int): List<String> {
        val things = tables.room(room)?.getValue("things")?.jsonObject ?: return emptyList()
        return things.values.mapNotNull { it.jsonObject["glows_with"]?.jsonArray }.flatten().map { things.getValue(it.jsonPrimitive.content).jsonObject.getValue("effect_name").jsonPrimitive.content }
    }

    private fun ((RomParser, Int, Int, RebirthLevel, Int) -> String).partially(rom: RomParser): (Int, Int, RebirthLevel, Int) -> String =
        { room, state, level, area -> this(rom, room, state, level, area) }

    /** The layout of a room's state: Rebirth's own where the level is the original's, and else one of the mod's. */
    private fun layout(rom: RomParser, room: Int, state: Int, level: RebirthLevel, area: Int): String {
        val own = tables.room(room)
        val original = if (own == null) null else base.parseRoomStatesWithData(room).getOrNull(state)
        val versions = own?.getValue("versions")?.jsonArray?.map { it.jsonArray[0].jsonPrimitive.content }
        val version = if (versions == null) null else if (state == rom.parseRoomStatesWithData(room).lastIndex) "otherwise" else versions.getOrNull(state)
        val (file, about) = own?.getValue("layouts")?.jsonObject?.entries
            ?.firstOrNull { (_, l) -> l.jsonObject.getValue("versions").jsonArray.any { it.jsonPrimitive.content == version } }?.let { it.key to it.value.jsonObject } ?: (null to null)
        val before = original?.let { base.decompressLZ2(it.levelDataPtr) }
        if (file != null && (rom === base || (before.contentEquals(level.data) && original?.tileset == level.tileset))) return file

        val set = requireNotNull(tables.graphics(level.tileset)) { "${names[room]} is drawn with the tileset ${level.tileset}, which no room of the original uses and Rebirth does not have." }
        val target = "rooms/$prefix/${names[room]}_${RebirthRoomConverter.sha1(level.data + level.tileset.toByte()).take(8)}.json"
        if (target in layouts) return target
        // Rebirth's own tile stays wherever the edit left the block as it was: some of its rooms have rock filled in.
        val kept = about?.getValue("own")?.jsonObject?.takeIf {
            about.getValue("level").jsonPrimitive.int == original?.levelDataPtr && original.tileset == level.tileset && before?.size == level.data.size
        }
        val was = if (kept != null) RebirthLevel(before!!, level.columns, level.rows, level.tileset, names.getValue(room)) else null
        val legend = linkedMapOf<JsonObject, Char>()
        fun letter(tile: JsonObject) = legend.getOrPut(tile) { FIRST_LETTER + legend.size }
        val unknown = sortedMapOf<String, Int>()
        val rows = List(level.rows) { y ->
            String(CharArray(level.columns) { x ->
                val at = y * level.columns + x
                val same = was != null && was.word(at) == level.word(at) && was.bts(at) == level.bts(at)
                val tile = (if (same) kept?.get(at.toString()) else null)?.let { tables.tiles[it.jsonPrimitive.int].jsonObject } ?: tile(level.tileset, level.word(at), level.bts(at), area)
                if (tile == null) unknown.merge("type ${(level.word(at) shr 12).toString(16)} with BTS ${level.bts(at).toString(16)}", 1, Int::plus)
                letter(tile ?: JsonObject(emptyMap()))
            })
        }
        require(unknown.isEmpty()) { "${names[room]} has blocks no room of the original has, which Rebirth has nothing for: ${unknown.entries.joinToString { "${it.key} (${it.value} of them)" }}." }
        // What the room's terrain becomes in play, as the way that opens for the animals, is what it is in the original.
        val patches = about?.getValue("patches")?.jsonObject.orEmpty().filterValues { it.jsonObject.getValue("row").jsonPrimitive.int < level.rows }.mapValues { (_, patch) ->
            JsonObject(patch.jsonObject + ("rows" to JsonArray(patch.jsonObject.getValue("rows").jsonArray.map { row ->
                JsonPrimitive(row.jsonArray.joinToString("") { letter(tables.tiles[it.jsonPrimitive.int].jsonObject).toString() })
            })))
        }
        check(legend.values.none { it.isSurrogate() }) { "${names[room]} has more different tiles than there are letters for." }
        levels[target] = level
        layouts[target] = buildJsonObject {
            put("tile_size", 16)
            put("graphics", set.getValue("graphics"))
            set["backdrop"]?.takeIf { it !is JsonNull }?.let { put("backdrop", it) }
            putJsonObject("tiles") { legend.forEach { (tile, letter) -> put(letter.toString(), tile) } }
            putJsonArray("rows") { rows.forEach { add(it) } }
            if (patches.isNotEmpty()) put("patches", JsonObject(patches))
        }
        return target
    }

    /** The tile of a block: the original's own where a room of it has the same block, and else its rule with its picture; null where there is no rule. */
    private fun tile(tileset: Int, word: Int, bts: Int, area: Int): JsonObject? {
        tables.table("whole")["$tileset:$word:$bts:$area"]?.let { return tables.tiles[it.jsonPrimitive.int].jsonObject }
        val rules = tables.table("rules")
        val type = word shr 12
        // What a block does by its BTS is the area's own only from 0x80 on; below, a block of another area's rooms is the same.
        val rule = rules["$type:$bts:$area"] ?: (0..7).firstNotNullOfOrNull { other -> rules["$type:$bts:$other"]?.takeIf { bts < 0x80 || type == 1 } }
            ?: rules["$type:0:$area"]?.takeIf { type in PLAIN } ?: return AIR[type]?.let { solid -> tile(tileset, (solid shl 12) or (word and 0xFFF), bts, area) }?.let(::asAir)
        val shown = tables.text("pictures", "$tileset:${word and 0xFFF}")
            ?: tables.text("stands", (word and 0xFFF).toString())?.let { stand ->
                val parts = stand.removeSuffix(".png").split('_')
                pictures.picture(tileset, parts[0].toInt() or (if ("h" in parts) 0x400 else 0) or if ("v" in parts) 0x800 else 0)
            } ?: pictures.picture(tileset, word)
        val data = tables.tiles[rule.jsonPrimitive.int].jsonObject
        // What the block shows as it breaks, or for what it is, is of the set the room is drawn with.
        data["block"]?.let { block -> tables.table("block_tiles")[block.jsonPrimitive.content]?.jsonArray?.forEach { pictures.picture(if (tileset == RebirthTables.RED_CRATERIA) 0 else tileset, it.jsonPrimitive.int) } }
        return if (shown.isEmpty()) data else JsonObject(data + ("picture" to JsonPrimitive(shown)))
    }

    /** A block that breaks as [solid] does and stops nothing. */
    private fun asAir(solid: JsonObject): JsonObject? {
        val block = solid["block"]?.jsonPrimitive?.content ?: return null
        val air = "blocks/${prefix}_${block.substringAfterLast('/').replace("_block_", "_air_")}"
        blocks[air] = buildJsonObject { put("made_from", block); put("solid", false); put("held_by_room_object", JsonNull) }
        return JsonObject(solid + ("block" to JsonPrimitive(air)))
    }

    private fun whole(room: RebirthRoom): JsonObject {
        val taken = hashSetOf<String>()
        val named = IdentityHashMap<RebirthThing, String>()
        for (thing in room.things) named[thing] = unique(thing.name, taken)
        fun name(thing: RebirthThing) = named.getValue(thing)
        return JsonObject(room.settings.mapValues { json(it.value, ::name) } + mapOf(
            "versions" to json(room.versions, ::name), "things" to JsonObject(room.things.associate { name(it) to json(it.settings, ::name) })))
    }

    private fun unique(name: String, taken: MutableSet<String>): String {
        if (taken.add(name)) return name
        var number = 2
        while (!taken.add("$name$number")) number++
        return "$name$number"
    }

    /** What is given of Rebirth's [own] room to make what was [before] the edits what is [after] them; null where nothing is. */
    private fun differences(own: JsonObject, before: RebirthRoom, after: RebirthRoom, lost: MutableSet<String>): JsonObject? {
        val things = own.getValue("things").jsonObject
        val taken = things.keys.toMutableSet()
        val named = IdentityHashMap<RebirthThing, String>()
        fun name(thing: RebirthThing) = named[thing] ?: thing.name
        // Each thing of the original's has the name of Rebirth's thing of its kind in its place.
        val free = things.keys.toMutableSet()
        for (thing in before.things) {
            val at = thing.at?.let { json(it, ::name) } ?: RebirthRoomConverter.ORIGIN
            fun isOne(key: String): Boolean {
                val one = things.getValue(key).jsonObject
                return (one["kind"] ?: one["definition"])?.jsonPrimitive?.content == thing.kind && (one["at"] ?: RebirthRoomConverter.ORIGIN) == at
            }
            val key = if (thing.name in free && isOne(thing.name)) thing.name else free.firstOrNull(::isOne)
            if (key != null) { named[thing] = key; free -= key }
        }
        val left = after.things.toMutableList()
        val pairs = mutableListOf<Pair<RebirthThing, RebirthThing>>()
        val gone = before.things.toMutableList()
        fun pair(isOne: (RebirthThing, RebirthThing) -> Boolean) {
            for (thing in gone.toList()) left.firstOrNull { isOne(thing, it) }?.let { pairs += thing to it; gone -= thing; left -= it }
        }
        fun plainly(thing: RebirthThing) = thing.name + json(thing.settings) { it.name + it.at }
        pair { a, b -> plainly(a) == plainly(b) }
        pair { a, b -> a.kind == b.kind && a.at == b.at && a.kind != "trigger" }
        pair { a, b -> a.kind == b.kind && a.kind !in setOf("door", "trigger", "camera_zone", "entry_point") && "door_cap" !in a.kind }
        for ((a, b) in pairs) named[a]?.let { named[b] = it }
        for (thing in left) named[thing] = unique(thing.name, taken)

        val changed = linkedMapOf<String, JsonElement>()
        val anew = linkedMapOf<String, JsonObject>()
        for (thing in gone) if (named[thing] != null) changed[named.getValue(thing)] = JsonNull else lost += "the end of ${thing.name}, which Rebirth has otherwise"
        for ((a, b) in pairs) {
            // What a thing is remembered by stays with it wherever it is moved to.
            val (x, y) = listOf(a, b).map { one -> json(one.settings - setOf("remembered_as", "resumes_at") - if (one.kind == "objects/item_shell.json") setOf("present_when") else emptySet(), ::name).jsonObject }
            val set = (x.keys + y.keys).filter { x[it] != y[it] }
            if (set.isEmpty()) continue
            if (named[a] == null) { lost += "a change to ${a.name}, which Rebirth has otherwise"; continue }
            val key = named.getValue(a)
            val has = things.getValue(key).jsonObject
            val given = over(has, set.associateWith { y[it] })
            if (given == null) anew[key] = JsonObject((has - set) + y.filterKeys { it in set }) else if (given.isNotEmpty()) changed[key] = given
        }
        for (thing in left) changed[name(thing)] = json(thing.settings, ::name)
        // A thing that cannot be made what it is by values laid over it is taken away and stands under another name, by which all that tell it know it.
        for ((key, settings) in anew) {
            val other = unique(key, taken)
            fun told(value: JsonElement): JsonElement = when (value) {
                is JsonArray -> JsonArray(value.map(::told))
                is JsonPrimitive -> if (value.isString && value.content == key) JsonPrimitive(other) else value
                else -> value
            }
            for ((teller, it) in things) if (changed[teller] != JsonNull && teller != key) {
                val now = JsonObject(it.jsonObject + (changed[teller] as? JsonObject).orEmpty())
                val names = now.filter { (setting, value) -> setting in NAMING && told(value) != value }.mapValues { told(it.value) }
                if (names.isNotEmpty()) changed[teller] = JsonObject((changed[teller] as? JsonObject).orEmpty() + names)
            }
            for ((teller, it) in changed.toList()) if (teller !in things && it is JsonObject) changed[teller] = JsonObject(it.mapValues { (setting, value) -> if (setting in NAMING) told(value) else value })
            changed[key] = JsonNull
            changed[other] = settings
        }
        // What tells a thing that is there no more tells it no more, and one that was there for it alone goes with it.
        do {
            val gone = changed.filterValues { it == JsonNull }.keys
            var more = false
            for ((teller, it) in things) if (changed[teller] != JsonNull) for ((setting, value) in it.jsonObject + (changed[teller] as? JsonObject).orEmpty()) {
                if (setting !in NAMING) continue
                val left = if (value is JsonArray) JsonArray(value.filter { it.jsonPrimitive.contentOrNull !in gone }) else value
                if (value is JsonArray && left != value && left.jsonArray.isNotEmpty()) changed[teller] = JsonObject((changed[teller] as? JsonObject).orEmpty() + (setting to left))
                else if ((value is JsonArray && left != value) || (value is JsonPrimitive && value.isString && value.content in gone)) { changed[teller] = JsonNull; more = true }
            }
        } while (more)

        val order = own.getValue("versions").jsonArray.map { it.jsonArray[0].jsonPrimitive.content }
        val versions = linkedMapOf<String, JsonElement>()
        if (before.versions.values.map { it["when"] } != after.versions.values.map { it["when"] }) {
            // The first version whose condition holds is the one in force, so where the states are others, all are given anew in their order.
            for (version in order) versions[version] = JsonNull
            for ((key, now) in after.versions) {
                val same = before.versions.entries.firstOrNull { it.value["when"] == now["when"] }
                val given = if (same == null) null else own.getValue("versions").jsonArray[if (same.key == "otherwise") order.lastIndex else order.indexOf(versionOf(order, same.key))].jsonArray[1].jsonObject
                val changes = now.filter { same == null || same.value[it.key] != it.value }.mapValues { json(it.value, ::name) }
                versions["${prefix}_$key"] = JsonObject((given.orEmpty() - if ("music" in changes) MUSIC else emptySet()) + changes)
            }
        } else for ((key, was) in before.versions) {
            val now = after.versions.getValue(key)
            val set = (was.keys + now.keys).filter { was[it] != now[it] }.associateWith { setting -> now[setting]?.let { json(it, ::name) } }
            val version = versionOf(order, key) ?: continue
            val has = own.getValue("versions").jsonArray[order.indexOf(version)].jsonArray[1].jsonObject
            val given = checkNotNull(over(has, set)) { "A version of a room is without a setting that has no value to be without it by: ${set.keys}." }
            if (given.isNotEmpty()) versions[version] = given
        }
        val settings = (before.settings.keys + after.settings.keys).filter { before.settings[it] != after.settings[it] }.associateWith { setting -> after.settings[setting]?.let { json(it, ::name) } ?: DEFAULTS.getValue(setting) }
        val all = settings + (if (versions.isEmpty()) emptyMap() else mapOf("versions" to JsonObject(versions))) + if (changed.isEmpty()) emptyMap() else mapOf("things" to JsonObject(changed))
        return if (all.isEmpty()) null else JsonObject(all)
    }

    /**
     * What is given over [own] to have each of [settings] as it is there, where none is one it is to be without; null where no values can: the
     * game lays a mod's values over its own as deep as they go, and takes none away.
     */
    private fun over(own: JsonObject, settings: Map<String, JsonElement?>): JsonObject? = JsonObject(buildMap {
        for ((setting, value) in settings) {
            val has = own[setting]
            when {
                value == has -> Unit
                setting in CONDITIONS -> if (has == null) put(setting, checkNotNull(value)) else put(setting, instead(has.jsonObject, value?.jsonObject ?: Conditions.of("all", emptyList())) ?: return null)
                value == null -> put(setting, DEFAULTS[setting] ?: return null)
                else -> put(setting, value)
            }
        }
    })

    /** The condition that asks what [now] does, laid over [was]: a condition is one question, so it is asked within the one that is there. */
    private fun instead(was: JsonObject, now: JsonObject): JsonObject? = when (val question = was.keys.single()) {
        now.keys.single() -> now
        "any", "all" -> Conditions.of(question, listOf(now))
        "none" -> Conditions.of("none", listOf(Conditions.of("none", listOf(now))))
        else -> null
    }

    /** The name Rebirth has for one of the original's states. */
    private fun versionOf(order: List<String>, state: String) = if (state == "otherwise") state else order.getOrNull(state.removePrefix("state_").toInt() - 1)

    /** The cells of each area's map, where the project drew it otherwise. */
    private fun maps(notCarried: MutableList<String>): Map<String, ByteArray> = buildMap {
        for ((number, area) in RebirthRoomConverter.AREAS.take(7).withIndex()) {
            val (was, now) = base.readMinimapTiles(number) to edited.readMinimapTiles(number)
            if (was == now) continue
            val own = tables.table("maps").getValue(area).jsonObject
            val known = own.getValue("tiles").jsonArray.mapTo(hashSetOf()) { it.jsonPrimitive.content }
            val cells = own.getValue("cells").jsonArray.associateByTo(linkedMapOf()) { it.jsonObject.getValue("column").jsonPrimitive.int to it.jsonObject.getValue("row").jsonPrimitive.int }
            val missing = sortedSetOf<String>()
            for (y in 0 until 31) for (x in 0 until 64) {
                val word = now.getTile(x, y)
                if (word == was.getTile(x, y)) continue
                val shows = "tile_%02x".format(word and 0x3FF) + (if (word and 0x4000 != 0) "_across" else "") + if (word and 0x8000 != 0) "_down" else ""
                if (word and 0x3FF == BLANK) cells -= x to y + 1
                else if (shows in known) cells[x to y + 1] = buildJsonObject { put("column", x); put("row", y + 1); put("shows", shows) }
                else missing += shows
            }
            if (missing.isNotEmpty()) notCarried += "the map of $area: ${missing.size} of its tiles, which Rebirth's map of the area has no picture of"
            put("areas/$area.json", buildJsonObject { put("cells", JsonArray(cells.values.toList())) }.toString().encodeToByteArray())
        }
    }

    companion object {
        private const val FIRST_LETTER = 'À'

        private val CONDITIONS = setOf("present_when", "held_shut_by")

        /** The settings that name another thing of the room. */
        private val NAMING = setOf("target", "leader", "tells", "tells_when_opened", "glows_with", "liquid", "darkens", "listed_after", "listed_second_after",
            "listed_after_wing", "mother", "victim", "told_when_grown", "told_when_gone", "told_of_room", "hidden_in_fight", "arena_view", "told_when_locked",
            "told_when_escape_begins", "told_when_away", "told_when_wall_falls", "gunship", "crocomire", "floor", "statue")

        /** What a setting is where a thing does not give it. */
        private val DEFAULTS = Json.parseToJsonElement("""{"at": [0, 0], "size": [16, 64], "travel": "right", "samus_step": 0.78125, "keeps_music": false, "music": "",
            "music_set": "", "scroll_share": [1, 1], "opens_to": "open", "view_at": [0, 0], "always_active": false, "respawns_when_killed": false, "look": "", "drifts": false,
            "tide_reach": 0, "low_surface": 0, "high_surface": 0, "move_speed": 0, "move_delay": 0, "sets_off_at_once": false, "starts_raised": false,
            "closes_behind_entry": "", "turns_only_in_view": false, "view_above_otherwise": 112, "status_updates": {}}""").jsonObject

        private val MUSIC = setOf("music", "music_set", "keeps_music", "music_is_theme")

        /** The map's tile that shows nothing. */
        private const val BLANK = 0x1F

        /** Air and rock, whose BTS does nothing. */
        private val PLAIN = setOf(0x0, 0x8)

        /** The kinds of air that break, by a shot and by a bomb, each with the block that breaks so. */
        private val AIR = mapOf(0x4 to 0xC, 0x7 to 0xF)

        fun zip(files: Map<String, ByteArray>): ByteArray = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { zip -> for ((path, bytes) in files) { zip.putNextEntry(ZipEntry(path)); zip.write(bytes); zip.closeEntry() } }
        }.toByteArray()

        fun write(files: Map<String, ByteArray>, folder: File) {
            require(!folder.exists()) { "$folder is there already." }
            for ((path, bytes) in files) File(folder, path).apply { parentFile.mkdirs() }.writeBytes(bytes)
        }
    }
}
