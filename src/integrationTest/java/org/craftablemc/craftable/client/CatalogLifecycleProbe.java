package org.craftablemc.craftable.client;

import net.minecraft.client.Minecraft;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RecipesUpdatedEvent;
import net.neoforged.neoforge.event.TagsUpdatedEvent;
import org.craftablemc.craftable.Craftable;
import org.craftablemc.craftable.client.recipebook.ClientBrowsePlanner;

/** 中文：从网络事件计到首次可操作，区分同步等待、静态建库和打开菜单后才允许的动态授权。
 * English: Time actual network events through first control, separating sync, static indexing and menu-only authority. */
@EventBusSubscriber(modid = Craftable.MOD_ID, value = Dist.CLIENT)
public final class CatalogLifecycleProbe {
    private static long login, recipes;
    private static int ticks, builds;
    private static boolean control, ready;
    private CatalogLifecycleProbe() {}

    @SubscribeEvent
    public static void tags(TagsUpdatedEvent event) {
        if (event.getUpdateCause() == TagsUpdatedEvent.UpdateCause.CLIENT_PACKET_RECEIVED)
            Craftable.LOGGER.info("JOIN_CATALOG tags received on {}", Thread.currentThread().getName());
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void login(ClientPlayerNetworkEvent.LoggingIn event) {
        login = System.nanoTime();
        recipes = ticks = 0;
        control = ready = false;
        builds = ClientBrowsePlanner.catalogBuilds();
        sample("login");
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void recipes(RecipesUpdatedEvent event) {
        recipes = System.nanoTime();
        ready = false;
        sample("recipes");
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void synced(RecipesUpdatedEvent event) {
        sample("synced");
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void tick(ClientTickEvent.Post event) {
        var mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null || login == 0) return;
        ticks++;
        if (!ready && ClientBrowsePlanner.catalogReady()) {
            sample("ready");
            ready = true;
        }
        if (!control && mc.screen == null) {
            sample("control");
            control = true;
        }
    }

    static void sample(String phase) {
        long now = System.nanoTime();
        var mc = Minecraft.getInstance();
        Craftable.LOGGER.info("JOIN_CATALOG {} loginUs={} recipesUs={} ticks={} entries={} builds={} ready={} authorized={} screen={}",
                phase, (now - login) / 1000, recipes == 0 ? -1 : (now - recipes) / 1000, ticks,
                mc.level == null ? -1 : mc.level.getRecipeManager().getRecipes().size(),
                ClientBrowsePlanner.catalogBuilds() - builds, ClientBrowsePlanner.catalogReady(),
                ClientBrowsePlanner.ready(), mc.screen == null ? "-" : mc.screen.getClass().getSimpleName());
    }
}
