package com.marrow.mc264;

import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCoreRuntime;
import net.minecraft.core.BlockPos;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.Level;

/** Typed Minecraft {@code 26.4.1} item subclass backing a Marrow-registered item definition. */
public class MarrowItem extends Item {
    private final int defId;
    private final HostCoreRuntime runtime;

    public MarrowItem(int defId, Item.Properties properties, HostCoreRuntime runtime) {
        super(properties);
        this.defId = defId;
        this.runtime = runtime;
    }

    /** Zero-based Marrow content definition ID. */
    public int defId() {
        return defId;
    }

    @Override
    public InteractionResult useOn(UseOnContext ctx) {
        if (runtime == null) {
            return InteractionResult.PASS;
        }
        Level level = ctx.getLevel();
        Player player = ctx.getPlayer();
        BlockPos pos = ctx.getClickedPos();
        int rc = runtime.onBlockEvent(
            level.isClientSide(),
            false,
            HostAbi.EV_ITEM_USE,
            player != null ? player.getId() : 0L,
            Mc264Adapter.dimensionId(level),
            pos.getX(), pos.getY(), pos.getZ(),
            ctx.getClickedFace().get3DDataValue(),
            level.getBlockState(pos),
            ctx.getHand().ordinal(),
            player != null && player.isShiftKeyDown(),
            ctx.getItemInHand()
        );
        return rc != 0 ? InteractionResult.SUCCESS : InteractionResult.PASS;
    }

    @Override
    public InteractionResult use(Level level, Player player, InteractionHand hand) {
        if (runtime == null) {
            return InteractionResult.PASS;
        }
        BlockPos pos = player.blockPosition();
        int rc = runtime.onBlockEvent(
            level.isClientSide(),
            false,
            HostAbi.EV_ITEM_USE,
            player.getId(),
            Mc264Adapter.dimensionId(level),
            pos.getX(), pos.getY(), pos.getZ(),
            0,
            this,
            hand.ordinal(),
            player.isShiftKeyDown(),
            player.getItemInHand(hand)
        );
        return rc != 0 ? InteractionResult.SUCCESS : InteractionResult.PASS;
    }
}
