SMEDIT with **Export Rebirth Mod**: a project's rooms as a mod of [Super Metroid: Rebirth](https://github.com/MrJackSpade/SuperMetroidDecomp).

**The game must be version 2.1.0 or later.** Until 2.1.0 is out, that is one of its [unstable builds](https://github.com/MrJackSpade/SuperMetroidDecomp/releases).

**Windows:** unpack `SuperMetroidEditor-Windows.zip` and run `Super Metroid Editor.exe`, or install with the `.msi`.

1. Make a project from the original Super Metroid (Japan, USA) ROM, and edit its rooms or make new ones.
2. Press **Export Rebirth Mod**. `<project>-rebirth.zip` is written beside the project.
3. In the game: **MODS**, **IMPORT**, and pick the zip.

**In the mod:** terrain, new rooms, doors and their caps, items, stations, enemies, scrolling, water, lava and weather, music, backgrounds, the pause map, and tiles you drew.

**Not in the mod:** patches, assembly code, Samus's and enemies' drawings, sound and text, and new kinds of object or enemy. Bosses stay in their own rooms. What your rooms have that could not be carried is listed in `<project>-rebirth.txt`.

A fork of [SMEDIT](https://github.com/kennycason/super_metroid_editor) by Kenny Cason and Lucas Vinze, v1.0.52, under the Apache License 2.0. No ROM is included.
