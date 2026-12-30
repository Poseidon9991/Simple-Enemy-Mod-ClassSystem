package com.poseidon.sem_classsystem.compat.sbw;

import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity;
import com.poseidon.sem_classsystem.SemClassSystem;
import com.poseidon.sem_classsystem.config.ClassSystemConfig;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.registries.ForgeRegistries;
import org.joml.Vector3f;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

// Zero-compile-dep reflective soft-compat for Enhanced Falling Trees (efallingtrees).
// Lets armored/tracked AI ground vehicles plow through and fell trees with the real falling
// TreeEntity animation instead of getting stuck routing around every trunk in forests.
public final class EnhancedFallingTreesCompat {

    public static final String MODID = "efallingtrees";
    private static final ResourceLocation TREE_ENTITY_ID = new ResourceLocation(MODID, "tree");
    private static final int GIANT_TRUNK_CHECK_HEIGHT = 4;

    private static volatile boolean resolved = false;
    private static volatile boolean available = false;
    private static boolean loggedError = false;

    private static Method mGetTreeType;
    private static Method mBlockGathering;
    private static Constructor<?> cTreeEntity;
    private static Method mSetData;
    private static Method mGetBlocks;

    // Memoize TreeRegistry.getTreeType(BlockState).isPresent() so moving hulls & A* don't
    // run EFT's linear registry scan per block. Cleared on server stop.
    private static final Map<BlockState, Boolean> TREE_TYPE_CACHE = new ConcurrentHashMap<>();

    private EnhancedFallingTreesCompat() {}

    public static void clearCache() {
        TREE_TYPE_CACHE.clear();
    }

    public static boolean available() {
        if (resolved) return available;
        synchronized (EnhancedFallingTreesCompat.class) {
            if (resolved) return available;
            if (ModList.get() == null || !ModList.get().isLoaded(MODID)) {
                resolved = true;
                available = false;
                return false;
            }
            if (!ForgeRegistries.ENTITY_TYPES.containsKey(TREE_ENTITY_ID)) {
                // Early bootstrap before entity registry populated — retry later.
                return false;
            }
            try {
                Class<?> clsRegistry = Class.forName("me.adda.enhanced_falling_trees.api.TreeRegistry");
                Class<?> clsTreeType = Class.forName("me.adda.enhanced_falling_trees.api.TreeType");
                Class<?> clsTreeEntity = Class.forName("me.adda.enhanced_falling_trees.entity.TreeEntity");

                mGetTreeType = clsRegistry.getMethod("getTreeType", BlockState.class);
                mBlockGathering = clsTreeType.getMethod("blockGatheringAlgorithm", BlockPos.class, LevelAccessor.class);
                cTreeEntity = clsTreeEntity.getConstructor(EntityType.class, Level.class);
                mSetData = clsTreeEntity.getMethod("setData", Set.class, BlockPos.class, clsTreeType, Entity.class, ItemStack.class);
                mGetBlocks = clsTreeEntity.getMethod("getBlocks");

                available = true;
                SemClassSystem.LOGGER.info("[SEM-CS] Enhanced Falling Trees detected: armored vehicles can fell trees");
            } catch (Throwable t) {
                available = false;
                SemClassSystem.LOGGER.warn("[SEM-CS] Enhanced Falling Trees present but API mismatch; tree felling disabled", t);
            }
            resolved = true;
            return available;
        }
    }

    // Heavy/armored ground vehicles (tracked hulls, tanks, IFVs, SPAA, SPG artillery) can plow trees.
    public static boolean canVehicleFellTrees(VehicleEntity vehicle) {
        if (!ClassSystemConfig.sbwVehicleTreeFellingEnabled() || !available()) return false;
        if (!HullClassifier.isDrivableGroundHull(vehicle)) return false;
        if (HullClassifier.isTracked(vehicle)) return true;
        HullClassifier.Role role = HullClassifier.roleOf(vehicle);
        return role == HullClassifier.Role.TANK
                || role == HullClassifier.Role.IFV_APC
                || role == HullClassifier.Role.SPAA
                || role == HullClassifier.Role.ARTILLERY;
    }

    public static boolean isFoliage(BlockState state) {
        return state.is(BlockTags.LEAVES);
    }

    public static boolean isFellable(BlockGetter level, BlockPos pos, BlockState state) {
        if (!available() || state.isAir()) return false;
        try {
            boolean registered = TREE_TYPE_CACHE.computeIfAbsent(state, EnhancedFallingTreesCompat::lookupTreeTypePresent);
            if (!registered) return false;
            if (!isNaturalTreeLog(level, pos, state)) {
                return false;
            }
            if (ClassSystemConfig.sbwVehicleTreeExemptGiantTrunks() && isGiantTrunk(level, pos, state)) {
                return false;
            }
            return true;
        } catch (Throwable t) {
            warnOnce("isFellable failed", t);
            return false;
        }
    }

