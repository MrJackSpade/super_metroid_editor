package com.supermetroid.editor.rebirth

import com.supermetroid.editor.rom.RomParser
import kotlinx.serialization.json.*
import java.io.File

/**
 * Writes what an edited ROM changes of the original's rooms as a mod of Super Metroid: Rebirth.
 *
 * It carries a room's terrain. What else of a room was edited is named in [Report.notCarried]; a block Rebirth has
 * nothing for is an error naming it.
 */
class RebirthModExporter(private val base: RomParser, private val edited: RomParser) {
    class Report(val rooms: List<String>, val notCarried: List<String>)

    private val tables = Json.parseToJsonElement(
        requireNotNull(javaClass.getResourceAsStream("/rebirth/tables.json")) { "The Rebirth tables are missing." }
            .use { it.readBytes().decodeToString() }).jsonObject
    private val tiles = tables.getValue("tiles").jsonArray
    private val whole = tables.getValue("whole").jsonObject
    private val rules = tables.getValue("rules").jsonObject
    private val pictures = tables.getValue("pictures").jsonObject
    private val held = tables.getValue("held").jsonArray.mapTo(hashSetOf()) { it.jsonPrimitive.content }

    /** Writes the mod [id] into [folder], of the rooms named by [only] (hex IDs), or every room whose terrain was edited. */
    fun export(folder: File, id: String, name: String, only: Set<String>): Report {
        val known = tables.getValue("rooms").jsonObject
        val unknown = only - known.keys
        require(unknown.isEmpty()) { "Rebirth has no room ${unknown.joinToString()}." }
        val files = linkedMapOf<String, JsonObject>()
        val rooms = mutableListOf<String>()
        val notCarried = mutableListOf<String>()
        for ((key, entry) in known) {
            if (only.isNotEmpty() && key !in only) continue
            val roomId = key.toInt(16)
            val path = entry.jsonObject.getValue("room").jsonPrimitive.content
            val before = base.parseRoomStatesWithData(roomId)
            val after = edited.parseRoomStatesWithData(roomId)
            val differs = differences(roomId, before, after)
            val versions = linkedMapOf<String, JsonElement>()
            var newest: String? = null
            for ((file, about) in entry.jsonObject.getValue("layouts").jsonObject) {
                val layout = about.jsonObject
                val tileset = layout.getValue("tileset").jsonPrimitive.int
                val at = before.indexOfFirst { it.levelDataPtr == layout.getValue("level").jsonPrimitive.int && it.tileset == tileset }
                check(at >= 0) { "The base ROM's $path has no state with the level Rebirth's layout $file was made of." }
                val now = requireNotNull(after.getOrNull(at)) { "$path has fewer states than the original." }
                val level = edited.decompressLZ2(now.levelDataPtr)
                val original = base.decompressLZ2(before[at].levelDataPtr)
                if (level.contentEquals(original) && now.tileset == tileset) continue
                require(now.tileset == tileset) { "$path is drawn with another tileset, which the export does not carry." }
                val header = requireNotNull(edited.readRoomHeader(roomId))
                val target = "rooms/$id/${file.removePrefix("rooms/")}"
                files[target] = layout(path, level, original, header.width * 16, header.height * 16, header.area, layout)
                layout.getValue("versions").jsonArray.forEach {
                    versions[it.jsonPrimitive.content] = buildJsonObject { put("layout_file", target) }
                }
                newest = target
            }
            if (newest != null) {
                files[path] = buildJsonObject {
                    put("versions", JsonObject(versions))
                    putJsonObject("things") { putJsonObject("Terrain") { put("layout_file", newest) } }
                }
                rooms += path
            }
            if (differs.isNotEmpty()) notCarried += "$path: ${differs.joinToString()}"
        }
        require(rooms.isNotEmpty()) { "No room's terrain differs from the original's." }
        files["mod.json"] = buildJsonObject { put("id", id); put("name", name) }
        for ((file, data) in files) File(folder, file).apply { parentFile.mkdirs() }.writeText(data.toString())
        return Report(rooms, notCarried)
    }

    /** What of the room, beside its terrain, differs from the original's. */
    private fun differences(roomId: Int, before: List<RomParser.StateData>, after: List<RomParser.StateData>): List<String> {
        val a = requireNotNull(base.readRoomHeader(roomId))
        val b = requireNotNull(edited.readRoomHeader(roomId)) { "The edited ROM has no room ${roomId.toString(16)}." }
        val found = mutableListOf<String>()
        if (listOf(a.area, a.mapX, a.mapY, a.width, a.height) != listOf(b.area, b.mapX, b.mapY, b.width, b.height)) found += "its size or place on the map"
        if (base.parseDoorList(a.doorOut) != edited.parseDoorList(b.doorOut)) found += "its doors"
        if (before.size != after.size) found += "its states"
        val pairs = before.zip(after)
        if (pairs.any { (x, y) -> base.parsePlmSet(x.plmSetPtr) != edited.parsePlmSet(y.plmSetPtr) }) found += "its objects"
        if (pairs.any { (x, y) -> base.parseEnemyPopulation(x.enemySetPtr) != edited.parseEnemyPopulation(y.enemySetPtr) }) found += "its enemies"
        if (pairs.any { (x, y) -> base.parseFxEntries(x.fxPtr) != edited.parseFxEntries(y.fxPtr) }) found += "its effects"
        if (pairs.any { (x, y) -> x.musicData != y.musicData || x.musicTrack != y.musicTrack }) found += "its music"
        return found
    }

