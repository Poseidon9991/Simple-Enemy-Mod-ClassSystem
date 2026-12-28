package com.poseidon.sem_classsystem.block;

import com.poseidon.sem_classsystem.world.DepotSavedData;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.HorizontalDirectionalBlock;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.DirectionProperty;
import net.minecraft.world.phys.BlockHitResult;

import javax.annotation.Nullable;

// Dedicated directional Naval Pier dock pad for surface ships & submarines (speedboat, tiny_speedboat, triomphant).
// FACING points outward toward the berth/open water so players control which side vessels moor on.
// Reuses VehicleDepotBlockEntity for FE charging, 18-slot ordnance storage, hull repair, and team locking.
public class NavalPierBlock extends VehicleDepotBlock {

    public static final DirectionProperty FACING = HorizontalDirectionalBlock.FACING;

    public NavalPierBlock(Properties properties) {
        super(properties);
        this.registerDefaultState(this.stateDefinition.any().setValue(FACING, Direction.NORTH));
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        builder.add(FACING);
    }

    @Nullable
    @Override
    public BlockState getStateForPlacement(BlockPlaceContext ctx) {
        // Face away from placing player so it points outward toward the water berth
        return this.defaultBlockState().setValue(FACING, ctx.getHorizontalDirection());
    }

    @Override
    public BlockState rotate(BlockState state, Rotation rot) {
        return state.setValue(FACING, rot.rotate(state.getValue(FACING)));
    }

    @Override
    public BlockState mirror(BlockState state, Mirror mirror) {
        return state.rotate(mirror.getRotation(state.getValue(FACING)));
    }

    public static Direction pierFacing(BlockState state) {
        return state.hasProperty(FACING) ? state.getValue(FACING) : Direction.NORTH;
    }

    @Override
    public void onPlace(BlockState state, Level level, BlockPos pos, BlockState oldState, boolean movedByPiston) {
        if (!level.isClientSide && level instanceof ServerLevel sl) {
            DepotSavedData.get(sl).addIfAbsent(sl, pos, DepotSavedData.PUBLIC_OWNER, DepotSavedData.KIND_PIER);
        }
    }

    @Override
    public void setPlacedBy(Level level, BlockPos pos, BlockState state,
                            @Nullable LivingEntity placer, ItemStack stack) {
        if (!level.isClientSide && level instanceof ServerLevel sl && placer instanceof Player player) {
            DepotSavedData.get(sl).add(sl, pos, player.getUUID(), DepotSavedData.KIND_PIER);
            if (level.getBlockEntity(pos) instanceof VehicleDepotBlockEntity depot) {
                depot.setOwnerUuid(player.getUUID());
            }
            if (!com.poseidon.sem_classsystem.compat.sbw.SbwCompat.hasPierWater(sl, pos)) {
                player.displayClientMessage(Component.literal(
                                "Warning: No navigable water (depth >= 2) within 8 blocks of this Naval Pier.")
                        .withStyle(ChatFormatting.YELLOW), true);
            }
        }
    }

    @Override
    public InteractionResult use(BlockState state, Level level, BlockPos pos,
                                 Player player, InteractionHand hand, BlockHitResult hit) {
        if (level.isClientSide) {
            return InteractionResult.SUCCESS;
        }
        if (player instanceof ServerPlayer sp && level instanceof ServerLevel sl
                && level.getBlockEntity(pos) instanceof VehicleDepotBlockEntity depot) {
            java.util.UUID owner = depot.ownerUuid() != null
                    ? depot.ownerUuid()
                    : DepotSavedData.get(sl).ownerOf(sl, pos);
            if (!DepotSavedData.canAccess(sl, sp.getUUID(), owner)) {
                sp.displayClientMessage(Component.literal("Naval Pier locked: owned by another player or team.")
                        .withStyle(ChatFormatting.RED), true);
                return InteractionResult.FAIL;
            }
            Direction dir = state.getValue(FACING);
            boolean wet = com.poseidon.sem_classsystem.compat.sbw.SbwCompat.hasPierWater(sl, pos);
            sp.displayClientMessage(Component.literal(
                            String.format("Naval Pier [%s] FE: %,d / %,d  |  %s",
                                    dir.getName().toUpperCase(), depot.energyStored(), depot.maxEnergy(),
                                    wet ? "Load ammo, missiles, flares & Iron" : "NO WATER NEARBY (depth >= 2)"))
                    .withStyle(wet ? ChatFormatting.AQUA : ChatFormatting.YELLOW), true);
            sp.openMenu(depot);
            return InteractionResult.CONSUME;
        }
        return InteractionResult.PASS;
    }
}
