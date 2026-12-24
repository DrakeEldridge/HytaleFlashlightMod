package dev.del.flashlight;

import com.hypixel.hytale.component.Ref;
import com.hypixel.hytale.server.core.asset.type.blocktype.config.BlockType;
import com.hypixel.hytale.server.core.universe.world.chunk.section.BlockSection;
import com.hypixel.hytale.server.core.universe.world.storage.ChunkGrid;
import com.hypixel.hytale.server.core.universe.world.storage.ChunkStore;

import java.util.HashMap;
import java.util.Map;

/** Reads blocks of a chunk grid (the world's own, or any other), caching the sections it has looked at. */
final class BlockReader {
    final ChunkGrid grid;
    final Map<Long, BlockSection> sections = new HashMap<>();

    BlockReader(ChunkGrid grid) { this.grid = grid; }

    BlockSection section(int x, int y, int z) {
        long key = Cells.key(x >> 5, y >> 5, z >> 5);
        if (sections.containsKey(key)) return sections.get(key);
        BlockSection s = null;
        Ref<ChunkStore> ref = grid.getChunkSectionReferenceAtBlock(x, y, z);
        if (ref != null && ref.isValid()) s = grid.getStore().getComponent(ref, BlockSection.getComponentType());
        sections.put(key, s);
        return s;
    }

    int id(int x, int y, int z) {
        BlockSection s = section(x, y, z);
        return s == null ? BlockType.EMPTY_ID : s.get(x, y, z);
    }

    int rotation(int x, int y, int z) {
        BlockSection s = section(x, y, z);
        return s == null ? 0 : s.getRotationIndex(x, y, z);
    }

    int filler(int x, int y, int z) {
        BlockSection s = section(x, y, z);
        return s == null ? 0 : s.getFiller(x, y, z);
    }

    String name(int id) {
        if (id == BlockType.EMPTY_ID) return null;
        BlockType t = BlockType.getAssetMap().getAsset(id);
        return t == null ? null : t.getId();
    }
}
