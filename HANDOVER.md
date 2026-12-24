# Flashlight mod: handover

Last updated: 2026-12-24 14:20 NZ, version **0.1.7** (deployed as Flashlight.jar and **tested by the owner: all good** — one Legendary item in the creative menu with the new icon, comes off, Q toggles with the click, arm pose in first and third person, lights the sub, /flashlightshape keeps on/off). Ready for the first push to GitHub (setup_git.bat, then git push -u origin main).

## Versions

- 0.1.7 (owner: 'just delete the unused stuff, dont want any unused junk'): 36 of the 67 files in Common/Characters/Animations/DEL_Flashlight weren't used by Server/Item/Animations/DEL_Flashlight.json (third person uses the one pose Hytale_Flashlight_Anim for every state except Interact; the unused ones were the per-state third-person copies plus Fall/Fall_Far/Jump/Jump_Far _FPS): removed. 31 left, all used. remove_unused_anims.bat (project root, deletes itself) took them out of the project folder.
- 0.1.6 (owner 10:23: icon made again, 'make flashlight legendary'): Common/Icons/Items/DEL_Flashlight.png replaced with his new one (64x64), IconProperties {"Scale": 0.800000011920929, "Rotation": [90, 97, 178], "Translation": [3, 8]}; Quality Legendary on all four flashlight items (was Rare).
- 0.1.5 (owner made the icon in the asset editor from the off model): Common/Icons/Items/DEL_Flashlight.png replaced (64x64), IconProperties (Scale 0.6, Rotation 97 / 331 / 22.5, Translation 3 / 12) on all four flashlight items.
- 0.1.4 (owner: 'we're not using grid air anymore ... remove from flashlight, it's a waste'; SubGrid 0.1.222 removed it): GridLit's walk-through-air case (SubGrid_GridAir as an open cell, lamps standing in for it) removed; lamps go only in empty grid cells again.
- 0.1.3 (owner: 'only 1 flashlight in the creative menu', 'hide the (invisible) items', 'the flashlight should be off by default', 'it no longer works with the sub, def want it to work on the sub ... sep mods'): item ids re-mapped: `DEL_Flashlight` = the OFF square flashlight (the only item in the creative list), `DEL_Flashlight_On`, `DEL_Flashlight_Pixel` (off), `DEL_Flashlight_Pixel_On`; every other flashlight item and all `DEL_FlashLamp*` have `"Variant": true` (hidden from the creative library unless "show variants" is on). build.bat deletes the old `DEL_Flashlight_Off.json` / `DEL_Flashlight_Pixel_Off.json` if still there. **Chunk grids:** `Grids` (an EntityTickingSystem on ChunkGridAttachment + TransformComponent notes every grid entity; box = the grid's loaded 32-block sections, refreshed every 5 s; grid <-> world from the entity's position, yaw / pitch / roll and the attachment's pivot, the same maths as SubGrid's DryHull in its default calibration) and `GridLit` (SubGrid's SubLit 0.1.114 made generic: the cone traced through each grid in reach, DEL_FlashLamp lamps put in the grid's open cells, fade / fill / count / spacing the same). Hooked into LitBlocks.flashlight / clear / left and the status line ("grids: ..."). Main grid skipped.
- 0.1.2 (owner: 'rename it to just Flashlight' (read as: the off item's name; all four items are now "Flashlight"); 'make the command for the cone shape, we have pixel and square'): items DEL_Flashlight_Pixel / DEL_Flashlight_Pixel_Off (SubGrid's Flashlight_Pixel model + texture; the off one without its Beam node, nothing fullbright), only DEL_Flashlight in the creative list. FlashlightPlugin.isFlashlight / isOn / isPixel / item(pixel, on); Q keeps the shape; `/flashlightshape square|pixel` (no permission) swaps every flashlight in the hotbar, keeping on / off (SettingCommand.STORE / REF thread-locals). LitBlocks.shapeOfItem already gives the pixel light for ids ending "_Pixel". SubGrid's pixelflip / squareflip (mirrored-face texture layouts, broken) and its round beam (removed in SubGrid 0.1.134) aren't brought over; "line" is only a SubGrid window-beam shape, no flashlight model.
- 0.1.1 (owner: Q switches it on and off, with his click sound): `FlashlightKeys`: key action `DEL_Flashlight_Toggle` (Server/InputActions, Keycode Q, rebindable), taken back from every player on PlayerReady and given only while `DEL_Flashlight` or `DEL_Flashlight_Off` is in the hand (`FlashlightTick.HELD`), the way SubGrid's helm keys work (Q itself only reaches the server as Ability 1, repeated every ~0.1 s). A press (PlayerInputActionEvent.Started) is queued in `PRESSED`; the tick swaps the active hotbar slot between `DEL_Flashlight` (on) and `DEL_Flashlight_Off` (model `Flashlight_Off.blockymodel` = the on model without its `Beam` node and with the lens `fl15--C14` flat instead of fullbright; no light) and plays `DEL_Flashlight_Click` (Server/Audio/SoundEvents -> Common/Sounds/DEL_Flashlight/Flashlight_Click.ogg, the owner's click, mono 48 kHz 0.48 s) at the player, 3D, MaxDistance 16. The light only runs for `DEL_Flashlight`.
- 0.1.0: moved out of SubGrid (below).

