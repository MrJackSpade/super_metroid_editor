package com.supermetroid.editor.rebirth

import com.supermetroid.editor.rom.RomParser

/** A room's scrolling: a camera zone for each screen something changes, and the triggers that change them. */
internal class RebirthCamera(private val rom: RomParser, private val width: Int, private val screens: List<Int>, private val scroll: (Int) -> Int) {
    private class Change(val at: List<Int>?, val size: List<Int>?, val entry: String?, val sets: List<Pair<Int, Int>>)

    fun things(plms: List<RomParser.PlmEntry>, arrivals: List<Pair<String, Int>>, unknown: (Int) -> Unit): List<RebirthThing> {
        val changes = mutableListOf<Change>()
        for (plm in plms) if (plm.id == RebirthObjects.SCROLL) {
            val sets = commands(plm.param)
            for (run in runs(plm, plms.filter { it.id in RebirthObjects.SCROLL_EXTENSIONS })) {
                val (x, y) = run.minOf { it.first } to run.minOf { it.second }
                changes += Change(listOf(x * 16, y * 16), listOf((run.maxOf { it.first } - x + 1) * 16, (run.maxOf { it.second } - y + 1) * 16), null, sets)
            }
        }
        for ((entry, routine) in arrivals.distinct()) if (routine != 0) {
            val sets = routine(routine)
            if (sets == null) unknown(routine) else changes += Change(null, null, entry, sets)
        }

        val told = changes.flatMap { it.sets }
        val zones = (screens.indices.filter { screens[it] == 0 } + told.map { it.first }).toSortedSet().associateWith { screen ->
            val opens = (listOf(screens.getOrElse(screen) { 0 }) + told.filter { it.first == screen }.map { it.second }).firstOrNull { it != 0 } ?: 1
            val (x, y) = screen % width to screen / width
            RebirthThing("Screen${x}x$y", kindOf("camera_zone").apply {
                if (screen != 0) put("at", listOf(x * 256, y * 256))
                if (opens == 2) put("opens_to", "open_aligned_to_top")
            })
        }
        return zones.values + changes.flatMap { change ->
            change.sets.map { (screen, to) ->
                val word = listOf("close", "open_fully", "open_to_top")[to]
                if (change.entry != null) RebirthThing("Arriving", kindOf("trigger", "target" to zones[screen], "what" to word, "at_entry" to change.entry))
                else RebirthThing("Scroll", kindOf("trigger", "at" to change.at).apply {
                    if (change.size != listOf(16, 16)) put("size", change.size)
                    put("target", zones[screen])
                    put("what", word)
                    put("while_touched", true)
                    put("acts_by_room_object", true)
                })
            }
        }
    }

    /**
     * The blocks a trigger is met by, in straight runs: its own with the first run of the blocks that lead to it, and then each further run.
     * Each block of an extension leads to the one beside it, and so in the end to the trigger, wherever the list has it.
     */
    private fun runs(plm: RomParser.PlmEntry, extensions: List<RomParser.PlmEntry>): List<List<Pair<Int, Int>>> {
        val runs = mutableListOf<List<Pair<Int, Int>>>()
        val leading = extensions.distinctBy { it.x to it.y }.groupBy { val way = RebirthObjects.SCROLL_EXTENSIONS.getValue(it.id); it.x + way.first to it.y + way.second }
        fun follow(run: MutableList<Pair<Int, Int>>, way: Pair<Int, Int>?) {
            val last = run.last()
            val next = leading[last].orEmpty().map { it.x to it.y }.filter { cell -> cell !in run && runs.none { cell in it } }
            val onward = next.firstOrNull { way == null || (it.first - last.first to it.second - last.second) == way }
            if (onward != null) follow(run.apply { add(onward) }, onward.first - last.first to onward.second - last.second) else runs += run
            for (cell in next) if (cell != onward) follow(mutableListOf(cell), cell.first - last.first to cell.second - last.second)
        }
        follow(mutableListOf(plm.x to plm.y), null)
        return runs
    }

    private fun commands(pointer: Int): List<Pair<Int, Int>> {
        var at = rom.snesToPc(0x8F0000 or pointer)
        return buildList {
            while (rom.readByteAt(at) < 0x80) {
                add(rom.readByteAt(at) to scroll(rom.readByteAt(at + 1)))
                at += 2
            }
        }
    }

    /** The screens a door's routine sets, where that is all it does: PHP, SEP #$20, then LDA #value and STA $7ECD20 + screen, PLP, RTS. */
    private fun routine(pointer: Int): List<Pair<Int, Int>>? {
        var at = rom.snesToPc(0x8F0000 or pointer)
        fun next() = rom.readByteAt(at++)
        if (listOf(next(), next(), next()) != listOf(0x08, 0xE2, 0x20)) return null
        val sets = mutableListOf<Pair<Int, Int>>()
        while (rom.readByteAt(at) == 0xA9) {
            at++
            val value = next()
            while (rom.readByteAt(at) == 0x8F) {
                at++
                val address = next() or (next() shl 8) or (next() shl 16)
                if (address !in SCROLLS_AT..SCROLLS_AT + 0x31) return null
                sets += address - SCROLLS_AT to scroll(value)
            }
        }
        return sets.takeIf { next() == 0x28 && next() == 0x60 }
    }

    private companion object {
        /** Where the original keeps how each screen of the room lets the view in. */
        const val SCROLLS_AT = 0x7ECD20
    }
}