    // Distinguishes real forest tree trunks from village houses / player-built log walls & pillars.
    // Rejects any log touching man-made structure blocks or lacking a leaf canopy overhead.
    private static boolean isNaturalTreeLog(BlockGetter level, BlockPos pos, BlockState logState) {
        BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos();
        // 1. Reject logs attached to man-made structure blocks (village houses, cabins, fences, roofs)
        for (int dy = 0; dy <= 1; dy++) {
            int y = pos.getY() + dy;
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    if (dx == 0 && dz == 0) continue;
                    m.set(pos.getX() + dx, y, pos.getZ() + dz);
                    BlockState adj = level.getBlockState(m);
                    if (isStructureBlock(adj)) {
                        return false;
                    }
                }
            }
        }
        // 2. Require actual leaves above the trunk (within 14 blocks up, +-1 XZ) so bare house beams never fell
        int topLogY = pos.getY();
        for (int dy = 1; dy <= 12; dy++) {
            m.set(pos.getX(), pos.getY() + dy, pos.getZ());
            BlockState up = level.getBlockState(m);
            if (up.is(BlockTags.LEAVES)) {
                return true;
            }
            if (isStructureBlock(up)) {
                return false;
            }
            if (up.is(logState.getBlock()) || up.is(BlockTags.LOGS)) {
                topLogY = pos.getY() + dy;
                continue;
            }
            break;
        }
        for (int y = topLogY; y <= topLogY + 3; y++) {
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    m.set(pos.getX() + dx, y, pos.getZ() + dz);
                    BlockState s = level.getBlockState(m);
                    if (s.is(BlockTags.LEAVES)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static boolean isStructureBlock(BlockState s) {
        if (s.isAir() || s.is(BlockTags.LEAVES) || s.is(BlockTags.LOGS)) return false;
        if (s.is(BlockTags.PLANKS) || s.is(BlockTags.STAIRS) || s.is(BlockTags.SLABS)
                || s.is(BlockTags.DOORS) || s.is(BlockTags.TRAPDOORS) || s.is(BlockTags.FENCES)
                || s.is(BlockTags.FENCE_GATES) || s.is(BlockTags.WALLS) || s.is(BlockTags.BEDS)
                || s.is(BlockTags.WOOL) || s.is(BlockTags.TERRACOTTA)) {
            return true;
        }
        return s.is(Blocks.COBBLESTONE) || s.is(Blocks.MOSSY_COBBLESTONE)
                || s.is(Blocks.STONE_BRICKS) || s.is(Blocks.BRICKS)
                || s.is(Blocks.GLASS) || s.is(Blocks.GLASS_PANE)
                || s.is(Blocks.CRAFTING_TABLE) || s.is(Blocks.FURNACE)
                || s.is(Blocks.CHEST) || s.is(Blocks.BARREL)
                || s.is(Blocks.TORCH) || s.is(Blocks.WALL_TORCH);
    }

    private static boolean lookupTreeTypePresent(BlockState state) {
        try {
            Object opt = mGetTreeType.invoke(null, state);
            return opt instanceof Optional<?> o && o.isPresent();
        } catch (Throwable t) {
            warnOnce("TreeRegistry.getTreeType failed", t);
            return false;
        }
    }

    // Scans a compact bumper/hull envelope around a moving heavy vehicle and fells up to 2 trunks per call.
    public static int tryFellAhead(VehicleEntity vehicle) {
        if (vehicle.level().isClientSide() || !canVehicleFellTrees(vehicle)) return 0;
        Level level = vehicle.level();
        Vector3f fwd = vehicle.getForwardDirection();
        double flen = Math.hypot(fwd.x(), fwd.z());
        double fx = flen > 1.0E-4D ? fwd.x() / flen : -Math.sin(Math.toRadians(vehicle.getYRot()));
        double fz = flen > 1.0E-4D ? fwd.z() / flen : Math.cos(Math.toRadians(vehicle.getYRot()));

        double halfW = Math.max(1.2D, vehicle.getBbWidth() * 0.5D + 0.55D);
        double probeX = vehicle.getX() + fx * (vehicle.getBbWidth() * 0.35D + 0.9D);
        double probeZ = vehicle.getZ() + fz * (vehicle.getBbWidth() * 0.35D + 0.9D);
        int minX = Mth.floor(probeX - halfW);
        int maxX = Mth.floor(probeX + halfW);
        int minZ = Mth.floor(probeZ - halfW);
        int maxZ = Mth.floor(probeZ + halfW);
        int baseY = Mth.floor(vehicle.getY());
        int maxY = baseY + Math.min(3, Math.max(2, Mth.ceil(vehicle.getBbHeight())));

        int felled = 0;
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        for (int x = minX; x <= maxX && felled < 2; x++) {
            for (int z = minZ; z <= maxZ && felled < 2; z++) {
                if (!level.hasChunk(x >> 4, z >> 4)) continue;
                for (int y = baseY; y <= maxY && felled < 2; y++) {
                    cursor.set(x, y, z);
                    BlockState state = level.getBlockState(cursor);
                    if (isFellable(level, cursor, state)) {
                        if (tryFell(level, cursor.immutable(), vehicle)) {
                            felled++;
                            break; // trunk gone; move to next XZ column
                        }
                    }
                }
            }
        }
        return felled;
    }

    @SuppressWarnings("unchecked")
    public static boolean tryFell(Level level, BlockPos pos, Entity owner) {
        if (!available()) return false;
        try {
            BlockState state = level.getBlockState(pos);
            if (!isFellable(level, pos, state)) return false;
            Optional<?> treeTypeOpt = (Optional<?>) mGetTreeType.invoke(null, state);
            if (treeTypeOpt == null || treeTypeOpt.isEmpty()) return false;
            Object treeType = treeTypeOpt.get();

            Set<BlockPos> gathered = (Set<BlockPos>) mBlockGathering.invoke(treeType, pos, level);
            if (gathered == null || gathered.isEmpty()) return false;

            EntityType<?> treeEntityType = ForgeRegistries.ENTITY_TYPES.getValue(TREE_ENTITY_ID);
            if (treeEntityType == null) return false;

            Entity treeEntity = (Entity) cTreeEntity.newInstance(treeEntityType, level);
            treeEntity.setPos(pos.getCenter().add(0.0D, -0.5D, 0.0D));
            mSetData.invoke(treeEntity, gathered, pos, treeType, owner, ItemStack.EMPTY);
            level.addFreshEntity(treeEntity);

            // Two-pass clean removal (matches EFT's destroyTree without requiring a Player)
            BlockState air = Blocks.AIR.defaultBlockState();
            List<BlockPos> removedPos = new ArrayList<>(gathered.size());
            List<BlockState> removedOld = new ArrayList<>(gathered.size());
            for (BlockPos bp : gathered) {
                removedOld.add(level.getBlockState(bp));
                removedPos.add(bp);
                level.setBlock(bp, air, Block.UPDATE_ALL, 0);
            }
            int neighborFlags = Block.UPDATE_ALL & -34;
            for (int i = 0; i < removedPos.size(); i++) {
                BlockPos bp = removedPos.get(i);
                BlockState old = removedOld.get(i);
                old.updateIndirectNeighbourShapes(level, bp, neighborFlags, 511);
                air.updateNeighbourShapes(level, bp, neighborFlags, 511);
                air.updateIndirectNeighbourShapes(level, bp, neighborFlags, 511);
            }
            Map<BlockPos, BlockState> blocks = (Map<BlockPos, BlockState>) mGetBlocks.invoke(treeEntity);
            if (blocks != null) {
                for (Map.Entry<BlockPos, BlockState> entry : blocks.entrySet()) {
                    level.sendBlockUpdated(entry.getKey().offset(pos), entry.getValue(), air, 3);
                }
            }
            return true;
        } catch (Throwable t) {
            warnOnce("tryFell failed", t);
            return false;
        }
    }

    static boolean isGiantTrunk(BlockGetter level, BlockPos pos, BlockState state) {
        Block log = state.getBlock();
        for (int cx = -1; cx <= 0; cx++) {
            for (int cz = -1; cz <= 0; cz++) {
                if (squareMatches(level, pos, cx, cz, log)) return true;
            }
        }
        return false;
    }

    private static boolean squareMatches(BlockGetter level, BlockPos pos, int cx, int cz, Block log) {
        for (int dy = 0; dy < GIANT_TRUNK_CHECK_HEIGHT; dy++) {
            if (!level.getBlockState(pos.offset(cx, dy, cz)).is(log)
                    || !level.getBlockState(pos.offset(cx + 1, dy, cz)).is(log)
                    || !level.getBlockState(pos.offset(cx, dy, cz + 1)).is(log)
                    || !level.getBlockState(pos.offset(cx + 1, dy, cz + 1)).is(log)) {
                return false;
            }
        }
        return true;
    }

    private static void warnOnce(String msg, Throwable t) {
        if (!loggedError) {
            loggedError = true;
            SemClassSystem.LOGGER.warn("[SEM-CS] Enhanced Falling Trees compat error: {}", msg, t);
        }
    }
}
