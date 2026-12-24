package dev.del.flashlight;

import com.hypixel.hytale.component.Ref;
import com.hypixel.hytale.component.Store;
import com.hypixel.hytale.server.core.Message;
import com.hypixel.hytale.server.core.command.system.CommandContext;
import com.hypixel.hytale.server.core.command.system.CommandSender;
import com.hypixel.hytale.server.core.command.system.ParseResult;
import com.hypixel.hytale.server.core.command.system.arguments.system.RequiredArg;
import com.hypixel.hytale.server.core.command.system.arguments.types.SingleArgumentType;
import com.hypixel.hytale.server.core.command.system.basecommands.AbstractPlayerCommand;
import com.hypixel.hytale.server.core.command.system.suggestion.SuggestionResult;
import com.hypixel.hytale.server.core.event.events.player.PlayerDisconnectEvent;
import com.hypixel.hytale.server.core.event.events.player.PlayerInputActionEvent;
import com.hypixel.hytale.server.core.event.events.player.PlayerReadyEvent;
import com.hypixel.hytale.server.core.plugin.JavaPlugin;
import com.hypixel.hytale.server.core.plugin.JavaPluginInit;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.world.World;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;

import javax.annotation.Nonnull;
import java.util.Locale;
import java.util.function.Function;

/**
 * A handheld flashlight whose beam really lights the world: while it's held, the blocks, plants, the water's surface
 * and mobs it points at are lit (LitBlocks), and put back as the beam moves on. Moved out of the SubGrid submarine mod.
 */
public final class FlashlightPlugin extends JavaPlugin {
    /** 0.1.3: the flashlight comes off (DEL_Flashlight, the one in the creative menu); Q turns it on (DEL_Flashlight_On). */
    static final String ITEM = "DEL_Flashlight_On";
    /** 0.1.1: the same flashlight switched off (no beam in its model, no light); Q swaps the two. */
    static final String ITEM_OFF = "DEL_Flashlight";
    /** 0.1.2: the pixel beam (Hytale's blocky circle), on and off; /flashlightshape swaps square <-> pixel. */
    static final String ITEM_PIXEL = "DEL_Flashlight_Pixel_On", ITEM_PIXEL_OFF = "DEL_Flashlight_Pixel";

    static boolean isFlashlight(String id) {
        return ITEM.equals(id) || ITEM_OFF.equals(id) || ITEM_PIXEL.equals(id) || ITEM_PIXEL_OFF.equals(id);
    }
    static boolean isOn(String id) { return ITEM.equals(id) || ITEM_PIXEL.equals(id); }
    static boolean isPixel(String id) { return ITEM_PIXEL.equals(id) || ITEM_PIXEL_OFF.equals(id); }
    static String item(boolean pixel, boolean on) {
        return pixel ? (on ? ITEM_PIXEL : ITEM_PIXEL_OFF) : (on ? ITEM : ITEM_OFF);
    }
    /** 0.1.1: the on / off click (Server/Audio/SoundEvents). */
    static final String CLICK = "DEL_Flashlight_Click";

    public FlashlightPlugin(@Nonnull JavaPluginInit init) {
        super(init);
    }

