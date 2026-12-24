package dev.del.flashlight;

import com.hypixel.hytale.component.CommandBuffer;
import com.hypixel.hytale.component.Ref;
import com.hypixel.hytale.protocol.BlockMaterial;
import com.hypixel.hytale.protocol.ColorLight;
import com.hypixel.hytale.protocol.DrawType;
import com.hypixel.hytale.protocol.Opacity;
import com.hypixel.hytale.server.core.asset.type.blocktype.config.BlockType;
import com.hypixel.hytale.server.core.modules.entity.component.DynamicLight;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.world.World;
import com.hypixel.hytale.server.core.universe.world.chunk.BlockOperations;
import com.hypixel.hytale.server.core.universe.world.storage.ChunkGrid;
import com.hypixel.hytale.server.core.universe.world.storage.ChunkStore;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import org.joml.Vector3d;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 0.1.88: the flashlight's light, rewritten from scratch (owner: clear out the old modes; his hybrid design).
 *
 * Every 100 ms while the flashlight is held, rays across the beam's cone (out to {@link #range}, 100 blocks) find the
 * blocks it hits, and each gets a light level from a heat map of the cone: full in the middle and close up, falling to 0
 * at the cone's edge and at the far end. Then, as real changes in the world (so the server works out the light and every
 * player sees it):
 *  - every plain solid natural block (sand, stone, gravel...) hit is swapped for its glowing copy at that level. Copies
 *    are made at startup for each such block at every level 1-15 (0.1.107; was 5 levels, 15 / 12 / 9 / 6 / 3)
 *    (DEL_FlashGlow15_Soil_Sand ...); a level
 *    that rounds to 0 leaves the block as it is. The copies' opacity is Transparent: the game never lets light out of
 *    an opaque block, even its own (0.1.83's probe).
 *  - plants, coral, shells and anything else that isn't a plain solid block get an invisible lamp (DEL_FlashLamp1..14,
 *    DEL_FlashLamp = 15) in an open cell fixed next to them, while they're in the beam.
 *  - mobs in the beam carry a light themselves (DynamicLight), so the mob itself is lit (a lamp in their cell lit the
 *    ground round them but not them).
 * Nothing changes while the holder keeps still (aim within aimDeg, eyes within aimMove): any change makes the game work
 * the area's light out again, which shows as a blink. 0.1.107: the exposed natural blocks round each ray's hit are lit
 * too (fill), and everything fades toward its level by fadeUp / fadeDown levels a trace instead of popping on and off
 * (the beam just left: fades out; holdMs, now 0 by default, delays that). Everything placed is put
 * back when the beam leaves, the flashlight is put away, the holder leaves, or the light is switched off; lit_real.txt
 * lists what's placed so leftovers from a crash are put back when a player next gets into that world.
 */
final class LitBlocks {
    // settings (commands in FlashlightPlugin; all until restart)
    static volatile boolean enabled = true;
    static volatile double range = 100;
    static volatile boolean heat = true;
    static volatile int plantCount = 40, plantSpacing = 2, mobCount = 6;
    /** 0.1.102: lamps where the beam crosses the water's surface (owner: show the light on the surface). */
    static volatile boolean waterSurface = true;
    static volatile int surfaceCount = 250, surfaceSpacing = 1;
    static volatile int surfaceFill = 64;   // 0.1.126: how far (cells) the surface light spreads from the rays' crossings   // 0.1.107: 250 (gap fill finds more surface cells; was 150)
    /** 0.1.103: how far down / up the light goes, in degrees (the third-person arm stops about here). */
    static volatile double maxDown = 60, maxUp = 90;   // 0.1.114: down 60 (owner tested /sublitdown 60: matches the cone; was 80). 0.1.106: no up limit (was 70)
    static volatile long holdMs = 0;     // 0.1.107: 0, the fade (fadeDown) now does this job (0.1.94: owner picked 120)
    static volatile double aimMove = 0.35, aimDeg = 2.5;

    // 0.1.107 (owner's video: the lit patch steps in brightness): glowing copies at every level 1-15 (were 15/12/9/6/3)
    static final int[] LEVELS = {15, 14, 13, 12, 11, 10, 9, 8, 7, 6, 5, 4, 3, 2, 1};
    /** 0.1.107: levels a thing may rise / fall per trace (every EVERY), so light fades in and out over a few traces
     *  instead of popping on and off. /sublitfade <up> <down>; 15 15 = no fade. */
    static volatile int fadeUp = 8, fadeDown = 6;   // 0.1.142: owner tested /sublitfadein 8 /sublitfadeout 6: smoother (half the block changes while sweeping; was 5 / 3)
    /** 0.1.107: the rays are a few blocks apart far off (more on ground seen at a slant), so ground between two rays'
     *  hits stayed dark, and which blocks a ray landed on changed with every small turn (blinking, stripes). Now each
     *  ray hit also lights the exposed blocks around it, out to this many steps, by where they sit in the cone.
     *  /sublitfill <0-6>; 0 = rays only, as before. */
    static volatile int fill = 3;
    static final double HALF_ANGLE = Math.atan(480.0 / 1280);   // 0.1.101: the flashlight model's cone, 480 out over 1280 along (20.6 deg; 0.1.99: 240, 10.6 deg)
    static final int GRID = 27;                               // rays across the cone (27 x 27, inside the circle; 0.1.107, was 19)
    static final long EVERY = 50_000_000L;                    // 0.1.93: 20 traces a second (was 10; the light trailed fast sweeps)
    /** 0.1.93: aim this far ahead along the way the view is turning (ms), so the light lands where the beam will be
     *  by the time the world has re-lit and the client has the change. /sublitlead. */
    static volatile int leadMs = 60;   // 0.1.94: owner tested and picked 60 (0.1.93: 120)
    /** 0.1.93: block light spreads about 1 level a block in every direction, so a level-15 block lights ~14 blocks
     *  round it: near the player, where the cone is 2-3 blocks wide, that made a round blob far wider than the beam.
     *  A block's level is now capped at (blocks it is inside the cone's edge) + bleed, so the light runs out at the
     *  edge (plus a little soft spill). /sublitbleed (15 = no cap, as 0.1.92). */
    static volatile int bleed = 10;   // 0.1.94: owner tested and picked 10 (0.1.93: 3)
    static final String GLOW_PREFIX = "DEL_FlashGlow";
    static final String LAMP_NAME = "DEL_FlashLamp";
    static final String EMPTY_NAME = BlockType.EMPTY_KEY;
    static final int SET = com.hypixel.hytale.server.core.universe.world.SetBlockSettings.NO_SET_FILLER
        | com.hypixel.hytale.server.core.universe.world.SetBlockSettings.NO_BREAK_FILLER
        | com.hypixel.hytale.server.core.universe.world.SetBlockSettings.NO_SEND_PARTICLES
        | com.hypixel.hytale.server.core.universe.world.SetBlockSettings.NO_SEND_AUDIO
        | com.hypixel.hytale.server.core.universe.world.SetBlockSettings.NO_DROP_ITEMS;

    private LitBlocks() { }

    /** Block types this mod (or SubGrid, if it's installed too) made itself: never lit or copied. */
    static boolean ours(String id) { return id != null && (id.startsWith("DEL_Flash") || id.startsWith("SubGrid_")); }

    static String glowName(int level, String base) { return GLOW_PREFIX + level + "_" + base; }

    static String lampName(int level) { return level >= 15 ? LAMP_NAME : LAMP_NAME + Math.max(1, level); }

    // ------------------------------------------------------------------------------------------------------------
    // Glowing copies, made at startup

    private static volatile boolean copiesMade;
    static volatile int copyBases, copyTypes;

    /** Which blocks get glowing copies: plain solid natural ones (what the sea floor, caves and reefs are made of). */
    static boolean natural(String id) {
        if (id.startsWith("Soil_") || id.startsWith("Rock_") || id.startsWith("Ore_") || id.startsWith("Rubble_")) return true;
        String l = id.toLowerCase(java.util.Locale.ROOT);
        return l.contains("coral") || l.contains("sand") || l.contains("gravel");
    }

    static boolean solidCube(BlockType t) {
        return t != null && t.getDrawType() == DrawType.Cube && t.getMaterial() == BlockMaterial.Solid;
    }

    /**
     * For every plain solid natural block type, a copy per level in LEVELS (BlockType.clone, light set, opacity
     * Transparent), loaded into the asset store under our pack. Refused if a player is already online (adding block
     * types then is sent to their game live, which crashed it in 0.1.77's pool).
     */
    static synchronized void makeCopies() {
        if (copiesMade) return;
        var map = BlockType.getAssetMap();
        if (map.getIndexOrDefault("Soil_Sand", -1) < 0) return;
        copiesMade = true;
        if (com.hypixel.hytale.server.core.universe.Universe.get() != null
            && com.hypixel.hytale.server.core.universe.Universe.get().getPlayerCount() > 0) {
            Cells.log("[Flashlight] glow copies: not made, a player is already online (they're made before anyone joins)");
            return;
        }
        long t0 = System.nanoTime();
        try {
            java.lang.reflect.Field lightF = BlockType.class.getDeclaredField("light");
            lightF.setAccessible(true);
            java.lang.reflect.Field opacityF = BlockType.class.getDeclaredField("opacity");
            opacityF.setAccessible(true);
            List<BlockType> out = new ArrayList<>();
            int bases = 0;
            for (BlockType b : new ArrayList<>(map.getAssetMap().values())) {
                String id = b.getId();
                if (id == null || id.startsWith("*") || ours(id) || !natural(id) || !solidCube(b)) continue;
                bases++;
                for (int lv : LEVELS) {
                    String nm = glowName(lv, id);
                    if (map.getIndexOrDefault(nm, -1) >= 0) continue;
                    BlockType c = b.clone(nm);
                    lightF.set(c, new ColorLight((byte) 0, (byte) lv, (byte) lv, (byte) lv));
                    opacityF.set(c, Opacity.Transparent);
                    out.add(c);
                }
            }
            String pack = map.getAssetPack(LAMP_NAME);
            if (pack == null) { Cells.log("[Flashlight] glow copies: our asset pack wasn't found"); return; }
            BlockType.getAssetStore().loadAssets(pack, out);
            int made = 0;
            for (BlockType c : out) if (map.getIndexOrDefault(c.getId(), -1) >= 0) made++;
            copyBases = bases;
            copyTypes = made;
            Cells.log("[Flashlight] glow copies: %d block types (%d solid natural blocks x %d levels) made in %d ms",
                made, bases, LEVELS.length, (System.nanoTime() - t0) / 1_000_000);
        } catch (Throwable e) {
            Cells.log("[Flashlight] glow copies: making them failed: %s", e);
        }
    }

