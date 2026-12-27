package org.craftablemc.craftable.client;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.function.BiPredicate;
import javax.annotation.Nullable;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.craftablemc.craftable.client.recipebook.ClientBrowsePlanner;
import org.craftablemc.craftable.planner.PlanView;

import static org.craftablemc.craftable.client.CraftingPlanOverlay.text;
import static org.craftablemc.craftable.client.RecipeChoicePage.inside;
import static org.lwjgl.glfw.GLFW.*;

/** 燃料选择是当前做法的一层浏览。只有明确点选才提交投入意图，库存与估算都不能替代规划。
 * Browse fuel for one candidate. Only a deliberate pick changes intent. Stock and estimates never replace planning. */
final class RecipeFuelPicker {
    private static final int SLOT = 18, ARROW = 14;
    private final RecipeChoiceCard card;
    private final RecipeCardPattern pattern;
    private final Object catalog = ClientBrowsePlanner.catalogGeneration();
    private final BiPredicate<PlanView.Candidate, ResourceLocation> apply;
    private final List<Item> allFuels;
    private List<Item> fuels;
    private final boolean changesRecipe;
    private int runs;
    private final ItemStack input;
    private final ItemStack output;
    private ScreenRectangle grid, back, station, previous, next, filter;
    private boolean stockedOnly, filterFocused;
    @Nullable private ScreenRectangle changedSlot;
    private int pointerX = Integer.MIN_VALUE, pointerY = Integer.MIN_VALUE;
    private int columns, capacity, focus;
    @Nullable private Map<Item, Integer> stock;
    private long scope;

    RecipeFuelPicker(RecipeChoiceCard card, boolean selected, int runs, boolean stockedOnly,
            BiPredicate<PlanView.Candidate, ResourceLocation> apply) {
        this.card = card;
        this.pattern = card.pattern();
        this.changesRecipe = !selected;
        this.apply = apply;
        input = pattern.input(0, 0, 0);
        output = card.candidate().output();
        this.runs = Math.max(1, runs);
        this.stockedOnly = stockedOnly;
        scope = ClientBrowsePlanner.scopeVersion();
        stock = ClientBrowsePlanner.fuelStock(card.station());
        // 整张表只排序一次。库存变化只影响可见集合，余下物品的相对顺序不变。
        // Sort once. Filtering after a stock change keeps the relative order of surviving items.
        allFuels = ClientBrowsePlanner.fuelItems(card.station()).stream()
                .sorted(Comparator.comparingInt(this::priority).thenComparing(BuiltInRegistries.ITEM::getKey))
                .toList();
        fuels = visibleFuels();
        focus = pattern.selectedFuel() == null ? 0 : fuels.indexOf(pattern.selectedFuel()) + 1;
    }

    private int priority(Item item) {
        if (item == pattern.selectedFuel()) return 0;
        if (stock != null && stock.containsKey(item)) return 1;
        return item == Items.COAL || item == Items.CHARCOAL || item == Items.STICK || item == Items.LAVA_BUCKET ? 2 : 3;
    }

    ResourceLocation recipe() { return card.candidate().recipe(); }
    boolean stockedOnly() { return stockedOnly; }

    private List<Item> visibleFuels() {
        if (!stockedOnly || stock == null) return allFuels;
        return allFuels.stream().filter(item -> item == pattern.selectedFuel() || stock.containsKey(item)).toList();
    }

    @Nullable private Item itemAt(int index) {
        return index < 0 || option(index) == 0 ? null : fuels.get(option(index) - 1);
    }

    private void refilter() {
        var visible = visibleFuels();
        if (visible.equals(fuels)) return;
        var focused = itemAt(focus);
        var pointed = itemAt(index(pointerX, pointerY));
        int oldPage = page();
        fuels = visible;
        int position = focused == null ? -1 : fuels.indexOf(focused);
        if (position >= 0) focus = position + 1 + position / (capacity - 1);
        else {
            focus = Math.min(pages() - 1, oldPage) * capacity;
            // 键盘原先选中的物品消失时，将焦点交给筛选，避免回车误清除指定。
            // A vanished focus must not turn the next Enter into an unintended Auto selection.
            if (focused != null) filterFocused = true;
        }
        // 指针没动，续租却换了格内物品。等玩家移开再允许点选，键盘仍按物品身份操作。
        // A renewal can move another fuel under a stationary pointer. Require re-entry for clicks only.
        int now = index(pointerX, pointerY);
        if (now >= 0 && itemAt(now) != pointed) changedSlot = cell(now);
    }

    private void toggleFilter() {
        stockedOnly = !stockedOnly;
        refilter();
    }