    @Override
    protected void setup() {
        Cells.LOGGER = getLogger();
        getEntityStoreRegistry().registerSystem(new FlashlightTick());
        getEntityStoreRegistry().registerSystem(new Grids.Tracker());   // 0.1.3: chunk grids, lit by GridLit
        LitBlocks.startCopyMaker();   // the glowing block copies, made before anyone joins
        LitBlocks.initFile(getDataDirectory());   // lit_real.txt: what's lit now, put back after a crash
        getEventRegistry().registerGlobal(PlayerDisconnectEvent.class, (PlayerDisconnectEvent e) -> {
            if (e.getPlayerRef() != null) {
                LitBlocks.left(e.getPlayerRef().getUuid());
                FlashlightTick.HELD.remove(e.getPlayerRef().getUuid());
                FlashlightKeys.PRESSED.remove(e.getPlayerRef().getUuid());
            }
        });
        getEventRegistry().registerGlobal(PlayerReadyEvent.class, (PlayerReadyEvent e) -> {
            Ref<EntityStore> p = e.getPlayerRef();
            if (p != null && p.isValid()) {
                LitBlocks.putBackSaved(p.getStore().getExternalData().getWorld());
                // 0.1.1: the on / off key isn't wanted until a flashlight is in their hand (the tick gives it then)
                PlayerRef pr = p.getStore().getComponent(p, PlayerRef.getComponentType());
                if (pr != null) {
                    FlashlightKeys.removeFor(pr);
                    FlashlightTick.HELD.remove(pr.getUuid());
                }
            }
        });
        getEventRegistry().registerGlobal(PlayerInputActionEvent.Started.class,
            (PlayerInputActionEvent.Started e) -> FlashlightKeys.handle(e));

        // 0.1.2: the beam's shape (swaps every flashlight in your hotbar, keeping it on or off)
        getCommandRegistry().registerCommand(new SettingCommand("flashlightshape", "Flashlight beam shape: square or pixel (swaps the flashlights in your hotbar)",
            "shape", "square or pixel", true, new String[]{"square", "pixel"}, m -> {
                boolean pixel;
                if (m.equals("square") || m.equals("box") || m.equals("s")) pixel = false;
                else if (m.equals("pixel") || m.equals("round") || m.equals("circle") || m.equals("p")) pixel = true;
                else return "Use /flashlightshape square or /flashlightshape pixel.";
                int n = swapShape(SettingCommand.STORE.get(), SettingCommand.REF.get(), pixel);
                return n == 0 ? "No flashlight in your hotbar to change (the shape goes with the flashlight)."
                    : "Flashlight beam: " + (pixel ? "pixel" : "square") + " (" + n + " flashlight" + (n == 1 ? "" : "s") + " swapped).";
            }));
        // 0.1.8: status for anyone; on / off (the whole server's flashlight light) for admins only
        getCommandRegistry().registerCommand(new SettingCommand("flashlight", "Flashlight light: status (anyone), on or off (admins: for the whole server)",
            "on|off|status", "on, off or status", true, new String[]{"status", "on", "off"}, m -> {
                if (m.equals("status")) return LitBlocks.status();
                if (!m.equals("on") && !m.equals("off")) return "Use /flashlight on, off or status.";
                LitBlocks.setEnabled(m.equals("on"));
                return "Flashlight light: " + m + " (until restart).";
            }));
        getCommandRegistry().registerCommand(new SettingCommand("flashlightrange", "Flashlight: how far the light reaches, in blocks (12-150)",
            "blocks", "12 to 150", false, new String[]{"25", "50", "75", "100", "150"}, m -> {
                double n; try { n = Double.parseDouble(m); } catch (NumberFormatException e) { return "Use /flashlightrange <12-150>."; }
                if (n < 12 || n > 150) return "Use /flashlightrange <12-150>.";
                LitBlocks.range = n;
                return "Flashlight reach: " + (int) n + " blocks (until restart).";
            }));
        getCommandRegistry().registerCommand(new SettingCommand("flashlightheat", "Flashlight: strength from where things are in the beam (on) or all full (off)",
            "on|off", "on or off", false, new String[]{"on", "off"}, m -> {
                if (!m.equals("on") && !m.equals("off")) return "Use /flashlightheat on or off.";
                LitBlocks.heat = m.equals("on");
                return "Heat map: " + m + " (until restart).";
            }));
        getCommandRegistry().registerCommand(new SettingCommand("flashlightplants", "Flashlight: lamps on plants and small blocks at once (0-200)",
            "count", "0 to 200", false, new String[]{"0", "20", "40", "80", "200"}, m -> {
                int n; try { n = Integer.parseInt(m); } catch (NumberFormatException e) { return "Use /flashlightplants <0-200>."; }
                if (n < 0 || n > 200) return "Use /flashlightplants <0-200>.";
                LitBlocks.plantCount = n;
                return "Plant lamps: up to " + n + " (until restart).";
            }));
        getCommandRegistry().registerCommand(new SettingCommand("flashlightmobs", "Flashlight: mobs carrying a light at once (0-20)",
            "count", "0 to 20", false, new String[]{"0", "3", "6", "10", "20"}, m -> {
                int n; try { n = Integer.parseInt(m); } catch (NumberFormatException e) { return "Use /flashlightmobs <0-20>."; }
                if (n < 0 || n > 20) return "Use /flashlightmobs <0-20>.";
                LitBlocks.mobCount = n;
                return "Mob lights: up to " + n + " (until restart).";
            }));
        getCommandRegistry().registerCommand(new SettingCommand("flashlightfadein", "Flashlight: levels a block brightens per update, 20 a second (1-15, 15 = no fade in)",
            "levels", "1 to 15", false, new String[]{"1", "2", "3", "5", "8", "15"}, m -> {
                int n; try { n = Integer.parseInt(m); } catch (NumberFormatException e) { return "Use /flashlightfadein <1-15>."; }
                if (n < 1 || n > 15) return "Use /flashlightfadein <1-15>.";
                LitBlocks.fadeUp = n;
                return "Light fades in by " + n + " level(s) every 50 ms (until restart).";
            }));
        getCommandRegistry().registerCommand(new SettingCommand("flashlightfadeout", "Flashlight: levels a block dims per update, 20 a second (1-15, 15 = no fade out)",
            "levels", "1 to 15", false, new String[]{"1", "2", "3", "5", "6", "8", "15"}, m -> {
                int n; try { n = Integer.parseInt(m); } catch (NumberFormatException e) { return "Use /flashlightfadeout <1-15>."; }
                if (n < 1 || n > 15) return "Use /flashlightfadeout <1-15>.";
                LitBlocks.fadeDown = n;
                return "Light fades out by " + n + " level(s) every 50 ms (until restart).";
            }));
        getCommandRegistry().registerCommand(new SettingCommand("flashlightfill", "Flashlight: fill this many blocks round each ray's hit (0-6, 0 = rays only)",
            "blocks", "0 to 6", false, new String[]{"0", "1", "2", "3", "4", "5", "6"}, m -> {
                int n; try { n = Integer.parseInt(m); } catch (NumberFormatException e) { return "Use /flashlightfill <0-6>."; }
                if (n < 0 || n > 6) return "Use /flashlightfill <0-6>.";
                LitBlocks.fill = n;
                return "Light fills " + n + " block(s) round each ray's hit (until restart).";
            }));
        getCommandRegistry().registerCommand(new SettingCommand("flashlightlead", "Flashlight: aim this many ms ahead while turning (0-400)",
            "ms", "0 to 400", false, new String[]{"0", "30", "60", "120", "200"}, m -> {
                int n; try { n = Integer.parseInt(m); } catch (NumberFormatException e) { return "Use /flashlightlead <0-400>."; }
                if (n < 0 || n > 400) return "Use /flashlightlead <0-400>.";
                LitBlocks.leadMs = n;
                return "The light leads your turning by " + n + " ms (until restart).";
            }));
        getCommandRegistry().registerCommand(new SettingCommand("flashlightdown", "Flashlight: how far down it can point, in degrees (0-90)",
            "degrees", "0 to 90", false, new String[]{"60", "70", "80", "90"}, m -> {
                double n; try { n = Double.parseDouble(m); } catch (NumberFormatException e) { return "Use /flashlightdown <0-90>."; }
                if (n < 0 || n > 90) return "Use /flashlightdown <0-90>.";
                LitBlocks.maxDown = n;
                return "The light points down at most " + n + " degrees (until restart).";
            }));
        getCommandRegistry().registerCommand(new SettingCommand("flashlightup", "Flashlight: how far up it can point, in degrees (0-90)",
            "degrees", "0 to 90", false, new String[]{"60", "70", "80", "90"}, m -> {
                double n; try { n = Double.parseDouble(m); } catch (NumberFormatException e) { return "Use /flashlightup <0-90>."; }
                if (n < 0 || n > 90) return "Use /flashlightup <0-90>.";
                LitBlocks.maxUp = n;
                return "The light points up at most " + n + " degrees (until restart).";
            }));
        getCommandRegistry().registerCommand(new SettingCommand("flashlightsurface", "Flashlight on the water's surface: lamps this many blocks apart (1-4)",
            "blocks", "1 to 4", false, new String[]{"1", "2", "3", "4"}, m -> {
                int n; try { n = Integer.parseInt(m); } catch (NumberFormatException e) { return "Use /flashlightsurface <1-4>."; }
                if (n < 1 || n > 4) return "Use /flashlightsurface <1-4>.";
                LitBlocks.surfaceSpacing = n;
                return "Lamps on the water's surface " + n + " block(s) apart (until restart).";
            }));
        getCommandRegistry().registerCommand(new SettingCommand("flashlightbleed", "Flashlight: how far light spills past the beam's edge (0-15, 15 = no limit)",
            "blocks", "0 to 15", false, new String[]{"0", "3", "5", "10", "15"}, m -> {
                int n; try { n = Integer.parseInt(m); } catch (NumberFormatException e) { return "Use /flashlightbleed <0-15>."; }
                if (n < 0 || n > 15) return "Use /flashlightbleed <0-15>.";
                LitBlocks.bleed = n;
                return "Light spills up to " + n + " blocks past the beam's edge (until restart).";
            }));
        getCommandRegistry().registerCommand(new SettingCommand("flashlightstep", "Flashlight: only change a block's brightness when it moves by at least this many levels (1-4, 1 = every change)",
            "levels", "1 to 4", false, new String[]{"1", "2", "3", "4"}, m -> {
                int n; try { n = Integer.parseInt(m); } catch (NumberFormatException e) { return "Use /flashlightstep <1-4>."; }
                if (n < 1 || n > 4) return "Use /flashlightstep <1-4>.";
                LitBlocks.minStep = n;
                return n == 1 ? "Every brightness change is shown (until restart)." : "Brightness changes smaller than " + n + " levels are skipped (until restart).";
            }));
        getCommandRegistry().registerCommand(new SettingCommand("flashlightstill", "Flashlight: no changes while you hold this still (degrees, or off)",
            "degrees", "0 to 30 (off = never held)", false, new String[]{"off", "1", "2.5", "5"}, m -> {
                if (m.equals("off")) { LitBlocks.aimDeg = 0; LitBlocks.aimMove = 0; return "The light is never held still (until restart)."; }
                double d; try { d = Double.parseDouble(m); } catch (NumberFormatException e) { return "Use /flashlightstill <0-30> or off."; }
                if (d < 0 || d > 30) return "Use /flashlightstill <0-30> or off.";
                LitBlocks.aimDeg = d;
                LitBlocks.aimMove = Math.max(0.35, d / 7.0);
                return "The light holds still while the aim moves less than " + d + " degrees (until restart).";
            }));
    }

