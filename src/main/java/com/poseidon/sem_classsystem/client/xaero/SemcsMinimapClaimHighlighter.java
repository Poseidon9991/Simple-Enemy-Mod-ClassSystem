package com.poseidon.sem_classsystem.client.xaero;

import com.poseidon.sem_classsystem.client.UnitMarkerStore;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import xaero.common.minimap.highlight.ChunkHighlighter;
import xaero.hud.minimap.info.render.compile.InfoDisplayCompiler;

import java.util.Map;
import java.util.Set;
import java.util.UUID;

// Native Xaero Minimap chunk highlighter for SEM claimed territory:
// renders merged outer territory borders + subtle inner chunk grid directly
// into the minimap FBO (clips cleanly to circular/square frames and rotates
// natively with the minimap).
public final class SemcsMinimapClaimHighlighter extends ChunkHighlighter {

    public static final SemcsMinimapClaimHighlighter INSTANCE = new SemcsMinimapClaimHighlighter();

    // Own claims: sleek tactical emerald-cyan; other players: warm amber.
    private static final int OWN_RGB = 0x2EE898;
    private static final int OTHER_RGB = 0xFFAA33;

    private static final int OWN_FILL = toXaeroColor(OWN_RGB, 0x46);
    private static final int OWN_OUTER = toXaeroColor(OWN_RGB, 0xE6);
    private static final int OWN_INNER = toXaeroColor(OWN_RGB, 0x58);

    private static final int OTHER_FILL = toXaeroColor(OTHER_RGB, 0x40);
    private static final int OTHER_OUTER = toXaeroColor(OTHER_RGB, 0xDC);
    private static final int OTHER_INNER = toXaeroColor(OTHER_RGB, 0x50);

    private SemcsMinimapClaimHighlighter() {
        super(true);
    }

    // Xaero ChunkHighlighter packs color bytes as BGRA (blue<<24 | green<<16 | red<<8 | alpha).
    private static int toXaeroColor(int rgb, int alpha) {
        int b = (rgb & 0xFF) << 24;
        int g = ((rgb >> 8) & 0xFF) << 16;
        int r = ((rgb >> 16) & 0xFF) << 8;
        return b | g | r | (alpha & 0xFF);
    }

    private static boolean matchesDimension(ResourceKey<Level> dimension) {
        if (dimension == null) {
            return false;
        }
        String claimDim = UnitMarkerStore.claimsDimension();
        return !claimDim.isEmpty() && claimDim.equals(dimension.location().toString());
    }

    @Override
    public boolean regionHasHighlights(ResourceKey<Level> dimension, int regionX, int regionZ) {
        if (!matchesDimension(dimension) || UnitMarkerStore.claims().isEmpty()) {
            return false;
        }
        for (Set<Long> chunks : UnitMarkerStore.claims().values()) {
            for (long key : chunks) {
                int cx = ChunkPos.getX(key);
                int cz = ChunkPos.getZ(key);
                if ((cx >> 5) == regionX && (cz >> 5) == regionZ) {
                    return true;
                }
            }
        }
        return false;
    }

    @Override
    public boolean chunkIsHighlit(ResourceKey<Level> dimension, int chunkX, int chunkZ) {
        if (!matchesDimension(dimension)) {
            return false;
        }
        return UnitMarkerStore.claimOwner(chunkX, chunkZ) != null;
    }

    @Override
    protected int[] getColors(ResourceKey<Level> dimension, int chunkX, int chunkZ) {
        if (!matchesDimension(dimension)) {
            return null;
        }
        UUID owner = UnitMarkerStore.claimOwner(chunkX, chunkZ);
        if (owner == null) {
            return null;
        }
        Minecraft mc = Minecraft.getInstance();
        boolean mine = mc.player != null && owner.equals(mc.player.getUUID());
        int fill = mine ? OWN_FILL : OTHER_FILL;
        int outer = mine ? OWN_OUTER : OTHER_OUTER;
        int inner = mine ? OWN_INNER : OTHER_INNER;

        boolean sameNorth = owner.equals(UnitMarkerStore.claimOwner(chunkX, chunkZ - 1));
        boolean sameEast = owner.equals(UnitMarkerStore.claimOwner(chunkX + 1, chunkZ));
        boolean sameSouth = owner.equals(UnitMarkerStore.claimOwner(chunkX, chunkZ + 1));
        boolean sameWest = owner.equals(UnitMarkerStore.claimOwner(chunkX - 1, chunkZ));

        return new int[]{
                fill,
                sameNorth ? inner : outer,
                sameEast ? inner : outer,
                sameSouth ? inner : outer,
                sameWest ? inner : outer
        };
    }

    @Override
    public void addChunkHighlightTooltips(InfoDisplayCompiler compiler,
                                          ResourceKey<Level> dimension,
                                          int chunkX, int chunkZ, int width) {
        // Optional info display tooltip skipped to keep HUD clean
    }
}
