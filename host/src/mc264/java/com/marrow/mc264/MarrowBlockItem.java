package com.marrow.mc264;

import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.Block;

/** Typed Minecraft {@code 26.4.1} {@link BlockItem} subclass for a Marrow-registered block. */
public class MarrowBlockItem extends BlockItem {
    private final int defId;

    public MarrowBlockItem(int defId, Block block, Item.Properties properties) {
        super(block, properties);
        this.defId = defId;
    }

    /** Zero-based Marrow item definition ID. */
    public int defId() {
        return defId;
    }
}