    /** 0.1.2: every flashlight in the hotbar to the square or pixel beam, on stays on and off stays off. */
    static int swapShape(Store<EntityStore> store, Ref<EntityStore> ref, boolean pixel) {
        if (store == null || ref == null) return 0;
        var hotbar = store.getComponent(ref, com.hypixel.hytale.server.core.inventory.InventoryComponent.Hotbar.getComponentType());
        if (hotbar == null) return 0;
        var inv = hotbar.getInventory();
        int n = 0;
        for (short i = 0; i < inv.getCapacity(); i++) {
            var st = inv.getItemStack(i);
            if (st == null || st.isEmpty() || !isFlashlight(st.getItemId())) continue;
            String to = item(pixel, isOn(st.getItemId()));
            if (to.equals(st.getItemId())) continue;
            inv.setItemStackForSlot(i, new com.hypixel.hytale.server.core.inventory.ItemStack(to, 1));
            n++;
        }
        return n;
    }

    static void tell(PlayerRef p, String text) {
        if (p != null) p.sendMessage(Message.raw("[Flashlight] " + text));
    }

    /** A command with one word or number after it; the answer goes back to the player. */
    static final class SettingCommand extends AbstractPlayerCommand {
        private final RequiredArg<String> arg;
        private final Function<String, String> apply;
        private final boolean statusOpen;
        /** The player's store and ref while their command runs (for commands that change their inventory). */
        static final ThreadLocal<Store<EntityStore>> STORE = new ThreadLocal<>();
        static final ThreadLocal<Ref<EntityStore>> REF = new ThreadLocal<>();