    static void startCopyMaker() {
        Thread th = new Thread(() -> {
            for (int i = 0; i < 480 && !copiesMade; i++) {
                if (BlockType.getAssetMap() != null && BlockType.getAssetMap().getIndexOrDefault("Soil_Sand", -1) >= 0) {
                    try { Thread.sleep(1500); } catch (InterruptedException ignored) { return; }   // let the load settle
                    makeCopies();
                    return;
                }
                try { Thread.sleep(250); } catch (InterruptedException ignored) { return; }
            }
            if (!copiesMade) Cells.log("[Flashlight] glow copies: the game's block types never came in (2 min)");
        }, "Flashlight-glow-copies");
        th.setDaemon(true);
        th.start();
    }

    // ------------------------------------------------------------------------------------------------------------
    // State

    private static final class Seen {
        long at, mobAt;
        double[] lastYP; long lastDirAt;   // 0.1.106: last trace's real look yaw and pitch (radians), for the lead
        double[] aim;   // eye x y z and unit direction of the last trace that wasn't held still
        double[] aimBeam;   // 0.1.115: the beam's gain, shape, size and reach at that trace
        Map<Long, int[]> target = new HashMap<>();   // 0.1.107: what the last real trace wanted lit {kind, level} (held still keeps it)
    }
    private static final Map<UUID, Seen> PLAYERS = new ConcurrentHashMap<>();

    /** Something placed in the world: a glowing copy (kind 0) or a plant lamp (kind 1). */
    private static final class Placed {
        UUID owner; World world; String worldName;
        int kind, level;   // level: what's in the world (0.1.140: the owner's own level combined with the guests')
        int own;           // 0.1.140: the owner beam's own (faded) level
        /** 0.1.140: other beams lighting this same cell: beam -> {level, when (ns)}. */
        final Map<UUID, long[]> guests = new HashMap<>();
        int orig, rot, lit;
        String origName, litName;
        long lastHit;
    }
    /** World cell -> what's placed there (any player's). */
    private static final Map<Long, Placed> PLACED = new HashMap<>();

    /** Mobs carrying a light we gave them. */
    private static final class MobLight { UUID owner; int level; }
    private static final Map<Ref<EntityStore>, MobLight> MOBS = new ConcurrentHashMap<>();

    private static java.nio.file.Path file;

    // report (every 3 s while lighting)
    private static long reportAt, rTraceNs, rApplyNs;
    private static int rTraces, rHits, rFrozen, rChanged, rPlaced, rPutBack, rRelevel, rFailed, rFading, rReplaced;
    private static int rGuestShow, rHandOver, rShared;   // 0.1.141
    private static int rSkipped;   // 0.1.143
    static int errors;
    static volatile String last = "nothing yet";

    static void initFile(java.nio.file.Path dataDirectory) {
        file = dataDirectory.resolve("lit_real.txt");
    }

    static void error(RuntimeException e) {
        if (errors++ < 5) {
            StackTraceElement[] st = e.getStackTrace();
            Cells.log("[Flashlight] flashlight light failed: %s at %s", e, st.length > 0 ? st[0] : "?");
        }
    }

    static synchronized String status() {
        int blocks = 0, lamps = 0;
        for (Placed p : PLACED.values()) if (p.kind == 0) blocks++; else lamps++;
        return "Flashlight light: " + (enabled ? "on" : "off") + ", reach " + (int) range + ", heat map " + (heat ? "on" : "off")
            + ", plant lamps up to " + plantCount + ", mob lights up to " + mobCount + ". " + copyTypes + " glow copies ("
            + copyBases + " blocks x " + LEVELS.length + " levels). Now: " + blocks + " glowing blocks, " + lamps + " lamps, "
            + MOBS.size() + " mob lights. " + errors + " errors. Last: " + last;
    }

    static synchronized void setEnabled(boolean on) {
        enabled = on;
        if (!on) releaseAll();
    }

    // ------------------------------------------------------------------------------------------------------------
    // Heat map

    /** 0..1. 0.1.92 (owner: the lit patch should be the V of the beam, fainter further out, soft at the edges): full
     *  across the middle FULL_R of the cone, a cosine down to 0 at its edge (was 1 - r^2, which left only the middle
     *  ~70% visibly lit), times (1 - along / range)^2 (was linear, so it hardly dimmed over the first 20 blocks). */
    static final double FULL_R = 0.55;
    static double heatAt(double along, double perp) {
        if (along <= 0) return 0;
        return heatR(along, perp / (along * Math.tan(HALF_ANGLE)));
    }

    // 0.1.114 (owner: the light on the ground is a circle inside the square beam; make it follow the beam's shape):
    // how far across the beam a point is, in the beam's own measure (1 = its edge), for the held flashlight's shape.
    // a, b: across the look (right, up) divided by along x tan(HALF_ANGLE). Square: the larger of the two (the square
    // beam is that wide); pixel: the notched square (corners cut where both are past 1 - PIX_NOTCH, as the model).
    static final int SH_ROUND = 0, SH_SQUARE = 1, SH_PIXEL = 2;
    static final double PIX_NOTCH = 0.4;
    static int shapeOfItem(String id) {
        // 0.1.134: the round flashlight is gone; the plain SubGrid_Flashlight is the square one now
        if (id == null) return SH_SQUARE;
        if (id.contains("_Pixel")) return SH_PIXEL;   // DEL_Flashlight_Pixel(_On)
        return SH_SQUARE;
    }
    static double shapeR(int shape, double a, double b) {
        if (shape == SH_ROUND) return Math.sqrt(a * a + b * b);
        double x = Math.abs(a), y = Math.abs(b), m = Math.max(x, y);
        if (shape == SH_SQUARE) return m;
        return Math.max(m, Math.min(x, y) / (1 - PIX_NOTCH));
    }
    /** this trace's shape and across-the-beam directions (right, up) */
    private static int curShape;
    private static double crx = 1, cry, crz, cvx, cvy = 1, cvz;
    /** 0.1.115: this trace's beam: half its width / height where it starts (blocks; 0 for the flashlight, which starts
     *  from a point at the lens), how far its light reaches, and its strength (1 = full; window beams: /subbeam
     *  brightness x daylight). */
    private static double curHalfW, curHalfH, curRange = 100, curGain = 1;
    private static int curGrid = GRID;   // 0.1.115: rays across (window beams use fewer; the gap fill covers between)
    static final int WINDOW_GRID = 17;

    /** 0..1 at r across the beam (1 = its edge), along blocks out (the flashlight's reach). */
    static double heatR(double along, double r) { return heatR(along, r, range); }
    static double heatR(double along, double r, double reach) {
        if (along <= 0) return 0;
        if (r >= 1) return 0;
        double across = r <= FULL_R ? 1 : 0.5 + 0.5 * Math.cos(Math.PI * (r - FULL_R) / (1 - FULL_R));
        double d = Math.max(0, 1 - along / reach);
        return across * d * d;
    }

    /** 0.1.92: the light starts at the flashlight's lens (right hand, held out), not the middle of the head, so it lines
     *  up with the beam drawn by the model (owner's anim: the lens sits about this far from the eyes). Blocks. */
    static volatile double lensRight = 0.25, lensDown = 0.35, lensAhead = 0.75;

    /** Glow level 0 / 3 / 6 / 9 / 12 / 15 for a heat; a placed one keeps its level until the heat is 2 levels away. */
    static int glowLevel(double h, int old) {
        return glowLevel(h, old, 99);
    }
    static int glowLevel(double h, int old, double cap) {
        // 0.1.107: every level (copies at 1-15 now); keeps the old one while the heat is within 0.75 of it
        double raw = Math.max(0, Math.min(Math.min(heat ? 15 * h : (h > 0 ? 15 : 0), cap), 15));
        if (old > 0 && Math.abs(raw - old) < 0.75) return old;
        return (int) Math.round(raw);
    }

    /** Lamp level 0..15 for a heat; a placed one keeps its level while within 1. */
    static int lampLevel(double h, int old) {
        return lampLevel(h, old, 99);
    }
    static int lampLevel(double h, int old, double cap) {
        double raw = Math.max(0, Math.min(Math.min(heat ? 15 * h : (h > 0 ? 15 : 0), cap), 15));
        if (old > 0 && Math.abs(raw - old) < 0.75) return old;   // 0.1.107: was "within 1 level" (steps of 2)
        return (int) Math.round(raw);
    }

