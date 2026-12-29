package org.craftablemc.craftable.client.recipebook;

import com.mojang.blaze3d.platform.NativeImage;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.narration.ScreenNarrationCollector;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.neoforge.client.event.ScreenEvent;
import net.neoforged.neoforge.common.NeoForge;
import org.craftablemc.craftable.Craftable;
import org.craftablemc.craftable.api.CraftingResultCode;
import org.craftablemc.craftable.client.CraftableKeyMappings;
import org.craftablemc.craftable.client.recipebook.RecipeButtonPresentation.Badge;

/** 只控制显示状态，使用当前木棍配方和实际绘制方法，不改菜单、收藏或计算结果。
 * Render controlled presentations of the live stick recipe without touching menus, favorites or planner state. */
public final class BookBadgeChecks {
    private record Sample(String title, RecipeButtonVisualState visual, Badge badge, CraftingResultCode reason) {}
    private record Row(int offset, int scale, boolean stacked) {
        int x(int left, int column) { return left + 28 + 56 * column - 25 * scale / 2; }
    }

    private static final List<Row> ROWS = List.of(
            new Row(20, 1, false), new Row(50, 1, true),
            new Row(81, 2, false), new Row(136, 2, true));
    private static final List<Sample> SAMPLES = List.of(
            new Sample("Plain", RecipeButtonVisualState.CRAFTABLE, Badge.CRAFTABLE, CraftingResultCode.CREATED),
            new Sample("Ready", RecipeButtonVisualState.CRAFTABLE, Badge.CRAFTABLE, CraftingResultCode.CREATED),
            new Sample("Partial", RecipeButtonVisualState.PARTIAL, Badge.PARTIAL, CraftingResultCode.PARTIAL_CREATED),
            new Sample("Blocked", RecipeButtonVisualState.BLOCKED, Badge.BLOCKED, CraftingResultCode.MISSING_INGREDIENTS),
            new Sample("Budget", RecipeButtonVisualState.UNKNOWN, Badge.UNKNOWN, CraftingResultCode.SEARCH_BUDGET_EXCEEDED),
            new Sample("First", RecipeButtonVisualState.UNKNOWN, Badge.CHECKING, null),
            new Sample("Refresh", RecipeButtonVisualState.CRAFTABLE, Badge.CHECKING, null));
    private static Consumer<ScreenEvent.Render.Post> listener;
    private static CompletableFuture<Void> frame;

    private BookBadgeChecks() {}

