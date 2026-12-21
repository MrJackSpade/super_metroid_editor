package com.supermetroid.editor.rebirth

import com.supermetroid.editor.rom.RomParser
import kotlinx.serialization.json.*

/** A room's effect: its liquid, its weather, its heat, and the colours that move on its tiles. */
internal class RebirthEffects(private val rom: RomParser, private val tables: RebirthTables, private val area: String, tileset: Int) {
    private val graphics = tables.graphics(tileset)?.getValue("graphics")?.jsonPrimitive?.content

    fun things(pointer: Int, entry: (door: Int) -> String?, notCarried: MutableSet<String>): List<RebirthThing> {
        val effects = rom.parseFxEntries(pointer)
        val byDoor = effects.filter { !it.isDefault }.mapNotNull { effect -> entry(effect.doorSelect)?.let { it to effect } }
        val placed = mutableListOf<RebirthThing>()
        for ((point, effect) in byDoor) placed += of(effect, notCarried).onEach { it.onlyWhen = Conditions.ask("entered_at", point) }
        effects.firstOrNull { it.isDefault }?.let { effect ->
            val others = byDoor.map { Conditions.ask("entered_at", it.first) }
            placed += of(effect, notCarried).onEach { if (others.isNotEmpty()) it.onlyWhen = Conditions.of("none", others) }
        }
        return placed
    }

    private fun of(fx: RomParser.FxEntry, notCarried: MutableSet<String>): List<RebirthThing> {
        val placed = mutableListOf<RebirthThing>()
        when (fx.fxType) { 0x02 -> "lava"; 0x04 -> "acid"; 0x06, 0x26 -> "water"; else -> null }?.let { placed += liquid(fx, it, notCarried) }
        when (fx.fxType) {
            0x00, 0x02, 0x04, 0x06, 0x26 -> Unit
            0x08 -> placed += RebirthThing("Spores", kindOf("falling_spores", "look_file" to "effects/spores.json", "effect_name" to "spores"))
            0x0A -> placed += RebirthThing("Rain", kindOf("particle_rain", "always_when" to ALWAYS, "cartridge_when" to ALWAYS, "look_file" to "effects/rain.json", "effect_name" to "rain"))
            0x0C -> placed += RebirthThing("Fog", kindOf("real_fog", "look_file" to "effects/fog.json", "effect_name" to "fog"))
            0x24 -> placed += RebirthThing("Darkness", kindOf("fireflea_darkness", "effect_name" to "darkness"))
            else -> notCarried += "its effect ${fx.fxType.toString(16)}"
        }
        val colours = mutableListOf<RebirthThing>()
        for (bit in 0..7) if (fx.paletteFxBitflags and (1 shl bit) != 0) when (val name = COLOURS[area to bit]) {
            null -> notCarried += "its moving colours, the ${bit + 1}th of its area's"
            "heat" -> placed += RebirthThing("Heat", kindOf("overlay_effect", "effect_name" to "heat", "damage_hundredths" to 25, "among_colours" to true))
            else -> if ("colours/$graphics/$name.json" in tables.colours)
                colours += RebirthThing(camel(name), kindOf("colour_effect", "steps_file" to "colours/{graphics}/$name.json", "effect_name" to name))
        }
        placed += colours
        val hot = colours.filter { it.name.endsWith("HeatGlow") || it.name.endsWith("HeatPhase") }
        if (hot.isNotEmpty()) placed += RebirthThing("HeatGlow", kindOf("heat_glow", "glows_with" to hot))
        return placed
    }