    // 续租时保留翻页和焦点，重载后即使 ID 相同也不能沿用旧的燃料清单。
    // Preserve the page and focus across lease renewal, never across a reload that reused a recipe ID.
    boolean matches(RecipeChoiceCard current, boolean selected) {
        return catalog == ClientBrowsePlanner.catalogGeneration() && changesRecipe != selected
                && recipe().equals(current.candidate().recipe()) && card.station() == current.station()
                && current.pattern() != null && current.pattern().selectedFuel() == pattern.selectedFuel()
                && current.candidate().rejection() == card.candidate().rejection()
                && ItemStack.matches(output, current.candidate().output());
    }

    void refreshStock(int batches) {
        runs = Math.max(1, batches);
        scope = ClientBrowsePlanner.scopeVersion();
        updateStock(ClientBrowsePlanner.fuelStock(card.station()));
    }

    private void updateStock(@Nullable Map<Item, Integer> fresh) {
        if (java.util.Objects.equals(fresh, stock)) return;
        stock = fresh;
        if (stockedOnly) refilter();
    }

    private void checkStock() {
        if (catalog != ClientBrowsePlanner.catalogGeneration() || scope != ClientBrowsePlanner.scopeVersion()
                || !ClientBrowsePlanner.ready()) updateStock(null);
        else if (stock == null) refreshStock(runs);
    }

    void position(ScreenRectangle viewport, ScreenRectangle body, ScreenRectangle filter) {
        this.filter = filter;
        int oldPage = capacity == 0 ? 0 : page();
        int selectedIndex = capacity == 0 ? focus : option(focus);
        columns = Math.max(1, viewport.width() / SLOT);
        int rows = Math.max(1, viewport.height() / SLOT);
        grid = new ScreenRectangle(viewport.left() + (viewport.width() - columns * SLOT) / 2, viewport.top(),
                columns * SLOT, rows * SLOT);
        capacity = columns * rows;
        // 每页都保留第一个格子给「自动」，改变行数也要保持同一物品的键盘焦点。
        // Reserve the first slot of each page for Auto. Preserve the focused item across row-count changes.
        focus = selectedIndex == 0 ? Math.min(pages() - 1, oldPage) * capacity
                : selectedIndex + (selectedIndex - 1) / (capacity - 1);
        back = new ScreenRectangle(body.left(), body.top() - RecipeStationTabs.TAB_HEIGHT, 26, RecipeStationTabs.TAB_HEIGHT);
        station = new ScreenRectangle(back.right() + 1, back.top(), 26, back.height());
        int digits = Integer.toString(Math.ceilDiv(allFuels.size(), capacity - 1)).length();
        int gap = Minecraft.getInstance().font.width("8".repeat(digits * 2) + "/") + 4;
        next = new ScreenRectangle(filter.left() - 3 - ARROW, body.top() + 4, ARROW, 20);
        previous = new ScreenRectangle(next.left() - ARROW - gap, next.top(), ARROW, next.height());
    }

    // 第 0 项为自动选择，无物品 ID，不参与库存计数。/ Index zero is automatic, with no item ID or stock.
    private int page() { return focus / capacity; }
    private int pages() { return Math.max(1, Math.ceilDiv(fuels.size(), capacity - 1)); }
    @Nullable ScreenRectangle nextBounds() { return page() + 1 < pages() ? next : null; }

    @Nullable ScreenRectangle bounds(@Nullable Item item) {
        if (item == null) return cell(page() * capacity);
        int index = fuels.indexOf(item) - page() * (capacity - 1);
        return index < 0 || index >= capacity - 1 ? null : cell(page() * capacity + 1 + index);
    }

    private int last() { return fuels.size() + pages() - 1; }

    private int option(int index) { return index % capacity == 0 ? 0 : index - index / capacity; }

    private ScreenRectangle cell(int index) {
        int local = index % capacity;
        return new ScreenRectangle(grid.left() + local % columns * SLOT,
                grid.top() + local / columns * SLOT, SLOT, SLOT);
    }

    private int index(double x, double y) {
        if (!inside(grid, x, y)) return -1;
        int index = page() * capacity + (int) (y - grid.top()) / SLOT * columns + (int) (x - grid.left()) / SLOT;
        return index > last() ? -1 : index;
    }

    boolean overTab(double x, double y) {
        return y >= back.top() && y < back.bottom() && x >= back.left() && x < station.right();
    }

    boolean pager(double x, double y) {
        return pages() > 1 && (inside(previous, x, y) || inside(next, x, y));
    }

    void turn(int step) {
        if (page() + step >= 0 && page() + step < pages()) {
            focus = Math.min(last(), focus + step * capacity);
            changedSlot = null;
        }
    }

