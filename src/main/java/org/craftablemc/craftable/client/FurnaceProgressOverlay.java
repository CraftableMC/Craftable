package org.craftablemc.craftable.client;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.gui.screens.inventory.CraftingScreen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.Items;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ContainerScreenEvent;
import net.neoforged.neoforge.client.event.ScreenEvent;
import org.craftablemc.craftable.Craftable;
import org.craftablemc.craftable.client.menu.AmbientInventoryScreen;
import org.craftablemc.craftable.client.recipebook.RecipeBookProjection;
import org.craftablemc.craftable.network.FurnaceProgressPayload;
import org.craftablemc.craftable.network.FurnaceProgressPayload.Entry;
import org.craftablemc.craftable.network.FurnaceProgressPayload.Mode;

/** 三个合成界面共用一份只读快照。滚轮只改变查看的订单，时间和结算始终服从服务端。
 * Three crafting screens share one read-only snapshot. Scrolling only changes which order is shown.
 * The server owns progress and settlement. */
@EventBusSubscriber(modid = Craftable.MOD_ID, value = Dist.CLIENT)
public final class FurnaceProgressOverlay {
    private static Connection connection;
    private static FurnaceProgressPayload progress;
    private static UUID selected;
    private static int index;

    private FurnaceProgressOverlay() {}

    /** 旧连接或旧维度的延迟包不能改动当前选择。整包替换同时淘汰已结算的订单。
     * Ignore delayed updates from other connections or dimensions. Replacing the list retires settled entries. */
    public static void receive(FurnaceProgressPayload payload, Connection source) {
        var mc = Minecraft.getInstance();
        if (mc.getConnection() == null || mc.getConnection().getConnection() != source || mc.level == null
                || !mc.level.dimension().location().equals(payload.dimension())) return;
        if (payload.entries().isEmpty()) { clear(); return; }
        if (source != connection) clear();
        var previous = progress == null ? null : progress.entries().get(index);
        connection = source;
        progress = payload;
        // 手动选择按 ID 保持。自动模式优先沿用仍在运行的订单，暂停时让位给新的运行单。
        // Keep explicit selections by ID. In automatic mode retain a running order, preferring it over paused work.
        index = 0;
        for (int i = 0; i < payload.entries().size(); i++) {
            var entry = payload.entries().get(i);
            if (entry.id().equals(selected)) { index = i; return; }
            if (entry.mode() == Mode.RUNNING && (payload.entries().get(index).mode() != Mode.RUNNING
                    || previous != null && previous.id().equals(entry.id()))) index = i;
        }
        selected = null;
    }

    public static void clear() {
        connection = null;
        progress = null;
        selected = null;
        index = 0;
    }

    static Entry current() {
        var mc = Minecraft.getInstance();
        if (progress != null && (mc.getConnection() == null || mc.getConnection().getConnection() != connection
                || mc.level == null || !mc.level.dimension().location().equals(progress.dimension()))) clear();
        return progress == null ? null : progress.entries().get(index);
    }

    @SubscribeEvent
    public static void background(ContainerScreenEvent.Render.Background event) {
        var value = current();
        var screen = event.getContainerScreen();
        var area = area(screen);
        if (value == null || area == null || !visible(screen)) return;
        var graphics = event.getGuiGraphics();
        int x = screen.getGuiLeft() + area.x(), y = screen.getGuiTop() + area.barY();
        int color = color(value.mode());
        graphics.fill(x - 1, y - 1, x + area.width() + 1, y + 3, 0xFF494949);
        graphics.fill(x, y, x + area.width(), y + 2, 0xFFB3B3B3);
        int width = (int) ((long) value.elapsed() * area.width() / value.total());
        if (width > 0) graphics.fill(x, y, x + width, y + 2, color);
        graphics.fill(x + area.width() + 2, y, x + area.width() + 4, y + 2, color);
        if (progress.entries().size() > 1) {
            int cx = screen.getGuiLeft() + area.countCenter(), cy = screen.getGuiTop() + area.countY();
            var font = Minecraft.getInstance().font;
            String count = (index + 1) + "/" + progress.entries().size();
            graphics.drawString(font, count, cx - font.width(count) / 2, cy, 0x404040, false);
            if (others(Mode.READY) > 0) graphics.fill(cx - 8, cy + 9, cx - 1, cy + 11, 0xFF358131);
            if (others(Mode.REFUND) > 0) graphics.fill(cx + 1, cy + 9, cx + 8, cy + 11, 0xFFAB3629);
        }
    }

