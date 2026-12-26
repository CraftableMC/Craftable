package org.craftablemc.craftable.client;

import java.util.List;
import java.util.function.Supplier;
import javax.annotation.Nullable;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import org.craftablemc.craftable.client.recipebook.RecipeButtonVisualState;

import static org.craftablemc.craftable.client.CraftingPlanOverlay.text;

/** 只在卡片的 56 像素高区域内画图。悬停与绘制共用同一帧的物品，提示由页面最后绘制。
 * Draw inside the card's 56-pixel strip. Hit testing uses the same frame's stacks. The page draws tooltips last. */
final class RecipeCardDiagram {
    static final int HEIGHT = 56;
    private static final int SLOT = 18, OUTPUT = 26, ARROW = 24, PLUS = 10;
    static final ResourceLocation TABLE = ResourceLocation.withDefaultNamespace("textures/gui/container/crafting_table.png");
    static final ResourceLocation FLAME = ResourceLocation.withDefaultNamespace("container/furnace/lit_progress");

    /** 普通物品沿用原版提示。特定槽位的额外说明由页面接在物品提示之后。
     * Keep native item tooltips. The page appends any notes specific to the hovered slot. */
    record Hover(ItemStack stack, List<Component> lines) {
        static final Hover EMPTY = new Hover(ItemStack.EMPTY, List.of());
    }

    private final GuiGraphics graphics;
    private final int mouseX, mouseY;
    private Hover hovered = Hover.EMPTY;

    private RecipeCardDiagram(GuiGraphics graphics, int mouseX, int mouseY) {
        this.graphics = graphics;
        this.mouseX = mouseX;
        this.mouseY = mouseY;
    }

    // 单列共享三格宽的投入区，窄图样居中。副产物独占右端，不推移主产物。
    // Center smaller patterns in a three-slot area. A side product never shifts the output column.
    static final int WIDTH = 3 * SLOT + 6 + ARROW + 6 + OUTPUT + PLUS + SLOT;

    static ScreenRectangle fuelBounds(RecipeCardPattern pattern, int x, int y, long frame) {
        boolean separateBucket = pattern.collectsWater() && pattern.fuel(frame) == RecipeCardPattern.Fuel.HEAT;
        return new ScreenRectangle(x + (separateBucket ? SLOT / 2 : SLOT), y + HEIGHT / 2 + 9, SLOT, SLOT);
    }

    static Hover draw(GuiGraphics g, int x, int y, ItemStack output, @Nullable RecipeCardPattern pattern, long frame,
            int mouseX, int mouseY, RecipeButtonVisualState state, Supplier<Component> method, Supplier<List<Component>> summary) {
        var diagram = new RecipeCardDiagram(g, mouseX, mouseY);
        int centerY = y + HEIGHT / 2;
        int arrowX = x + 3 * SLOT + 6;
        int resultX = arrowX + ARROW + 6;
        if (pattern != null) {
            int columns = pattern.gridSize() == 1 ? pattern.sourceWidth() : pattern.gridSize();
            diagram.inputs(pattern, columns, x, y, frame);
            g.blit(TABLE, arrowX, centerY - 8, 89, 35, ARROW, 17);
            var cost = pattern.cost();
            if (cost != null) diagram.time(cost, arrowX, centerY);
            else if (diagram.inside(arrowX, centerY - 8, ARROW, 17))
                diagram.hovered = new Hover(ItemStack.EMPTY, List.of(method.get()));
            if (!pattern.byproduct().isEmpty()) diagram.secondary(pattern, resultX + OUTPUT, centerY);
        }
        if (diagram.outputSlot(output, resultX, centerY - OUTPUT / 2, state)) return new Hover(output, summary.get());
        return diagram.hovered;
    }