    // ------------------------------------------------------------------------------------------------------------
    // Each trace

    /** The flashlight's holder: trace the beam and light what it hits (every EVERY ns). World thread. */
    static synchronized void flashlight(PlayerRef pr, Vector3d eye, Vector3d dir, World world, int shape) {
        Seen s = PLAYERS.computeIfAbsent(pr.getUuid(), k -> new Seen());
        long now = System.nanoTime();
        if (s.at != 0 && now - s.at < EVERY) return;
        s.at = now;
        double len = Math.sqrt(dir.x * dir.x + dir.y * dir.y + dir.z * dir.z);
        if (len < 1e-6) return;
        double dx = dir.x / len, dy = dir.y / len, dz = dir.z / len;
        // 0.1.101: the look's up / down angle, for the report (third person vs first person check)
        double pitchDeg = Math.toDegrees(Math.asin(Math.max(-1, Math.min(1, dy))));
        rPitchMin = Math.min(rPitchMin, pitchDeg); rPitchMax = Math.max(rPitchMax, pitchDeg);
        // 0.1.106 (owner: looking down fast, the light briefly went all the way down before the down limit
        // caught it): the lead now works in angles. The look's yaw and pitch are led on along how they're turning
        // (yaw by at most 35 degrees), then the pitch is limited to -maxDown..maxUp, so the led aim can't run past
        // straight down and flip round (it was led on as a vector, which near the bottom swung past vertical, and
        // only then limited). Was 0.1.93's vector lead + 0.1.103's limit.
        double yaw = Math.atan2(dx, dz), pitch = Math.asin(Math.max(-1, Math.min(1, dy)));
        if (s.lastYP != null && leadMs > 0) {
            double dt = (now - s.lastDirAt) / 1e6;
            if (dt > 1 && dt < 300) {
                double k = leadMs / dt;
                double dyaw = yaw - s.lastYP[0];
                while (dyaw > Math.PI) dyaw -= 2 * Math.PI;
                while (dyaw < -Math.PI) dyaw += 2 * Math.PI;
                double lim35 = Math.toRadians(35);
                yaw += Math.max(-lim35, Math.min(lim35, dyaw * k));
                pitch += Math.max(-lim35, Math.min(lim35, (pitch - s.lastYP[1]) * k));
            }
        }
        s.lastYP = new double[]{Math.atan2(dx, dz), Math.asin(Math.max(-1, Math.min(1, dy)))};
        s.lastDirAt = now;
        pitch = Math.max(-Math.toRadians(maxDown), Math.min(Math.toRadians(maxUp), pitch));
        dx = Math.sin(yaw) * Math.cos(pitch); dy = Math.sin(pitch); dz = Math.cos(yaw) * Math.cos(pitch);
        // 0.1.92: from the lens: right of the look (forward x up, flat), down, and ahead along the look
        double hx = -dz, hz = dx, hlen = Math.sqrt(hx * hx + hz * hz);
        if (hlen > 1e-6) { hx /= hlen; hz /= hlen; } else { hx = 0; hz = 0; }
        eye = new Vector3d(eye.x + hx * lensRight + dx * lensAhead,
                           eye.y - lensDown + dy * lensAhead,
                           eye.z + hz * lensRight + dz * lensAhead);
        UUID me = pr.getUuid();
        // 0.1.114: the beam's shape and its across directions: right (level) and up (right x look... flipped to point up)
        curShape = shape;
        if (hlen > 1e-6) { crx = hx; cry = 0; crz = hz; } else { crx = 1; cry = 0; crz = 0; }
        cvx = cry * dz - crz * dy; cvy = crz * dx - crx * dz; cvz = crx * dy - cry * dx;
        double cvl = Math.sqrt(cvx * cvx + cvy * cvy + cvz * cvz);
        if (cvl > 1e-9) { cvx /= cvl; cvy /= cvl; cvz /= cvl; }
        GridLit.trace(me, world, eye.x, eye.y, eye.z, dx, dy, dz, shape,
            new double[]{crx, cry, crz}, new double[]{cvx, cvy, cvz});   // the same cone on chunk grids (their own blocks)
        curHalfW = 0; curHalfH = 0; curRange = range; curGain = 1;
        cast(s, me, world, eye, dx, dy, dz, now);
        report(now);
    }

    /**
     * 0.1.115 (owner: the sub's window beams should light like the flashlight, not with point lights): one window
     * beam's light, as the flashlight's (glowing copies, plant lamps, the water's surface; gap fill and fade), from
     * the middle of its window group (o, just outside the glass), along d, its width along r. Its light starts as wide
     * as the beam (halfW x halfH blocks) and widens at the cone's angle. Each beam has its own owner id; every
     * WINDOW_EVERY ns at most. World thread (the sub's tick).
     */
    static final long WINDOW_EVERY = 150_000_000L;
    static synchronized void windowBeam(UUID owner, World world, double ox, double oy, double oz, double dx, double dy, double dz,
                                        double rx, double ry, double rz, int shape, double halfW, double halfH, double reach, double gain) {
        if (!enabled || world == null) return;
        Seen s = PLAYERS.computeIfAbsent(owner, k -> new Seen());
        long now = System.nanoTime();
        if (s.at != 0 && now - s.at < WINDOW_EVERY) return;
        s.at = now;
        double dl = Math.sqrt(dx * dx + dy * dy + dz * dz), rl = Math.sqrt(rx * rx + ry * ry + rz * rz);
        if (dl < 1e-9 || rl < 1e-9) return;
        dx /= dl; dy /= dl; dz /= dl; rx /= rl; ry /= rl; rz /= rl;
        curShape = shape; crx = rx; cry = ry; crz = rz;
        cvx = cry * dz - crz * dy; cvy = crz * dx - crx * dz; cvz = crx * dy - cry * dx;
        double cvl = Math.sqrt(cvx * cvx + cvy * cvy + cvz * cvz);
        if (cvl > 1e-9) { cvx /= cvl; cvy /= cvl; cvz /= cvl; }
        curHalfW = halfW; curHalfH = halfH; curRange = reach; curGain = gain; curGrid = WINDOW_GRID;
        try { cast(s, owner, world, new Vector3d(ox, oy, oz), dx, dy, dz, now); }
        finally { curHalfW = 0; curHalfH = 0; curRange = range; curGain = 1; curGrid = GRID; }
        report(now);
    }

    /** 0.1.115: a window beam is gone (switched off, windows changed, sub gone): put back all it lit. */
    static synchronized void releaseBeam(UUID owner) {
        release(owner);
        PLAYERS.remove(owner);
    }

