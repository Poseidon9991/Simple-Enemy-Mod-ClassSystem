package com.poseidon.sem_classsystem.item;

import com.poseidon.sem_classsystem.SemClassSystem;
import com.poseidon.sem_classsystem.entity.ai.UnitChunkDutyGoal;
import com.poseidon.sem_classsystem.network.PacketAssignRoute;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.TagKey;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import net.nekoyuni.SimpleEnemyMod.entity.ai.orders.OrderType;
import net.nekoyuni.SimpleEnemyMod.entity.unit.PmcUnitEntity;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;

/**
 * Field Baton / Route Plotter — lets players plot ground patrol routes in-world
 * without Xaero's map or claimed chunks:
 * - Right-click block: add waypoint (up to 32)
 * - Sneak + Right-click road block (dirt path or #sem_classsystem:patrol_roads): auto-trace road
 * - Right-click owned unit: assign route (Sneak + click: assign all owned units within 16m)
 * - Sneak + Right-click air: clear stored route
 */
public class PatrolBatonItem extends Item {

    public static final int MAX_WAYPOINTS = PacketAssignRoute.MAX_WAYPOINTS;
    public static final TagKey<Block> PATROL_ROADS_TAG = BlockTags.create(
            new ResourceLocation(SemClassSystem.MODID, "patrol_roads"));

    private static final String TAG_ROUTE = "semcs_baton_route";
    private static final String TAG_DIM = "semcs_baton_dim";

    private static final int MAX_TRACE_STEPS = 90;         // ~3 blocks per step -> up to ~270 blocks
    private static final int ROAD_BRUSH_RADIUS = 2;        // sweeps 1..5 block wide roads cleanly
    private static final int LOCAL_SEARCH_LIMIT = 12;      // max road steps to cross brush/narrow bends
    private static final double SAMPLE_SPACING_SQR = 64.0; // keep a waypoint every ~8 blocks
    private static final double SQUAD_ASSIGN_RADIUS = 16.0D;

    public PatrolBatonItem(Properties properties) {
        super(properties);
    }

