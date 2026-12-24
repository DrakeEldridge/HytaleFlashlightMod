# Flashlight (Hytale mod)

A handheld flashlight whose beam really lights up the world. Point it and the blocks, plants, the water's surface and the creatures in the beam light up, brightest in the middle and fading towards the edge and the far end, and go dark again as the beam moves on.

Server plugin + asset pack, by DEL. Works on a vanilla server (no server changes).

## Use

- Get the **Flashlight** (Tools, or `/give DEL_Flashlight`), put it in your hotbar and select it. It comes switched off.
- Point it: the light follows where you look, up to about 100 blocks.
- **Q** switches it on and off (with a click). You can rebind it in Settings -> Controls ("Flashlight: on / off"); the key is only taken while the flashlight is in your hand, so Q works as normal otherwise.
- `/flashlightshape square` or `/flashlightshape pixel` picks the beam's shape (square, or pixel: a blocky circle). It swaps the flashlights in your hotbar, so the shape stays with the flashlight.
- Put it away (select another slot) and everything it lit goes back to normal.

## How it lights things

Hytale has no light that moves with you, so the flashlight changes the world itself, 20 times a second:
- plain natural blocks it hits (stone, sand, dirt...) are swapped for glowing copies of themselves (made at startup, one per light level);
- plants, coral and other small blocks get an invisible lamp next to them;
- the water's surface gets invisible lamps where the beam crosses it;
- creatures in the beam carry a light themselves.

Everything is put back when the beam leaves. What's lit is also written to `lit_real.txt` in the mod's data folder, so anything left after a crash is put back the next time a player joins that world.

## Commands

`/flashlight status` and `/flashlightshape square | pixel` (anyone; the shape swaps only your own flashlights). `/flashlight on | off` (admins: switches the flashlight light for the whole server, until restart). Settings (admins; they last until the server restarts):

| Command | What it does | Default |
|---|---|---|
| `/flashlightrange <12-150>` | how far the light reaches, in blocks | 100 |
| `/flashlightheat on\|off` | brighter in the middle (on) or the same everywhere (off) | on |
| `/flashlightplants <0-200>` | lamps on plants and small blocks at once | 40 |
| `/flashlightmobs <0-20>` | creatures lit at once | 6 |
| `/flashlightfadein <1-15>` / `/flashlightfadeout <1-15>` | light levels a block gains / loses per update (15 = no fade) | 8 / 6 |
| `/flashlightfill <0-6>` | also light the blocks round each ray's hit | 3 |
| `/flashlightlead <0-400>` | aim this many ms ahead while turning | 60 |
| `/flashlightdown <0-90>` / `/flashlightup <0-90>` | how far down / up it can point, in degrees | 60 / 90 |
| `/flashlightsurface <1-4>` | lamps on the water's surface, blocks apart | 1 |
| `/flashlightbleed <0-15>` | how far light spills past the beam's edge | 10 |
| `/flashlightstep <1-4>` | skip brightness changes smaller than this | 1 |
| `/flashlightstill <0-30>\|off` | no changes while you hold this still (degrees) | 2.5 |

## Build

Needs a Java 25 JDK and Hytale installed with the launcher. Run `build.bat`: it compiles against your install's `HytaleServer.jar` (or `libs\HytaleServer.jar`) and makes `dist\Flashlight-<version>.jar`. Copy that into your Mods folder.

The version is in `src/main/resources/manifest.json`.

## Chunk grids (moving block structures, e.g. SubGrid submarines)

The beam also lights the blocks of chunk grids: block structures that move as their own grid (Hytale Update 8), such as a SubGrid submarine. Their blocks aren't part of the world, so the flashlight traces its cone through each grid nearby in the grid's own coordinates and puts invisible lamps into the grid itself. This works for any mod's grids; nothing is needed from the other mod.

## With SubGrid

This flashlight came out of the SubGrid submarine mod. Install either or both: with both, the flashlight lights the sub inside and out. They use their own block and item names (`DEL_Flash...` here) and leave each other's blocks alone.
