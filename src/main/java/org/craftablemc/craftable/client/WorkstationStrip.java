package org.craftablemc.craftable.client;

import java.util.List;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;

/** 画布边缘的一行环境图标。这里只管有序的展示项，权限和工作站识别由外部负责。
 * A single strip of ordered icons at the canvas edge. The caller owns discovery and authorization. */
final class WorkstationStrip {
    private static final int TOP = 14, STEP = 20, ICON = 16, INSET = 6;
    private List<ItemStack> items = List.of();
    private int left, right, first, visible;

    void resize(int left, int right) {
        this.left = left;
        this.right = right;
        fit();
    }

    void show(List<ItemStack> items) {
        this.items = List.copyOf(items);
        fit();
    }

    private void fit() {
        // 最后一枚图标不需要尾间距。确定溢出后才给右箭头留空间，左侧起点不动。
        // The last icon needs no trailing gap. Reserve the right arrow only on overflow, never move the origin.
        int width = right - left - INSET;
        visible = Math.min(items.size(), capacity(width));
        if (overflow()) visible = capacity(width - INSET);
        move(0);
    }

    private static int capacity(int width) {
        return Math.max(0, (width + STEP - ICON) / STEP);
    }

    private boolean overflow() { return visible < items.size(); }

    private void move(int step) { first = Math.clamp(first + step, 0, items.size() - visible); }

    // 图标间隙、失效的箭头也归这一层，不能让下面的配方链响应。
    // Include gaps and disabled arrows so events cannot reach the underlying graph.
    boolean over(double x, double y) {
        if (visible == 0 || y < TOP || y >= TOP + STEP) return false;
        if (overflow()) return x >= left - INSET && x < right + INSET;
        return x >= iconStart() && x < Math.min(right, iconStart() + visible * STEP);
    }

    private int iconStart() { return left + INSET - 2; }

    private int arrowAt(double x, double y) {
        if (!overflow() || !over(x, y)) return 0;
        if (x < iconStart()) return -1;
        if (x >= right - INSET + 2) return 1;
        return 0;
    }

    ItemStack iconAt(double x, double y) {
        if (!over(x, y) || x < iconStart()) return ItemStack.EMPTY;
        int i = (int) ((x - iconStart()) / STEP);
        return i < visible ? items.get(first + i) : ItemStack.EMPTY;
    }

    void click(double x, double y) { move(arrowAt(x, y)); }

    void scroll(double dx, double dy) { move((int) -Math.signum(dy != 0 ? dy : dx)); }

    void render(GuiGraphics g, int mx, int my) {
        if (visible == 0) return;
        g.pose().pushPose();
        // 原版物品还会自行抬高 150，整行要高于节点遮罩，同时低于提示。
        // Item rendering adds 150. Keep both the icons and arrows above graph shading but below tooltips.
        g.pose().translate(0, 0, 130);
        for (int i = 0; i < visible; i++)
            g.renderItem(items.get(first + i), left + INSET + i * STEP, TOP + 2);
        if (overflow()) {
            g.pose().translate(0, 0, 150);
            int hover = arrowAt(mx, my);
            arrow(g, left, "backward", first > 0, hover < 0);
            arrow(g, right, "forward", first + visible < items.size(), hover > 0);
        }
        g.pose().popPose();
    }

    private static void arrow(GuiGraphics g, int centerX, String direction, boolean enabled, boolean hovered) {
        var icon = ResourceLocation.withDefaultNamespace("recipe_book/page_" + direction + (enabled && hovered ? "_highlighted" : ""));
        if (!enabled) g.setColor(.55F, .55F, .55F, 1F);
        try {
            g.blitSprite(icon, centerX - 4, TOP + (STEP - 11) / 2, 8, 11);
        } finally {
            if (!enabled) g.setColor(1, 1, 1, 1);
        }
    }
}