    /** The light of one beam (this trace's shape, size, reach and strength are in the cur... fields). */
    private static void cast(Seen s, UUID me, World world, Vector3d eye, double dx, double dy, double dz, long now) {
        BlockReader r = new BlockReader(world.getChunkStore());
        var map = BlockType.getAssetMap();

        long t0 = System.nanoTime();
        Set<Long> surf = new HashSet<>();   // 0.1.102: open cells where rays cross the water's surface
        var fluids = new com.hypixel.hytale.server.core.universe.world.accessor.SectionReader(world.getChunkStore());
        Map<Long, Long> hits = trace(r, fluids, eye, dx, dy, dz, surf);
        rTraceNs += System.nanoTime() - t0;
        rTraces++;
        rHits += hits.size();

        boolean frozen = false;
        if (s.aim != null) {
            double mx = eye.x - s.aim[0], my = eye.y - s.aim[1], mz = eye.z - s.aim[2];
            double cos = dx * s.aim[3] + dy * s.aim[4] + dz * s.aim[5];
            frozen = mx * mx + my * my + mz * mz < aimMove * aimMove && cos > Math.cos(Math.toRadians(aimDeg));
            // 0.1.115: and the beam itself is the same (a window beam's brightness, daylight, shape or size)
            double[] beam = {curGain, curShape, curHalfW, curHalfH, curRange};
            if (frozen && !java.util.Arrays.equals(beam, s.aimBeam)) frozen = false;
        }
        // 0.1.107: first what the beam wants lit now (target: cell -> {kind, level}), then every placed thing steps
        // toward its target by at most fadeUp / fadeDown levels (fade in / out instead of popping on and off)
        Map<Long, int[]> target;
        if (frozen) {
            // 0.1.91: holding still keeps what the last real trace wanted (a slow sweep that's mostly "held still"
            // used to keep everything ever lit, painting the ground)
            rFrozen++;
            target = s.target;
            for (long k : target.keySet()) {
                Placed p = PLACED.get(k);
                if (p != null && p.owner.equals(me)) p.lastHit = now;
            }
        } else {
            target = new HashMap<>();
            List<long[]> plants = new ArrayList<>();   // {cell, score bits, level}
            Set<Long> lampCells = new HashSet<>();
            Map<Long, Integer> glowDepth = new HashMap<>();   // natural blocks lit: how many steps from a ray's hit
            java.util.ArrayDeque<Long> queue = new java.util.ArrayDeque<>();
            for (var hit : hits.entrySet()) {
                long hk = hit.getKey();
                int x = Cells.unX(hk), y = Cells.unY(hk), z = Cells.unZ(hk);
                Placed had = PLACED.get(hk);   // 0.1.140: another beam's cell is shared, not skipped
                int id = had != null && had.kind == 0 ? had.orig : r.id(x, y, z);
                if (id == BlockType.EMPTY_ID) continue;
                if (glowable(id)) {
                    // a plain solid natural block: its glowing copy (and, below, the exposed ones round it)
                    if (glowDepth.containsKey(hk)) continue;
                    if (had == null && r.filler(x, y, z) != 0) continue;
                    int lv = glowAt(hk, had, me, eye, dx, dy, dz);
                    if (lv <= 0) continue;
                    target.put(hk, new int[]{0, lv});
                    glowDepth.put(hk, 0);
                    queue.add(hk);
                } else {
                    BlockType t = map.getAsset(id);
                    if (t == null || t.getId() == null || ours(t.getId())) continue;
                    // plants, coral, shells...: a lamp in an open cell fixed next to it
                    long k = lampCell(r, hk, hit.getValue(), eye);
                    if (k == Long.MIN_VALUE || !lampCells.add(k)) continue;
                    Placed hl = PLACED.get(k);
                    if (hl != null && hl.kind != 1) continue;
                    double h = heatOf(k, eye, dx, dy, dz), cap = capOf(k, eye, dx, dy, dz);
                    int lv = lampLevel(h, prevOf(hl, me), cap);
                    if (lv <= 0) continue;
                    // 0.1.141: adding to another beam's lamp places nothing, so it doesn't use this beam's plantCount
                    if (hl != null && !hl.owner.equals(me)) { target.put(k, new int[]{1, lv}); continue; }
                    plants.add(new long[]{k, Double.doubleToLongBits(-h - (prevOf(hl, me) > 0 ? 1000 : 0)), lv});
                }
            }
            // 0.1.107 gap fill: from each lit natural block, its neighbours (faces and edges) that are natural too,
            // show a face to the lens, and are in the cone, out to `fill` steps; each lit by its own place in the cone
            int fillN = fill, budget = 6000;
            while (!queue.isEmpty() && budget > 0) {
                long ck = queue.poll();
                int d = glowDepth.get(ck);
                if (d >= fillN) continue;
                int cx = Cells.unX(ck), cy = Cells.unY(ck), cz = Cells.unZ(ck);
                for (int ox = -1; ox <= 1; ox++) for (int oy = -1; oy <= 1; oy++) for (int oz = -1; oz <= 1; oz++) {
                    int n = Math.abs(ox) + Math.abs(oy) + Math.abs(oz);
                    if (n == 0 || n == 3) continue;
                    int x = cx + ox, y = cy + oy, z = cz + oz;
                    long nk = Cells.key(x, y, z);
                    if (glowDepth.containsKey(nk)) continue;
                    glowDepth.put(nk, fillN + 1);   // looked at (not lit unless set below)
                    budget--;
                    Placed had = PLACED.get(nk);
                    if (had != null && had.kind != 0) continue;
                    int id = had != null ? had.orig : r.id(x, y, z);
                    if (id == BlockType.EMPTY_ID || !glowable(id)) continue;
                    if (had == null && r.filler(x, y, z) != 0) continue;
                    if (!facesLens(r, x, y, z, eye)) continue;
                    int lv = glowAt(nk, had, me, eye, dx, dy, dz);
                    if (lv <= 0) continue;
                    target.put(nk, new int[]{0, lv});
                    glowDepth.put(nk, d + 1);
                    queue.add(nk);
                }
            }
            // plant lamps: brightest first (placed ones first), plantSpacing apart, up to plantCount
            plants.sort((a, b) -> Double.compare(Double.longBitsToDouble(a[1]), Double.longBitsToDouble(b[1])));
            List<Long> got = new ArrayList<>();
            for (long[] c : plants) {
                if (got.size() >= plantCount) break;
                long k = c[0];
                if (target.containsKey(k) || near(got, k, plantSpacing)) continue;
                target.put(k, new int[]{1, (int) c[2]});
                got.add(k);
            }
            // 0.1.102: the water's surface where the beam crosses it: lamps there, brightest first, surfaceSpacing apart,
            // up to surfaceCount (their own budget, apart from plants). 0.1.107: the rays' crossings plus the surface
            // cells round them out to `fill` steps (the same layer: air over water, or water under air)
            Map<Long, Integer> sd = new HashMap<>();
            java.util.ArrayDeque<Long> sq = new java.util.ArrayDeque<>();
            // 0.1.128 (owner: the two long side windows still flicker as the sub bobs): they sit at the waterline, so
            // when the sub bobs down their level beams start under the water and never cross the surface (no ray
            // crossings, nothing to spread from: dark), and back up they do (lit). Also seed from the surface right
            // above or below the beam's middle line, and count a surface cell as in the beam when the beam passes
            // within SURF_REACH blocks under or over it (surfHeat).
            if (waterSurface) {
                for (double t = 1; t <= curRange; t += 1) {
                    int px = (int) Math.floor(eye.x + dx * t), py = (int) Math.floor(eye.y + dy * t), pz = (int) Math.floor(eye.z + dz * t);
                    for (int oy = -SURF_REACH - 1; oy <= SURF_REACH + 1; oy++) {
                        int y = py + oy;
                        boolean w0 = wet(fluids, px, y, pz);
                        if (wet(fluids, px, w0 ? y + 1 : y - 1, pz) == w0) continue;   // not at the surface
                        long k = Cells.key(px, y, pz);
                        if (open(r, k) && surfHeat(k, eye, dx, dy, dz) > 0) surf.add(k);
                    }
                }
            }
            // 0.1.131 (owner: after diving and rising, no light on the water until the world is reopened; tilting the sub
            // up brings some back): lamps were also going into the water's top layer (crossings from below, 0.1.128's
            // seeds), and the game keeps taking blocks out of water cells (0.1.130's check found ~160 a second gone and
            // put back, even while just floating). Every surface lamp now goes in the air cell right above the water.
            {
                Set<Long> air = new HashSet<>();
                for (long k : surf) {
                    int x = Cells.unX(k), y = Cells.unY(k), z = Cells.unZ(k);
                    if (wet(fluids, x, y, z)) {
                        if (wet(fluids, x, y + 1, z)) continue;   // not the top of the water
                        k = Cells.key(x, y + 1, z);
                    } else if (!wet(fluids, x, y - 1, z)) continue;   // not just above the water
                    if (open(r, k)) air.add(k);
                }
                surf.clear();
                surf.addAll(air);
            }
            for (long k : surf) { sd.put(k, 0); sq.add(k); }
            // 0.1.126 (owner: a dark line across every beam's light on the water, nearer the hull when the sub bobs down,
            // ~15 blocks out when it bobs up): rays close to level cross the surface far apart (distance = height /
            // tan(angle)), more than 2 x fill cells between rows, so a band between them stayed dark, at a distance set
            // by the window's height. The surface is now filled out from the crossings as far as the beam reaches
            // (surfaceFill steps; heatOf > 0 keeps it inside the beam), so its whole footprint is lit.
            int sBudget = 16000, sFill = Math.max(fillN, surfaceFill);
            while (!sq.isEmpty() && sBudget > 0) {
                long ck = sq.poll();
                int d = sd.get(ck);
                if (d >= sFill) continue;
                int cx = Cells.unX(ck), cy = Cells.unY(ck), cz = Cells.unZ(ck);
                boolean wet = wet(fluids, cx, cy, cz);
                for (int[] o : FLAT4) {
                    int x = cx + o[0], z = cz + o[1];
                    long nk = Cells.key(x, cy, z);
                    if (sd.containsKey(nk)) continue;
                    sd.put(nk, sFill + 1);
                    sBudget--;
                    if (wet(fluids, x, cy, z) != wet) continue;
                    if (wet(fluids, x, wet ? cy + 1 : cy - 1, z) == wet) continue;   // not at the surface
                    if (!open(r, nk)) continue;
                    if (surfHeat(nk, eye, dx, dy, dz) <= 0) continue;   // 0.1.128: within SURF_REACH of the beam
                    surf.add(nk);
                    sd.put(nk, d + 1);
                    sq.add(nk);
                }
            }
            List<long[]> sl = new ArrayList<>();
            for (long k : surf) {
                if (target.containsKey(k)) continue;
                Placed hl = PLACED.get(k);
                if (hl != null && hl.kind != 1) continue;
                if (hl == null && !open(r, k)) continue;
                long hk2 = surfCell(k, eye, dx, dy, dz);   // 0.1.128: the beam's cell nearest above / below
                double h = heatOf(hk2, eye, dx, dy, dz), cap = capOf(hk2, eye, dx, dy, dz);
                int lv = lampLevel(h, prevOf(hl, me), cap);
                if (lv <= 0) continue;
                // 0.1.141 (owner: 0.1.140 lagged; its log had ~20x the block changes of 0.1.139): another beam's lamps
                // counted against this beam's surfaceCount, so overlapping beams kept pushing each other's cells out of
                // their 250 (put back, placed again, handed over, every trace). Adding to another beam's lamp places
                // nothing, so it's now outside the budget.
                if (hl != null && !hl.owner.equals(me)) { target.put(k, new int[]{1, lv}); continue; }
                // 0.1.138 (owner: 0.1.137, the 0.1.125 light code, brings the light back after a dive, so 0.1.126+ broke
                // it): only surfaceCount lamps per beam, and placed ones came first whatever their brightness (+1000).
                // Before 0.1.126 a beam had few surface cells and never reached the cap; 0.1.126's spread gives it
                // thousands, so the lamps placed far out during a dive kept all 250 places after rising and the bright
                // water by the hull never got one (0.1.136 log: 2000 lamps, nothing changing). Placed ones now only win
                // when about as bright (PLACED_EDGE: 25% more heat), enough not to flicker at the cap.
                sl.add(new long[]{k, Double.doubleToLongBits(-h * (prevOf(hl, me) > 0 ? 1 + PLACED_EDGE : 1)), lv});
            }
            sl.sort((a, b) -> Double.compare(Double.longBitsToDouble(a[1]), Double.longBitsToDouble(b[1])));
            List<Long> sgot = new ArrayList<>();
            for (long[] c : sl) {
                if (sgot.size() >= surfaceCount) break;
                long k = c[0];
                if (target.containsKey(k) || (surfaceSpacing > 1 && near(sgot, k, surfaceSpacing))) continue;
                target.put(k, new int[]{1, (int) c[2]});
                sgot.add(k);
            }
            for (long k : target.keySet()) {
                Placed p = PLACED.get(k);
                if (p != null && p.owner.equals(me)) p.lastHit = now;
            }
            s.aim = new double[]{eye.x, eye.y, eye.z, dx, dy, dz};
            s.aimBeam = new double[]{curGain, curShape, curHalfW, curHalfH, curRange};
            s.target = target;
        }
        // step toward the target
        Map<Long, int[]> want = new HashMap<>();   // cell -> {kind, own level} this trace
        Map<Long, Integer> guest = new HashMap<>();   // 0.1.140: other beams' cells this beam adds light to
        int up = Math.max(1, fadeUp), down = Math.max(1, fadeDown);
        for (var en : target.entrySet()) {
            long k = en.getKey();
            int kind = en.getValue()[0], tl = en.getValue()[1];
            Placed p = PLACED.get(k);
            if (p != null && p.kind != kind) continue;
            boolean mine = p == null || p.owner.equals(me);
            int cur = Math.max(0, mine ? (p == null ? 0 : p.own) : prevOf(p, me));
            int nl = tl > cur ? Math.min(tl, cur + up) : Math.max(tl, cur - down);
            if (nl <= 0) continue;
            if (mine) want.put(k, new int[]{kind, nl}); else guest.put(k, nl);
        }
        for (var en : PLACED.entrySet()) {
            Placed p = en.getValue();
            long k = en.getKey();
            if (target.containsKey(k)) continue;
            if (!p.owner.equals(me)) {
                long[] g = p.guests.get(me);   // 0.1.140: a cell this beam was adding to fades out too
                if (g != null && g[0] - down > 0) guest.put(k, (int) g[0] - down);
                continue;
            }
            if (now - p.lastHit < holdMs * 1_000_000L) { want.put(k, new int[]{p.kind, p.own}); continue; }
            int nl = p.own - down;
            if (nl > 0) { want.put(k, new int[]{p.kind, nl}); rFading++; }
        }
        // 0.1.140: add this beam's light to the other beams' cells, and show it now (a window beam traces only every
        // 150 ms, so waiting for the owner made the flashlight's light trail its sweep there)
        List<Runnable> guestOps = new ArrayList<>();
        for (var en : PLACED.entrySet()) {
            Placed p = en.getValue();
            if (p.owner.equals(me)) continue;
            Integer g = guest.get(en.getKey());
            boolean had = p.guests.containsKey(me);
            if (g != null) p.guests.put(me, new long[]{g, now}); else if (had) p.guests.remove(me); else continue;
            if (showLevel(en.getKey(), p, shown(p, now), guestOps)) rGuestShow++;
        }
        apply(me, want, r, world, guestOps);
    }

