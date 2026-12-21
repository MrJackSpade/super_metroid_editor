package com.supermetroid.editor.rebirth

import com.supermetroid.editor.rom.RomParser
import com.supermetroid.editor.rom.TileGraphics
import kotlinx.serialization.json.*
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO

/**
 * The pictures of an edited ROM's tiles, by the names Rebirth asks for them by.
 *
 * A tile Rebirth has is its own picture. One it has only in another mirroring, or only as part of other pictures of its own, is laid
 * from those. One the project drew, and one Rebirth has nothing of, is a picture of the mod's.
 */
internal class RebirthPictures(private val base: RomParser, private val edited: RomParser, private val tables: RebirthTables, private val prefix: String) {
    private val sheets = hashMapOf<Pair<Boolean, Int>, TileGraphics?>()
    private val drawn = linkedMapOf<String, ByteArray>()
    private val laid = linkedMapOf<String, JsonObject>()

    /** The tiles of the original the mod carries as pictures, since Rebirth has nothing of them. */
    val carried = sortedSetOf<String>()

    private fun sheet(isEdited: Boolean, tileset: Int) = sheets.getOrPut(isEdited to tileset) {
        TileGraphics(if (isEdited) edited else base).takeIf { it.loadTileset(tileset) }
    }

    private fun graphics(tileset: Int) = tables.graphics(tileset)?.getValue("graphics")?.jsonPrimitive?.content

    /** Gives every tile whose drawing was edited its new picture, in every room that shows it. */
    fun replaceEdited() {
        for (tileset in 0 until TileGraphics.NUM_TILESETS) {
            if (tileset in TileGraphics.MODE7_CERES_TILESETS || graphics(tileset) == null) continue
            for (tile in 0 until TileGraphics.METATILE_COUNT) if (isEdited(tileset, tile)) for (flips in 0..3) {
                val name = name(tileset, tile, flips)
                if (name in tables.held) draw(tileset, tile, flips, name)
            }
        }
    }

    private fun isEdited(tileset: Int, tile: Int): Boolean {
        val (was, now) = sheet(false, tileset) to sheet(true, tileset)
        return !(was?.renderMetatile(tile) contentEquals now?.renderMetatile(tile)) || priorities(false, tileset, tile) != priorities(true, tileset, tile)
    }

    private fun priorities(isEdited: Boolean, tileset: Int, tile: Int) =
        sheet(isEdited, tileset)?.getMetatileWords(tile)?.map { it and 0x2000 != 0 } ?: List(4) { false }

    private fun name(tileset: Int, tile: Int, flips: Int) =
        "tiles/${if (tileset == RebirthTables.RED_CRATERIA) "red_crateria" else graphics(tileset)}/$tile${if (flips and 1 != 0) "_h" else ""}${if (flips and 2 != 0) "_v" else ""}.png"

    /** The picture of a block of a tileset, by the block's word; empty for a block that shows nothing. */
    fun picture(tileset: Int, word: Int): String {
        val (tile, flips) = (word and 0x3FF) to (word shr 10 and 3)
        val name = name(tileset, tile, flips)
        val pixels = sheet(true, tileset)?.renderMetatile(tile)
        if (pixels == null || pixels.all { it ushr 24 == 0 }) return ""
        if (name in tables.held || name in drawn || name in laid) return name
        if (isEdited(tileset, tile)) { draw(tileset, tile, flips, name); return name }
        val turned = (0..3).firstOrNull { name(tileset, tile, it) in tables.held }
        val pieces = if (turned != null) listOf(Piece(name(tileset, tile, turned), 0, 0, 16, 0, 0, turned))
            else tables.table("pieces")["$tileset:$tile"]?.jsonArray?.map { Piece(it.jsonArray) }
        if (pieces == null) { draw(tileset, tile, flips, name); carried += name.removePrefix("tiles/"); return name }
        val quarters = pieces.flatMap { it.quarters() }.map { it.flipped(flips) }
        laid[name] = picture(quarters)
        val front = priorities(true, tileset, tile)
        val shown = (0..3).filter { front[flippedQuarter(it, flips)] }
        quarters.filter { it.toY / 8 * 2 + it.toX / 8 in shown }.takeIf { it.isNotEmpty() }?.let { laid[name.removeSuffix(".png") + ".front.png"] = picture(it) }
        return name
    }