    private fun liquid(fx: RomParser.FxEntry, family: String, notCarried: MutableSet<String>): List<RebirthThing> {
        val placed = mutableListOf<RebirthThing>()
        val type = LIQUIDS[family to fx.paletteBlend] ?: family.also { notCarried += "the colour of its $family (${fx.paletteBlend.toString(16)}), which is plain $family" }
        val (start, target) = fx.liquidSurfaceStart to fx.liquidSurfaceNew
        val speed = Math.abs(fx.liquidSpeed.signed16()) / 256.0
        val moves = target != 0xFFFF && speed != 0.0 && target != start
        if (start != 0xFFFF) {
            val liquid = RebirthThing("Liquid", kindOf("liquid", "type_file" to "liquids/$type.json").apply {
                val (low, high) = if (moves) maxOf(start, target) to minOf(start, target) else start to start
                if (low != 0) put("low_surface", low)
                if (high != 0) put("high_surface", high)
                if (fx.fxBitC and 1 != 0) put("drifts", true)
                if (fx.fxBitC and 0x80 != 0) put("tide_reach", 8)
                else if (fx.fxBitC and 0x40 != 0) { put("tide_reach", 32); put("tide_turn_above", 0.5); put("tide_turn_below", 0.875) }
                if (moves) {
                    put("move_speed", speed)
                    put("move_delay", fx.liquidDelay)
                    put("sets_off_at_once", true)
                    if (target > start) put("starts_raised", true)
                }
            })
            placed += liquid
            placed += if (family == "water") RebirthThing("WaterLook", kindOf("real_water")) else RebirthThing("BoilingLook", kindOf("boiling_liquid", "liquid" to liquid))
            // Every pool of lava of the original's bubbles.
            if (family == "lava") placed += RebirthThing("LavaBubbling", kindOf("lava_bubbling",
                "sounds" to listOf("enemy_lava_bubbling_burst", "enemy_lava_bubbling_falling", "enemy_lava_bubbling_rising"), "starts_when" to ALWAYS))
        } else if (family != "water") placed += RebirthThing("Liquid", kindOf("liquid", "type_file" to "liquids/$type.json", "lies_below_room" to true))
        if (fx.fxBitC and 2 != 0) placed += if (family == "water")
            RebirthThing("BackdropWave", kindOf("backdrop_wave_effect", "wave_file" to "effects/backdrop_wave_water.json", "effect_name" to "backdrop_wave"))
        else RebirthThing("HeatShimmer", kindOf("heat_shimmer", "wave_file" to "effects/backdrop_wave_heat.json", "effect_name" to "heat_shimmer"))
        return placed
    }

    private companion object {
        val ALWAYS = Conditions.of("all", emptyList())
        val LIQUIDS = mapOf(
            ("lava" to 0x02) to "lava", ("acid" to 0x00) to "acid", ("acid" to 0x02) to "acid_lava", ("acid" to 0x48) to "acid_water", ("water" to 0x48) to "water",
            ("water" to 0x42) to "water_indigo", ("water" to 0xE2) to "water_teal", ("water" to 0xE8) to "water_green", ("water" to 0xEE) to "water_purple",
        )

        /** The moving colours each bit of an effect starts, by the room's area. The first of Norfair's is the heat's burn. */
        val COLOURS = mapOf(
            ("brinstar" to 0) to "brinstar_blue_background_spores", ("brinstar" to 1) to "brinstar_red_background_glow", ("brinstar" to 2) to "beacon_flashing",
            ("crateria" to 0) to "crateria_lightning", ("crateria" to 1) to "upper_crateria_red_flashing", ("crateria" to 2) to "crateria_escape_yellow_lightning",
            ("crateria" to 3) to "old_tourian_red_flashing", ("crateria" to 4) to "old_tourian_background_railings_flash_yellow",
            ("crateria" to 5) to "old_tourian_background_panels_flash_yellow", ("crateria" to 6) to "parlor_escape_sky_flicker", ("wrecked_ship" to 0) to "wrecked_ship_green_lights",
            ("crateria" to 7) to "beacon_flashing", ("maridia" to 0) to "maridia_sand_pits", ("maridia" to 1) to "maridia_sand_falls",
            ("maridia" to 2) to "maridia_background_waterfalls", ("norfair" to 0) to "heat", ("norfair" to 1) to "norfair_foreground_and_heat_phase",
            ("norfair" to 2) to "norfair_green_foreground_heat_glow", ("norfair" to 3) to "norfair_purple_foreground_heat_glow",
            ("norfair" to 4) to "norfair_dark_foreground_heat_glow", ("tourian" to 1) to "tourian_glowing_arkanoid_blocks_and_red_orbs",
            ("tourian" to 4) to "tourian_background_red_flashing", ("tourian" to 5) to "tourian_general_level_red_flashing",
            ("tourian" to 6) to "tourian_red_flashing_arkanoid_blocks_and_red_orbs",
        )
    }
}
