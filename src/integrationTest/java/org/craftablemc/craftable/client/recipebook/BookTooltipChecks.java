package org.craftablemc.craftable.client.recipebook;

import com.sun.jna.Pointer;
import com.sun.jna.platform.win32.User32;
import com.sun.jna.platform.win32.WinDef;
import java.util.List;
import java.util.function.Consumer;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.narration.ScreenNarrationCollector;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.recipebook.RecipeBookPage;
import net.minecraft.client.gui.screens.recipebook.RecipeButton;
import net.minecraft.client.gui.screens.recipebook.RecipeCollection;
import net.minecraft.core.NonNullList;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.BundleContents;
import net.minecraft.world.item.crafting.CraftingBookCategory;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.ShapelessRecipe;
import net.neoforged.neoforge.client.event.RenderTooltipEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.player.ItemTooltipEvent;
import org.craftablemc.craftable.Craftable;
import org.craftablemc.craftable.client.mixin.RecipeBookPageAccessor;
import org.lwjgl.glfw.GLFWNativeWin32;
import org.lwjgl.system.Platform;

public final class BookTooltipChecks {
    private BookTooltipChecks() {}

    public static List<Component> verifyItem(RecipeButton button) {
        var route = RecipeButtonTargetResolver.preferredRecipe(button);
        var stack = route.value().getResultItem(button.getCollection().registryAccess());
        var expected = Screen.getTooltipFromItem(Minecraft.getInstance(), stack);
        var lines = button.getTooltipText();
        if (!expected.equals(lines)) throw new AssertionError("Button changed " + route.id() + " tooltip: " + lines);
        return lines;
    }

    public static String spoken(RecipeButton button) {
        var narration = new ScreenNarrationCollector();
        narration.update(button::updateNarration);
        return narration.collectNarrationText(true);
    }

    // 仅在隔离页面模拟模组的物品说明，连同原版收纳袋图像一起走真实绘制入口。
    // Simulate mod text on an isolated page and render it with the vanilla bundle image.
    static void verifyExternal(Minecraft mc, GuiGraphics gui) {
        var page = BookFilterChecks.isolatedPage(mc);
        var stack = new ItemStack(Items.BUNDLE);
        stack.set(DataComponents.CUSTOM_NAME, Component.literal("Field kit").withStyle(ChatFormatting.AQUA));
        stack.set(DataComponents.BUNDLE_CONTENTS, new BundleContents(List.of(new ItemStack(Items.STICK))));
        List<RecipeHolder<?>> recipes = List.of(new RecipeHolder<>(Craftable.id("tooltip_sample"),
                new ShapelessRecipe("", CraftingBookCategory.MISC, stack,
                        NonNullList.of(Ingredient.EMPTY, Ingredient.of(Items.STRING)))));
        page.updateCollections(List.of(new RecipeBookEntry(new RecipeCollection(mc.level.registryAccess(), recipes), recipes)), true);
        page.render(gui, 0, 0, 16, 36, 0);
        var button = ((RecipeBookPageAccessor) page).craftable$getHoveredButton();
        var output = ((RecipeBookBrowser.Rotation) button).craftable$frame().output();
        var action = Component.literal("Right-click").withStyle(ChatFormatting.GOLD)
                .append(Component.literal(" to open").withStyle(ChatFormatting.WHITE));
        var expanded = Component.literal("Extra details").withStyle(ChatFormatting.ITALIC);
        Consumer<ItemTooltipEvent> sample = event -> {
            if (!event.getItemStack().is(Items.BUNDLE)) return;
            var lines = event.getToolTip();
            lines.add(action);
            for (int n = 1; n <= 5; n++) lines.add(Component.literal("Instruction " + n).withStyle(ChatFormatting.GRAY));
            if (event.getFlags().hasShiftDown()) lines.add(expanded);
        };
        boolean advanced = mc.options.advancedItemTooltips;
        NeoForge.EVENT_BUS.addListener(sample);
        try {
            mc.options.advancedItemTooltips = false;
            var normal = verifyItem(button);
            if (!normal.contains(action) || normal.contains(expanded)) throw new AssertionError("Wrong mod tooltip");
            mc.options.advancedItemTooltips = true;
            var detailed = verifyItem(button);
            if (detailed.size() <= normal.size()) throw new AssertionError("Advanced item information missing");
            if (Platform.get() == Platform.WINDOWS) {
                var window = new WinDef.HWND(Pointer.createConstant(GLFWNativeWin32.glfwGetWin32Window(mc.getWindow().getWindow())));
                var shift = new WinDef.WPARAM(0x10);
                try {
                    User32.INSTANCE.SendMessage(window, 0x100, shift, new WinDef.LPARAM(0x002A0001));
                    if (!verifyItem(button).contains(expanded)) throw new AssertionError("Shift did not expand the tooltip");
                } finally {
                    User32.INSTANCE.SendMessage(window, 0x101, shift, new WinDef.LPARAM(0xC02A0001L));
                }
                if (!verifyItem(button).equals(detailed)) throw new AssertionError("Shift tooltip stayed expanded");
            }
            verifyDraw(page, gui, output, detailed);
            Consumer<ItemTooltipEvent> suppress = event -> {
                if (event.getItemStack() == output) event.getToolTip().clear();
            };
            NeoForge.EVENT_BUS.addListener(suppress);
            try {
                verifyDraw(page, gui, output, List.of());
            } finally {
                NeoForge.EVENT_BUS.unregister(suppress);
            }
            Craftable.LOGGER.info("BOOK_TOOLTIP PASS bundle, styled mod text, advanced, shift={}, empty text",
                    Platform.get() == Platform.WINDOWS);
        } finally {
            mc.options.advancedItemTooltips = advanced;
            NeoForge.EVENT_BUS.unregister(sample);
        }
    }

    private static void verifyDraw(RecipeBookPage page, GuiGraphics gui, ItemStack output, List<Component> expected) {
        int[] draws = {0};
        Consumer<RenderTooltipEvent.GatherComponents> gather = event -> {
            var parts = event.getTooltipElements();
            boolean image = !expected.isEmpty();
            if (event.getItemStack() != output || parts.size() != expected.size() + (image ? 1 : 0)
                    || (image && parts.get(1).right().isEmpty())
                    || !parts.stream().flatMap(p -> p.left().stream()).toList().equals(expected))
                throw new AssertionError("Recipe page lost the stack, bundle image or mod text");
            draws[0]++;
        };
        NeoForge.EVENT_BUS.addListener(gather);
        try {
            page.renderTooltip(gui, 16, 36);
            if (draws[0] != 1) throw new AssertionError("Expected exactly one tooltip render");
        } finally {
            NeoForge.EVENT_BUS.unregister(gather);
        }
    }
}
