package dev.del.flashlight;

import com.hypixel.hytale.component.Ref;
import com.hypixel.hytale.component.Store;
import com.hypixel.hytale.server.core.asset.type.blocktype.config.BlockType;
import com.hypixel.hytale.server.core.modules.entity.component.TransformComponent;
import com.hypixel.hytale.server.core.universe.world.World;
import com.hypixel.hytale.server.core.universe.world.chunk.BlockOperations;
import com.hypixel.hytale.server.core.universe.world.storage.ChunkGrid;
import com.hypixel.hytale.server.core.universe.world.storage.ChunkStore;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;

/**
 * The flashlight's light on chunk grids (any block structure that moves as its own grid, e.g. a SubGrid submarine).
 * The world light (LitBlocks) only changes the world's own blocks; a grid's blocks live in their own grid, which the
 * world's light doesn't reach. Here the same cone of rays is traced through each grid in reach (in the grid's own
 * coordinates, from its entity's position and rotation and the grid's pivot), and an invisible lamp block
 * (DEL_FlashLamp1..15) is put in the grid in the open cell in front of each hit, so the grid lights its own blocks.
 * Brightest first, `spacing` apart, up to `count` per grid; same heat map, edge cap, fade and fill as the world light.
 * Lamps only go in empty grid cells and are taken out only if they are still our lamp. The first time a grid is seen,
 * any of our lamps left in it (e.g. saved with the grid's blocks) are removed.
 * (From SubGrid's SubLit 0.1.114, which did this for its subs only.)
 */
final class GridLit {
    private GridLit() { }

    static volatile boolean enabled = true;
    static volatile int count = 200, spacing = 1;   // 0.1.107: 200 (gap fill); 0.1.104: every cell (owner saw a checker pattern on the hull at 2 apart; was 40, 2)

    private static final class Lamp { UUID owner; World world; int level, lit; long lastHit; }
    private static final Map<ChunkGrid, Map<Long, Lamp>> LAMPS = new HashMap<>();
    private static final Set<ChunkGrid> SCRUBBED = Collections.newSetFromMap(new WeakHashMap<>());
    static int rPlaced, rRemoved, rSubs;

    /** One flashlight trace (world thread, during the tick): done in a world task, outside the tick. */
    static void trace(UUID me, World world, double ex, double ey, double ez, double dx, double dy, double dz,
                      int shape, double[] right, double[] up) {
        if (!enabled || world == null) return;
        long now = System.nanoTime();
        world.execute(() -> {
            try { run(me, world, ex, ey, ez, dx, dy, dz, now, shape, right, up); }
            catch (RuntimeException e) { LitBlocks.errors++; }
        });
    }

    private static boolean isOurLamp(int id) {
        if (id == BlockType.EMPTY_ID) return false;
        BlockType t = BlockType.getAssetMap().getAsset(id);
        return t != null && t.getId() != null && t.getId().startsWith(LitBlocks.LAMP_NAME);
    }

    /** An open cell for the beam: empty or one of our lamps. */
    private static boolean open(int id) { return id == BlockType.EMPTY_ID || isOurLamp(id); }

    private static boolean set(ChunkGrid g, int x, int y, int z, int id) {
        BlockType t = id == BlockType.EMPTY_ID ? BlockType.EMPTY : BlockType.getAssetMap().getAsset(id);
        if (t == null) return false;
        Ref<ChunkStore> sec = g.getChunkSectionReferenceAtBlock(x, y, z);
        if (sec == null || !sec.isValid()) return false;
        return BlockOperations.setBlock(g, sec, x, y, z, id, t, 0, 0, LitBlocks.SET);
    }

    /** First sight of a grid: take out any of our lamps left in it (e.g. saved with the grid's blocks). */
    private static void scrub(Grids.Box h) {
        if (!SCRUBBED.add(h.grid)) return;
        BlockReader r = new BlockReader(h.grid);
        Map<Long, Lamp> mine = LAMPS.get(h.grid);
        int n = 0;
        for (int x = h.min[0]; x <= h.max[0]; x++)
            for (int y = h.min[1]; y <= h.max[1]; y++)
                for (int z = h.min[2]; z <= h.max[2]; z++) {
                    if (mine != null && mine.containsKey(Cells.key(x, y, z))) continue;
                    if (isOurLamp(r.id(x, y, z)) && set(h.grid, x, y, z, BlockType.EMPTY_ID)) n++;
                }
        if (n > 0) Cells.log("[Flashlight] grid light: took %d leftover lamp(s) out of a grid", n);
    }

