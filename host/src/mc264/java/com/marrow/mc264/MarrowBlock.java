package com.marrow.mc264;

import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.WorldEventGate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.WorldlyContainer;
import net.minecraft.world.WorldlyContainerHolder;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.redstone.Orientation;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * Typed Minecraft {@code 26.4.1} block subclass backing a Marrow-registered block definition.
 *
 * <p>Compiled directly against unobfuscated {@code 26.4.1} on JDK 25: zero runtime bytecode
 * emission, zero {@code MVMAP}, and zero reflection.
 */
public class MarrowBlock extends Block implements WorldlyContainerHolder {
    private final int defId;
    private final int wireDefId;
    private final boolean signalSource;
    private final VoxelShape outlineShape;
    private final VoxelShape collisionShape;
    private final HostCoreRuntime runtime;

    public MarrowBlock(
        int defId,
        BlockBehaviour.Properties properties,
        boolean signalSource,
        VoxelShape outlineShape,
        VoxelShape collisionShape,
        HostCoreRuntime runtime
    ) {
        super(properties);
        this.defId = defId;
        this.wireDefId = defId + 1;
        this.signalSource = signalSource;
        this.outlineShape = outlineShape != null ? outlineShape : Shapes.block();
        this.collisionShape = collisionShape != null ? collisionShape : this.outlineShape;
        this.runtime = runtime;
    }

    /** Zero-based Marrow content definition ID. */
    public int defId() {
        return defId;
    }

    /** One-based wire definition ID carried in {@code EventRecord} payloads. */
    public int wireDefId() {
        return wireDefId;
    }

    @Override
    protected VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext ctx) {
        return outlineShape;
    }

    @Override
    protected VoxelShape getCollisionShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext ctx) {
        return collisionShape;
    }

    @Override
    protected boolean isSignalSource(BlockState state) {
        return signalSource;
    }

    @Override
    protected int getSignal(BlockState state, BlockGetter level, BlockPos pos, Direction direction) {
        return 0;
    }

    @Override
    protected InteractionResult useWithoutItem(
        BlockState state,
        Level level,
        BlockPos pos,
        Player player,
        BlockHitResult hit
    ) {
        if (runtime == null) {
            return InteractionResult.PASS;
        }
        int rc = runtime.onBlockEvent(
            level.isClientSide(),
            false,
            HostAbi.EV_BLOCK_INTERACT,
            player != null ? player.getId() : 0L,
            Mc264Adapter.dimensionId(level),
            pos.getX(), pos.getY(), pos.getZ(),
            hit.getDirection().get3DDataValue(),
            this,
            0,
            player != null && player.isShiftKeyDown(),
            ItemStack.EMPTY
        );
        return rc != 0 ? InteractionResult.SUCCESS : InteractionResult.PASS;
    }

    @Override
    protected InteractionResult useItemOn(
        ItemStack stack,
        BlockState state,
        Level level,
        BlockPos pos,
        Player player,
        InteractionHand hand,
        BlockHitResult hit
    ) {
        if (runtime == null) {
            return InteractionResult.TRY_WITH_EMPTY_HAND;
        }
        int rc = runtime.onBlockEvent(
            level.isClientSide(),
            false,
            HostAbi.EV_BLOCK_INTERACT,
            player != null ? player.getId() : 0L,
            Mc264Adapter.dimensionId(level),
            pos.getX(), pos.getY(), pos.getZ(),
            hit.getDirection().get3DDataValue(),
            this,
            hand.ordinal(),
            player != null && player.isShiftKeyDown(),
            stack
        );
        return rc != 0 ? InteractionResult.SUCCESS : InteractionResult.TRY_WITH_EMPTY_HAND;
    }

    @Override
    public void setPlacedBy(Level level, BlockPos pos, BlockState state, LivingEntity placer, ItemStack stack) {
        super.setPlacedBy(level, pos, state, placer, stack);
        if (runtime == null) {
            return;
        }
        runtime.onBlockEvent(
            level.isClientSide(),
            false,
            HostAbi.EV_BLOCK_PLACE,
            placer != null ? placer.getId() : 0L,
            Mc264Adapter.dimensionId(level),
            pos.getX(), pos.getY(), pos.getZ(),
            0,
            this,
            0,
            placer != null && placer.isShiftKeyDown(),
            stack
        );
    }

    @Override
    public BlockState playerWillDestroy(Level level, BlockPos pos, BlockState state, Player player) {
        if (runtime != null) {
            int flags = (player != null && player.isCreative()) ? WorldEventGate.EV_FLAG_CREATIVE : 0;
            runtime.onBlockEvent(
                level.isClientSide(),
                false,
                HostAbi.EV_BLOCK_BREAK,
                player != null ? player.getId() : 0L,
                Mc264Adapter.dimensionId(level),
                pos.getX(), pos.getY(), pos.getZ(),
                0,
                this,
                0,
                player != null && player.isShiftKeyDown(),
                ItemStack.EMPTY,
                flags
            );
        }
        return super.playerWillDestroy(level, pos, state, player);
    }

    @Override
    protected void affectNeighborsAfterRemoval(BlockState state, ServerLevel level, BlockPos pos, boolean movedByPiston) {
        super.affectNeighborsAfterRemoval(state, level, pos, movedByPiston);
        if (runtime != null) {
            runtime.onBlockEvent(
                false,
                true,
                HostAbi.EV_BLOCK_BREAK,
                0L,
                Mc264Adapter.dimensionId(level),
                pos.getX(), pos.getY(), pos.getZ(),
                0,
                this,
                0,
                false,
                ItemStack.EMPTY
            );
        }
    }

    @Override
    protected void neighborChanged(
        BlockState state,
        Level level,
        BlockPos pos,
        Block neighborBlock,
        Orientation orientation,
        boolean movedByPiston
    ) {
        super.neighborChanged(state, level, pos, neighborBlock, orientation, movedByPiston);
        if (runtime != null && !level.isClientSide()) {
            runtime.onBlockEvent(
                false,
                false,
                HostAbi.EV_NEIGHBOR_CHANGED,
                0L,
                Mc264Adapter.dimensionId(level),
                pos.getX(), pos.getY(), pos.getZ(),
                0,
                this,
                0,
                false,
                ItemStack.EMPTY
            );
        }
    }

    @Override
    public WorldlyContainer getContainer(BlockState state, LevelAccessor level, BlockPos pos) {
        return null;
    }
}