    // 只有返回或应用成功才收起这一层。 / Only Back or a successful edit returns to recipes.
    boolean click(double x, double y) {
        if (inside(back, x, y)) return true;
        checkStock();
        filterFocused = inside(filter, x, y);
        if (filterFocused) {
            pointerX = pointerY = Integer.MIN_VALUE;
            changedSlot = null;
            toggleFilter();
        } else if (pager(x, y)) turn(inside(previous, x, y) ? -1 : 1);
        else {
            int target = index(x, y);
            if (target >= 0 && !inside(changedSlot, x, y)) {
                focus = target;
                return confirm();
            }
        }
        return false;
    }

    boolean key(int key) {
        checkStock();
        switch (key) {
            case GLFW_KEY_TAB -> { filterFocused = !filterFocused; return false; }
            case GLFW_KEY_ENTER, GLFW_KEY_KP_ENTER, GLFW_KEY_SPACE -> {
                if (!filterFocused) return confirm();
                toggleFilter();
                return false;
            }
            case GLFW_KEY_UP -> {
                if (focus % capacity < columns || filterFocused) { filterFocused = true; return false; }
                focus -= columns;
            }
            case GLFW_KEY_DOWN -> {
                if (!filterFocused) focus = Math.min(last(), focus + columns);
            }
            case GLFW_KEY_PAGE_UP -> turn(-1);
            case GLFW_KEY_PAGE_DOWN -> turn(1);
            case GLFW_KEY_HOME -> focus = 0;
            case GLFW_KEY_END -> focus = last();
            case GLFW_KEY_LEFT -> focus = Math.max(0, focus - 1);
            case GLFW_KEY_RIGHT -> focus = Math.min(last(), focus + 1);
            case GLFW_KEY_ESCAPE -> { return true; }
            default -> { return false; }
        }
        filterFocused = false;
        return false;
    }

    private boolean confirm() {
        if (catalog != ClientBrowsePlanner.catalogGeneration()) return true;
        int index = option(focus);
        if (index == 0) return changesRecipe || apply.test(card.candidate(), null);
        Item item = fuels.get(index - 1);
        return ClientBrowsePlanner.fuelSample(card.station(), item, 0) != null
                && apply.test(card.candidate(), BuiltInRegistries.ITEM.getKey(item));
    }

    private Component target() {
        return WorkstationIcon.forStation(card.station()).name().copy().append(" · ")
                .append(input.getHoverName()).append(" → ").append(output.getHoverName());
    }

    private boolean selected(int index) {
        return !changesRecipe && (index == 0 ? pattern.selectedFuel() == null : pattern.selectedFuel() == fuels.get(index - 1));
    }

    private List<Component> notes(int index) {
        var lines = new ArrayList<Component>();
        if (index == 0) {
            lines.add(text("fuel_auto"));
            lines.add(text(changesRecipe ? "fuel_cancel" : "fuel_auto_hint"));
        } else {
            var item = fuels.get(index - 1);
            var sample = ClientBrowsePlanner.fuelSample(card.station(), item, 0);
            boolean dual = pattern.collectsWater() && item == Items.LAVA_BUCKET;
            if (sample == null) lines.add(text("cost_unknown"));
            else {
                long needed = Math.ceilDiv((long) pattern.cooking().ticks() * runs, sample.ticks());
                lines.add(text("fuel_estimate", runs, needed));
                if (pattern.collectsWater()) {
                    // 每次接水消耗一只桶。添熔岩时用它的桶，余热足够时另取空桶。
                    // Every collection needs a bucket. Fresh lava supplies it, residual heat requires an empty one.
                    long empty = dual ? Math.max(0L, runs - needed) : runs;
                    if (empty > 0) lines.add(text("fuel_buckets", empty));
                    if (dual) lines.add(text("fuel_collect_heat"));
                }
                if (!sample.remainder().isEmpty() && (!dual || needed > runs))
                    lines.add(text("cost_return", sample.remainder().getHoverName()));
                if (Math.ceilDiv(pattern.cooking().ticks(), sample.ticks()) + pattern.ingredients().size()
                        > (dual ? 10 : 9)) lines.add(text("cost_limit"));
            }
            lines.add(stock == null ? text("fuel_pending") : text("fuel_stock", stock.getOrDefault(item, 0)));
            if (changesRecipe) lines.add(text("fuel_pick_method", target()));
        }
        if (selected(index)) lines.add(text("fuel_current"));
        return lines;
    }

    private List<Component> filterHint() {
        return List.of(CommonComponents.optionStatus(text("fuel_only"), stockedOnly),
                text(stock == null ? "fuel_pending" : "fuel_only_hint"));
    }

    List<Component> narration() {
        checkStock();
        var lines = new ArrayList<Component>();
        lines.add(text("choose_fuel"));
        lines.add(target());
        if (filterFocused) {
            lines.addAll(filterHint());
            return lines;
        }
        int index = option(focus);
        if (index > 0) lines.add(new ItemStack(fuels.get(index - 1)).getHoverName());
        lines.addAll(notes(index));
        return lines;
    }

