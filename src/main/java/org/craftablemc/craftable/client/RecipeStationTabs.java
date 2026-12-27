package org.craftablemc.craftable.client;

import java.util.EnumSet;
import java.util.List;
import javax.annotation.Nullable;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.craftablemc.craftable.client.recipebook.ClientBrowsePlanner.StationStatus;
import org.craftablemc.craftable.workstation.WorkstationCapability;

/** 只维护标签的可见范围。第 0 项固定为“全部”，工作站的逻辑序号不随滚动改变。
 * Owns only the visible tab range. All stays at index zero and scrolling never renumbers a station. */
final class RecipeStationTabs {
    static final int TAB_HEIGHT = 28;
    private static final int WIDTH = 26, STEP = WIDTH + 1, MIN_ARROW = 14;
    private static final ItemStack BOOK = new ItemStack(Items.KNOWLEDGE_BOOK);
    private static final ResourceLocation ARROW_TAB =
            ResourceLocation.withDefaultNamespace("container/creative_inventory/tab_top_unselected_2");
    private List<WorkstationCapability> stations = List.of();
    private int offset, visible;
    private ScreenRectangle row;
    @Nullable private ScreenRectangle previous, next;

    int size() { return 1 + stations.size(); }
    @Nullable WorkstationCapability station(int index) { return index == 0 ? null : stations.get(index - 1); }
    int indexOf(@Nullable WorkstationCapability station) {
        if (station == null) return 0;
        int index = stations.indexOf(station);
        return index < 0 ? -1 : index + 1;
    }

    void layout(EnumSet<WorkstationCapability> available, int width) {
        stations = List.copyOf(available);
        // 最后一个标签不需要尾部间距。溢出时先扣除“全部”和两个箭头，余宽分给两侧的点击区。
        // The last tab needs no trailing gap. Reserve All and both arrows before allocating whole tabs.
        boolean overflow = size() * STEP - 1 > width;
        visible = overflow ? Math.max(1, (width - STEP - 2 * MIN_ARROW) / STEP) : stations.size();
        offset = Math.clamp(offset, 0, stations.size() - visible);
    }

    void position(int x, int y, int width) {
        boolean fits = visible == stations.size();
        row = new ScreenRectangle(x, y, fits ? Math.min(width, size() * STEP) : width, TAB_HEIGHT);
        if (fits) {
            previous = next = null;
            return;
        }
        int free = row.width() - STEP - visible * STEP;
        previous = new ScreenRectangle(x + STEP, y, free / 2, TAB_HEIGHT);
        next = new ScreenRectangle(previous.right() + visible * STEP, y, free - free / 2, TAB_HEIGHT);
    }

    ScreenRectangle row() { return row; }
    @Nullable ScreenRectangle previous() { return previous; }
    @Nullable ScreenRectangle next() { return next; }
    boolean canScroll(int step) { return step < 0 ? offset > 0 : offset + visible < stations.size(); }

    void scroll(int step) {
        if (canScroll(step)) offset += step;
    }

    // 焦点只在越界时带动标签栏，不让选中的分类把鼠标刚浏览到的其他标签拉回去。
    // Reveal keyboard focus only at the edges. The active filter must not pull the strip back after a mouse scroll.
    void reveal(int index) {
        if (index > 0 && index < size()) offset = Math.clamp(offset, index - visible, index - 1);
    }

    @Nullable ScreenRectangle bounds(int index) {
        if (index == 0) return new ScreenRectangle(row.left(), row.top(), WIDTH, TAB_HEIGHT);
        int slot = index - 1 - offset;
        if (slot < 0 || slot >= visible) return null;
        int left = previous == null ? row.left() + STEP : previous.right();
        return new ScreenRectangle(left + slot * STEP, row.top(), WIDTH, TAB_HEIGHT);
    }

    List<Component> tooltip(int index) {
        return index == 0 ? List.of(CraftingPlanOverlay.text("all_methods")) : RecipeChoiceCard.stationTooltip(station(index));
    }

    // 未选标签压在面板下，选中标签盖过面板上沿。/ Only the active creative tab covers the panel rim.
    void background(GuiGraphics g, @Nullable WorkstationCapability category, boolean selected) {
        if (!selected && previous != null) {
            arrowBackground(g, previous);
            arrowBackground(g, next);
        }
        for (int i = 0; i < size(); i++) {
            if ((station(i) == category) != selected) continue;
            var box = bounds(i);
            if (box == null) continue;
            String name = "container/creative_inventory/tab_top_" + (selected ? "selected_" : "unselected_")
                    + (i == 0 ? "1" : "2");
            g.blitSprite(ResourceLocation.withDefaultNamespace(name), box.left(), box.top(), WIDTH, 32);
        }
    }

    // 拼接原版标签的左右两端。盖住下层工作站图标，避免它看起来像半个标签。
    // Join the two ends of a native tab so a station on the underlying graph cannot look like a clipped tab.
    private static void arrowBackground(GuiGraphics g, ScreenRectangle box) {
        int left = box.width() / 2, right = box.width() - left;
        // 底图向面板下延伸 4 像素，填满倒角处的空隙。
        // Extend the sprite four pixels under the panel to fill the gap at its beveled corner.
        int y = box.top() + 4;
        g.blitSprite(ARROW_TAB, WIDTH, 32, 0, 0, box.left(), y, left, TAB_HEIGHT);
        g.blitSprite(ARROW_TAB, WIDTH, 32, WIDTH - right, 0, box.left() + left, y, right, TAB_HEIGHT);
    }

    void icon(GuiGraphics g, int index, ScreenRectangle box, boolean selected, boolean focused) {
        int x = box.left() + 5, y = box.top() + 9;
        if (focused) g.renderOutline(x - 2, y - 2, 20, 20, 0xffeeeeee);
        if (index == 0) g.renderItem(BOOK, x, y);
        else {
            var station = station(index);
            boolean absent = RecipeChoiceCard.environment(station) == StationStatus.ABSENT;
            WorkstationIcon.forStation(station).draw(g, x, y, absent, selected ? 0xb3c6c6c6 : 0xb38b8b8b);
        }
    }
}
