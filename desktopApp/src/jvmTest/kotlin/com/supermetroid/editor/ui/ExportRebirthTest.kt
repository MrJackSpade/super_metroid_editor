package com.supermetroid.editor.ui

import com.supermetroid.editor.data.SmEditProjectFormat
import com.supermetroid.editor.rebirth.RebirthModExport
import com.supermetroid.editor.rom.RomParser
import com.supermetroid.editor.rom.TestRomHelper
import kotlinx.serialization.json.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.zip.ZipFile
import kotlin.test.*

/** Export Rebirth Mod, from a project to the zip the game imports. */
class ExportRebirthTest {
    @TempDir lateinit var directory: File

    private fun rom(): RomParser {
        val rom = TestRomHelper.loadRomParser()
        assumeTrue(rom != null, "ROM not available; skipping")
        return rom!!
    }

    @Test fun `the original against itself changes no room`() {
        val rom = rom()
        val mod = RebirthModExport(rom, rom, emptyMap(), "none", "None").make()
        assertEquals(emptyList(), mod.rooms)
        assertEquals(emptyList(), mod.notCarried)
        assertEquals(setOf("mod.json"), mod.files.keys)
    }

    @Test fun `a project's edited rooms and its new one are in the zip`() {
        val rom = rom()
        val name = "Super Metroid Sandbox"
        val source = generateSequence(File("").absoluteFile) { it.parentFile }.map { File(it, "projects/$name/$name.smedit") }.first(File::isFile)
        val base = File(directory, "original.smc").apply { writeBytes(rom.getRomData()) }
        val project = SmEditProjectFormat.decode(source.readText()).copy(romPath = base.name)
        val file = File(directory, "$name.smedit").apply { writeText(SmEditProjectFormat.encode(project)) }
        val log = mutableListOf<String>()
        val path = assertNotNull(ProjectFileService.exportRebirth(project, RomParser(base.readBytes()), log::add, log::add, file.path), log.takeLast(5).joinToString("\n"))
        assertTrue(File(path.removeSuffix(".zip") + ".txt").isFile)
        ZipFile(path).use { zip ->
            fun json(entry: String) = Json.parseToJsonElement(zip.getInputStream(assertNotNull(zip.getEntry(entry), entry)).readBytes().decodeToString()).jsonObject
            assertEquals("super-metroid-sandbox", json("mod.json").getValue("id").jsonPrimitive.content)
            val room = json("rooms/crateria/super_metroid_sandbox_north_east_landing_site.room")
            val layout = room.getValue("versions").jsonObject.getValue("otherwise").jsonObject.getValue("layout_file").jsonPrimitive.content
            assertEquals(5 * 16, json(layout).getValue("rows").jsonArray.size)
            assertTrue("Terrain" in json("rooms/crateria/landing_site.room").getValue("things").jsonObject)
        }
    }
}