    public static boolean capture(Minecraft mc) throws Exception {
        if (frame == null) {
            frame = new CompletableFuture<>();
            var screen = mc.screen;
            listener = event -> {
                NeoForge.EVENT_BUS.unregister(listener);
                listener = null;
                try {
                    if (screen != event.getScreen()) throw new AssertionError("Badge capture lost the inventory screen");
                    render(mc, event.getGuiGraphics());
                    BookTooltipChecks.verifyExternal(mc, event.getGuiGraphics());
                    frame.complete(null);
                } catch (Exception | AssertionError failure) {
                    frame.completeExceptionally(failure);
                }
            };
            NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, listener);
        }
        if (!frame.isDone()) return false;
        frame.join();
        frame = null;
        return true;
    }

    private static void render(Minecraft mc, GuiGraphics gui) throws Exception {
        var book = RecipeBookProjection.component(mc.screen);
        var stick = ResourceLocation.withDefaultNamespace("stick");
        var entry = RecipeBookProjection.scope(book).stream()
                .filter(c -> c.getRecipes().stream().anyMatch(r -> r.id().equals(stick))).findFirst().orElseThrow();
        if (!(entry instanceof RecipeBookEntry) || entry.getRecipes().size() < 2)
            throw new AssertionError("Expected multiple routes in the live stick entry");
        var recipe = entry.getRecipes().stream().filter(r -> r.id().equals(stick)).findFirst().orElseThrow();
        var output = recipe.value().getResultItem(entry.registryAccess());
        if (output.getCount() != 4) throw new AssertionError("Expected four sticks from planks");
        int left = mc.getWindow().getWidth() / 2 - 166, top = mc.getWindow().getHeight() / 2 - 96;
        var displays = new ArrayList<RecipeButtonPresentation>();
        // 前两列只差收藏星。每一档都对照单配方和同物多做法，不改玩家的 GUI 设置。
        // Only the star differs between the first two columns. Compare both layouts at each scale without changing GUI settings.
        for (var sample : SAMPLES) {
            var display = new RecipeButtonPresentation(recipe, recipe, output, sample.visual, sample.badge, sample.reason,
                    !displays.isEmpty());
            verifyNarration(display);
            displays.add(display);
        }
        verifyNarration(new RecipeButtonPresentation(recipe, recipe, output, RecipeButtonVisualState.OTHER_VARIANT_CRAFTABLE,
                Badge.BLOCKED, CraftingResultCode.MISSING_INGREDIENTS, false));
        verifyNarration(new RecipeButtonPresentation(recipe, recipe, output, RecipeButtonVisualState.UNKNOWN,
                Badge.UNKNOWN, null, false));
        gui.flush();
        gui.pose().pushPose();
        try {
            float pixel = (float) (1 / mc.getWindow().getGuiScale());
            gui.pose().scale(pixel, pixel, 1);
            gui.pose().translate(0, 0, 350);
            gui.fill(left - 62, top, left + 56 * SAMPLES.size() + 4, top + 192, 0xFF252525);
            for (var row : ROWS)
                gui.drawString(mc.font, row.scale + (row.stacked ? "x many" : "x single"),
                        left - 56, top + row.offset + 25 * row.scale / 2 - 4, 0xFFFFFF);
            for (int i = 0; i < SAMPLES.size(); i++)
                gui.drawCenteredString(mc.font, SAMPLES.get(i).title, left + 28 + 56 * i, top + 5, 0xFFFFFF);
            drawCells(gui, displays, left, top, false);
            try (var base = Screenshot.takeScreenshot(mc.getMainRenderTarget())) {
                drawCells(gui, displays, left, top, true);
                try (var pixels = Screenshot.takeScreenshot(mc.getMainRenderTarget())) {
                    var folder = Files.createDirectories(mc.gameDirectory.toPath().resolve("screenshots"));
                    pixels.writeToFile(folder.resolve("inventory-smoke-book-badges.png"));
                    for (int i = 0; i < SAMPLES.size(); i++) {
                        var sample = SAMPLES.get(i);
                        var sprite = Craftable.id("textures/gui/sprites/recipe_book/status_"
                                + sample.badge.name().toLowerCase(Locale.ROOT) + ".png");
                        try (var stream = mc.getResourceManager().open(sprite); var mask = NativeImage.read(stream)) {
                            verifySprite(mask, sample.badge);
                            for (var row : ROWS)
                                verify(base, pixels, mask, sample, row, row.x(left, i), top + row.offset, i != 0);
                        }
                    }
                }
            }
        } finally { gui.pose().popPose(); }
        Craftable.LOGGER.warn("BOOK_BADGES PASS 1x/2x single and stacked, status, favorite, count narrated only");
    }

    private static void drawCells(GuiGraphics gui, List<RecipeButtonPresentation> displays, int left, int top, boolean overlay) {
        for (int i = 0; i < displays.size(); i++) {
            var display = displays.get(i);
            for (var row : ROWS) {
                gui.pose().pushPose();
                try {
                    gui.pose().translate(row.x(left, i), top + row.offset, 0);
                    gui.pose().scale(row.scale, row.scale, 1);
                    if (overlay) {
                        display.drawOverlays(gui, 0, 0);
                    } else {
                        display.visual().drawButton(gui, row.stacked, 0, 0, 25, 25);
                        // 原版 RecipeButton 对相同成品的多条做法分别向右下和左上错开一像素。
                        // Mirror vanilla's one-pixel offsets in both directions for routes with the same result.
                        if (row.stacked) gui.renderItem(display.output(), 5, 5, 0, 10);
                        int offset = row.stacked ? 3 : 4;
                        gui.renderFakeItem(display.output(), offset, offset);
                    }
                } finally {
                    gui.pose().popPose();
                }
            }
        }
        gui.flush();
    }

    // 单独核对旁白。刷新可以保留绿色，但不能读出过期的“可合成”或缺料原因。
    // Check narration independently. Refresh may keep a green tint without announcing stale success or shortages.
    private static void verifyNarration(RecipeButtonPresentation display) {
        var narration = new ScreenNarrationCollector();
        narration.update(display::narrate);
        var spoken = narration.collectNarrationText(true);
        var expected = switch (display.badge()) {
            case CRAFTABLE -> Component.translatable("status.craftable.craftable");
            case PARTIAL -> Component.translatable("status.craftable.partial");
            case BLOCKED -> Component.translatable("tooltip.craftable.blocked_reason",
                    Component.translatable("status.craftable.blocked"), Component.translatable("reason.craftable.missing_ingredients"));
            case UNKNOWN -> Component.translatable(display.reason() == null
                    ? "status.craftable.limited" : "reason.craftable.search_budget_exceeded");
            case CHECKING -> Component.translatable("tooltip.craftable.pending");
        };
        var key = CraftableKeyMappings.CREATE_ONE.getTranslatedKeyMessage();
        boolean add = spoken.contains(Component.translatable("screen.craftable.book.favorite").getString());
        boolean remove = spoken.contains(Component.translatable("screen.craftable.book.unfavorite").getString());
        boolean other = spoken.contains(Component.translatable("tooltip.craftable.other_variant_craftable").getString());
        if (!spoken.contains(display.output().getHoverName().getString()) || !spoken.contains("×4 " + expected.getString())
                || !spoken.contains(Component.translatable("tooltip.craftable.create_one", key).getString())
                || !spoken.contains(Component.translatable("tooltip.craftable.recipe_details", key).getString())
                || add == remove || remove != display.favorite()
                || other != (display.visual() == RecipeButtonVisualState.OTHER_VARIANT_CRAFTABLE))
            throw new AssertionError(display.badge() + " narration mismatch: " + spoken);
        var rest = spoken.replace(expected.getString(), "");
        for (String id : List.of("tooltip.craftable.pending", "reason.craftable.missing_ingredients",
                "status.craftable.craftable", "status.craftable.partial", "status.craftable.limited",
                "reason.craftable.search_budget_exceeded")) {
            if (rest.contains(Component.translatable(id).getString()))
                throw new AssertionError(display.badge() + " leaked " + id + " in " + spoken);
        }
    }

    // 白色笔画和投影独立核对，避免把同一张错图当作截图的参照。
    // Check the stroke and its shadow independently of the screenshot reference.
    private static void verifySprite(NativeImage mask, Badge badge) {
        var rows = switch (badge) {
            case CRAFTABLE -> List.of("...#...", "...#...", ".#####.", "...#...", "...#...");
            case PARTIAL -> List.of(".......", "..#....", ".#.#.#.", "....#..", ".......");
            case BLOCKED -> List.of("...#...", "...#...", "...#...", ".......", "...#...");
            case UNKNOWN -> List.of("..###..", ".#...#.", "...##..", ".......", "...#...");
            case CHECKING -> List.of(".......", ".......", "#.#.#..", ".......", ".......");
        };
        if (mask.getWidth() != 7 || mask.getHeight() != 7) throw new AssertionError(badge + " sprite size");
        for (int y = 0; y < 7; y++) for (int x = 0; x < 7; x++) {
            boolean stroke = y >= 1 && y <= 5 && rows.get(y - 1).charAt(x) == '#';
            boolean shadow = x > 0 && y > 1 && rows.get(y - 2).charAt(x - 1) == '#';
            int expected = stroke ? -1 : shadow ? 0xAA333333 : 0;
            if (mask.getPixelRGBA(x, y) != expected)
                throw new AssertionError(badge + " wrong stroke or shadow at " + x + "," + y);
        }
    }

    private static void verify(NativeImage base, NativeImage pixels, NativeImage mask, Sample sample, Row row,
            int x, int y, boolean favorite) {
        int scale = row.scale;
        var label = sample.title + (row.stacked ? " stacked" : " single") + " at " + scale + "x";
        // 中行的空隙也要核对，否则错画成加号的省略号仍会通过。
        // Check gaps in the center row too. A plus sign contains every white dot of an ellipsis.
        for (int v = 0; v < 7; v++) for (int u = 0; u < 7; u++) {
            int expected = mask.getPixelRGBA(u, v);
            int actual = pixels.getPixelRGBA(x + (17 + u) * scale, y + (1 + v) * scale);
            if ((expected == -1 || v == 3 && u < 5) && (expected == -1) != (actual == -1))
                throw new AssertionError(label + " wrong badge pixel " + u + "," + v);
        }
        if (sample.badge == Badge.CHECKING) {
            int tint = pixels.getPixelRGBA(x + 2 * scale, y + 21 * scale);
            boolean green = (tint >> 8 & 255) > (tint & 255) + 10;
            if (green != (sample.visual == RecipeButtonVisualState.CRAFTABLE))
                throw new AssertionError(label + " wrong initial/refresh tint");
        }
        if ((pixels.getPixelRGBA(x + 4 * scale, y + 4 * scale) == 0xFF32CFFF) != favorite)
            throw new AssertionError(label + " incorrect favorite star");
        // 数量仍在旁白里。和同一格叠加角标前逐像素对照，文字及阴影都不能落到右下角。
        // The count remains in narration. Compare with the same unmarked cell to catch both digits and shadows.
        for (int v = 12 * scale; v < 23 * scale; v++) for (int u = 12 * scale; u < 23 * scale; u++)
            if (pixels.getPixelRGBA(x + u, y + v) != base.getPixelRGBA(x + u, y + v))
                throw new AssertionError(label + " unexpected stack count or decoration at " + u + "," + v);
    }
}
