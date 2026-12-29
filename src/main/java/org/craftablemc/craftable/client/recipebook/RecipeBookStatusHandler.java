package org.craftablemc.craftable.client.recipebook;

import java.util.LinkedHashSet;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import org.craftablemc.craftable.Craftable;
import org.craftablemc.craftable.client.mixin.RecipeBookComponentAccessor;
import org.craftablemc.craftable.client.mixin.RecipeBookPageAccessor;

/** 每 tick 最多提交一次可见范围，实际搜索仍由浏览调度器限额执行。
 * Collect the visible scope once per tick. Only the bounded browse scheduler runs searches. */
@EventBusSubscriber(modid = Craftable.MOD_ID, value = Dist.CLIENT)
public final class RecipeBookStatusHandler {
    private static long lastTick = Long.MIN_VALUE, displayedRevision = -1;
    private static long displayedAt = Long.MIN_VALUE;
    private static Object currentView;
    private RecipeBookStatusHandler() {}

    @SubscribeEvent
    public static void onTick(ClientTickEvent.Pre event) {
        var mc = Minecraft.getInstance();
        if (org.craftablemc.craftable.client.CraftingPlanOverlay.active()) return;
        var component = RecipeBookProjection.component(mc.screen);
        if (!RecipeBookProjection.active() || component == null || mc.level == null || mc.player == null) return;
        long now = mc.level.getGameTime();
        if (lastTick == now) return;
        lastTick = now;
        if (currentView != component) { currentView = component; displayedRevision = -1; }
        if (!component.isVisible()) { ClientBrowsePlanner.scope(List.of(), List.of(), List.of()); return; }
        var browser = RecipeBookBrowser.of(component);
        if (browser.stale() || (displayedRevision != ClientRecipeStatusStore.presentationRevision()
                && (displayedRevision == -1 || now < displayedAt || now - displayedAt >= 4))) {
            component.recipesUpdated();
            displayedRevision = ClientRecipeStatusStore.presentationRevision();
            displayedAt = now;
        }
        var page = ((RecipeBookComponentAccessor) component).craftable$getRecipeBookPage();
        var access = (RecipeBookPageAccessor) page;
        var foreground = new LinkedHashSet<ResourceLocation>();
        var hovered = new LinkedHashSet<ResourceLocation>();
        var button = access.craftable$getHoveredButton();
        var target = button != null && button.visible ? RecipeButtonTargetResolver.preferredRecipe(button) : null;
        if (target != null) {
            hovered.add(target.id());
            RecipeButtonTargetResolver.candidates(button).forEach(r -> hovered.add(r.id()));
        }
        foreground.addAll(hovered);
        access.craftable$getButtons().stream().filter(b -> b.visible).forEach(b ->
                RecipeButtonTargetResolver.candidates(b).forEach(r -> foreground.add(r.id())));
        var scope = mc.player.getRecipeBook().isFiltering(mc.player.containerMenu instanceof
                net.minecraft.world.inventory.RecipeBookMenu<?, ?> menu ? menu : mc.player.inventoryMenu)
                ? browser.routes() : List.copyOf(foreground);
        ClientBrowsePlanner.scope(List.copyOf(foreground), scope, List.copyOf(hovered));
    }

    public static void afterCreate(ResourceLocation recipe) {
        ClientBrowsePlanner.afterCreate(recipe);
    }
    public static void clearRequestState() {
        RecipeBookInputHandler.clearRequestState();
        lastTick = Long.MIN_VALUE; displayedRevision = -1; currentView = null;
        ClientBrowsePlanner.invalidate();
    }
}
