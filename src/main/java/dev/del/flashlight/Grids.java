package dev.del.flashlight;

import com.hypixel.hytale.component.ArchetypeChunk;
import com.hypixel.hytale.component.CommandBuffer;
import com.hypixel.hytale.component.Ref;
import com.hypixel.hytale.component.Store;
import com.hypixel.hytale.component.query.Query;
import com.hypixel.hytale.component.system.tick.EntityTickingSystem;
import com.hypixel.hytale.math.util.ChunkUtil;
import com.hypixel.hytale.server.core.modules.entity.chunkgrid.ChunkGridAttachment;
import com.hypixel.hytale.server.core.modules.entity.component.TransformComponent;
import com.hypixel.hytale.server.core.universe.world.World;
import com.hypixel.hytale.server.core.universe.world.storage.ChunkGrid;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import org.joml.Vector3d;
import org.joml.Vector3dc;

import javax.annotation.Nonnull;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The chunk grids in the world (entities with a ChunkGridAttachment: any block structure that moves as its own
 * grid), for GridLit. Grid coordinates <-> world: the grid's entity position and rotation (yaw, pitch, roll) and the
 * grid's pivot point, the game's own way of placing a grid (the same maths SubGrid uses for its subs).
 */
final class Grids {
    private Grids() { }

    /** One grid: its blocks' box (grid coordinates, from its loaded sections, refreshed every few seconds). */
    static final class Box {
        final Ref<EntityStore> ent;
        ChunkGrid grid;
        Vector3dc pivot;
        int[] min, max;
        long boxAt;

        Box(Ref<EntityStore> ent) { this.ent = ent; }

        TransformComponent transform() {
            if (ent == null || !ent.isValid()) return null;
            return ent.getStore().getComponent(ent, TransformComponent.getComponentType());
        }
    }

    private static final Map<Ref<EntityStore>, Box> GRIDS = new ConcurrentHashMap<>();
    static final long BOX_EVERY = 5_000_000_000L;
    static final int SECTION_LOW = -4, SECTION_HIGH = 12;

    /** The grids of this world (world thread), with fresh boxes. */
    static List<Box> inWorld(World world) {
        List<Box> out = new ArrayList<>();
        long now = System.nanoTime();
        for (var it = GRIDS.values().iterator(); it.hasNext(); ) {
            Box b = it.next();
            if (b.ent == null || !b.ent.isValid()) { it.remove(); continue; }
            Store<EntityStore> st = b.ent.getStore();
            if (st.getExternalData().getWorld() != world) continue;
            ChunkGridAttachment a = st.getComponent(b.ent, ChunkGridAttachment.getComponentType());
            ChunkGrid g = a == null ? null : a.getChunkGrid();
            if (g == null || g.isMainChunkGrid() || g.isDisposed()) continue;
            if (g != b.grid || b.min == null || now - b.boxAt > BOX_EVERY) {
                b.grid = g;
                b.pivot = a.getPivotPoint();
                if (!box(b)) continue;
                b.boxAt = now;
            }
            if (b.min == null || b.pivot == null) continue;
            out.add(b);
        }
        return out;
    }

    /** The box of the grid's loaded sections (32 blocks a side). */
    private static boolean box(Box b) {
        int x0 = Integer.MAX_VALUE, y0 = Integer.MAX_VALUE, z0 = Integer.MAX_VALUE;
        int x1 = Integer.MIN_VALUE, y1 = Integer.MIN_VALUE, z1 = Integer.MIN_VALUE;
        try {
            for (long idx : b.grid.getChunkIndexes()) {
                int cx = ChunkUtil.xOfChunkIndex(idx), cz = ChunkUtil.zOfChunkIndex(idx);
                for (int sy = SECTION_LOW; sy <= SECTION_HIGH; sy++) {
                    var ref = b.grid.getChunkSectionReferenceAtBlock(cx << 5, sy << 5, cz << 5);
                    if (ref == null || !ref.isValid()) continue;
                    x0 = Math.min(x0, cx << 5); x1 = Math.max(x1, (cx << 5) + 31);
                    y0 = Math.min(y0, sy << 5); y1 = Math.max(y1, (sy << 5) + 31);
                    z0 = Math.min(z0, cz << 5); z1 = Math.max(z1, (cz << 5) + 31);
                }
            }
        } catch (RuntimeException e) {
            return false;
        }
        if (x0 > x1) { b.min = null; return false; }
        b.min = new int[]{x0, y0, z0};
        b.max = new int[]{x1, y1, z1};
        return true;
    }

    static double[] toWorld(Box h, TransformComponent t, double gx, double gy, double gz) {
        Vector3d pos = t.getPosition();
        double turn = t.getRotation().yaw();
        double cos = Math.cos(turn), sin = Math.sin(turn);
        double pitch = t.getRotation().pitch(), cp = Math.cos(pitch), sp = Math.sin(pitch);
        double roll = t.getRotation().roll(), cr = Math.cos(roll), sr = Math.sin(roll);
        double lx0 = gx - h.pivot.x(), ly0 = gy - h.pivot.y(), lz = gz - h.pivot.z();
        double lx = lx0 * cr - ly0 * sr, ly = lx0 * sr + ly0 * cr;
        double y1 = ly * cp - lz * sp, z1 = ly * sp + lz * cp;
        return new double[]{pos.x + lx * cos + z1 * sin, pos.y + y1, pos.z - lx * sin + z1 * cos};
    }

    static double[] toGrid(Box h, TransformComponent t, double px, double py, double pz) {
        Vector3d pos = t.getPosition();
        double turn = t.getRotation().yaw();
        double cos = Math.cos(turn), sin = Math.sin(turn);
        double pitch = t.getRotation().pitch(), cp = Math.cos(pitch), sp = Math.sin(pitch);
        double roll = t.getRotation().roll(), cr = Math.cos(roll), sr = Math.sin(roll);
        double dx = px - pos.x, dz = pz - pos.z, dy = py - pos.y;
        double lx = dx * cos - dz * sin;
        double lzTurned = dx * sin + dz * cos;
        double ly = dy * cp + lzTurned * sp;
        double gz = h.pivot.z() - dy * sp + lzTurned * cp;
        double gx = h.pivot.x() + lx * cr + ly * sr;
        double gy = h.pivot.y() - lx * sr + ly * cr;
        return new double[]{gx, gy, gz};
    }

    /** Notes every grid entity as it ticks. */
    public static final class Tracker extends EntityTickingSystem<EntityStore> {
        private final Query<EntityStore> query = Query.and(ChunkGridAttachment.getComponentType(), TransformComponent.getComponentType());

        @Nonnull @Override public Query<EntityStore> getQuery() { return query; }

        @Override
        public void tick(float dt, int index, @Nonnull ArchetypeChunk<EntityStore> chunk, @Nonnull Store<EntityStore> store,
                         @Nonnull CommandBuffer<EntityStore> commands) {
            Ref<EntityStore> ref = chunk.getReferenceTo(index);
            if (ref != null && !GRIDS.containsKey(ref)) GRIDS.put(ref, new Box(ref));
        }
    }
}
