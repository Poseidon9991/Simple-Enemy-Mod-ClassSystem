package com.poseidon.sem_classsystem.block;

import com.poseidon.sem_classsystem.registry.SemcsRegistries;
import com.poseidon.sem_classsystem.world.DepotSavedData;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Containers;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityTicker;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

import javax.annotation.Nullable;

// Drive-on Motor Pool / Vehicle Depot pad.
// Flat outline with empty collision shape so heavy hulls drive directly onto it,
// transferring stored FE power, real ammo items, and hull/part repairs.
public class VehicleDepotBlock extends Block implements EntityBlock {

    private static final VoxelShape SHAPE = Block.box(0.0D, 0.0D, 0.0D, 16.0D, 2.0D, 16.0D);

    public VehicleDepotBlock(Properties properties) {
        super(properties);
    }

    @Override
    public VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
        return SHAPE;
    }

    @Override
    public VoxelShape getCollisionShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
        return Shapes.empty();
    }

    @Nullable
    @Override
    public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
        return new VehicleDepotBlockEntity(pos, state);
    }

    @Nullable
    @Override
    public <T extends BlockEntity> BlockEntityTicker<T> getTicker(Level level, BlockState state, BlockEntityType<T> type) {
        if (level.isClientSide) return null;
        return type == SemcsRegistries.VEHICLE_DEPOT_BE.get()
                ? (lvl, pos, st, be) -> VehicleDepotBlockEntity.serverTick(lvl, pos, st, (VehicleDepotBlockEntity) be)
                : null;
    }

    @Override
    public void onPlace(BlockState state, Level level, BlockPos pos, BlockState oldState, boolean movedByPiston) {
        super.onPlace(state, level, pos, oldState, movedByPiston);
        if (!level.isClientSide && level instanceof ServerLevel sl) {
            DepotSavedData.get(sl).add(sl, pos);
        }
    }

    @Override
    public void setPlacedBy(Level level, BlockPos pos, BlockState state,
                            @Nullable LivingEntity placer, ItemStack stack) {
        super.setPlacedBy(level, pos, state, placer, stack);
        if (!level.isClientSide && level instanceof ServerLevel sl && placer instanceof Player player) {
            DepotSavedData.get(sl).add(sl, pos, player.getUUID());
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
                sp.displayClientMessage(Component.literal("Depot locked: owned by another player or team.")
                        .withStyle(ChatFormatting.RED), true);
                return InteractionResult.FAIL;
            }
            sp.displayClientMessage(Component.literal(
                            String.format("Depot FE: %,d / %,d  |  Put ammo & Iron Ingots inside",
                                    depot.energyStored(), depot.maxEnergy()))
                    .withStyle(ChatFormatting.AQUA), true);
            sp.openMenu(depot);
            return InteractionResult.CONSUME;
        }
        return InteractionResult.PASS;
    }

    @Override
    public void onRemove(BlockState state, Level level, BlockPos pos, BlockState newState, boolean movedByPiston) {
        if (!state.is(newState.getBlock())) {
            if (level instanceof ServerLevel sl) {
                DepotSavedData.get(sl).remove(sl, pos);
            }
            if (level.getBlockEntity(pos) instanceof VehicleDepotBlockEntity depot) {
                Containers.dropContents(level, pos, depot);
            }
        }
        super.onRemove(state, level, pos, newState, movedByPiston);
    }
}
