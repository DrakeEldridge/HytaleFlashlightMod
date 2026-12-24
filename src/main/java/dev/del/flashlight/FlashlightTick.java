package dev.del.flashlight;

import com.hypixel.hytale.component.ArchetypeChunk;
import com.hypixel.hytale.component.CommandBuffer;
import com.hypixel.hytale.component.Ref;
import com.hypixel.hytale.component.Store;
import com.hypixel.hytale.component.query.Query;
import com.hypixel.hytale.component.system.tick.EntityTickingSystem;
import com.hypixel.hytale.server.core.inventory.InventoryComponent;
import com.hypixel.hytale.server.core.modules.entity.EntityModule;
import com.hypixel.hytale.server.core.modules.entity.chunkgrid.ChunkGridAttachment;
import com.hypixel.hytale.server.core.modules.entity.component.HeadRotation;
import com.hypixel.hytale.server.core.modules.entity.component.Intangible;
import com.hypixel.hytale.server.core.modules.entity.component.TransformComponent;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.world.World;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import org.joml.Vector3d;

import javax.annotation.Nonnull;
import java.util.ArrayList;
import java.util.List;

/**
 * Per player, every tick: while the flashlight is the selected hotbar item, its light (LitBlocks: glowing block
 * copies, plant lamps, the water's surface, mob lights) follows where they look; put away, it's all put back.
 * (Moved out of SubGrid, where it was SubLights.FlashlightTick.)
 *
 * 0.1.1: Q (FlashlightKeys) switches it on and off with a click: the item in the hand is swapped between
 * DEL_Flashlight (on: its model has the beam, and the world is lit) and DEL_Flashlight_Off (no beam, lens dark).
 * The on / off key is only given to a player while either is in their hand.
 * 0.1.2: and the pixel beam: DEL_Flashlight_Pixel / DEL_Flashlight_Pixel_Off (/flashlightshape).
 */
public final class FlashlightTick extends EntityTickingSystem<EntityStore> {
    private final Query<EntityStore> query = Query.and(PlayerRef.getComponentType(), TransformComponent.getComponentType());

    @Nonnull @Override public Query<EntityStore> getQuery() { return query; }

    static boolean isFlashlight(String id) { return FlashlightPlugin.isFlashlight(id); }

    /** Players who had a flashlight (on or off) in their hand last tick: they have the on / off key. */
    static final java.util.Set<java.util.UUID> HELD = java.util.concurrent.ConcurrentHashMap.newKeySet();

    private static int clickIndex = Integer.MIN_VALUE;

    private static void click(Vector3d at, CommandBuffer<EntityStore> commands) {
        try {
            if (clickIndex == Integer.MIN_VALUE)
                clickIndex = com.hypixel.hytale.server.core.asset.type.soundevent.config.SoundEvent.getAssetMap().getIndex(FlashlightPlugin.CLICK);
            if (clickIndex < 0) return;
            com.hypixel.hytale.server.core.universe.world.SoundUtil.playSoundEvent3d(clickIndex,
                com.hypixel.hytale.protocol.SoundCategory.SFX, at.x, at.y + 1.4, at.z, commands);
        } catch (RuntimeException e) {
            Cells.log("[Flashlight] couldn't play the click: %s", e);
        }
    }

    @Override
    public void tick(float dt, int index, @Nonnull ArchetypeChunk<EntityStore> chunk, @Nonnull Store<EntityStore> store,
                     @Nonnull CommandBuffer<EntityStore> commands) {
        Ref<EntityStore> me = chunk.getReferenceTo(index);
        var hotbar = chunk.getComponent(index, InventoryComponent.Hotbar.getComponentType());
        var item = hotbar == null ? null : hotbar.getActiveItem();
        PlayerRef pr = chunk.getComponent(index, PlayerRef.getComponentType());
        if (pr == null) return;
        boolean inHand = item != null && !item.isEmpty() && isFlashlight(item.getItemId());
        java.util.UUID u = pr.getUuid();
        TransformComponent tt = chunk.getComponent(index, TransformComponent.getComponentType());
        // the on / off key only while a flashlight is in the hand
        if (inHand && HELD.add(u)) FlashlightKeys.addFor(pr);
        else if (!inHand && HELD.remove(u)) FlashlightKeys.removeFor(pr);
        // Q: swap on <-> off, with a click
        if (FlashlightKeys.PRESSED.remove(u) && inHand && hotbar != null) {
            String id = item.getItemId();
            String to = FlashlightPlugin.item(FlashlightPlugin.isPixel(id), !FlashlightPlugin.isOn(id));
            try {
                byte slot = hotbar.getActiveSlot();
                if (slot >= 0) {
                    hotbar.getInventory().setItemStackForSlot(slot, new com.hypixel.hytale.server.core.inventory.ItemStack(to, 1));
                    item = hotbar.getActiveItem();
                    if (tt != null) click(tt.getPosition(), commands);
                }
            } catch (RuntimeException e) {
                Cells.log("[Flashlight] couldn't switch the flashlight: %s", e);
            }
        }
        boolean holding = item != null && !item.isEmpty() && FlashlightPlugin.isOn(item.getItemId());   // on (square or pixel)
        World w = store.getExternalData().getWorld();
        HeadRotation hh = chunk.getComponent(index, HeadRotation.getComponentType());
        try {
            if (holding && LitBlocks.enabled && w != null && tt != null && hh != null) {
                Vector3d p0 = tt.getPosition();
                Vector3d eye = new Vector3d(p0.x, p0.y + 1.6, p0.z);
                Vector3d dir = hh.getDirection();
                LitBlocks.flashlight(pr, eye, dir, w, LitBlocks.shapeOfItem(item.getItemId()));
                if (LitBlocks.mobCount > 0 && LitBlocks.mobDue(pr)) {
                    List<Ref<EntityStore>> near = new ArrayList<>();
                    try {
                        store.getResource(EntityModule.get().getEntitySpatialResourceType())
                            .getSpatialStructure().collect(eye, LitBlocks.range + 1, near);
                    } catch (RuntimeException ignored) { }
                    List<Ref<EntityStore>> refs = new ArrayList<>();
                    List<double[]> pos = new ArrayList<>();
                    for (Ref<EntityStore> e : near) {
                        if (e == null || !e.isValid() || e.equals(me)) continue;
                        if (commands.getComponent(e, Intangible.getComponentType()) != null) continue;
                        if (commands.getComponent(e, ChunkGridAttachment.getComponentType()) != null) continue;
                        if (commands.getComponent(e, PlayerRef.getComponentType()) != null) continue;
                        TransformComponent et = commands.getComponent(e, TransformComponent.getComponentType());
                        if (et == null) continue;
                        Vector3d ep = et.getPosition();
                        refs.add(e);
                        pos.add(new double[]{ep.x, ep.y + 0.5, ep.z});
                    }
                    LitBlocks.mobLights(pr, eye, dir, refs, pos, commands);
                }
            } else if (w != null && LitBlocks.showing(pr)) {
                LitBlocks.clear(pr, w);
                LitBlocks.clearMobs(pr, commands);
            }
        } catch (RuntimeException e) {
            LitBlocks.error(e);
        }
    }
}