    /** Put back what's not wanted, re-level what changed, place what's new: all in one world task (one relight). */
    /** 0.1.130: when each owner last checked its placed blocks were really still there. */
    private static final Map<UUID, Long> VERIFIED = new HashMap<>();
    static final long VERIFY_EVERY = 1_000_000_000L;

    private static void apply(UUID me, Map<Long, int[]> want, BlockReader r, World world, List<Runnable> guestOps) {
        var map = BlockType.getAssetMap();
        List<Runnable> ops = new ArrayList<>(guestOps);   // 0.1.140: the light this beam adds to other beams' cells
        boolean changed = !guestOps.isEmpty();
        // 0.1.130 (owner: after diving and coming back up, the beams' light on the water didn't come back until the
        // world was reopened; the log had 2000 lamps 'placed' and none placed again): something else (the water
        // round the sub as it dived) had taken our lamps out of the world, but PLACED still listed them, so they
        // were never put back. About once a second per beam: a wanted cell that PLACED says is lit but isn't is
        // placed again if it's free (lamp: empty; glow copy: still its original block), else forgotten.
        long vnow = System.nanoTime();
        Long vlast = VERIFIED.get(me);
        boolean verify = vlast == null || vnow - vlast >= VERIFY_EVERY;
        if (verify) VERIFIED.put(me, vnow);
        var it = PLACED.entrySet().iterator();
        while (it.hasNext()) {
            var en = it.next();
            Placed p = en.getValue();
            if (!p.owner.equals(me) || want.containsKey(en.getKey())) continue;
            long k = en.getKey();
            if (handOver(p, vnow)) {   // 0.1.140: another beam still lights it: it's theirs now, nothing goes dark
                rHandOver++;
                showLevel(k, p, shown(p, vnow), ops);
                changed = true;
                continue;
            }
            it.remove();
            ops.add(() -> putBack(k, p));
            changed = true;
        }
        for (var en : want.entrySet()) {
            long k = en.getKey();
            int kind = en.getValue()[0], level = en.getValue()[1];
            Placed had = PLACED.get(k);
            if (had != null && had.owner.equals(me)) {   // 0.1.140: own level in, the added-up level shown
                had.own = level;
                level = shown(had, vnow);
            }
            if (had != null && verify && had.owner.equals(me)) {
                int hx = Cells.unX(k), hy = Cells.unY(k), hz = Cells.unZ(k);
                int cur = r.id(hx, hy, hz);
                if (cur != had.lit) {
                    BlockType ct = cur == BlockType.EMPTY_ID ? null : map.getAsset(cur);
                    boolean ours = ct != null && ct.getId() != null && (ct.getId().startsWith(LAMP_NAME) || ct.getId().startsWith(GLOW_PREFIX));
                    boolean free = had.kind == 1 ? cur == BlockType.EMPTY_ID : cur == had.orig;
                    if (free || ours) {
                        String nm = had.kind == 0 ? glowName(level, had.origName) : lampName(level);
                        int nid = map.getIndexOrDefault(nm, -1);
                        if (nid >= 0) {
                            had.level = level; had.litName = nm; had.lit = nid;
                            Placed hp = had;
                            if (free) ops.add(() -> place(k, hp));
                            else ops.add(() -> relevel(k, hp, cur));   // another level of ours is there
                            rReplaced++;
                            changed = true;
                        }
                    } else {
                        PLACED.remove(k);   // something else is there now: leave it be
                        changed = true;
                    }
                    continue;
                }
            }
            if (had != null) {
                if (showLevel(k, had, level, ops)) changed = true;
                continue;
            }
            int x = Cells.unX(k), y = Cells.unY(k), z = Cells.unZ(k);
            Placed p = new Placed();
            p.owner = me; p.world = world; p.worldName = world.getName();
            p.kind = kind; p.level = level; p.own = level; p.lastHit = System.nanoTime();
            p.orig = r.id(x, y, z); p.rot = kind == 0 ? r.rotation(x, y, z) : 0;
            BlockType ot = map.getAsset(p.orig);
            p.origName = p.orig == BlockType.EMPTY_ID || ot == null || ot.getId() == null ? EMPTY_NAME : ot.getId();
            p.litName = kind == 0 ? glowName(level, p.origName) : lampName(level);
            p.lit = map.getIndexOrDefault(p.litName, -1);
            if (p.lit < 0) continue;
            PLACED.put(k, p);
            ops.add(() -> place(k, p));
            changed = true;
        }
        if (!ops.isEmpty()) {
            rChanged++;
            world.execute(() -> {
                long a0 = System.nanoTime();
                for (Runnable op : ops) op.run();
                synchronized (LitBlocks.class) { rApplyNs += System.nanoTime() - a0; }
            });
        }
        if (changed) save();
    }

    private static double rPitchMin = Double.POSITIVE_INFINITY, rPitchMax = Double.NEGATIVE_INFINITY;   // 0.1.101

    private static void report(long now) {
        if (now - reportAt < 3_000_000_000L) return;
        int blocks = 0, lamps = 0;
        for (Placed p : PLACED.values()) if (p.kind == 0) blocks++; else lamps++;
        last = String.format("%d traces, %d blocks hit (%.2f ms each); now %d glowing blocks, %d lamps, %d mob lights; "
                + "%d placed, %d put back, %d re-levelled, %d failed; %d traces changed things (%.1f ms of world time), %d held still",
            rTraces, rHits, rTraces == 0 ? 0.0 : rTraceNs / 1e6 / rTraces, blocks, lamps, MOBS.size(),
            rPlaced, rPutBack, rRelevel, rFailed, rChanged, rApplyNs / 1e6, rFrozen);
        last += String.format("; %d fading steps (fade %d up / %d down, fill %d)", rFading, fadeUp, fadeDown, fill);
        last += String.format("; %d found missing and put back", rReplaced);   // 0.1.130
        int shared = 0;
        for (Placed p : PLACED.values()) if (!p.guests.isEmpty()) shared++;
        last += String.format("; shared: %d cells lit by 2+ beams, %d re-levels from added light, %d handed over (add %.1f)",
            shared, rGuestShow, rHandOver, addLevels);   // 0.1.141
        rGuestShow = rHandOver = 0;
        last += String.format("; %d small steps skipped (step %d)", rSkipped, minStep);   // 0.1.143
        rSkipped = 0;
        last += String.format("; grids: %d lamps (%d placed, %d taken out, %d grid traces)", GridLit.lampCount(), GridLit.rPlaced, GridLit.rRemoved, GridLit.rSubs);
        GridLit.rPlaced = GridLit.rRemoved = GridLit.rSubs = 0;
        if (rPitchMin <= rPitchMax) last += String.format("; look %.0f..%.0f deg (+ up, - down)", rPitchMin, rPitchMax);
        rPitchMin = Double.POSITIVE_INFINITY; rPitchMax = Double.NEGATIVE_INFINITY;
        Cells.log("[Flashlight] flashlight light (last 3 s): %s", last);
        reportAt = now;
        rTraces = rHits = rFrozen = rChanged = rPlaced = rPutBack = rRelevel = rFailed = rFading = rReplaced = 0;
        rTraceNs = rApplyNs = 0;
    }