Project folder: `I:\Documents\Projects\Hytale Mods\Flashlight`. GitHub: https://github.com/DrakeEldridge/HytaleFlashlightMod (the owner pushes; `setup_git.bat` makes the local repo once).
The `hytale-template-plugin-main` folder there is only a reference for layout; it isn't used or built.

## Where it came from

Moved out of SubGrid (`I:\Documents\Projects\Hytale Mods\Grid Chunks\Submarine Build Folder`), where the flashlight was the "Sub Light Tester" and its light system LitBlocks also lights the sub's windows. Taken from SubGrid at 0.1.220:
- `LitBlocks.java` (SubGrid 0.1.144) -> `dev.del.flashlight.LitBlocks`: DryHull.key/unX/unY/unZ/log -> `Cells`, HullShapes.Reader -> `BlockReader`, the SubLit calls (the flashlight lighting subs' own grids) removed, block names `SubGrid_Glow<n>_<base>` / `SubGrid_Lamp<n>` -> `DEL_FlashGlow<n>_<base>` / `DEL_FlashLamp<n>`, and `ours(id)` skips both `DEL_Flash...` and `SubGrid_...` blocks. The window-beam entry (`windowBeam`, used only by SubGrid) is still in, unused.
- `SubLights.FlashlightTick` (SubGrid 0.1.172) -> `FlashlightTick` (item id `DEL_Flashlight`).
- The `/subflashlight` and `/sublit...` commands -> `/flashlight` and `/flashlight<setting>` (`/sublitsub` and `/sublitadd`, about subs and window lights, left out). `/flashlight` needs no permission; the settings use the default command permission.
- Item: the square flashlight (`Flashlight_Square` model + texture, the one SubGrid_Flashlight used since 0.1.134) as `DEL_Flashlight`; its animation set `DEL_Flashlight` (Characters/Animations/DEL_Flashlight, a copy of SubGrid's Flashlight folder); 15 invisible lamp blocks `DEL_FlashLamp`, `DEL_FlashLamp1..14` with hitbox `DEL_FlashNoHitbox`.

SubGrid 0.1.221 took its flashlight items, assets, tick and `/subflash` out (it keeps LitBlocks / SubLit for its window lights) and treats `DEL_FlashLamp*` as lamps (not hull, not plants).

## To do

- Test in game: holding it lights the world, putting it away puts everything back, `/flashlight status`.
- Maybe: a crafting recipe, a battery / on-off toggle, the beam cone in first person.

## Build

`build.bat` (javac + jar, version from manifest.json) -> `dist\Flashlight-<version>.jar`. In this project the version is bumped in `src/main/resources/manifest.json` only.
