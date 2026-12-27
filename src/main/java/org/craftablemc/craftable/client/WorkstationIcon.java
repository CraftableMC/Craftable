package org.craftablemc.craftable.client;

import java.util.List;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.craftablemc.craftable.workstation.WorkstationCapability;

/** 画布和配方卡共用的工作站图标。随身合成格只在选择页出现。
 * Shared station icons for the graph and cards. Only the chooser needs the inventory grid. */
record WorkstationIcon(WorkstationCapability capability, ItemStack stack) {
    static final List<WorkstationIcon> ICONS = List.of(
            new WorkstationIcon(WorkstationCapability.CRAFTING_3X3, new ItemStack(Items.CRAFTING_TABLE)),
            new WorkstationIcon(WorkstationCapability.FURNACE, new ItemStack(Items.FURNACE)),
            new WorkstationIcon(WorkstationCapability.BLAST_FURNACE, new ItemStack(Items.BLAST_FURNACE)),
            new WorkstationIcon(WorkstationCapability.SMOKER, new ItemStack(Items.SMOKER)),
            new WorkstationIcon(WorkstationCapability.CAMPFIRE, new ItemStack(Items.CAMPFIRE)),
            new WorkstationIcon(WorkstationCapability.STONECUTTER, new ItemStack(Items.STONECUTTER)),
            new WorkstationIcon(WorkstationCapability.SMITHING_TABLE, new ItemStack(Items.SMITHING_TABLE)),
            new WorkstationIcon(WorkstationCapability.BREWING_STAND, new ItemStack(Items.BREWING_STAND)));
    private static final WorkstationIcon INVENTORY = new WorkstationIcon(WorkstationCapability.CRAFTING_2X2, ItemStack.EMPTY);

    static WorkstationIcon forStation(WorkstationCapability station) {
        if (station == WorkstationCapability.CRAFTING_2X2) return INVENTORY;
        for (var icon : ICONS) if (icon.capability == station) return icon;
        throw new IllegalArgumentException("Missing workstation icon: " + station);
    }

    Component name() {
        return this == INVENTORY ? Component.translatable("screen.craftable.plan.inventory") : stack.getHoverName();
    }

    // 用所在标签或配方面板的底色淡化图标，不改变渲染器全局颜色，也不改变命中区域。
    // Fade into the local tab or panel color without changing global shader state or hit testing.
    void draw(GuiGraphics g, int x, int y, boolean missing, int shade) {
        draw(g, x, y);
        if (missing) g.fill(x, y, x + 16, y + 16, 210, shade);
    }

    void draw(GuiGraphics g, int x, int y) {
        if (this == INVENTORY) {
            g.pose().pushPose();
            g.pose().translate(x, y, 0);
            g.pose().scale(16f / 36, 16f / 36, 1);
            g.blit(ResourceLocation.withDefaultNamespace("textures/gui/container/crafting_table.png"), 0, 0, 29, 16, 36, 36);
            g.pose().popPose();
        } else g.renderItem(stack, x, y);
    }
}
