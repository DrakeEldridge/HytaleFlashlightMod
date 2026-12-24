package dev.del.flashlight;

import com.hypixel.hytale.protocol.UpdateType;
import com.hypixel.hytale.protocol.packets.assets.UpdateInputActionConfigs;
import com.hypixel.hytale.server.core.asset.type.inputaction.InputActionDefinition;
import com.hypixel.hytale.server.core.asset.type.inputaction.InputActionPacketGenerator;
import com.hypixel.hytale.server.core.event.events.player.PlayerInputActionEvent;
import com.hypixel.hytale.server.core.universe.PlayerRef;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The on / off key (Server/InputActions/DEL_Flashlight_Toggle.json, Q; can be rebound in Settings -> Controls).
 *
 * Q is the game's Ability 1, which only reaches the server as a press repeated every ~0.1 s, so the flashlight has
 * its own key action instead (the way SubGrid's helm keys work). The server gives every key action to every player
 * when they join; this one is taken back when they're ready and only given while the flashlight is in their hand,
 * so Q works as normal the rest of the time. A press is queued here and handled on the world's thread by
 * FlashlightTick (swap on / off, click).
 */
final class FlashlightKeys {
    static final String TOGGLE = "DEL_Flashlight_Toggle";
    private static final InputActionPacketGenerator PACKETS = new InputActionPacketGenerator();
    /** Players whose on / off key was pressed since their last tick. */
    static final Set<UUID> PRESSED = ConcurrentHashMap.newKeySet();

    private FlashlightKeys() { }

    static void addFor(PlayerRef player) {
        if (player == null) return;
        try {
            var map = InputActionDefinition.getAssetMap();
            InputActionDefinition def = map.getAsset(TOGGLE);
            if (def == null || def.isUnknown()) return;
            Map<String, InputActionDefinition> ours = new LinkedHashMap<>();
            ours.put(TOGGLE, def);
            var packet = (UpdateInputActionConfigs) PACKETS.generateInitPacket(map, ours);
            packet.type = UpdateType.AddOrUpdate;
            player.getPacketHandler().writeNoCache(packet);
        } catch (Throwable t) {
            Cells.log("[Flashlight] couldn't give the on / off key: %s", t);
        }
    }

    static void removeFor(PlayerRef player) {
        if (player == null) return;
        try {
            var packet = PACKETS.generateRemovePacket(InputActionDefinition.getAssetMap(), Set.of(TOGGLE), null);
            player.getPacketHandler().writeNoCache(packet);
        } catch (Throwable t) {
            Cells.log("[Flashlight] couldn't take the on / off key back: %s", t);
        }
    }

    static void handle(PlayerInputActionEvent.Started e) {
        if (!TOGGLE.equals(e.getActionId())) return;
        PlayerRef player = e.getPlayerRefComponent();
        if (player != null) PRESSED.add(player.getUuid());
    }
}