    @SubscribeEvent
    public static void scroll(ScreenEvent.MouseScrolled.Pre event) {
        if (current() == null || progress.entries().size() < 2 || event.getScrollDeltaY() == 0
                || !hovered(event.getScreen(), event.getMouseX(), event.getMouseY())) return;
        index = Math.floorMod(index + (event.getScrollDeltaY() > 0 ? -1 : 1), progress.entries().size());
        selected = progress.entries().get(index).id();
        event.setCanceled(true);
    }

    @SubscribeEvent
    public static void tooltip(ScreenEvent.Render.Post event) {
        var value = current();
        if (value == null || !hovered(event.getScreen(), event.getMouseX(), event.getMouseY())) return;
        // 原页面的提示遍历已结束。直接绘制，避免滚动后仍显示上一单的提示。
        // The parent tooltip pass has ended. Draw directly so scrolling never leaves the old order's tooltip.
        event.getGuiGraphics().renderComponentTooltip(Minecraft.getInstance().font, lines(value),
                event.getMouseX(), event.getMouseY());
    }

    static List<Component> lines(Entry value) {
        var lines = new ArrayList<Component>();
        var station = WorkstationIcon.forStation(value.station()).name();
        lines.add(value.target() == Items.AIR ? station : value.target().getDescription().copy().append(" · ").append(station));
        lines.add(Component.translatable("tooltip.craftable.furnace." + value.mode().name().toLowerCase(Locale.ROOT)));
        if (value.mode() != Mode.READY && value.mode() != Mode.REFUND)
            lines.add(Component.translatable("tooltip.craftable.furnace.remaining",
                    (value.total() - (long) value.elapsed() + 19) / 20));
        if (progress.entries().size() > 1) {
            int ready = others(Mode.READY), refund = others(Mode.REFUND);
            if (ready > 0) lines.add(Component.translatable("tooltip.craftable.furnace.other_ready", ready));
            if (refund > 0) lines.add(Component.translatable("tooltip.craftable.furnace.other_refund", refund));
            lines.add(Component.translatable("tooltip.craftable.furnace.scroll"));
        }
        return lines;
    }

    private static int others(Mode mode) {
        int count = 0;
        for (int i = 0; i < progress.entries().size(); i++)
            if (i != index && progress.entries().get(i).mode() == mode) count++;
        return count;
    }

    private static boolean hovered(Screen screen, double mx, double my) {
        var area = area(screen);
        if (area == null || !(screen instanceof AbstractContainerScreen<?> container) || !visible(screen)
                || !container.getMenu().getCarried().isEmpty()) return false;
        double x = mx - container.getGuiLeft(), y = my - container.getGuiTop();
        boolean arrow = x >= area.x() - 1 && x < area.x() + area.width() + 1 && y >= area.y() && y < area.barY() + 3;
        boolean marker = x >= area.x() + area.width() + 2 && x < area.x() + area.width() + 4
                && y >= area.barY() && y < area.barY() + 2;
        return arrow || marker || progress.entries().size() > 1 && x >= area.countCenter() - 10 && x < area.countCenter() + 10
                && y >= area.countY() && y < area.countY() + 11;
    }

    private static boolean visible(Screen screen) {
        if (!RecipeBookProjection.modeAllowed() || CraftingPlanOverlay.active()) return false;
        var book = RecipeBookProjection.component(screen);
        // 窄屏时配方书挡住背包，隐藏的进度条也不能拦截滚轮。
        // A narrow recipe book obscures the inventory, so its hidden progress bar must not intercept scrolling.
        return book != null && (screen.width >= 379 || !book.isVisible());
    }

    // 临时 3×3 的箭头紧贴背包槽，序号放到结果格外侧。
    // The expanded inventory's arrow touches the storage row. Keep its counter beyond the result slot.
    private static Area area(Screen screen) {
        if (screen instanceof AmbientInventoryScreen) return new Area(105, 63, 22, 79, 161, 66);
        if (screen instanceof InventoryScreen) return new Area(134, 28, 18, 45, 143, 49);
        if (screen instanceof CraftingScreen) return new Area(90, 35, 22, 54, 101, 58);
        return null;
    }

    private static int color(Mode mode) {
        return switch (mode) {
            case RUNNING -> 0xFFE0C45A;
            case UNLOADED, EXTINGUISHED -> 0xFF969696;
            case BUSY -> 0xFFE39B43;
            case READY -> 0xFF73C66B;
            case REFUND -> 0xFFE17060;
        };
    }

    private record Area(int x, int y, int width, int barY, int countCenter, int countY) {}
}