    private fun layout(path: String, level: ByteArray, original: ByteArray, columns: Int, rows: Int, area: Int, about: JsonObject): JsonObject {
        fun at(index: Int) = level[index].toInt() and 0xFF
        val blocks = columns * rows
        val words = at(0) or (at(1) shl 8)
        require(words == blocks * 2 && level.size >= 2 + blocks * 3) { "$path's level is not the size its header gives." }
        val tileset = about.getValue("tileset").jsonPrimitive.int
        // Rebirth's own tile stays wherever the edit left the block as it was: some of its rooms have rock filled in.
        val own = about.getValue("own").jsonObject.takeIf { original.size == level.size }
        fun untouched(index: Int) = listOf(2 + index * 2, 3 + index * 2, 2 + words + index).all { level[it] == original[it] }
        val legend = linkedMapOf<JsonObject, Char>()
        val missing = sortedMapOf<String, Int>()
        val lines = List(rows) { row ->
            buildString {
                for (column in 0 until columns) {
                    val index = row * columns + column
                    val kept = own?.get(index.toString())?.takeIf { untouched(index) }
                    val tile = if (kept != null) Tile.Of(tiles[kept.jsonPrimitive.int].jsonObject) else tile(tileset, about.getValue("graphics").jsonPrimitive.content,
                        at(2 + index * 2) or (at(3 + index * 2) shl 8), at(2 + words + index), area)
                    if (tile is Tile.Missing) { missing.merge(tile.what, 1, Int::plus); continue }
                    append(legend.getOrPut((tile as Tile.Of).data) { FIRST_LETTER + legend.size })
                }
            }
        }
        require(missing.isEmpty()) { "Rebirth has nothing for these blocks of $path: ${missing.entries.joinToString { "${it.key} (${it.value})" }}." }
        // What the room's terrain becomes in play, as its way opening for the animals, is what it is in the original.
        val patches = about.getValue("patches").jsonObject.mapValues { (_, patch) ->
            JsonObject(patch.jsonObject + ("rows" to JsonArray(patch.jsonObject.getValue("rows").jsonArray.map { row ->
                JsonPrimitive(row.jsonArray.joinToString("") {
                    legend.getOrPut(tiles[it.jsonPrimitive.int].jsonObject) { FIRST_LETTER + legend.size }.toString()
                })
            })))
        }
        check(legend.values.none { it.isSurrogate() }) { "$path has more different tiles than there are letters for." }
        return buildJsonObject {
            put("tile_size", 16)
            put("graphics", about.getValue("graphics"))
            about["backdrop"]?.takeIf { it !is JsonNull }?.let { put("backdrop", it) }
            putJsonObject("tiles") { legend.forEach { (tile, letter) -> put(letter.toString(), tile) } }
            putJsonArray("rows") { lines.forEach { add(it) } }
            if (patches.isNotEmpty()) put("patches", JsonObject(patches))
        }
    }

    private sealed interface Tile {
        class Of(val data: JsonObject) : Tile
        class Missing(val what: String) : Tile
    }

    /** The tile of a block: the original's own where a room of it has the same block, and else its rule with its picture. */
    private fun tile(tileset: Int, graphics: String, word: Int, bts: Int, area: Int): Tile {
        whole["$tileset:$word:$bts:$area"]?.let { return Tile.Of(tiles[it.jsonPrimitive.int].jsonObject) }
        val rule = rules["${word ushr 12}:$bts:$area"]
            ?: return Tile.Missing("block type ${(word ushr 12).toString(16)} with BTS ${bts.toString(16)}")
        val own = "tiles/$graphics/${word and 0x3FF}${if (word and 0x400 != 0) "_h" else ""}${if (word and 0x800 != 0) "_v" else ""}.png"
        val picture = pictures["$tileset:${word and 0xFFF}"]?.jsonPrimitive?.content ?: own.takeIf { it in held }
            ?: return Tile.Missing("picture $own")
        val data = tiles[rule.jsonPrimitive.int].jsonObject
        return Tile.Of(if (picture.isEmpty()) data else JsonObject(data + ("picture" to JsonPrimitive(picture))))
    }

    private companion object {
        const val FIRST_LETTER = 'À'
    }
}