    private static synchronized void run(UUID me, World world, double ex, double ey, double ez,
                                         double dx, double dy, double dz, long now, int shape, double[] right, double[] up) {
        var map = BlockType.getAssetMap();
        double tan = Math.tan(LitBlocks.HALF_ANGLE), range = LitBlocks.range;
        long hold = LitBlocks.holdMs * 1_000_000L;
        Set<ChunkGrid> seen = new HashSet<>();
        for (Grids.Box h : Grids.inWorld(world)) {
            TransformComponent t = h.transform();
            if (t == null) continue;
            // whole grid out of reach: skip
            double[] c = Grids.toWorld(h, t, (h.min[0] + h.max[0] + 1) / 2.0, (h.min[1] + h.max[1] + 1) / 2.0, (h.min[2] + h.max[2] + 1) / 2.0);
            double sx = h.max[0] - h.min[0] + 1, sy = h.max[1] - h.min[1] + 1, sz = h.max[2] - h.min[2] + 1;
            double rad = 0.5 * Math.sqrt(sx * sx + sy * sy + sz * sz) + 2;
            double cx = c[0] - ex, cy = c[1] - ey, cz = c[2] - ez;
            if (cx * cx + cy * cy + cz * cz > (range + rad) * (range + rad)) continue;
            scrub(h);
            seen.add(h.grid);
            rSubs++;

            // the cone in the grid's coordinates
            double[] g0 = Grids.toGrid(h, t, ex, ey, ez);
            double[] g1 = Grids.toGrid(h, t, ex + dx, ey + dy, ez + dz);
            double gx = g1[0] - g0[0], gy = g1[1] - g0[1], gz = g1[2] - g0[2];
            double gl = Math.sqrt(gx * gx + gy * gy + gz * gz);
            if (gl < 1e-9) continue;
            gx /= gl; gy /= gl; gz /= gl;
            // 0.1.114: the beam's own across directions (right, up) in the grid's coordinates, for its shape
            double[] gr1 = Grids.toGrid(h, t, ex + right[0], ey + right[1], ez + right[2]);
            double[] gv1 = Grids.toGrid(h, t, ex + up[0], ey + up[1], ez + up[2]);
            double rx = gr1[0] - g0[0], ry = gr1[1] - g0[1], rz = gr1[2] - g0[2];
            double vx = gv1[0] - g0[0], vy = gv1[1] - g0[1], vz = gv1[2] - g0[2];

            BlockReader r = new BlockReader(h.grid);
            Map<Long, Lamp> cur = LAMPS.computeIfAbsent(h.grid, k -> new HashMap<>());
            Map<Long, Double> best = new HashMap<>();   // 0.1.107: raw level 0..15 (was rounded)
            int[] lo = {h.min[0], h.min[1], h.min[2]}, hi = {h.max[0] + 1, h.max[1] + 1, h.max[2] + 1};
            for (int i = 0; i < LitBlocks.GRID; i++) {
                for (int j = 0; j < LitBlocks.GRID; j++) {
                    double a = 2 * (i + 0.5) / LitBlocks.GRID - 1, b = 2 * (j + 0.5) / LitBlocks.GRID - 1;
                    double frac = LitBlocks.shapeR(shape, a, b);   // 0.1.114: by the beam's shape
                    if (frac > 1) continue;
                    double px = gx + (rx * a + vx * b) * tan, py = gy + (ry * a + vy * b) * tan, pz = gz + (rz * a + vz * b) * tan;
                    double pl = Math.sqrt(px * px + py * py + pz * pz); px /= pl; py /= pl; pz /= pl;
                    double[] o = g0, p = {px, py, pz};
                    // the ray's stretch inside the hull's box
                    double t0 = 0.6, t1 = range;
                    boolean miss = false;
                    for (int ax = 0; ax < 3 && !miss; ax++) {
                        if (Math.abs(p[ax]) < 1e-9) { if (o[ax] < lo[ax] || o[ax] > hi[ax]) miss = true; continue; }
                        double ta = (lo[ax] - o[ax]) / p[ax], tb = (hi[ax] - o[ax]) / p[ax];
                        t0 = Math.max(t0, Math.min(ta, tb)); t1 = Math.min(t1, Math.max(ta, tb));
                    }
                    if (miss || t0 > t1) continue;
                    double ox = o[0] + px * t0, oy = o[1] + py * t0, oz = o[2] + pz * t0;
                    int ix = (int) Math.floor(ox), iy = (int) Math.floor(oy), iz = (int) Math.floor(oz);
                    int stx = px > 0 ? 1 : -1, sty = py > 0 ? 1 : -1, stz = pz > 0 ? 1 : -1;
                    double tdx = Math.abs(px) < 1e-9 ? Double.MAX_VALUE : 1 / Math.abs(px);
                    double tdy = Math.abs(py) < 1e-9 ? Double.MAX_VALUE : 1 / Math.abs(py);
                    double tdz = Math.abs(pz) < 1e-9 ? Double.MAX_VALUE : 1 / Math.abs(pz);
                    double tx = Math.abs(px) < 1e-9 ? Double.MAX_VALUE : t0 + (px > 0 ? ix + 1 - ox : ox - ix) * tdx;
                    double ty = Math.abs(py) < 1e-9 ? Double.MAX_VALUE : t0 + (py > 0 ? iy + 1 - oy : oy - iy) * tdy;
                    double tz = Math.abs(pz) < 1e-9 ? Double.MAX_VALUE : t0 + (pz > 0 ? iz + 1 - oz : oz - iz) * tdz;
                    long before = Long.MIN_VALUE;
                    double tt = t0;
                    while (tt <= t1) {
                        int id = r.id(ix, iy, iz);
                        long k = Cells.key(ix, iy, iz);
                        if (!open(id)) {
                            if (before != Long.MIN_VALUE) {
                                double heat = LitBlocks.heatR(tt, frac);
                                double cap = (1 - frac) * tt * tan + LitBlocks.bleed;
                                double lv = Math.max(0, Math.min(15, Math.min(15 * heat, cap)));
                                if (lv >= 0.5) best.merge(before, lv, Math::max);
                            }
                            break;
                        }
                        before = k;
                        if (tx <= ty && tx <= tz) { ix += stx; tt = tx; tx += tdx; }
                        else if (ty <= tz) { iy += sty; tt = ty; ty += tdy; }
                        else { iz += stz; tt = tz; tz += tdz; }
                    }
                }
            }
            // 0.1.107 gap fill: from each lamp cell, the open cells round it (faces and edges) that sit against a
            // hull block showing a face to the lens and are in the cone, out to LitBlocks.fill steps
            Map<Long, Integer> depth = new HashMap<>();
            java.util.ArrayDeque<Long> queue = new java.util.ArrayDeque<>();
            for (long k : best.keySet()) { depth.put(k, 0); queue.add(k); }
            int fillN = LitBlocks.fill, budget = 4000;
            while (!queue.isEmpty() && budget > 0) {
                long ck = queue.poll();
                int d = depth.get(ck);
                if (d >= fillN) continue;
                int qx = Cells.unX(ck), qy = Cells.unY(ck), qz = Cells.unZ(ck);
                for (int ox = -1; ox <= 1; ox++) for (int oy = -1; oy <= 1; oy++) for (int oz = -1; oz <= 1; oz++) {
                    int n = Math.abs(ox) + Math.abs(oy) + Math.abs(oz);
                    if (n == 0 || n == 3) continue;
                    int x = qx + ox, y = qy + oy, z = qz + oz;
                    if (x < lo[0] || y < lo[1] || z < lo[2] || x >= hi[0] || y >= hi[1] || z >= hi[2]) continue;
                    long nk = Cells.key(x, y, z);
                    if (depth.containsKey(nk)) continue;
                    depth.put(nk, fillN + 1);
                    budget--;
                    int id = r.id(x, y, z);
                    if (!open(id)) continue;
                    if (!againstLitFace(r, x, y, z, g0)) continue;
                    double vx0 = x + 0.5 - g0[0], vy0 = y + 0.5 - g0[1], vz0 = z + 0.5 - g0[2];
                    double along = vx0 * gx + vy0 * gy + vz0 * gz;
                    if (along <= 0) continue;
                    double wa = along * tan;
                    double rn = LitBlocks.shapeR(shape, (vx0 * rx + vy0 * ry + vz0 * rz) / wa, (vx0 * vx + vy0 * vy + vz0 * vz) / wa);
                    double heat = LitBlocks.heatR(along, rn);
                    double lv = Math.max(0, Math.min(15, Math.min(15 * heat, (1 - rn) * wa + LitBlocks.bleed)));
                    if (lv < 0.5) continue;
                    best.merge(nk, lv, Math::max);
                    depth.put(nk, d + 1);
                    queue.add(nk);
                }
            }
            // brightest first (ones already in first), `spacing` apart, up to `count`
            List<long[]> cand = new ArrayList<>();
            for (var b : best.entrySet()) {
                Lamp had = cur.get(b.getKey());
                if (had != null && !had.owner.equals(me)) continue;
                double raw = b.getValue();
                int lv = had != null && Math.abs(raw - had.level) < 0.75 ? had.level : (int) Math.round(raw);
                if (lv <= 0) continue;
                cand.add(new long[]{b.getKey(), lv + (had != null ? 100 : 0)});
            }
            cand.sort((p1, p2) -> Long.compare(p2[1], p1[1]));
            Map<Long, Integer> want = new HashMap<>();
            List<Long> got = new ArrayList<>();
            for (long[] cd : cand) {
                if (got.size() >= count) break;
                long k = cd[0];
                int x = Cells.unX(k), y = Cells.unY(k), z = Cells.unZ(k);
                boolean near = false;
                if (spacing > 1)
                    for (long o2 : got)
                        if (Math.max(Math.abs(Cells.unX(o2) - x), Math.max(Math.abs(Cells.unY(o2) - y), Math.abs(Cells.unZ(o2) - z))) < spacing) { near = true; break; }
                if (near) continue;
                want.put(k, (int) (cd[1] % 100));
                got.add(k);
            }
            step(me, world, h.grid, r, cur, want, now, hold);
        }
        for (var e : LAMPS.entrySet())
            if (!seen.contains(e.getKey())) step(me, world, e.getKey(), null, e.getValue(), Map.of(), now, hold);
    }