    private void inputs(RecipeCardPattern pattern, int columns, int left, int topY, long frame) {
        int centerY = topY + HEIGHT / 2;
        int x = left + (3 - columns) * SLOT / 2;
        var fuel = pattern.fuel(frame);
        if (fuel == RecipeCardPattern.Fuel.NONE) {
            // 切石、锻造和营火是单行投入。合成格保留空位，不能按非空原料数压缩。
            // Stonecutting, smithing and campfires use a single row. Preserve all holes in crafting grids.
            int top = centerY - pattern.gridSize() * SLOT / 2;
            for (int row = 0; row < pattern.gridSize(); row++)
                for (int column = 0; column < columns; column++)
                    slot(pattern.input(column, row, frame), x + column * SLOT, top + row * SLOT);
            return;
        }

        // 两行原版槽之间保留完整火焰。接水的熔岩桶同时是燃料和容器，只在燃料槽出现一次。
        // Keep the full flame between native slots. A lava bucket supplies heat and collects water in one slot.
        int upper = centerY - 27, lower = centerY + 9;
        int center = x + (columns - 1) * SLOT / 2;
        int fuelX = fuelBounds(pattern, left, topY, frame).left();
        if (fuel == RecipeCardPattern.Fuel.BLAZE_POWDER) {
            slot(pattern.input(0, 0, frame), x, upper);
            slot(pattern.input(1, 0, frame), x + SLOT, upper);
        } else {
            slot(pattern.input(0, 0, frame), center, upper);
            graphics.blitSprite(FLAME, center + 2, centerY - 7, 14, 14);
            if (pattern.collectsWater() && fuel == RecipeCardPattern.Fuel.HEAT) {
                slot(pattern.input(1, 0, frame), x + SLOT, lower);
            }
        }
        var cost = pattern.cost();
        var stack = cost.fuel(frame);
        if (pattern.selectedFuel() != null) graphics.renderOutline(fuelX - 1, lower - 1, SLOT + 2, SLOT + 2, 0xff58421b);
        if (slot(stack, fuelX, lower)) {
            var notes = new java.util.ArrayList<>(cost.fuelTooltip(frame));
            if (pattern.selectableFuel()) notes.add(text("fuel_shortcut"));
            hovered = new Hover(stack, notes);
        }
        else if (fuel != RecipeCardPattern.Fuel.BLAZE_POWDER && inside(center + 2, centerY - 7, 14, 14))
            hovered = new Hover(ItemStack.EMPTY, List.of(text("needs_fuel")));
        if (stack.isEmpty())
            graphics.drawCenteredString(Minecraft.getInstance().font, "?", fuelX + SLOT / 2, lower + 5, 0xffffffff);
    }

    private void time(RecipeProcessingCost cost, int arrowX, int centerY) {
        // 续租时保留基础时间。耗时较长的配方可借用产物下方的空白，避开燃料槽。
        // A lease gap still shows base duration. Long labels may extend under the output, never into fuel.
        var font = Minecraft.getInstance().font;
        String label = cost.label();
        int width = font.width(label);
        int left = arrowX + Math.max(-6, (ARROW - width) / 2);
        graphics.drawString(font, label, left, centerY + 14, 0xff404040, false);
        if (inside(arrowX, centerY - 8, ARROW, 17) || inside(left, centerY + 9, width, 17))
            hovered = new Hover(ItemStack.EMPTY, cost.timeTooltip());
    }

    private void secondary(RecipeCardPattern pattern, int x, int centerY) {
        // 接水是副产物，龙息的空瓶是返还物。两者都与主产物同时交付，不参与轮播。
        // Collected water is a byproduct. An empty dragon's breath bottle is a remainder. Neither rotates with the output.
        int mark = x + PLUS / 2;
        graphics.fill(mark - 3, centerY, mark + 4, centerY + 1, 0xff404040);
        if (pattern.collectsWater()) graphics.fill(mark, centerY - 3, mark + 1, centerY + 4, 0xff404040);
        else {
            graphics.fill(mark + 3, centerY - 3, mark + 4, centerY, 0xff404040);
            for (int dy = 1; dy <= 2; dy++) {
                graphics.fill(mark - 3 + dy, centerY - dy, mark - 2 + dy, centerY - dy + 1, 0xff404040);
                graphics.fill(mark - 3 + dy, centerY + dy, mark - 2 + dy, centerY + dy + 1, 0xff404040);
            }
        }
        var stack = pattern.byproduct();
        if (slot(stack, x + PLUS, centerY - SLOT / 2))
            hovered = new Hover(stack, List.of(text(pattern.collectsWater() ? "byproduct" : "remainder")));
    }

    private boolean inside(int x, int y, int width, int height) {
        return mouseX >= x && mouseY >= y && mouseX < x + width && mouseY < y + height;
    }

    private boolean slot(ItemStack stack, int x, int y) {
        graphics.blit(TABLE, x, y, 29, 16, SLOT, SLOT);
        return slotContents(stack, x, y, SLOT);
    }

    private boolean outputSlot(ItemStack stack, int x, int y, RecipeButtonVisualState state) {
        // 成品从第一帧起就用配方书按钮，探测结果只改变着色。
        // Keep the book button from the first frame. Probe results change only its tint.
        state.drawButton(graphics, false, x, y, OUTPUT, OUTPUT);
        return slotContents(stack, x, y, OUTPUT);
    }

    private boolean slotContents(ItemStack stack, int x, int y, int size) {
        int inset = (size - 16) / 2;
        if (!stack.isEmpty()) {
            graphics.renderItem(stack, x + inset, y + inset);
            graphics.renderItemDecorations(Minecraft.getInstance().font, stack, x + inset, y + inset);
        }
        if (!inside(x, y, size, size)) return false;
        // 沿用原版叠色，只给外框留一个像素。高亮跟随槽内尺寸，物品仍为 16×16。
        // Use vanilla's overlay inside the one-pixel rim. The highlight follows the slot, the item stays 16×16.
        graphics.fillGradient(RenderType.guiOverlay(), x + 1, y + 1, x + size - 1, y + size - 1,
                0x80ffffff, 0x80ffffff, 0);
        hovered = stack.isEmpty() ? Hover.EMPTY : new Hover(stack, List.of());
        return true;
    }
}
