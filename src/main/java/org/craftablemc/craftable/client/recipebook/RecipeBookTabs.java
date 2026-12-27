package org.craftablemc.craftable.client.recipebook;

import java.util.ArrayList;
import java.util.List;
import javax.annotation.Nullable;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.craftablemc.craftable.Craftable;
import org.craftablemc.craftable.client.recipebook.RecipeBookTabLayout.Arrow;
import org.craftablemc.craftable.client.recipebook.RecipeBookTabLayout.Slot;
import org.lwjgl.glfw.GLFW;

/** 翻页只换可见分类，选中另一个分类才更新配方范围。
 * Paging only reveals categories. Only a different selection changes recipe demand. */
public final class RecipeBookTabs {
    public record Tab(ResourceLocation id, Component name, ItemStack icon) {}
    public static final ResourceLocation ALL = Craftable.id("all");
    public static final ResourceLocation FAVORITES = Craftable.id("favorites");
    private static final Tab COMPASS = new Tab(ALL, Component.translatable("screen.craftable.book.all"), new ItemStack(Items.COMPASS));
    private static final Tab STAR = new Tab(FAVORITES, Component.translatable("screen.craftable.book.favorites"), ItemStack.EMPTY);
    private static final ResourceLocation STAR_SPRITE = Craftable.id("recipe_book/favorites");
    private static final ResourceLocation TOP = sprite("container/creative_inventory/tab_top_unselected_2");
    private static final ResourceLocation TOP_ACTIVE = sprite("container/creative_inventory/tab_top_selected_2");
    private static final ResourceLocation BOTTOM = sprite("container/creative_inventory/tab_bottom_unselected_2");
    private static final ResourceLocation BOTTOM_ACTIVE = sprite("container/creative_inventory/tab_bottom_selected_2");
    private static final ResourceLocation SIDE = sprite("recipe_book/tab"), SIDE_ACTIVE = sprite("recipe_book/tab_selected");

    private record Label(Tab tab, Slot slot, boolean selected, ScreenRectangle hit, ScreenRectangle draw) {}
    private final Runnable onChanged;
    private List<Tab> categories = List.of(), navigation = List.of(COMPASS, STAR);
    private Tab selection = COMPASS;
    private int page;
    private RecipeBookTabLayout.Frame frame;
    private RecipeBookTabLayout layout;
    private List<Label> labels = List.of();
    private Component hovered;
    private boolean pageChanged;

    public RecipeBookTabs(Runnable onChanged) { this.onChanged = onChanged; }

    private static ResourceLocation sprite(String name) { return ResourceLocation.withDefaultNamespace(name); }

    public void update(List<Tab> next) {
        if (categories.equals(next)) return;
        boolean follow = bounds(selected()) != null;
        categories = List.copyOf(next);
        var order = new ArrayList<>(List.of(COMPASS, STAR));
        order.addAll(categories);
        navigation = List.copyOf(order);
        // 重载后跟随注册名，不把原序号交给新的分类。
        // Rebind by registry ID. A reused ordinal must never retarget the selection.
        selection = navigation.stream().filter(tab -> tab.id().equals(selected())).findFirst().orElse(COMPASS);
        if (frame != null) arrange(follow);
    }

    public ResourceLocation selected() { return selection.id(); }

    public void position(int x, int y, int screenWidth, int screenHeight) {
        var next = new RecipeBookTabLayout.Frame(x, y, screenWidth, screenHeight);
        if (next.equals(frame)) return;
        frame = next;
        arrange(true);
    }

    private void arrange(boolean follow) {
        layout = frame.arrange(categories.size());
        bind(follow);
    }

    int pageIndex() { return page; }
    int pageCount() { return layout == null ? 1 : Math.max(1, Math.ceilDiv(categories.size(), layout.categories().size())); }
    List<Tab> visibleTabs() { return labels.stream().map(Label::tab).toList(); }

    private Label label(Tab tab, Slot slot) {
        boolean active = tab == selection;
        return new Label(tab, slot, active, slot.hit(active), slot.draw(active));
    }

    // 只给实际可见的栏目绑定位置。末页空位、收起的箭头均没有输入目标。
    // Bind only visible controls. Empty cells and hidden arrows have no input target.
    private void bind(boolean follow) {
        int capacity = layout.categories().size();
        int index = follow ? categories.indexOf(selection) : -1;
        page = index >= 0 ? index / capacity : Math.min(page, pageCount() - 1);
        var visible = new ArrayList<Label>();
        visible.add(label(COMPASS, layout.all()));
        visible.add(label(STAR, layout.favorites()));
        int first = page * capacity;
        for (int i = 0; i < capacity && first + i < categories.size(); i++)
            visible.add(label(categories.get(first + i), layout.categories().get(i)));
        labels = List.copyOf(visible);
        hovered = null;
        pageChanged = false;
    }

    @Nullable ScreenRectangle bounds(ResourceLocation id) {
        for (var label : labels) if (label.tab.id().equals(id)) return label.hit;
        return null;
    }

    @Nullable ScreenRectangle drawBounds(ResourceLocation id) {
        for (var label : labels) if (label.tab.id().equals(id)) return label.draw;
        return null;
    }

    @Nullable ScreenRectangle arrowBounds(int direction) {
        if (layout != null) for (var arrow : layout.arrows()) if (arrow.direction() == direction) return arrow.box();
        return null;
    }

    private static boolean inside(ScreenRectangle box, double x, double y) {
        return x >= box.left() && x < box.right() && y >= box.top() && y < box.bottom();
    }

    @Nullable private Label labelAt(double x, double y) {
        for (var label : labels) if (inside(label.hit, x, y)) return label;
        return null;
    }