    /** 0.1.107: an open cell next to a hull block (not one of our lamps) whose face toward this cell is turned to the lens. */
    private static boolean againstLitFace(BlockReader r, int x, int y, int z, double[] eye) {
        int[][] dirs = {{1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}};
        for (int[] d : dirs) {
            int id = r.id(x + d[0], y + d[1], z + d[2]);
            if (open(id)) continue;
            // the block's face toward us points along -d; turned to the lens if the lens is on that side of it
            double bx = x + d[0] + 0.5, by = y + d[1] + 0.5, bz = z + d[2] + 0.5;
            if (-d[0] * (eye[0] - bx) - d[1] * (eye[1] - by) - d[2] * (eye[2] - bz) > 0.5) return true;
        }
        return false;
    }

    /** 0.1.107: every lamp of this holder in the grid steps toward its wanted level by LitBlocks.fadeUp / fadeDown
     *  levels (0 when not wanted, after the hold), placed / re-levelled / taken out to match. */
    private static void step(UUID me, World world, ChunkGrid g, BlockReader r, Map<Long, Lamp> cur,
                             Map<Long, Integer> want, long now, long hold) {
        var map = BlockType.getAssetMap();
        int up = Math.max(1, LitBlocks.fadeUp), down = Math.max(1, LitBlocks.fadeDown);
        for (var w : want.entrySet()) {
            long k = w.getKey();
            int tl = w.getValue();
            Lamp had = cur.get(k);
            int x = Cells.unX(k), y = Cells.unY(k), z = Cells.unZ(k);
            if (r == null) r = new BlockReader(g);
            if (had != null) {
                had.lastHit = now;
                int nl = tl > had.level ? Math.min(tl, had.level + up) : Math.max(tl, had.level - down);
                if (nl == had.level) continue;
                int lit = map.getIndexOrDefault(LitBlocks.lampName(nl), -1);
                if (lit >= 0 && r.id(x, y, z) == had.lit && set(g, x, y, z, lit)) { had.level = nl; had.lit = lit; }
                continue;
            }
            int nl = Math.min(tl, up);
            int lit = map.getIndexOrDefault(LitBlocks.lampName(nl), -1);
            if (lit < 0 || r.id(x, y, z) != BlockType.EMPTY_ID || !set(g, x, y, z, lit)) continue;
            Lamp l = new Lamp();
            l.owner = me; l.world = world; l.level = nl; l.lit = lit; l.lastHit = now;
            cur.put(k, l);
            rPlaced++;
        }
        var it = cur.entrySet().iterator();
        while (it.hasNext()) {
            var en = it.next();
            Lamp l = en.getValue();
            if (!l.owner.equals(me) || want.containsKey(en.getKey())) continue;
            if (hold > 0 && now - l.lastHit < hold) continue;
            long k = en.getKey();
            int x = Cells.unX(k), y = Cells.unY(k), z = Cells.unZ(k);
            try {
                if (r == null) r = new BlockReader(g);
                if (r.id(x, y, z) != l.lit) { it.remove(); rRemoved++; continue; }   // not ours any more
                int nl = l.level - down;
                if (nl <= 0) {
                    set(g, x, y, z, BlockType.EMPTY_ID);
                    it.remove();
                    rRemoved++;
                    continue;
                }
                int lit = map.getIndexOrDefault(LitBlocks.lampName(nl), -1);
                if (lit >= 0 && set(g, x, y, z, lit)) { l.level = nl; l.lit = lit; }
            } catch (RuntimeException ex) {
                it.remove();
                rRemoved++;
            }
        }
    }

