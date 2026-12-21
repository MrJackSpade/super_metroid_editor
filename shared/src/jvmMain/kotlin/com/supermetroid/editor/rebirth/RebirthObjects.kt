package com.supermetroid.editor.rebirth

import com.supermetroid.editor.rom.RomParser
import kotlinx.serialization.json.*

/** The objects of a room: its doors' caps, items, stations and gates. */
internal class RebirthObjects(
    private val tables: RebirthTables, private val room: Int, private val area: String,
    /** What the names this room remembers things by begin with, so that they are the world's own. */
    private val unique: String, private val quota: Int,
) {
    fun things(plms: List<RomParser.PlmEntry>, level: RebirthLevel, arriving: List<Pair<String, RebirthDoor>>, notCarried: MutableSet<String>): List<RebirthThing> {
        val plain = linkedMapOf<Pair<Int, Int>, RebirthThing>()
        for (y in 0 until level.rows) for (x in 0 until level.columns) if (level.type(x, y) == 0xC && level.bts(x, y) in 0x40..0x43)
            plain[x to y] = cap(x, y, "blue", WAYS[level.bts(x, y) - 0x40])
        for ((_, door) in arriving) {
            val at = closed(door)
            if (door.entry.direction and 4 != 0 && at !in plain && at.first < level.columns && at.second < level.rows) plain[at] = cap(at.first, at.second, "blue", door.way)
        }

        val gates = plms.filter { it.id == GATE }.associate { (it.x to it.y) to RebirthThing("Gate", definitionOf("objects/gate.json", listOf(it.x * 16, it.y * 16))) }
        val listed = mutableListOf<RebirthThing>()
        for (plm in plms) {
            val (x, y) = plm.x to plm.y
            fun beside(blocks: Int) = listOf((x + blocks) * 16, y * 16)
            val item = (plm.id - FIRST_ITEM) / 4
            val lock = (plm.id - FIRST_CAP) / 6
            when {
                plm.id in FIRST_CAP..FIRST_CAP + 15 * 6 && (plm.id - FIRST_CAP) % 6 == 0 -> {
                    val (colour, way) = listOf("grey", "yellow", "green", "red")[lock / 4] to WAYS[lock % 4]
                    plain.remove(x to y)
                    val remembered = arrayOf<Pair<String, Any?>>("remembered" to "plain", "remembered_as" to "${unique}_${colour}_door_${x}_$y")
                    if (colour != "grey") { listed += cap(x, y, colour, way, *remembered); continue }
                    val held = opens(plm.param shr 8 and 0x7C)
                    if (held == null) {
                        notCarried += "the grey door at $x,$y, on a condition of its own"
                        plain[x to y] = cap(x, y, "blue", way)
                    } else listed += cap(x, y, colour, way, "held_shut_by" to held, *(if (plm.param and 0x8000 == 0) remembered else emptyArray()))
                }
                plm.id in FIRST_ITEM until FIRST_ITEM + 3 * ITEMS.size * 4 && (plm.id - FIRST_ITEM) % 4 == 0 -> {
                    val kind = ITEMS[item % ITEMS.size]
                    val taken = "${unique}_${kind}_${x}_$y"
                    listed += RebirthThing(camel(kind), definitionOf("items/$kind.json", listOf(x * 16 + 8, y * 16 + 8), "remembered_as" to taken))
                    // The second third of them are held in a Chozo's orb.
                    if (item / ITEMS.size == 1) listed += RebirthThing("ItemShell", definitionOf("objects/item_shell.json", beside(0)),
                        Conditions.of("none", listOf(Conditions.fact(taken))))
                }
                plm.id == 0xB6D3 -> listed += RebirthThing("MapStation", definitionOf("objects/map_station.json", beside(-2)))
                plm.id == 0xB6DF -> listed += RebirthThing("EnergyStation", definitionOf("objects/energy_station.json", beside(-1)))
                plm.id == 0xB6EB -> listed += RebirthThing("MissileStation", definitionOf("objects/missile_station.json", beside(-1)))
                plm.id == 0xB76F -> listed += saveStation(x, y, plms.count { it.id == plm.id } == 1)
                plm.id == GATE_SWITCH -> {
                    val gate = gates[x to y]
                    val switch = SWITCHES.getOrNull(plm.param / 2)
                    if (gate == null || switch == null) notCarried += "the gate's switch at $x,$y"
                    else listed += RebirthThing("GateSwitch", definitionOf("objects/gate_switch_$switch.json", beside(0), "comes_back" to "at_once",
                        "tells_when_opened" to listOf(gate), "tells_what" to "toggle"))
                }
                plm.id !in SILENT -> notCarried += "the object ${plm.id.toString(16)} at $x,$y"
            }
        }
        val things = gates.values + listed + plain.values
        for ((entry, door) in arriving) {
            val at = closed(door).let { listOf(it.first * 16, it.second * 16) }
            things.firstOrNull { "door_cap" in it.kind && it.at == at }?.settings?.putIfAbsent("closes_behind_entry", entry)
        }
        return things
    }

    /** The block of the cap that closes behind her as she comes in by a door. */
    private fun closed(door: RebirthDoor) = (door.entry.doorCapCode and 0xFF) to (door.entry.doorCapCode shr 8)

    private fun cap(x: Int, y: Int, colour: String, way: String, vararg more: Pair<String, Any?>) =
        RebirthThing(camel(colour) + "Cap", definitionOf("objects/door_cap_${colour}_$way.json", listOf(x * 16, y * 16), *more))

    /** What opens a grey door, by its kind. */
    private fun opens(kind: Int): JsonObject? = when (kind) {
        0x00, 0x04, 0x08 -> RebirthRoomConverter.BOSSES[area to when (kind) { 0 -> 1; 4 -> 2; else -> 4 }]?.let { Conditions.fact(it + "_defeated") }
        0x0C -> Conditions.ask("enemies_killed", quota.toString())
        0x10 -> Conditions.never
        0x18 -> Conditions.fact("animals_escaped")
        else -> null
    }

    private fun saveStation(x: Int, y: Int, isOnlyOne: Boolean): List<RebirthThing> {
        val own = tables.room(room)?.getValue("things")?.jsonObject?.values?.map { it.jsonObject }
            ?.firstOrNull { it["definition"]?.jsonPrimitive?.content == "objects/save_station.json" }?.getValue("resumes_at")?.jsonPrimitive?.content
        val point = own ?: "At${camel(unique.replace('-', '_'))}Save${if (isOnlyOne) "" else "${x}x$y"}"
        val top = (y - 3) * 16
        val stands = listOf(x * 16 + 16, top + 24)
        return listOf(
            RebirthThing("SaveStation", definitionOf("objects/save_station.json", listOf(x * 16 + 8, top), "resumes_at" to point)),
            RebirthThing(point, kindOf("entry_point", "at" to stands, "places_view" to true).apply {
                val view = stands.map { it / 256 * 256 }
                if (view != listOf(0, 0)) put("view_at", view)
            }),
        )
    }

    companion object {
        const val FIRST_CAP = 0xC842
        const val FIRST_ITEM = 0xEED7
        const val GATE = 0xC82A
        const val GATE_SWITCH = 0xC836
        val WAYS = listOf("left", "right", "up", "down")
        val ITEMS = listOf(
            "energy_tank", "missile_tank", "super_missile_tank", "power_bomb_tank", "bombs", "charge_beam", "ice_beam", "hi_jump_boots", "speed_booster",
            "wave_beam", "spazer_beam", "spring_ball", "varia_suit", "gravity_suit", "xray_scope", "plasma_beam", "grapple_beam", "space_jump", "screw_attack",
            "morph_ball", "reserve_tank",
        )
        val SWITCHES = listOf("blue_left", "blue_right", "red_left", "red_right", "green_left", "green_right", "yellow_left", "yellow_right")

        /** A scroll trigger, and what makes it longer, each with the way to the block it leads to: [RebirthCamera] places them. */
        const val SCROLL = 0xB703
        val SCROLL_EXTENSIONS = mapOf(0xB63B to (-1 to 0), 0xB63F to (1 to 0), 0xB643 to (0 to -1), 0xB647 to (0 to 1))

        /** What is a thing of no kind here: the gates, the scroll triggers, an elevator's platform, and the growth round an eye door. */
        private val SILENT = SCROLL_EXTENSIONS.keys + setOf(SCROLL, GATE, 0xB70B)
    }
}