    /** Rays across the cone, cell by cell, to the first block. Returns hit cell -> the open cell before it (or MIN). */
    private static Map<Long, Long> trace(BlockReader r, com.hypixel.hytale.server.core.universe.world.accessor.SectionReader fluids,
                                         Vector3d eye, double dx, double dy, double dz, Set<Long> surf) {
        Map<Long, Long> hits = new HashMap<>();
        double rx = crx, ry = cry, rz = crz, vx = cvx, vy = cvy, vz = cvz;   // 0.1.114: the beam's own across directions
        double tan = Math.tan(HALF_ANGLE), max = curRange;
        int grid = curGrid;
        for (int i = 0; i < grid; i++) {
            for (int j = 0; j < grid; j++) {
                double a = 2 * (i + 0.5) / grid - 1, b = 2 * (j + 0.5) / grid - 1;
                if (shapeR(curShape, a, b) > 1) continue;   // 0.1.114: the beam's shape (was the circle)
                double px = dx + (rx * a + vx * b) * tan, py = dy + (ry * a + vy * b) * tan, pz = dz + (rz * a + vz * b) * tan;
                double pl = Math.sqrt(px * px + py * py + pz * pz); px /= pl; py /= pl; pz /= pl;
                // 0.1.115: from across the beam's start (a window group's size; a point for the flashlight)
                double sxo = (rx * a * curHalfW + vx * b * curHalfH), syo = (ry * a * curHalfW + vy * b * curHalfH), szo = (rz * a * curHalfW + vz * b * curHalfH);
                double ox = eye.x + sxo + px * 0.6, oy = eye.y + syo + py * 0.6, oz = eye.z + szo + pz * 0.6;
                int cx = (int) Math.floor(ox), cy = (int) Math.floor(oy), cz = (int) Math.floor(oz);
                int sx = px > 0 ? 1 : -1, sy = py > 0 ? 1 : -1, sz = pz > 0 ? 1 : -1;
                double tdx = Math.abs(px) < 1e-9 ? Double.MAX_VALUE : 1 / Math.abs(px);
                double tdy = Math.abs(py) < 1e-9 ? Double.MAX_VALUE : 1 / Math.abs(py);
                double tdz = Math.abs(pz) < 1e-9 ? Double.MAX_VALUE : 1 / Math.abs(pz);
                double tx = Math.abs(px) < 1e-9 ? Double.MAX_VALUE : (px > 0 ? cx + 1 - ox : ox - cx) * tdx;
                double ty = Math.abs(py) < 1e-9 ? Double.MAX_VALUE : (py > 0 ? cy + 1 - oy : oy - cy) * tdy;
                double tz = Math.abs(pz) < 1e-9 ? Double.MAX_VALUE : (pz > 0 ? cz + 1 - oz : oz - cz) * tdz;
                long before = Long.MIN_VALUE;
                double t = 0;
                int wasWet = -1;   // 0.1.102: was the last cell water (1), not (0), unknown (-1)
                while (t + 0.6 <= max) {
                    long k = Cells.key(cx, cy, cz);
                    if (r.id(cx, cy, cz) != BlockType.EMPTY_ID && !isLamp(k)) {
                        if (r.filler(cx, cy, cz) == 0) hits.putIfAbsent(k, before);
                        break;
                    }
                    if (surf != null && waterSurface) {
                        int wet;
                        try { wet = fluids.getFluidId(cx, cy, cz) != 0 ? 1 : 0; } catch (RuntimeException e) { wet = 0; }
                        // crossing the surface: a lamp in the cell before it (the air above, or the water below)
                        if (wasWet >= 0 && wet != wasWet && before != Long.MIN_VALUE) surf.add(before);
                        wasWet = wet;
                    }
                    before = k;
                    if (tx <= ty && tx <= tz) { cx += sx; t = tx; tx += tdx; }
                    else if (ty <= tz) { cy += sy; t = ty; ty += tdy; }
                    else { cz += sz; t = tz; tz += tdz; }
                }
            }
        }
        return hits;
    }

    private static boolean isLamp(long k) {
        Placed p = PLACED.get(k);
        return p != null && p.kind == 1;
    }

    /** The open cell for a lamp lighting block hk: above if open, else the side facing the eyes, else the ray's own. */
    private static long lampCell(BlockReader r, long hk, Long front, Vector3d eye) {
        int x = Cells.unX(hk), y = Cells.unY(hk), z = Cells.unZ(hk);
        long up = Cells.key(x, y + 1, z);
        if (open(r, up)) return up;
        double ex = eye.x - (x + 0.5), ey = eye.y - (y + 0.5), ez = eye.z - (z + 0.5);
        long side;
        if (Math.abs(ex) >= Math.abs(ez) && Math.abs(ex) >= Math.abs(ey)) side = Cells.key(x + (ex > 0 ? 1 : -1), y, z);
        else if (Math.abs(ez) >= Math.abs(ey)) side = Cells.key(x, y, z + (ez > 0 ? 1 : -1));
        else side = Cells.key(x, y + (ey > 0 ? 1 : -1), z);
        if (open(r, side)) return side;
        if (front != null && front != Long.MIN_VALUE && open(r, front)) return front;
        return Long.MIN_VALUE;
    }

    /** Empty, or one of our lamps (any level). */
    private static boolean open(BlockReader r, long k) {
        if (r.id(Cells.unX(k), Cells.unY(k), Cells.unZ(k)) == BlockType.EMPTY_ID) return true;
        return isLamp(k);
    }


    // 0.1.107 helpers for the gap fill