    void background(GuiGraphics g) {
        g.blitSprite(ResourceLocation.withDefaultNamespace("container/creative_inventory/tab_top_unselected_1"),
                back.left(), back.top(), 26, 32);
    }

    void draw(GuiGraphics g, int mx, int my, boolean keyboard, int screenWidth, int screenHeight) {
        checkStock();
        pointerX = mx;
        pointerY = my;
        if (!inside(changedSlot, mx, my)) changedSlot = null;
        var font = Minecraft.getInstance().font;
        g.blitSprite(ResourceLocation.withDefaultNamespace("container/creative_inventory/tab_top_selected_2"),
                station.left(), station.top(), 26, 32);
        RecipeChoicePage.drawArrow(g, back, -1, true, true, mx, my);
        WorkstationIcon.forStation(card.station()).draw(g, station.left() + 5, station.top() + 9);
        int top = next.top();
        int right = pages() == 1 ? next.right() : previous.left() - 3;
        int pair = right - 45;
        boolean highlight = keyboard ? filterFocused : inside(filter, mx, my);
        RecipeChoicePage.drawFilter(g, filter, stockedOnly, highlight);
        int titleSpace = Math.max(1, pair - grid.left() - 1);
        var title = text("choose_fuel");
        if (font.width(title) > titleSpace) title = text("fuel_short");
        g.drawString(font, font.substrByWidth(title, titleSpace).getString(), grid.left(), top + 6, 0xff404040, false);
        g.renderItem(input, pair, top + 2);
        g.drawString(font, "→", pair + 18, top + 6, 0xff404040, false);
        g.renderItem(output, pair + 29, top + 2);
        if (pages() > 1) {
            String label = (page() + 1) + "/" + pages();
            g.drawString(font, label, (previous.right() + next.left() - font.width(label)) / 2, top + 6, 0xff404040, false);
            RecipeChoicePage.drawArrow(g, previous, -1, page() > 0, false, mx, my);
            RecipeChoicePage.drawArrow(g, next, 1, nextBounds() != null, false, mx, my);
        }

        int hover = highlight ? -1 : keyboard ? focus : index(mx, my);
        ItemStack hovered = ItemStack.EMPTY;
        for (int i = page() * capacity; i <= last() && i < (page() + 1) * capacity; i++) {
            var box = cell(i);
            int x = box.left(), y = box.top();
            g.blit(RecipeCardDiagram.TABLE, x, y, 29, 16, SLOT, SLOT);
            int index = option(i);
            if (index == 0) {
                g.pose().pushPose();
                g.pose().translate(x, y, 0);
                g.pose().scale(0.9f, 0.9f, 1);
                CraftingPlanOverlay.drawRefresh(g, 0, 0, i == hover, true, false);
                g.pose().popPose();
            } else {
                Item item = fuels.get(index - 1);
                var stack = new ItemStack(item);
                g.renderItem(stack, x + 1, y + 1);
                if (i == hover) hovered = stack;
                if (stock == null || !stock.containsKey(item)) {
                    g.fillGradient(RenderType.guiOverlay(), x + 1, y + 1, x + 17, y + 17,
                            0x80979797, 0x80979797, 0);
                    if (stock == null) g.drawString(font, "?", x + 11, y + 9, 0xffffffff);
                }
            }
            if (selected(index)) g.renderOutline(x, y, SLOT, SLOT, 0xff754711);
            if (i == hover) g.fillGradient(RenderType.guiOverlay(), x + 1, y + 1, x + 17, y + 17,
                    0x80ffffff, 0x80ffffff, 0);
        }
        List<Component> lines = highlight ? filterHint() : !keyboard && changedSlot != null ? List.of(text("fuel_changed"))
                : hover >= 0 ? notes(option(hover)) : inside(back, mx, my) ? List.of(text("fuel_back"))
                : inside(station, mx, my) || my >= top && my < next.bottom() && mx >= grid.left() && mx < right
                ? List.of(target()) : List.<Component>of();
        var anchor = highlight ? filter : cell(focus);
        int tx = Math.clamp(keyboard ? anchor.right() : mx, 0, screenWidth - 1);
        int ty = Math.clamp(keyboard ? anchor.bottom() : my, 0, screenHeight - 1);
        if (!hovered.isEmpty()) {
            var contents = new ArrayList<>(net.minecraft.client.gui.screens.Screen.getTooltipFromItem(Minecraft.getInstance(), hovered));
            contents.addAll(lines);
            g.renderTooltip(font, contents, hovered.getTooltipImage(), hovered, tx, ty);
        } else if (!lines.isEmpty()) g.renderComponentTooltip(font, lines, tx, ty);
    }
}