    @Nullable private Arrow arrowAt(double x, double y) {
        if (layout != null) for (var arrow : layout.arrows()) if (inside(arrow.box(), x, y)) return arrow;
        return null;
    }

    private boolean inStrip(double x, double y) {
        if (layout != null) for (var strip : layout.strips()) if (inside(strip, x, y)) return true;
        return false;
    }

    public boolean over(double x, double y) { return labelAt(x, y) != null || inStrip(x, y); }

    private boolean canPage(int direction) { return page + direction >= 0 && page + direction < pageCount(); }

    private void turn(int direction) {
        if (!canPage(direction)) return;
        page += direction;
        bind(false);
        pageChanged = true;
    }

    private void select(Tab tab) {
        if (selection == tab) return;
        selection = tab;
        bind(true);
        onChanged.run();
    }

    public boolean click(double x, double y, int button) {
        var label = labelAt(x, y);
        var arrow = arrowAt(x, y);
        if (label == null && arrow == null) return inStrip(x, y);
        if (button != GLFW.GLFW_MOUSE_BUTTON_LEFT) return true;
        if (label != null) select(label.tab);
        else if (canPage(arrow.direction())) turn(arrow.direction());
        else return true;
        Minecraft.getInstance().getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.UI_BUTTON_CLICK, 1.0F));
        return true;
    }

    public boolean scroll(double x, double y, double delta) {
        if (labelAt(x, y) == null && arrowAt(x, y) == null) return inStrip(x, y);
        if (delta != 0) turn(delta > 0 ? -1 : 1);
        return true;
    }

    public boolean keyPressed(int key, int modifiers) {
        if (layout == null || modifiers != GLFW.GLFW_MOD_ALT) return false;
        switch (key) {
            case GLFW.GLFW_KEY_PAGE_UP -> turn(-1);
            case GLFW.GLFW_KEY_PAGE_DOWN -> turn(1);
            case GLFW.GLFW_KEY_LEFT, GLFW.GLFW_KEY_RIGHT -> select(navigation.get(Math.floorMod(
                    navigation.indexOf(selection) + (key == GLFW.GLFW_KEY_LEFT ? -1 : 1), navigation.size())));
            default -> { return false; }
        }
        return true;
    }

    public void render(GuiGraphics g, int mx, int my) {
        if (layout == null) return;
        hovered = hint(mx, my);
        g.pose().pushPose();
        g.pose().translate(0, 0, 101);
        for (var label : labels) drawLabel(g, label);
        for (var arrow : layout.arrows()) drawArrow(g, arrow, inside(arrow.box(), mx, my));
        g.pose().popPose();
    }

    private static void drawLabel(GuiGraphics g, Label label) {
        var box = label.draw;
        boolean active = label.selected;
        int x = box.left(), y = box.top(), w = box.width(), h = box.height();
        switch (label.slot.edge()) {
            case LEFT -> {
                // 原版未选中的 35 像素侧签末尾有 5 像素透明留白。
                // Vanilla's inactive 35px sprite has five transparent columns at the spine.
                if (active) g.blitSprite(SIDE_ACTIVE, x, y, w, h);
                else g.blitSprite(SIDE, w + 5, h, 0, 0, x, y, w, h);
            }
            case TOP -> g.blitSprite(active ? TOP_ACTIVE : TOP, w, 32, 0, 0, x, y, w, h);
            case BOTTOM -> g.blitSprite(active ? BOTTOM_ACTIVE : BOTTOM, w, 32, 0, 32 - h, x, y, w, h);
        }
        int iconX = x + (w - 16) / 2;
        int iconY = switch (label.slot.edge()) {
            case LEFT -> y + (h - 16) / 2;
            case TOP -> label.hit.top() + 9;
            case BOTTOM -> label.hit.top() + 3;
        };
        if (label.tab == STAR) g.blitSprite(STAR_SPRITE, iconX, iconY, 16, 16);
        else g.renderFakeItem(label.tab.icon(), iconX, iconY);
    }

    private void drawArrow(GuiGraphics g, Arrow arrow, boolean hover) {
        var box = arrow.box();
        boolean enabled = canPage(arrow.direction());
        String background = !enabled ? "button_disabled" : hover ? "button_highlighted" : "button";
        String direction = arrow.direction() < 0 ? "backward" : "forward";
        g.blitSprite(sprite("widget/" + background), box.left(), box.top(), box.width(), box.height());
        if (!enabled) g.setColor(0.48F, 0.48F, 0.48F, 1);
        g.blitSprite(sprite("recipe_book/page_" + direction + (enabled && hover ? "_highlighted" : "")),
                box.left() + (box.width() - 8) / 2, box.top() + (box.height() - 11) / 2, 8, 11);
        if (!enabled) g.setColor(1, 1, 1, 1);
    }

    @Nullable private Component hint(int mx, int my) {
        var tab = labelAt(mx, my);
        if (tab != null) return tab.tab.name();
        var arrow = arrowAt(mx, my);
        if (arrow == null) return null;
        return Component.translatable(arrow.direction() < 0 ? "screen.craftable.book.previous_categories"
                : "screen.craftable.book.next_categories", page + 1, pageCount());
    }

    public boolean tooltip(GuiGraphics g, int mx, int my) {
        var text = hint(mx, my);
        if (text == null) return inStrip(mx, my);
        var font = Minecraft.getInstance().font;
        g.renderTooltip(font, font.split(text, Math.min(180, g.guiWidth() / 2 - 16)), mx, my);
        return true;
    }

    public Component narration() {
        if (hovered != null) return hovered;
        return pageChanged ? Component.translatable("screen.craftable.book.category_page", page + 1, pageCount())
                : selection.name();
    }
}
