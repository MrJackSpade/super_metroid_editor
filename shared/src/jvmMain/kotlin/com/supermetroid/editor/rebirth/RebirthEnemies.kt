package com.supermetroid.editor.rebirth

import com.supermetroid.editor.rom.RomParser

/**
 * What each enemy an original room places is in Rebirth. Every rule here reproduces every placement of its kind in the original.
 * An enemy with no rule is one whose room it is written for (a boss, a statue), and is reported.
 */
internal class RebirthEnemies(private val rom: RomParser, private val look: (Int) -> String?) {
    private val right = "right"
    private fun word(snes: Int, index: Int) = rom.readUInt16At(rom.snesToPc(snes) + index * 2)

    /** The things of a list of placements, in its order, and a line for each placement nothing here places. */
    fun place(list: List<RomParser.EnemyEntry>): Pair<List<RebirthThing>, List<String>> {
        val placed = arrayOfNulls<RebirthThing>(list.size)
        val unplaced = mutableListOf<String>()
        val later = mutableListOf<() -> Unit>()
        for ((index, e) in list.withIndex()) {
            if (e.id in PARTS) continue
            val rule = settings(e, index, list, placed, later)
            if (rule == null) { unplaced += "the ${RomParser.enemyName(e.id)} at ${e.x},${e.y}"; continue }
            if (rule.isEmpty()) continue
            val name = camel((rule["definition"] as String).substringAfterLast('/').removeSuffix(".json"))
            val isEnemy = !(rule["definition"] as String).startsWith("objects/") && !(rule["definition"] as String).endsWith("squeept_flame.json")
            if (isEnemy) {
                if (e.properties and 0x0800 != 0) rule["always_active"] = true
                if (e.properties and 0x4000 != 0) rule["respawns_when_killed"] = true
            } else {
                rule["turns_with_enemies"] = true
                if (e.properties and 0x0800 == 0) rule["turns_only_in_view"] = true
            }
            look(e.id)?.let { rule["look"] = it }
            placed[index] = RebirthThing(name, rule)
        }
        later.forEach { it() }
        return placed.filterNotNull() to unplaced
    }