    /** Which quarter of a tile shows in the place of [quarter] once the tile is flipped. */
    private fun flippedQuarter(quarter: Int, flips: Int) = quarter xor (flips and 1) xor (flips and 2)

    private class Piece(val picture: String, val x: Int, val y: Int, val size: Int, val toX: Int, val toY: Int, val turn: Int) {
        constructor(row: JsonArray) : this(row[0].jsonPrimitive.content, row[1].jsonPrimitive.int, row[2].jsonPrimitive.int, row[3].jsonPrimitive.int,
            row[4].jsonPrimitive.int, row[5].jsonPrimitive.int, row[6].jsonPrimitive.int)

        fun quarters() = if (size == 8) listOf(this) else (0..3).map { quarter ->
            val (across, down) = (quarter and 1) * 8 to (quarter shr 1) * 8
            Piece(picture, x + if (turn and 1 != 0) 8 - across else across, y + if (turn and 2 != 0) 8 - down else down, 8, toX + across, toY + down, turn)
        }

        fun flipped(flips: Int) = Piece(picture, x, y, size, if (flips and 1 != 0) 8 - toX else toX, if (flips and 2 != 0) 8 - toY else toY, turn xor flips)
    }

    private fun picture(quarters: List<Piece>) = buildJsonObject {
        putJsonArray("size") { add(16); add(16) }
        putJsonArray("parts") {
            for (piece in quarters) addJsonObject {
                put("picture", piece.picture)
                putJsonArray("from") { add(piece.x); add(piece.y); add(8); add(8) }
                put("x", piece.toX)
                put("y", piece.toY)
                if (piece.turn != 0) put("turn", piece.turn)
            }
        }
    }

    private fun draw(tileset: Int, tile: Int, flips: Int, name: String) {
        val sheet = requireNotNull(sheet(true, tileset)) { "The tileset $tileset cannot be read." }
        val pixels = requireNotNull(sheet.renderMetatile(tile)) { "The tile $tile of the tileset $tileset cannot be read." }
        fun shown(from: IntArray) = IntArray(256) { from[(if (flips and 2 != 0) 15 - it / 16 else it / 16) * 16 + if (flips and 1 != 0) 15 - it % 16 else it % 16] }
        drawn[name] = png(shown(pixels), 16, 16)
        val front = priorities(true, tileset, tile)
        if (front.any { it } || priorities(false, tileset, tile).any { it })
            drawn[name.removeSuffix(".png") + ".front.png"] = png(shown(IntArray(256) { if (front[it / 128 * 2 + it % 16 / 8]) pixels[it] else 0 }), 16, 16)
    }

    /** What of a layout glows with one moving colour, behind what stands in the room and in front of it. */
    fun glow(layout: String, level: RebirthLevel, effect: String) {
        val glowing = tables.table("glows")[graphics(level.tileset)]?.jsonObject?.get(effect)?.jsonArray?.mapTo(hashSetOf()) { it.jsonPrimitive.int }.orEmpty()
        val (width, height) = level.columns * 16 to level.rows * 16
        val (behind, front) = IntArray(width * height) to IntArray(width * height)
        val sheet = requireNotNull(sheet(true, level.tileset))
        val tiles = hashMapOf<Int, Pair<IntArray, List<Boolean>>>()
        for (index in 0 until level.columns * level.rows) {
            val word = level.word(index)
            val (glows, lies) = tiles.getOrPut(word and 0x3FF) {
                val pixels = sheet.renderMetatile(word and 0x3FF) ?: IntArray(256)
                IntArray(256) { if (sheet.palettePlace(word and 0x3FF, it % 16, it / 16) in glowing) pixels[it] else 0 } to priorities(true, level.tileset, word and 0x3FF)
            }
            if (glows.all { it == 0 }) continue
            for (at in 0 until 256) {
                val (x, y) = (if (word and 0x400 != 0) 15 - at % 16 else at % 16) to if (word and 0x800 != 0) 15 - at / 16 else at / 16
                val to = (index / level.columns * 16 + at / 16) * width + index % level.columns * 16 + at % 16
                (if (lies[y / 8 * 2 + x / 8]) front else behind)[to] = glows[y * 16 + x]
            }
        }
        drawn["${layout.removeSuffix(".json")}.$effect.glow.png"] = png(behind, width, height)
        drawn["${layout.removeSuffix(".json")}.$effect.glow_front.png"] = png(front, width, height)
    }

