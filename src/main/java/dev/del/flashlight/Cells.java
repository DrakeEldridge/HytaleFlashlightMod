package dev.del.flashlight;

import com.hypixel.hytale.logger.HytaleLogger;

import java.util.logging.Level;

/** Block cells packed into one long (x, y, z), and the mod's log. */
final class Cells {
    private Cells() { }

    static HytaleLogger LOGGER;

    static long key(int x, int y, int z) {
        return ((long) (x & 0x3FFFFFF) << 38) | ((long) (y & 0xFFF) << 26) | (z & 0x3FFFFFF);
    }

    static int unX(long k) { return (int) (k >> 38) << 6 >> 6; }
    static int unY(long k) { return (int) ((k >> 26) & 0xFFF) << 20 >> 20; }
    static int unZ(long k) { return (int) (k & 0x3FFFFFF) << 6 >> 6; }

    static void log(String msg, Object... args) {
        if (LOGGER == null) return;
        LOGGER.at(Level.INFO).log("%s", args.length == 0 ? msg : String.format(msg, args));
    }
}
