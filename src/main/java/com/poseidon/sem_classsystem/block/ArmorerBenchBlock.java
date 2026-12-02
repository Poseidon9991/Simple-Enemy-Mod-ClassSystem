package com.poseidon.sem_classsystem.block;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Containers;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.HorizontalDirectionalBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import net.minecraftforge.network.NetworkHooks;
import org.jetbrains.annotations.Nullable;

// Armorer Bench: anvil-style ballistic workbench for plate repair, fitting,
// and a 12-slot spare plate rack that owned units resupply from.
public class ArmorerBenchBlock extends HorizontalDirectionalBlock implements EntityBlock {

    private static final VoxelShape SHAPE_NS = Shapes.or(
            Block.box(1.0D, 0.0D, 2.0D, 15.0D, 3.0D, 14.0D),
            Block.box(3.0D, 3.0D, 3.5D, 13.0D, 8.0D, 12.5D),
            Block.box(0.0D, 8.0D, 1.0D, 16.0D, 12.0D, 15.0D),
            Block.box(2.0D, 12.0D, 11.5D, 7.5D, 16.0D, 14.0D)
    );
    private static final VoxelShape SHAPE_EW = Shapes.or(
            Block.box(2.0D, 0.0D, 1.0D, 14.0D, 3.0D, 15.0D),
            Block.box(3.5D, 3.0D, 3.0D, 12.5D, 8.0D, 13.0D),
            Block.box(1.0D, 8.0D, 0.0D, 15.0D, 12.0D, 16.0D),
            Block.box(2.0D, 12.0D, 2.0D, 4.5D, 16.0D, 7.5D)
    );

    public ArmorerBenchBlock(Properties properties) {
        super(properties);
        this.registerDefaultState(this.getStateDefinition().any().setValue(FACING, Direction.NORTH));
    }

    @Override
    public VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
        return state.getValue(FACING).getAxis() == Direction.Axis.X ? SHAPE_EW : SHAPE_NS;
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        builder.add(FACING);
    }

    @Override
    public BlockState getStateForPlacement(BlockPlaceContext context) {
        return this.defaultBlockState().setValue(FACING, context.getHorizontalDirection().getOpposite());
    }

    @Nullable
    @Override
    public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
        return new ArmorerBenchBlockEntity(pos, state);
    }

    @Override
    public InteractionResult use(BlockState state, Level level, BlockPos pos,
                                 Player player, InteractionHand hand, BlockHitResult hit) {
        if (level.isClientSide) {
            return InteractionResult.SUCCESS;
        }
        if (player instanceof ServerPlayer sp && level.getBlockEntity(pos) instanceof ArmorerBenchBlockEntity bench) {
            NetworkHooks.openScreen(sp, bench, pos);
            return InteractionResult.CONSUME;
        }
        return InteractionResult.PASS;
    }

    @Override
    public void onRemove(BlockState state, Level level, BlockPos pos,
                         BlockState newState, boolean movedByPiston) {
        if (!state.is(newState.getBlock())
                && level.getBlockEntity(pos) instanceof ArmorerBenchBlockEntity bench) {
            Containers.dropContents(level, pos, bench);
            level.updateNeighbourForOutputSignal(pos, this);
        }
        super.onRemove(state, level, pos, newState, movedByPiston);
    }
}