    /** Take out this holder's lamps in a grid that have been out of the beam for the hold time (all if hold < 0). */
    private static void expire(UUID me, ChunkGrid g, Map<Long, Lamp> cur, long now, long hold) {
        if (cur.isEmpty()) return;
        BlockReader r = null;
        var it = cur.entrySet().iterator();
        while (it.hasNext()) {
            var en = it.next();
            Lamp l = en.getValue();
            if (!l.owner.equals(me)) continue;
            if (hold >= 0 && now - l.lastHit < hold) continue;
            long k = en.getKey();
            int x = Cells.unX(k), y = Cells.unY(k), z = Cells.unZ(k);
            try {
                if (r == null) r = new BlockReader(g);
                if (r.id(x, y, z) == l.lit) set(g, x, y, z, BlockType.EMPTY_ID);
            } catch (RuntimeException ignored) { }
            it.remove();
            rRemoved++;
        }
    }

    /** Flashlight put away / player gone: take out all of this holder's lamps in grids. */
    static void clear(UUID me, World world) {
        if (world == null) return;
        world.execute(() -> {
            synchronized (GridLit.class) {
                for (var e : LAMPS.entrySet()) {
                    try { expire(me, e.getKey(), e.getValue(), System.nanoTime(), -1); }
                    catch (RuntimeException ex) { LitBlocks.errors++; }
                }
            }
        });
    }

    /** Player gone: take out their lamps, in whichever world each is. */
    static void left(UUID me) {
        Set<World> worlds = new HashSet<>();
        synchronized (GridLit.class) {
            for (Map<Long, Lamp> m : LAMPS.values())
                for (Lamp l : m.values()) if (l.owner.equals(me) && l.world != null) worlds.add(l.world);
        }
        for (World w : worlds) clear(me, w);
    }

    static synchronized int lampCount() {
        int n = 0;
        for (Map<Long, Lamp> m : LAMPS.values()) n += m.size();
        return n;
    }
}