    /** The place in the set's palettes of the colour a tile shows at a pixel; -1 where it shows none. */
    private fun TileGraphics.palettePlace(tile: Int, x: Int, y: Int): Int {
        val index = readMetatilePixel(tile, x, y)
        return if (index <= 0) -1 else getMetatilePixelPaletteRow(tile, x, y) * 16 + index
    }

    private val backdrops = hashMapOf<String, ByteArray>()

    /** A room's own background, drawn whole; null where it shows nothing. The mod holds it once a room it writes names it ([files]). */
    fun backdrop(rom: RomParser, state: RomParser.StateData, level: RebirthLevel, name: String): String? {
        val sheet = sheet(rom === edited, state.tileset) ?: return null
        val (pixels, width, height) = if (state.bgDataPtr != 0) {
            val map = rom.readBgTilemapLayout(state.bgDataPtr) ?: return null
            sheet.renderBgTilemap(map.words, map.widthTiles) ?: return null
        } else {
            val blocks = level.background ?: return null
            val (width, height) = level.columns * 16 to level.rows * 16
            val pixels = IntArray(width * height)
            for (index in 0 until level.columns * level.rows) {
                val word = (blocks[index * 2].toInt() and 0xFF) or ((blocks[index * 2 + 1].toInt() and 0xFF) shl 8)
                val tile = sheet.renderMetatile(word and 0x3FF) ?: continue
                for (at in 0 until 256) {
                    val from = (if (word and 0x800 != 0) 15 - at / 16 else at / 16) * 16 + if (word and 0x400 != 0) 15 - at % 16 else at % 16
                    pixels[(index / level.columns * 16 + at / 16) * width + index % level.columns * 16 + at % 16] = tile[from]
                }
            }
            Triple(pixels, width, height)
        }
        if (pixels.all { it ushr 24 == 0 }) return null
        val bytes = png(pixels, width, height)
        return "${name}_${RebirthRoomConverter.sha1(bytes).take(8)}.png".also { backdrops[it] = bytes }
    }

    /** Gives a set of graphics what of doors, items, stations, liquids and weather it lacks, as another set has it. */
    fun borrow(tileset: Int) {
        for ((name, from) in tables.table("borrowed").getValue(requireNotNull(graphics(tileset))).jsonObject) laid[name] = buildJsonObject {
            val (picture, width, height) = from.jsonArray
            putJsonArray("size") { add(width); add(height) }
            putJsonArray("parts") { addJsonObject { put("picture", picture); put("x", 0); put("y", 0) } }
        }
    }

    /** The mod's files of pictures, with the backdrops among [named]. */
    fun files(named: (String) -> Boolean): Map<String, ByteArray> = buildMap {
        putAll(drawn)
        putAll(backdrops.filterKeys(named))
        if (laid.isNotEmpty()) put("pictures.json", buildJsonObject { put("pictures", JsonObject(laid)) }.toString().encodeToByteArray())
    }

    private fun png(pixels: IntArray, width: Int, height: Int): ByteArray {
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
        image.setRGB(0, 0, width, height, pixels, 0, width)
        return ByteArrayOutputStream().also { check(ImageIO.write(image, "png", it)) { "No writer of PNG pictures is there." } }.toByteArray()
    }
}
