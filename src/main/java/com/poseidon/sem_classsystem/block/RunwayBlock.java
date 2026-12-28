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

// Dedicated directional Airfield Runway Pad for fixed-wing aircraft (A-10A, jets, bombers, AC-130, A400M).
// FACING points down the takeoff & landing runway axis so players control the exact strip orientation.
// Reuses VehicleDepotBlockEntity for FE charging, 18-slot ordnance storage, hull repair, and team locking.
public class RunwayBlock extends VehicleDepotBlock {

    public static final DirectionProperty FACING = HorizontalDirectionalBlock.FACING;

    public RunwayBlock(Properties properties) {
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
        // Face away from the placing player so placing it points down the runway in front of them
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

    public static float runwayYawDegrees(BlockState state) {
        if (state.hasProperty(FACING)) {
            return state.getValue(FACING).toYRot();
        }
        return 0.0F;
    }

    @Override
    public void onPlace(BlockState state, Level level, BlockPos pos, BlockState oldState, boolean movedByPiston) {
        if (!level.isClientSide && level instanceof ServerLevel sl) {
            DepotSavedData.get(sl).addIfAbsent(sl, pos, DepotSavedData.PUBLIC_OWNER, DepotSavedData.KIND_RUNWAY);
        }
    }

    @Override
    public void setPlacedBy(Level level, BlockPos pos, BlockState state,
                            @Nullable LivingEntity placer, ItemStack stack) {
        if (!level.isClientSide && level instanceof ServerLevel sl && placer instanceof Player player) {
            DepotSavedData.get(sl).add(sl, pos, player.getUUID(), DepotSavedData.KIND_RUNWAY);
            if (level.getBlockEntity(pos) instanceof VehicleDepotBlockEntity depot) {
                depot.setOwnerUuid(player.getUUID());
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
                sp.displayClientMessage(Component.literal("Runway locked: owned by another player or team.")
                        .withStyle(ChatFormatting.RED), true);
                return InteractionResult.FAIL;
            }
            Direction dir = state.getValue(FACING);
            sp.displayClientMessage(Component.literal(
                            String.format("Runway [%s] FE: %,d / %,d  |  Load bombs, missiles, shells, flares & Iron",
                                    dir.getName().toUpperCase(), depot.energyStored(), depot.maxEnergy()))
                    .withStyle(ChatFormatting.AQUA), true);
            sp.openMenu(depot);
            return InteractionResult.CONSUME;
        }
        return InteractionResult.PASS;
    }
}