    private static final int[][] FLAT4 = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};

    /** 0.1.128: how far (blocks) under or over a surface cell the beam may pass and still light it. */
    static volatile int SURF_REACH = 2;
    /**
     * 0.1.140 (owner: the flashlight's light vanished where it crossed the sub's window light on the water; a cell
     * already lit by one beam was skipped by every other): beams now share cells. The first beam owns the lamp or
     * glowing block; the others add their level as guests, and the cell shows the lights added together: brightness
     * grows by a factor per level, so two equal lights come out addLevels levels brighter than one, a much fainter one
     * adds next to nothing, and 15 stays the top. /sublitadd; 0 = the brighter one only.
     */
    static volatile double addLevels = 3;
    static final long GUEST_NS = 1_000_000_000L;   // a guest that hasn't traced for this long no longer counts

    /** 0.1.140: the level a cell shows: its owner's own level and its live guests', added. */
    static int shown(Placed p, long now) {
        if (p.guests.isEmpty()) return p.own;
        int max = p.own;
        double r = addLevels > 0 ? Math.pow(2, 1 / addLevels) : 0, sum = p.own > 0 ? Math.pow(r, p.own) : 0;
        var it = p.guests.values().iterator();
        while (it.hasNext()) {
            long[] g = it.next();
            if (now - g[1] > GUEST_NS) { it.remove(); continue; }
            int lv = (int) g[0];
            if (lv <= 0) continue;
            max = Math.max(max, lv);
            if (r > 0) sum += Math.pow(r, lv);
        }
        if (r <= 0 || sum <= 0) return Math.min(15, max);
        return (int) Math.max(1, Math.min(15, Math.round(Math.log(sum) / Math.log(r))));
    }

    /** 0.1.140: this beam's last level for a cell (its own if it owns it, its guest level if not; -1 if none). */
    private static int prevOf(Placed p, UUID me) {
        if (p == null) return -1;
        if (p.owner.equals(me)) return p.own;
        long[] g = p.guests.get(me);
        return g == null ? -1 : (int) g[0];
    }

    /** 0.1.140: the owner is done with a cell: hand it to its brightest live guest (true), else false (put it back). */
    private static boolean handOver(Placed p, long now) {
        UUID best = null; long bl = 0;
        for (var g : p.guests.entrySet()) {
            if (now - g.getValue()[1] > GUEST_NS || g.getValue()[0] <= bl) continue;
            best = g.getKey(); bl = g.getValue()[0];
        }
        if (best == null) return false;
        p.owner = best; p.own = (int) bl; p.guests.remove(best); p.lastHit = now;
        return true;
    }

    /**
     * 0.1.143 (owner: still a little hitching while sweeping; every brightness change is a block swap the client
     * relights round): a placed light only changes when its level moves by at least this much. A 1-level step can't
     * really be seen, and the fade steps (8 / 6) are bigger anyway. /sublitstep; 1 = every change, as before.
     */
    static volatile int minStep = 1;   // 0.1.144: owner: 2 left blotchy patterns and light patches that stayed after the flashlight moved on; back to every change

    /** 0.1.140: set a placed cell to a level, queueing the change in the world (false if nothing changes). */
    private static boolean showLevel(long k, Placed p, int level, List<Runnable> ops) {
        if (level == p.level || level <= 0) return false;
        if (Math.abs(level - p.level) < minStep) { rSkipped++; return false; }   // 0.1.143
        String nm = p.kind == 0 ? glowName(level, p.origName) : lampName(level);
        int nid = BlockType.getAssetMap().getIndexOrDefault(nm, -1);
        if (nid < 0) return false;
        int oldLit = p.lit;
        p.level = level; p.litName = nm; p.lit = nid;
        ops.add(() -> relevel(k, p, oldLit));
        return true;
    }

    /** 0.1.138: how much brighter a placed surface lamp counts when choosing the surfaceCount brightest. */
    static volatile double PLACED_EDGE = 0.25;
    /** The cell in this column, within SURF_REACH up or down, where the beam is strongest (k itself if none is lit). */
    private static long surfCell(long k, Vector3d eye, double dx, double dy, double dz) {
        int x = Cells.unX(k), y = Cells.unY(k), z = Cells.unZ(k);
        long best = k;
        double bh = heatOf(k, eye, dx, dy, dz);
        for (int d = 1; d <= SURF_REACH; d++)
            for (int sgn = -1; sgn <= 1; sgn += 2) {
                long c = Cells.key(x, y + sgn * d, z);
                double h = heatOf(c, eye, dx, dy, dz);
                if (h > bh) { bh = h; best = c; }
            }
        return best;
    }
    private static double surfHeat(long k, Vector3d eye, double dx, double dy, double dz) {
        return heatOf(surfCell(k, eye, dx, dy, dz), eye, dx, dy, dz);
    }
    private static final Map<Integer, Boolean> GLOWABLE = new HashMap<>();

    /** Has glowing copies (a plain solid natural block). Remembered per block id once the copies are made. */
    private static boolean glowable(int id) {
        Boolean b = GLOWABLE.get(id);
        if (b != null) return b;
        var map = BlockType.getAssetMap();
        BlockType t = map.getAsset(id);
        boolean g = t != null && t.getId() != null && !ours(t.getId())
            && map.getIndexOrDefault(glowName(15, t.getId()), -1) >= 0;
        if (copiesMade) GLOWABLE.put(id, g);
        return g;
    }

    private static double heatOf(long k, Vector3d eye, double dx, double dy, double dz) {
        double vx = Cells.unX(k) + 0.5 - eye.x, vy = Cells.unY(k) + 0.5 - eye.y, vz = Cells.unZ(k) + 0.5 - eye.z;
        double along = vx * dx + vy * dy + vz * dz;
        if (along <= 0) return 0;
        return heatR(along, acrossOf(vx, vy, vz, along), curRange) * curGain;
    }

    /** 0.1.114: how far across the beam (1 = its edge) the offset v from the lens is, in this trace's shape. */
    private static double acrossOf(double vx, double vy, double vz, double along) {
        double t = along * Math.tan(HALF_ANGLE);   // 0.1.115: plus the beam's own size where it starts
        return shapeR(curShape, (vx * crx + vy * cry + vz * crz) / (curHalfW + t), (vx * cvx + vy * cvy + vz * cvz) / (curHalfH + t));
    }

    /** 0.1.93: light runs out at the cone's edge (bleed blocks past it). */
    private static double capOf(long k, Vector3d eye, double dx, double dy, double dz) {
        double vx = Cells.unX(k) + 0.5 - eye.x, vy = Cells.unY(k) + 0.5 - eye.y, vz = Cells.unZ(k) + 0.5 - eye.z;
        double along = vx * dx + vy * dy + vz * dz;
        if (along <= 0) return bleed;
        return (1 - acrossOf(vx, vy, vz, along)) * (Math.min(curHalfW, curHalfH) + along * Math.tan(HALF_ANGLE)) + bleed;   // 0.1.114: by shape
    }

    /** The glow level a natural block at k wants (keeping its placed level when close). */
    private static int glowAt(long k, Placed had, UUID me, Vector3d eye, double dx, double dy, double dz) {
        return glowLevel(heatOf(k, eye, dx, dy, dz), had != null && had.kind == 0 ? prevOf(had, me) : -1, capOf(k, eye, dx, dy, dz));
    }

    /** Some face of the block at x y z is open (empty or one of our lamps) and turned toward the lens. */
    private static boolean facesLens(BlockReader r, int x, int y, int z, Vector3d eye) {
        double ex = eye.x - (x + 0.5), ey = eye.y - (y + 0.5), ez = eye.z - (z + 0.5);
        if (ex > 0.5 && open(r, Cells.key(x + 1, y, z))) return true;
        if (ex < -0.5 && open(r, Cells.key(x - 1, y, z))) return true;
        if (ey > 0.5 && open(r, Cells.key(x, y + 1, z))) return true;
        if (ey < -0.5 && open(r, Cells.key(x, y - 1, z))) return true;
        if (ez > 0.5 && open(r, Cells.key(x, y, z + 1))) return true;
        return ez < -0.5 && open(r, Cells.key(x, y, z - 1));
    }

    private static boolean wet(com.hypixel.hytale.server.core.universe.world.accessor.SectionReader fluids, int x, int y, int z) {
        try { return fluids.getFluidId(x, y, z) != 0; } catch (RuntimeException e) { return false; }
    }

    /** Within `spacing` (on every axis) of one already in `got`. */
    private static boolean near(List<Long> got, long k, int spacing) {
        int x = Cells.unX(k), y = Cells.unY(k), z = Cells.unZ(k);
        for (long o : got)
            if (Math.max(Math.abs(Cells.unX(o) - x), Math.max(Math.abs(Cells.unY(o) - y), Math.abs(Cells.unZ(o) - z))) < spacing) return true;
        return false;
    }

    // ------------------------------------------------------------------------------------------------------------
    // Mobs

    /** Due for a mob update (every EVERY ns). */
    static synchronized boolean mobDue(PlayerRef pr) {
        Seen s = PLAYERS.computeIfAbsent(pr.getUuid(), k -> new Seen());
        long now = System.nanoTime();
        if (s.mobAt != 0 && now - s.mobAt < EVERY) return false;
        s.mobAt = now;
        return true;
    }

    /** Mobs in the beam get a DynamicLight at their heat-map level; ones that left it lose the one we gave them. */
    static synchronized void mobLights(PlayerRef pr, Vector3d eye, Vector3d dir, List<Ref<EntityStore>> refs,
                                       List<double[]> pos, CommandBuffer<EntityStore> cb) {
        UUID me = pr.getUuid();
        double len = Math.sqrt(dir.x * dir.x + dir.y * dir.y + dir.z * dir.z);
        if (len < 1e-6) return;
        double dx = dir.x / len, dy = dir.y / len, dz = dir.z / len;
        List<Object[]> in = new ArrayList<>();   // {ref, heat}
        for (int i = 0; i < refs.size(); i++) {
            double[] p = pos.get(i);
            double vx = p[0] - eye.x, vy = p[1] - eye.y, vz = p[2] - eye.z;
            double along = vx * dx + vy * dy + vz * dz;
            if (along < 0.8 || along > range) continue;
            double perp = Math.sqrt(Math.max(0, vx * vx + vy * vy + vz * vz - along * along));
            double h = heatAt(along, perp);
            if (h > 0) in.add(new Object[]{refs.get(i), h});
        }
        in.sort((a, b) -> Double.compare((double) b[1], (double) a[1]));
        Set<Ref<EntityStore>> keep = new HashSet<>();
        for (Object[] o : in) {
            if (keep.size() >= mobCount) break;
            @SuppressWarnings("unchecked") Ref<EntityStore> ref = (Ref<EntityStore>) o[0];
            if (ref == null || !ref.isValid()) continue;
            MobLight ml = MOBS.get(ref);
            if (ml != null && !ml.owner.equals(me)) { keep.add(ref); continue; }   // another holder's
            if (ml == null && cb.getComponent(ref, DynamicLight.getComponentType()) != null) continue;   // its own light
            int lv = lampLevel((double) o[1], ml == null ? -1 : ml.level);
            if (lv <= 0) continue;
            keep.add(ref);
            if (ml != null && ml.level == lv) continue;
            if (ml == null) { ml = new MobLight(); ml.owner = me; MOBS.put(ref, ml); }
            ml.level = lv;
            cb.putComponent(ref, DynamicLight.getComponentType(), new DynamicLight(mobColor(lv)));
        }
        var it = MOBS.entrySet().iterator();
        while (it.hasNext()) {
            var en = it.next();
            MobLight ml = en.getValue();
            boolean orphan = ml.owner.getMostSignificantBits() == 0 && ml.owner.getLeastSignificantBits() == 0;
            if ((!ml.owner.equals(me) && !orphan) || keep.contains(en.getKey())) continue;
            it.remove();
            if (en.getKey().isValid()) cb.tryRemoveComponent(en.getKey(), DynamicLight.getComponentType());
        }
    }

    /** 0.1.96: white like the glow blocks and lamps (was warm: G 13/15, B 9/15, which showed as an orange-red patch
     *  under fish near the ground), radius 1..3 by level (was 2..5). */
    private static ColorLight mobColor(int lv) {
        int radius = 1 + lv / 7;
        return new ColorLight((byte) radius, (byte) lv, (byte) lv, (byte) lv);
    }

    /** Take away the lights this holder gave mobs. */
    static synchronized void clearMobs(PlayerRef pr, CommandBuffer<EntityStore> cb) {
        var it = MOBS.entrySet().iterator();
        while (it.hasNext()) {
            var en = it.next();
            if (!en.getValue().owner.equals(pr.getUuid())) continue;
            it.remove();
            if (en.getKey().isValid()) cb.tryRemoveComponent(en.getKey(), DynamicLight.getComponentType());
        }
    }

    // ------------------------------------------------------------------------------------------------------------
    // Putting things in the world and back

    private static synchronized void place(long k, Placed p) {
        if (PLACED.get(k) != p) return;   // released before it got placed
        int x = Cells.unX(k), y = Cells.unY(k), z = Cells.unZ(k);
        ChunkGrid g = p.world.getChunkStore();
        int now = new BlockReader(g).id(x, y, z);
        if (now != p.orig || !set(g, x, y, z, p.lit, p.rot)) {
            PLACED.remove(k);
            rFailed++;
            return;
        }
        rPlaced++;
    }

    private static synchronized void relevel(long k, Placed p, int oldLit) {
        int x = Cells.unX(k), y = Cells.unY(k), z = Cells.unZ(k);
        ChunkGrid g = p.world.getChunkStore();
        if (new BlockReader(g).id(x, y, z) == oldLit && set(g, x, y, z, p.lit, p.rot)) rRelevel++;
    }

    private static synchronized void putBack(long k, Placed p) {
        int x = Cells.unX(k), y = Cells.unY(k), z = Cells.unZ(k);
        ChunkGrid g = p.world.getChunkStore();
        int now = new BlockReader(g).id(x, y, z);
        if (now == p.lit && set(g, x, y, z, p.orig, p.rot)) rPutBack++;
        else if (now != p.orig) rFailed++;
    }

    private static boolean set(ChunkGrid g, int x, int y, int z, int id, int rot) {
        BlockType t = id == BlockType.EMPTY_ID ? BlockType.EMPTY : BlockType.getAssetMap().getAsset(id);
        if (t == null) return false;
        Ref<ChunkStore> sec = g.getChunkSectionReferenceAtBlock(x, y, z);
        if (sec == null || !sec.isValid()) return false;
        return BlockOperations.setBlock(g, sec, x, y, z, id, t, rot, 0, SET);
    }

    /**
     * 0.1.135 (owner: after a rise the light on the water comes back, then 0.1.134's refresh turns it off and on again,
     * which looks weird): a refresh that never goes dark. Every lamp this owner placed steps one level (up, or down at
     * the top) for a single world tick and back, so the game works the light out again with the lamps still there.
     */
    static synchronized int nudge(UUID owner) {
        Map<World, List<long[]>> by = new HashMap<>();
        var map = BlockType.getAssetMap();
        for (var en : PLACED.entrySet()) {
            Placed p = en.getValue();
            if (p.kind != 1 || !p.owner.equals(owner)) continue;
            int alt = map.getIndexOrDefault(lampName(p.level >= 15 ? p.level - 1 : p.level + 1), -1);
            if (alt < 0) continue;
            by.computeIfAbsent(p.world, w -> new ArrayList<>()).add(new long[]{en.getKey(), alt, p.lit});
        }
        int n = 0;
        for (var en : by.entrySet()) {
            World w = en.getKey();
            if (!w.isAlive()) continue;
            List<long[]> list = en.getValue();
            n += list.size();
            w.execute(() -> {
                ChunkGrid g = w.getChunkStore();
                BlockReader r = new BlockReader(g);
                List<long[]> done = new ArrayList<>();
                for (long[] c : list) {
                    int x = Cells.unX(c[0]), y = Cells.unY(c[0]), z = Cells.unZ(c[0]);
                    if (r.id(x, y, z) == (int) c[2] && set(g, x, y, z, (int) c[1], 0)) done.add(c);
                }
                w.execute(() -> {   // next tick: back to the real level
                    BlockReader r2 = new BlockReader(g);
                    for (long[] c : done) {
                        int x = Cells.unX(c[0]), y = Cells.unY(c[0]), z = Cells.unZ(c[0]);
                        if (r2.id(x, y, z) == (int) c[1]) set(g, x, y, z, (int) c[2], 0);
                    }
                });
            });
        }
        return n;
    }

    /** Put back everything this holder placed (flashlight put away, light off). Mob lights go via clearMobs. */
    static synchronized void clear(PlayerRef pr, World world) {
        release(pr.getUuid());
        GridLit.clear(pr.getUuid(), world);
        Seen s = PLAYERS.get(pr.getUuid());
        if (s != null) s.aim = null;
    }

    static synchronized boolean showing(PlayerRef pr) {
        UUID me = pr.getUuid();
        for (Placed p : PLACED.values()) if (p.owner.equals(me)) return true;
        for (MobLight m : MOBS.values()) if (m.owner.equals(me)) return true;
        return false;
    }

    /** The holder left the server. Their mob lights are taken off by the next holder's update (or a restart). */
    static synchronized void left(UUID owner) {
        release(owner);
        GridLit.left(owner);
        PLAYERS.remove(owner);
        for (MobLight m : MOBS.values()) if (m.owner.equals(owner)) m.owner = new UUID(0, 0);
    }

    private static synchronized void release(UUID owner) {
        Map<World, List<Runnable>> ops = new HashMap<>();
        long now = System.nanoTime();
        var it = PLACED.entrySet().iterator();
        while (it.hasNext()) {
            var en = it.next();
            Placed p = en.getValue();
            long k = en.getKey();
            if (!p.owner.equals(owner)) {
                if (p.guests.remove(owner) != null)   // 0.1.140: its added light goes; the owner shows the rest
                    showLevel(k, p, shown(p, now), ops.computeIfAbsent(p.world, w -> new ArrayList<>()));
                continue;
            }
            if (handOver(p, now)) {   // 0.1.140: another beam still lights it: keep it, at that beam's level
                showLevel(k, p, shown(p, now), ops.computeIfAbsent(p.world, w -> new ArrayList<>()));
                continue;
            }
            it.remove();
            ops.computeIfAbsent(p.world, w -> new ArrayList<>()).add(() -> putBack(k, p));
        }
        for (var en : ops.entrySet()) {
            if (!en.getKey().isAlive()) continue;
            List<Runnable> list = en.getValue();
            en.getKey().execute(() -> { for (Runnable op : list) op.run(); });
        }
        if (!ops.isEmpty()) save();
    }

    private static synchronized void releaseAll() {
        Set<UUID> owners = new HashSet<>();
        for (Placed p : PLACED.values()) owners.add(p.owner);
        for (UUID o : owners) release(o);
    }

    private static synchronized void save() {
        if (file == null) return;
        StringBuilder sb = new StringBuilder();
        for (var en : PLACED.entrySet()) {
            Placed p = en.getValue();
            long k = en.getKey();
            sb.append(p.worldName).append(' ').append(Cells.unX(k)).append(' ').append(Cells.unY(k)).append(' ')
              .append(Cells.unZ(k)).append(' ').append(p.origName).append(' ').append(p.rot).append(' ').append(p.litName).append('\n');
        }
        try {
            java.nio.file.Files.createDirectories(file.getParent());
            java.nio.file.Files.writeString(file, sb.toString());
        } catch (java.io.IOException ex) {
            Cells.log("[Flashlight] flashlight light: couldn't write %s: %s", file, ex);
        }
    }

    /**
     * A player is ready in this world: put back anything of this world still listed in lit_real.txt that isn't placed
     * now (left by a crash or a stop): where the cell holds the listed lit block, one of ours, or an unknown block.
     */
    static void putBackSaved(World world) {
        if (file == null || !java.nio.file.Files.exists(file)) return;
        List<String> lines;
        try { lines = java.nio.file.Files.readAllLines(file); } catch (java.io.IOException ex) { return; }
        String wn = world.getName();
        List<String[]> mine = new ArrayList<>();
        for (String l : lines) {
            String[] f = l.trim().split(" ");
            if (f.length == 7 && f[0].equals(wn)) mine.add(f);
        }
        if (mine.isEmpty()) return;
        world.execute(() -> {
            int done = 0, skipped = 0;
            synchronized (LitBlocks.class) {
                ChunkGrid g = world.getChunkStore();
                BlockReader r = new BlockReader(g);
                for (String[] f : mine) {
                    try {
                        int x = Integer.parseInt(f[1]), y = Integer.parseInt(f[2]), z = Integer.parseInt(f[3]);
                        long k = Cells.key(x, y, z);
                        if (PLACED.containsKey(k)) continue;
                        if (r.section(x, y, z) == null) { skipped++; continue; }
                        int orig = f[4].equals(EMPTY_NAME) ? BlockType.EMPTY_ID : BlockType.getAssetMap().getIndexOrDefault(f[4], -1);
                        BlockType nt = BlockType.getAssetMap().getAsset(r.id(x, y, z));
                        boolean ours = nt != null && nt.getId() != null && (f[6].equals(nt.getId()) || nt.getId().startsWith("DEL_Flash")
                            || nt.getId().startsWith(GLOW_PREFIX) || nt.getId().startsWith(LAMP_NAME) || nt.isUnknown());
                        if (orig >= 0 && ours && set(g, x, y, z, orig, Integer.parseInt(f[5]))) done++;
                    } catch (RuntimeException ex) {
                        skipped++;
                    }
                }
                if (skipped == 0) save();
            }
            Cells.log("[Flashlight] flashlight light: put back %d block(s) left from last time in %s (%d not loaded yet)", done, wn, skipped);
        });
    }
}