    @Override
    public InteractionResult useOn(UseOnContext context) {
        Level level = context.getLevel();
        Player player = context.getPlayer();
        if (player == null) {
            return InteractionResult.PASS;
        }
        if (level.isClientSide) {
            return InteractionResult.SUCCESS;
        }

        ItemStack stack = context.getItemInHand();
        BlockPos clickedPos = context.getClickedPos();
        String dim = level.dimension().location().toString();

        BlockPos roadBase = resolveRoadPos(level, clickedPos);
        if (player.isShiftKeyDown() && roadBase != null) {
            long[] traced = traceRoadRoute(level, roadBase, player.getLookAngle());
            if (traced.length < 2) {
                level.playSound(null, clickedPos, SoundEvents.NOTE_BLOCK_DIDGERIDOO.value(),
                        SoundSource.PLAYERS, 0.6F, 0.8F);
                player.displayClientMessage(Component.translatable(
                        "message.sem_classsystem.baton_road_short"), true);
                return InteractionResult.SUCCESS;
            }
            saveRoute(stack, dim, traced);
            level.playSound(null, clickedPos, SoundEvents.EXPERIENCE_ORB_PICKUP,
                    SoundSource.PLAYERS, 0.7F, 1.25F);
            player.displayClientMessage(Component.translatable(
                    "message.sem_classsystem.baton_road_traced", traced.length), true);
            player.getCooldowns().addCooldown(this, 8);
            return InteractionResult.SUCCESS;
        }

        BlockPos wp = level.getBlockState(clickedPos).blocksMotion()
                ? clickedPos.above()
                : clickedPos;
        long[] current = getRoute(stack, dim);
        if (current.length >= MAX_WAYPOINTS) {
            level.playSound(null, clickedPos, SoundEvents.UI_BUTTON_CLICK.value(),
                    SoundSource.PLAYERS, 0.5F, 0.7F);
            player.displayClientMessage(Component.translatable(
                    "message.sem_classsystem.baton_full", MAX_WAYPOINTS), true);
            return InteractionResult.SUCCESS;
        }
        long packed = wp.asLong();
        if (current.length > 0 && current[current.length - 1] == packed) {
            player.displayClientMessage(Component.translatable(
                    "message.sem_classsystem.baton_duplicate", current.length), true);
            return InteractionResult.SUCCESS;
        }

        long[] updated = new long[current.length + 1];
        System.arraycopy(current, 0, updated, 0, current.length);
        updated[current.length] = packed;
        saveRoute(stack, dim, updated);

        float pitch = Math.min(1.85F, 1.05F + updated.length * 0.03F);
        level.playSound(null, clickedPos, SoundEvents.COMPARATOR_CLICK,
                SoundSource.PLAYERS, 0.65F, pitch);
        player.displayClientMessage(Component.translatable(
                "message.sem_classsystem.baton_wp_added",
                updated.length, wp.getX(), wp.getY(), wp.getZ()), true);
        player.getCooldowns().addCooldown(this, 4);
        return InteractionResult.SUCCESS;
    }

    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        ItemStack stack = player.getItemInHand(hand);
        if (!player.isShiftKeyDown()) {
            return InteractionResultHolder.pass(stack);
        }
        if (!level.isClientSide) {
            long[] raw = getRawRoute(stack);
            if (raw.length > 0) {
                clearRoute(stack);
                level.playSound(null, player.blockPosition(), SoundEvents.UI_BUTTON_CLICK.value(),
                        SoundSource.PLAYERS, 0.6F, 0.8F);
                player.displayClientMessage(Component.translatable(
                        "message.sem_classsystem.baton_cleared"), true);
            } else {
                player.displayClientMessage(Component.translatable(
                        "message.sem_classsystem.baton_empty_hint"), true);
            }
        }
        return InteractionResultHolder.success(stack);
    }

    @Override
    public InteractionResult interactLivingEntity(ItemStack stack, Player player,
                                                  LivingEntity target, InteractionHand hand) {
        if (!(target instanceof PmcUnitEntity unit)) {
            return InteractionResult.PASS;
        }
        if (player.level().isClientSide) {
            return InteractionResult.SUCCESS;
        }
        if (!unit.isOwnedBy(player)) {
            player.displayClientMessage(Component.translatable(
                    "message.sem_classsystem.baton_not_owned"), true);
            return InteractionResult.SUCCESS;
        }

        String dim = player.level().dimension().location().toString();
        long[] route = getRoute(stack, dim);
        if (route.length < 2) {
            player.level().playSound(null, unit.blockPosition(), SoundEvents.UI_BUTTON_CLICK.value(),
                    SoundSource.PLAYERS, 0.5F, 0.75F);
            player.displayClientMessage(Component.translatable(
                    "message.sem_classsystem.baton_need_two"), true);
            return InteractionResult.SUCCESS;
        }

        if (player.isShiftKeyDown()) {
            List<PmcUnitEntity> squad = player.level().getEntitiesOfClass(
                    PmcUnitEntity.class,
                    unit.getBoundingBox().inflate(SQUAD_ASSIGN_RADIUS),
                    u -> u.isAlive() && u.isOwnedBy(player));
            for (PmcUnitEntity member : squad) {
                applyRoute(member, dim, route);
            }
            com.poseidon.sem_classsystem.event.UnitVoiceEvents.playSquadAck(squad);
            player.level().playSound(null, unit.blockPosition(), SoundEvents.EXPERIENCE_ORB_PICKUP,
                    SoundSource.PLAYERS, 0.8F, 1.15F);
            player.displayClientMessage(Component.translatable(
                    "message.sem_classsystem.baton_assigned_squad",
                    squad.size(), route.length), true);
        } else {
            applyRoute(unit, dim, route);
            com.poseidon.sem_classsystem.event.UnitVoiceEvents.playVoice(
                    unit, com.poseidon.sem_classsystem.event.UnitVoiceEvents.VoiceKind.ORDER_ACK);
            player.level().playSound(null, unit.blockPosition(), SoundEvents.EXPERIENCE_ORB_PICKUP,
                    SoundSource.PLAYERS, 0.75F, 1.2F);
            player.displayClientMessage(Component.translatable(
                    "message.sem_classsystem.baton_assigned_unit",
                    unit.getName().getString(), route.length), true);
        }
        player.getCooldowns().addCooldown(this, 6);
        return InteractionResult.SUCCESS;
    }

    @Override
    public void appendHoverText(ItemStack stack, @Nullable Level level,
                                List<Component> tooltip, TooltipFlag flag) {
        long[] raw = getRawRoute(stack);
        if (raw.length > 0) {
            String dim = stack.hasTag() ? stack.getTag().getString(TAG_DIM) : "";
            tooltip.add(Component.translatable("item.sem_classsystem.patrol_baton.stored",
                    raw.length, MAX_WAYPOINTS).withStyle(ChatFormatting.AQUA));
            if (!dim.isEmpty()) {
                String shortDim = dim.contains(":") ? dim.substring(dim.indexOf(':') + 1) : dim;
                tooltip.add(Component.literal("  Dim: " + shortDim)
                        .withStyle(ChatFormatting.DARK_GRAY));
            }
        } else {
            tooltip.add(Component.translatable("item.sem_classsystem.patrol_baton.none")
                    .withStyle(ChatFormatting.GRAY));
        }
        tooltip.add(Component.translatable("item.sem_classsystem.patrol_baton.hint1")
                .withStyle(ChatFormatting.YELLOW));
        tooltip.add(Component.translatable("item.sem_classsystem.patrol_baton.hint2")
                .withStyle(ChatFormatting.YELLOW));
        tooltip.add(Component.translatable("item.sem_classsystem.patrol_baton.hint3")
                .withStyle(ChatFormatting.DARK_AQUA));
    }

    // ---- Shared NBT helpers (used by client preview) ------------------------

    public static long[] getRoute(ItemStack stack, String dimension) {
        if (!stack.hasTag()) {
            return new long[0];
        }
        CompoundTag tag = stack.getTag();
        if (!dimension.equals(tag.getString(TAG_DIM))) {
            return new long[0];
        }
        return tag.getLongArray(TAG_ROUTE);
    }

    public static long[] getRawRoute(ItemStack stack) {
        return stack.hasTag() ? stack.getTag().getLongArray(TAG_ROUTE) : new long[0];
    }

    private static void saveRoute(ItemStack stack, String dimension, long[] route) {
        CompoundTag tag = stack.getOrCreateTag();
        tag.putString(TAG_DIM, dimension);
        tag.putLongArray(TAG_ROUTE, route);
    }

    private static void clearRoute(ItemStack stack) {
        if (!stack.hasTag()) {
            return;
        }
        CompoundTag tag = stack.getTag();
        tag.remove(TAG_ROUTE);
        tag.remove(TAG_DIM);
    }

    private static void applyRoute(PmcUnitEntity unit, String dimension, long[] route) {
        unit.setTarget(null);
        unit.releaseMovementLock();
        unit.setOrder(OrderType.HOLD_POSITION);
        unit.resetCommanderGoalCooldown();
        UnitChunkDutyGoal.assignRoute(unit, dimension, route);
    }

    // ---- Road detection & directional spline trace --------------------------

    @Nullable
    private static BlockPos resolveRoadPos(Level level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        if (isRoadBlock(state)) {
            return pos;
        }
        if (!state.blocksMotion()) {
            BlockPos below = pos.below();
            if (isRoadBlock(level.getBlockState(below))) {
                return below;
            }
        }
        return null;
    }

    public static boolean isRoadBlock(BlockState state) {
        return state.is(Blocks.DIRT_PATH) || state.is(PATROL_ROADS_TAG);
    }

    /**
     * Walks connected road blocks starting at {@code start} in the direction of
     * {@code lookVec}, handling 1..5 block wide paths, gentle elevation steps, curves,
     * and closed loops, downsampled every ~8 blocks up to {@link #MAX_WAYPOINTS}.
     */
    private static long[] traceRoadRoute(Level level, BlockPos start, Vec3 lookVec) {
        double hLen = Math.hypot(lookVec.x, lookVec.z);
        double dirX = hLen > 1.0E-4 ? lookVec.x / hLen : 1.0;
        double dirZ = hLen > 1.0E-4 ? lookVec.z / hLen : 0.0;

        List<BlockPos> spine = new ArrayList<>();
        spine.add(start.above());

        Set<Long> consumed = new HashSet<>();
        consumeBrush(level, start, consumed);

        BlockPos tip = start;
        for (int step = 0; step < MAX_TRACE_STEPS; step++) {
            BlockPos next = findNextRoadStep(level, tip, consumed, dirX, dirZ);
            if (next == null) {
                break;
            }

            double dx = next.getX() - tip.getX();
            double dz = next.getZ() - tip.getZ();
            double len = Math.hypot(dx, dz);
            if (len > 1.0E-4) {
                double ndx = dx / len;
                double ndz = dz / len;
                // Smooth forward heading so corners don't snap backwards
                double sx = dirX * 0.45 + ndx * 0.55;
                double sz = dirZ * 0.45 + ndz * 0.55;
                double sLen = Math.hypot(sx, sz);
                if (sLen > 1.0E-4) {
                    dirX = sx / sLen;
                    dirZ = sz / sLen;
                }
            }

            consumeBrush(level, next, consumed);
            tip = next;
            spine.add(tip.above());

            // Closed-loop check: if we walked a loop and arrived back near start, stop cleanly
            if (spine.size() >= 6 && tip.distSqr(start) <= 36.0) {
                break;
            }
        }

        return downsampleSpine(spine);
    }

    private static void consumeBrush(Level level, BlockPos center, Set<Long> consumed) {
        for (int dx = -ROAD_BRUSH_RADIUS; dx <= ROAD_BRUSH_RADIUS; dx++) {
            for (int dz = -ROAD_BRUSH_RADIUS; dz <= ROAD_BRUSH_RADIUS; dz++) {
                for (int dy = -1; dy <= 1; dy++) {
                    BlockPos p = center.offset(dx, dy, dz);
                    if (isRoadBlock(level.getBlockState(p))) {
                        consumed.add(p.asLong());
                    }
                }
            }
        }
    }

    @Nullable
    private static BlockPos findNextRoadStep(Level level, BlockPos tip, Set<Long> consumed,
                                             double dirX, double dirZ) {
        Queue<BlockPos> queue = new ArrayDeque<>();
        Map<Long, Integer> dist = new HashMap<>();
        long tipKey = tip.asLong();
        queue.add(tip);
        dist.put(tipKey, 0);

        List<BlockPos> candidates = new ArrayList<>();
        int bestStepDist = Integer.MAX_VALUE;

        while (!queue.isEmpty()) {
            BlockPos cur = queue.poll();
            int d = dist.get(cur.asLong());
            if (d >= bestStepDist || d >= LOCAL_SEARCH_LIMIT) {
                continue;
            }

            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    for (int dy = -1; dy <= 1; dy++) {
                        if (dx == 0 && dz == 0 && dy == 0) {
                            continue;
                        }
                        BlockPos nb = cur.offset(dx, dy, dz);
                        long nbKey = nb.asLong();
                        if (dist.containsKey(nbKey) || !isRoadBlock(level.getBlockState(nb))) {
                            continue;
                        }

                        boolean isUnconsumed = !consumed.contains(nbKey);
                        if (!isUnconsumed) {
                            // Only walk across consumed cells right next to tip (clearing tip's brush)
                            int cheb = Math.max(Math.abs(nb.getX() - tip.getX()),
                                    Math.abs(nb.getZ() - tip.getZ()));
                            if (cheb > ROAD_BRUSH_RADIUS + 1) {
                                continue;
                            }
                        }

                        int nd = d + 1;
                        dist.put(nbKey, nd);
                        if (isUnconsumed) {
                            if (nd <= bestStepDist) {
                                bestStepDist = nd;
                                candidates.add(nb);
                            }
                        } else {
                            queue.add(nb);
                        }
                    }
                }
            }
        }

        if (candidates.isEmpty()) {
            return null;
        }

        BlockPos best = null;
        double bestScore = -Double.MAX_VALUE;
        for (BlockPos cand : candidates) {
            double vx = cand.getX() - tip.getX();
            double vz = cand.getZ() - tip.getZ();
            double len = Math.hypot(vx, vz);
            double align = len > 1.0E-4 ? (vx * dirX + vz * dirZ) / len : 0.0;
            // Slightly penalize vertical jumps unless needed
            double score = align - Math.abs(cand.getY() - tip.getY()) * 0.1;
            if (score > bestScore) {
                bestScore = score;
                best = cand;
            }
        }
        return best;
    }

    private static long[] downsampleSpine(List<BlockPos> spine) {
        if (spine.size() <= 1) {
            return new long[0];
        }
        List<BlockPos> sampled = new ArrayList<>();
        BlockPos lastKept = spine.get(0);
        sampled.add(lastKept);

        for (int i = 1; i < spine.size() - 1; i++) {
            BlockPos candidate = spine.get(i);
            if (candidate.distSqr(lastKept) >= SAMPLE_SPACING_SQR) {
                sampled.add(candidate);
                lastKept = candidate;
                if (sampled.size() >= MAX_WAYPOINTS - 1) {
                    break;
                }
            }
        }

        BlockPos end = spine.get(spine.size() - 1);
        // Append end point if meaningfully separated from both lastKept and start loop
        if (end.distSqr(lastKept) >= 9.0 && sampled.size() < MAX_WAYPOINTS) {
            sampled.add(end);
        }

        long[] out = new long[sampled.size()];
        for (int i = 0; i < sampled.size(); i++) {
            out[i] = sampled.get(i).asLong();
        }
        return out;
    }
}