    /** The settings of one placement; empty for a part another placement answers for, and null where there is no rule. */
    private fun settings(
        e: RomParser.EnemyEntry, index: Int, list: List<RomParser.EnemyEntry>, placed: Array<RebirthThing?>, later: MutableList<() -> Unit>,
    ): LinkedHashMap<String, Any?>? {
        val at = listOf(e.x.signed16(), e.y.signed16())
        val (a, b) = e.extra2 to e.extra3
        fun of(name: String, vararg settings: Pair<String, Any?>) = definitionOf("enemies/$name.json", at, *settings)
        val none = linkedMapOf<String, Any?>()
        fun facing(isRight: Boolean) = "starts_facing" to if (isRight) right else "left"
        val crawl = "crawl_speed" to if (a == 0xFF) 0.0 else (a + 1) * 0.25
        fun surface(side: Int) = "starts_on" to listOf("left", "right", "above", "below")[side and 3]
        fun crawler(name: String) = of(name, surface(if (e.id == 0xDABF) e.properties else e.initParam),
            "presses_left" to (e.properties and 3 == 0), "presses_up" to (e.properties and 3 == 2), crawl)
        fun rest(value: Int) = if (value == 0xFF) -1 else value * 16
        fun shutter(name: String): LinkedHashMap<String, Any?>? {
            val trigger = listOf("timer", "samus_near", "at_once", "struck_once", "struck_each_time").getOrNull(a and 0xFF) ?: return null
            return of(name, "trigger" to trigger, "trigger_amount" to b, "moves_up_first" to (e.initParam shr 8 == 0), "speed" to (e.initParam and 0xFF) / 16.0,
                "travel" to (a shr 8), "rest_after_up" to rest(e.extra1 and 0xFF), "rest_after_down" to rest(e.extra1 shr 8))
        }
        fun swooper(name: String) = if (a and 0x8000 == 0) of(name) else of("${name}_flames", "leader" to placed.getOrNull(index - 1))
        fun pirate(name: String) = of("walking_pirate_$name", facing(a and 1 != 0), "laser_speed" to if (a and 0x8000 != 0) 2 else 4,
            "flinches_from_shots" to (a and 0x8000 != 0), "patrol_reach" to b)
        fun wallPirate(name: String) = of("wall_pirate_$name", "wall" to if (a and 1 != 0) right else "left",
            "laser_speed" to if (a and 0x8000 != 0) 2 else 4, "slow_jump" to (a and 0x8000 != 0), "jump_span" to b)
        fun hunter(colour: String): LinkedHashMap<String, Any?>? {
            val wings = list.getOrNull(index + 1)?.takeIf { it.id == e.id + 0x40 } ?: return null
            return of("ki_hunter_$colour", "wingless" to (a == 0xFFFF), "wings_lost_at_health" to wings.extra2)
        }
        /** What is listed at [place], once every placement has its thing. */
        fun MutableMap<String, Any?>.told(setting: String, place: Int) = apply { later += { placed.getOrNull(place)?.let { put(setting, it) } } }
        return when (e.id) {
            0xCEBF -> of("boyon", "speed_multiplier" to word(0xA286DF, a and 0xFF), "jump_height" to 48 + (a shr 8) * 16, "reach" to b)
            0xCFBF -> of("puyo", "hop_cooldown" to a, "big_hop_distance" to b)
            0xCFFF -> of("cacatac", "on_ceiling" to (a shr 8 == 0), facing(a and 1 != 0), "travel_distance" to when (b and 0xFF) { 0 -> 16; 1 -> 64; else -> return null },
                "speed" to (b shr 8) / 16.0)
            0xD03F -> of("owtch", "starts_by" to when (a and 0xFF) { 0 -> "moving_left"; 1 -> "moving_right"; else -> return null },
                "underground_wait" to ((a shr 8) + 1) * 32, "speed" to (b and 0xFF) / 16.0, "travel_distance" to ((b shr 8) + 1) * 16)
            0xD0FF -> of("mellow")
            0xD13F -> of("mella")
            0xD17F -> of("maridia_fly")
            0xD1BF -> of("multiviola", "heading" to a, "speed" to b)
            0xD1FF -> of("polyp")
            0xD23F -> if (a == 0) of("rinka") else null
            0xD27F -> of("rio")
            0xD2BF -> if (a and 0x8000 == 0) of("squeept") else of("squeept_flame", "leader" to placed.getOrNull(index - 1))
            0xD2FF -> swooper("geruta")
            0xD33F -> swooper("holtz")
            0xD37F -> of("oum")
            0xD3BF -> of("choot", "falling_path" to when (a shr 8) { 0 -> "normal"; 1 -> "wide"; 2 -> "very_wide"; else -> return null },
                "pattern_loops" to (a and 0xFF), "jump_delay" to b)
            0xD3FF -> of("grapple_ripper", "speed" to (e.initParam and 0xFF) / 16.0, "patrol_left" to a, "patrol_right" to b, facing(true))
            0xD43F -> of("jet_ripper", "speed" to a / 16.0, facing(b == 1))
            0xD47F -> of("ripper", "speed" to a / 16.0, facing(b == 1))
            0xD4BF -> if (a == 0) of("dragon").apply { told("listed_after_wing", index + 2) } else none
            0xD4FF -> if (e.initParam == 1) of("shutter_growing", "waits_for_samus_within" to a, "growth_speed" to (b + 1) / 16.0) else null
            0xD53F -> shutter("shutter_shootable")
            0xD5BF -> shutter("shutter_destroyable")
            0xD5FF -> shutter("kamer")
            0xD63F -> of("waver", facing(a and 1 != 0))
            0xD67F -> of("metaree")
            0xD6BF -> of("fireflea", "circles" to (a and 2 != 0), "radius" to ((b shr 8) + 1) * 8).apply {
                val speed = (b and 0xFF) / 16.0
                if (a and 2 != 0) put("turn_per_update", if (a and 1 == 0) -speed else speed) else { put("speed", speed); put("starts_upward", a and 1 == 0) }
            }
            0xD6FF -> of("skultera", "speed" to (a and 0xFF) / 16.0, facing(a shr 8 == 0), "radius" to (b and 0xFF), "angle_step" to (b shr 8))
            0xD73F -> definitionOf("objects/elevator.json", at, "goes_down" to (a == 0), "arrives_at_y" to b)
            0xD77F -> crawler("sciser")
            0xD7BF -> crawler("zero")
            0xD7FF -> of("tripper", facing(a and 1 != 0), "speed" to (b and 0xFF) / 16.0, "fastest_mark" to (b shr 8))
            0xD83F -> of("suspensor_platform", facing(a and 1 != 0), "speed" to (b and 0xFF) / 16.0, "fastest_mark" to (b shr 8))
            0xD87F -> of("sbug", "speed" to (a and 0xFF), "heading" to (a shr 8), "activation_distance" to (b and 0xFF),
                "runs" to when (b shr 8) { 0 -> "straight"; 1 -> "zig_zag"; 5 -> "dash"; else -> return null })
            0xD8FF -> of("mochtroid")
            0xD93F -> of("sidehopper", "on_ceiling" to (a != 0))
            0xD97F -> of("dessgeega", "on_ceiling" to (a != 0))
            0xD9BF -> of("sidehopper_large", "on_ceiling" to (a != 0))
            0xD9FF -> of("sidehopper_tourian", "on_ceiling" to (a != 0))
            0xDA3F -> of("dessgeega_large", "on_ceiling" to (a != 0))
            0xDA7F -> of("zoa")
            0xDABF -> crawler("viola")
            0xDB7F -> of("skree")
            0xDBBF -> of("yard", "starts_on" to (listOf("left", "left", "right", "right", "above", "above", "below", "below").getOrNull(e.initParam) ?: return null),
                "clockwise" to (e.initParam in setOf(1, 2, 4, 7)), crawl)
            0xDC3F -> crawler("orange_zoomer")
            0xDC7F -> crawler("zeela")
            0xDCBF -> crawler("sova")
            0xDCFF -> crawler("zoomer")
            0xDD3F -> crawler("armored_zoomer")
            0xDD7F -> of("metroid", "ice_damage_to_freeze" to b)
            0xDFBF -> of("boulder", "trigger_height" to e.initParam, "trigger_reach" to (b and 0xFF), "drop_height" to (b shr 8),
                "rolls" to if (a and 0xFF00 == 0) right else "left", "breaks_on_landing" to (a shr 8 == 2))
            0xDFFF -> of("kzan", "fall_speed" to a / 16.0, "fall_wait" to (b and 0xFF), "fall_distance" to (b shr 8))
            0xE07F -> if (b == 0) of("hibashi", "rest_updates" to a) else none
            0xE5BF -> definitionOf("objects/etecoon.json", at,
                "route" to (listOf("run_left_to_teaching_start", "run_right_to_teaching_start", "teach_at_once").getOrNull(b) ?: return null))
            0xE5FF -> if (index > 0 && list[index - 1].id == e.id) none else definitionOf("objects/dachora.json", at, facing(a and 1 != 0))
            0xE63F -> {
                if (a != 0) return none
                val speed = (b and 0xFF) / 16.0
                // Its first bob lasts a number the original reads from the second or the third enemy listed, where that is set up before it.
                val first = when (speed) {
                    0.5 -> if (index < 1) 0 else (list[1].extra3 shr 8) / 2
                    0.75 -> if (index < 2) 0 else 1
                    else -> return null
                }
                of("evir", "bob_speed" to speed, "bob_updates" to (b shr 8), "first_bob_updates" to first)
            }
            0xE6FF, 0xE73F -> of(if (e.id == 0xE6FF) "fune" else "namihe", facing(a and 0x10 != 0), "launch_speed" to ((b and 0xFF) + 1) / 4.0).apply {
                if (e.id == 0xE6FF) put("cooldown_updates", a shr 8) else put("level_distance", b shr 8)
            }
            0xE7BF -> of("yapping_maw", "activation_distance" to a, "strikes_down" to (b == 0))
            0xE7FF -> of("kago", "hit_count" to a)
            0xE83F -> if (a == 0) of("magdollite", "speed" to (b shr 8) / 16.0, "range" to (b and 0xFF), "listed_at" to index + 1)
                .apply { told("listed_after", index + 3); told("listed_second_after", index + 4) } else none
            0xE87F -> of("beetom")
            0xE8BF -> if (a != 0) of("powamp", "grapple_travel_distance" to b) else none
            0xE8FF -> of("work_robot")
            0xE93F -> of("work_robot_unpowered", "powered" to false,
                "pose" to (listOf("no_power_neutral", "no_power_leaning_left", "no_power_leaning_right").getOrNull(a) ?: return null))
            0xE97F -> of("bull", "acceleration_interval" to word(0xA3BC6A, a * 2), "deceleration_interval" to word(0xA3BC6A, a * 2 + 1), "maximum_speed" to b + 3.99609375)
            0xE9BF -> of("alcoon")
            0xE9FF -> of("atomic", "speed" to b, "spin" to (listOf("up_right_turning", "up_left_turning", "up_right_turning_back", "up_left_turning_back").getOrNull(a) ?: return null))
            0xEA3F -> of("spark", "does" to (listOf("always_live", "flickering", "dripping").getOrNull(a) ?: return null), "spell_updates" to b)
            0xEA7F -> of("face_block", "trigger_distance" to a, facing(b == 1))
            0xEABF -> hunter("green")
            0xEB3F -> hunter("yellow")
            0xEBBF -> hunter("red")
            0xF193 -> of("zeb")
            0xF1D3 -> of("zebbo")
            0xF213 -> {
                var first = index
                while (first > 0 && list[first - 1].id == e.id) first--
                val order = (index - first) % 5
                if (order == 0) of("gamet", "trigger_width" to (b and 0xFF), "speed" to (b shr 8) / 16.0)
                else of("gamet", "speed" to (b shr 8) / 16.0, "leader" to placed[index - order],
                    "spread_down" to listOf(-16, -32, 16, 32)[order - 1], "departure_wait" to listOf(96, 88, 112, 120)[order - 1])
            }
            0xF253 -> of("geega", "speed" to b / 16.0, facing(a == 0))
            0xF353 -> wallPirate("grey")
            0xF413 -> wallPirate("gold")
            0xF453 -> wallPirate("magenta")
            0xF493 -> wallPirate("silver")
            0xF593 -> of("ninja_pirate_gold", "starts_at_left_post" to (a == 1), "post_distance" to b)
            0xF613 -> of("ninja_pirate_silver", "starts_at_left_post" to (a == 1), "post_distance" to b)
            0xF653 -> pirate("grey")
            0xF693 -> pirate("green")
            0xF6D3 -> pirate("red")
            0xF713 -> pirate("gold")
            0xF753 -> pirate("magenta")
            0xF793 -> pirate("silver")
            else -> null
        }
    }

    private companion object {
        /** Parts of an enemy another placement answers for: a Ki-hunter's wings, a Kzan's underside, an Evir's shot. */
        val PARTS = setOf(0xEAFF, 0xEB7F, 0xEBFF, 0xE03F, 0xE67F)
    }
}