        SettingCommand(String name, String description, String argName, String argDescription, boolean statusOpen,
                       String[] options, Function<String, String> apply) {
            super(name, description);
            this.statusOpen = statusOpen;
            if (statusOpen) requireNoPermission();
            this.arg = withRequiredArg(argName, argDescription, new Choices(options));
            this.apply = apply;
            // 0.1.8: on an open command, every word but "status" still needs admin (this command's ".admin" permission)
            this.adminPerm = statusOpen && !name.equals("flashlightshape") ? registerExtendedPermission("admin") : null;
        }
        private final com.hypixel.hytale.server.core.permissions.PermissionQuery adminPerm;

        @Override
        protected void execute(@Nonnull CommandContext context, @Nonnull Store<EntityStore> store, @Nonnull Ref<EntityStore> ref,
                               @Nonnull PlayerRef player, @Nonnull World world) {
            String m = arg.get(context).trim().toLowerCase(Locale.ROOT);
            if (adminPerm != null && !m.equals("status") && !context.sender().hasPermission(adminPerm)) {
                tell(player, "Only admins can turn the flashlight light on or off for the server. /flashlight status shows how it's doing.");
                return;
            }
            STORE.set(store); REF.set(ref);
            try { tell(player, apply.apply(m)); }
            finally { STORE.remove(); REF.remove(); }
        }
    }

    /** Suggestions for a command's word (the ones starting with what's typed). */
    static final class Choices extends SingleArgumentType<String> {
        private final String[] options;

        Choices(String... options) {
            super("value", String.join(" | ", options), options);
            this.options = options;
        }

        @Override public String parse(String s, ParseResult r) { return s; }

        @Override public void suggest(CommandSender sender, String typed, int n, SuggestionResult result) {
            String t = typed == null ? "" : typed.trim().toLowerCase(Locale.ROOT);
            for (String o : options) if (o.toLowerCase(Locale.ROOT).startsWith(t)) result.suggest(o);
        }

        @Override public int getSuggestionValueCount() { return options.length; }
    }
}
