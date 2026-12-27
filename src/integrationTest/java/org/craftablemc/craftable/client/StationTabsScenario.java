package org.craftablemc.craftable.client;

import static org.craftablemc.craftable.client.PlanningClientFixture.click;
import static org.craftablemc.craftable.client.PlanningClientFixture.key;
import static org.craftablemc.craftable.client.PlanningClientFixture.require;
import static org.craftablemc.craftable.client.ProcessingStationScenario.AWKWARD;
import static org.craftablemc.craftable.client.RecipeChoiceChecks.press;
import static org.craftablemc.craftable.client.RecipeChoiceChecks.read;
import static org.craftablemc.craftable.client.RecipeChoiceChecks.scroll;
import static org.craftablemc.craftable.workstation.WorkstationCapability.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.PackLocationInfo;
import net.minecraft.server.packs.PackSelectionConfig;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.PathPackResources;
import net.minecraft.server.packs.repository.Pack;
import net.minecraft.server.packs.repository.PackSource;
import net.minecraft.world.inventory.RecipeBookType;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.alchemy.PotionContents;
import net.minecraft.world.item.alchemy.Potions;
import org.craftablemc.craftable.Craftable;
import org.craftablemc.craftable.api.CraftingResultCode;
import org.craftablemc.craftable.client.mixin.RecipeBookComponentAccessor;
import org.craftablemc.craftable.client.mixin.RecipeBookPageAccessor;
import org.craftablemc.craftable.client.recipebook.ClientBrowsePlanner;
import org.craftablemc.craftable.client.recipebook.ClientRecipeStatusStore;
import org.craftablemc.craftable.client.recipebook.RecipeBookProjection;
import org.craftablemc.craftable.client.recipebook.RecipeButtonTargetResolver;
import org.craftablemc.craftable.execution.CraftingService;
import org.craftablemc.craftable.workstation.WorkstationCapability;
import org.lwjgl.glfw.GLFW;

/** 在原版酿造验收后才挂载测试包，沿用同一物品的原版酿造路线，检查同步、分组和实际选择。
 * Mount the pack after vanilla brewing passes. Keep the native route and check sync, grouping and live selection. */
final class StationTabsScenario {
    private static final String PACK = "recipe-station-tabs";
    private static final Map<WorkstationCapability, ResourceLocation> ROUTES = Map.of(
            CRAFTING_2X2, fixture("crafting_2x2"), CRAFTING_3X3, fixture("crafting_3x3"),
            FURNACE, fixture("furnace"), BLAST_FURNACE, fixture("blast_furnace"),
            SMOKER, fixture("smoker"), CAMPFIRE, fixture("campfire"),
            STONECUTTER, fixture("stonecutter"), SMITHING_TABLE, fixture("smithing_table"), BREWING_STAND, AWKWARD);
    private enum Phase { LOAD, OPEN, SEARCH, HOVER, GRAPH, CHOICES, FIRST, LAST, BREW, BREW_FRAME, RESTORED }
    private Phase phase = Phase.LOAD;
    private int frames, savedScale = -1;
    private int buildsBeforeReload;
    private long captureAfter;
    private Pack pack;
    private List<String> previous;
    private CraftingPlanOverlay overlay;

    private static ResourceLocation fixture(String route) {
        return ResourceLocation.withDefaultNamespace("craftable_tabs/" + route);
    }

    void rendered() { frames++; }

    private void next(Phase value) {
        frames = 0;
        phase = value;
        Craftable.LOGGER.info("STATION_TABS {}", value);
    }

    boolean tick(Minecraft mc) throws ReflectiveOperationException {
        var target = PotionContents.createItemStack(Items.POTION, Potions.AWKWARD);
        var cutter = ROUTES.get(STONECUTTER);
        switch (phase) {
            case LOAD -> {
                mc.player.closeContainer();
                // 等上一个酿造场景的进度提示退出，不清空原版提示队列。
                // Let the previous brewing advancements fade without clearing vanilla's toast queue.
                captureAfter = Util.getMillis() + 6500;
                savedScale = mc.options.guiScale().get();
                mc.options.guiScale().set(3);
                mc.resizeDisplay();
                buildsBeforeReload = ClientBrowsePlanner.catalogBuilds();
                load(mc);
                next(Phase.OPEN);
            }
            case OPEN -> {
                if (mc.level.getRecipeManager().byKey(cutter).isEmpty()
                        || mc.player.getInventory().countItem(Items.AMETHYST_SHARD) != 1) return false;
                mc.setScreen(new InventoryScreen(mc.player));
                var book = RecipeBookProjection.component(mc.screen);
                if (!book.isVisible()) book.toggleVisibility();
                mc.player.getRecipeBook().setFiltering(RecipeBookType.CRAFTING, false);
                ProcessingStationScenario.search(mc, target.getHoverName().getString());
                ((RecipeBookComponentAccessor) book).craftable$getSearchBox().setFocused(false);
                next(Phase.SEARCH);
            }
            case SEARCH -> {
                if (!ClientBrowsePlanner.ready() || frames < 2) return false;
                // 标签、配方和新版租约属于同一次重载。首次授权不能再建一份静态目录。
                // Tags, recipes and the new lease belong to one reload. First use must not build the catalog again.
                require(ClientBrowsePlanner.catalogBuilds() == buildsBeforeReload + 1,
                        "Reload did not replace the catalog exactly once before the first authorized query");
                var button = ProcessingStationScenario.button(mc, AWKWARD);
                require(button != null, "Reloaded recipe book lost the native Awkward Potion");
                var collection = button.getCollection();
                // 药水共用同一物品 ID。误合并其他药水与漏掉一条工作站路线都必须失败。
                // Potion item IDs alone cannot detect unrelated effects or a missing station route.
                var recipes = collection.getRecipes();
                require(recipes.size() == ROUTES.size() && recipes.stream().allMatch(r ->
                        ROUTES.containsValue(r.id()) && ItemStack.matches(target, r.value().getResultItem(collection.registryAccess()))),
                        "Unexpected Awkward Potion button routes: " + recipes);
                if (ClientRecipeStatusStore.reason(cutter) != CraftingResultCode.CREATED
                        || !InventoryClientSmoke.bookFrameCurrent()) return false;
                require(RecipeButtonTargetResolver.preferredRecipe(button).id().equals(cutter),
                        "The funded stonecutter recipe was not the button target");
                RecipeChoiceChecks.point(button.getX() + 8, button.getY() + 8);
                next(Phase.HOVER);
            }
            case HOVER -> {
                if (frames < 2) return false;
                var book = (RecipeBookComponentAccessor) RecipeBookProjection.component(mc.screen);
                var hovered = ((RecipeBookPageAccessor) book.craftable$getRecipeBookPage()).craftable$getHoveredButton();
                require(hovered != null && hovered == ProcessingStationScenario.button(mc, AWKWARD),
                        "Pointer missed the actual potion button");
                key(CraftableKeyMappings.CREATE_ONE.getKey().getValue(), GLFW.GLFW_MOD_SHIFT);
                overlay = (CraftingPlanOverlay) read(CraftingPlanOverlay.class, null, "current");
                require(CraftingPlanOverlay.active(), "Shift+C did not open potion details");
                RecipeChoiceChecks.point(1, 1);
                next(Phase.GRAPH);
            }
            case GRAPH -> {
                if (frames < 2 || read(CraftingPlanOverlay.class, overlay, "draft") == null) return false;
                // 从链图上的切石机进入。点到原料、成品或左上角环境栏都不能替代工作站命中。
                // Enter through the chain's stonecutter, away from the input, output and environment strip.
                var graph = graph();
                var root = graph.items().stream().filter(PlanGraphProjection.Cell::root).findFirst().orElseThrow();
                require(root.station == STONECUTTER && root.recipes.contains(cutter), "Funded route lost its stonecutter");
                int x = graph.x(root.stepId()) + PlanGraphRouting.Node.STATION / 2;
                int y = graph.y(root.stepId()) + PlanGraphRouting.Node.STATION / 2;
                require(graph.isMouseOver(x, y) && x < graph.x(root), "Stonecutter icon outside the chain or over the potion");
                click(x, y);
                require(overlay.choicePage().visible && overlay.choicePage().selected(cutter),
                        "Stonecutter click did not open the potion's selected recipe");
                next(Phase.CHOICES);
            }
            case CHOICES -> {
                var page = overlay.choicePage();
                if (page.cards().isEmpty() || !ClientBrowsePlanner.ready()) return false;
                var routes = page.cards().stream().collect(Collectors.toMap(RecipeChoiceCard::station, c -> c.candidate().recipe()));
                require(ROUTES.equals(routes) && page.cards().stream().allMatch(c -> ItemStack.matches(c.candidate().output(), target))
                                && page.badge().isEmpty() && page.selected(cutter) && page.pageCount() > 1
                                && page.stationNextBounds() != null && page.tabBounds(CRAFTING_2X2) != null
                                && page.tabBounds(BREWING_STAND) == null,
                        "Missing potion route, unexpected component, truncation or no tab overflow: " + routes);
                next(Phase.FIRST);
            }
            case FIRST -> {
                var page = overlay.choicePage();
                if (frames < 2 || Util.getMillis() < captureAfter || !ClientBrowsePlanner.ready()) return false;
                var selected = page.cards().stream().filter(c -> c.candidate().recipe().equals(cutter)).findFirst().orElseThrow();
                if (page.result(selected).chain() != CraftingResultCode.CREATED) return false;
                require(graphNeeds().stream().anyMatch(s -> s.is(Items.AMETHYST_SHARD)),
                        "Initial graph omitted the funded stonecutter input");
                shot(mc, "first");
                browse(overlay);
                next(Phase.LAST);
            }
            case LAST -> {
                if (frames < 2 || !ClientBrowsePlanner.ready()) return false;
                shot(mc, "last");
                var page = overlay.choicePage();
                press(page.tabBounds(BREWING_STAND));
                require(page.category() == BREWING_STAND && RecipeChoiceChecks.ids(page).equals(List.of(AWKWARD))
                                && page.selected(cutter) && page.nextBounds() == null,
                        "Station filter changed the pin or lost native brewing");
                press(page.cardBounds(0));
                require(page.selected(AWKWARD) && !page.selected(cutter), "Click did not select the real brewing route");
                next(Phase.BREW);
            }
            case BREW -> {
                var draft = (CraftingService.Draft) read(CraftingPlanOverlay.class, overlay, "draft");
                if (draft == null || frames < 3 || !ClientBrowsePlanner.ready()) return false;
                require(draft.view().nodes().stream().anyMatch(n -> n.path().equals("0") && n.recipes().contains(AWKWARD))
                                && overlay.choicePage().visible && overlay.choicePage().selected(AWKWARD),
                        "Chain did not switch to the selected brewing route: " + draft.view().code());
                next(Phase.BREW_FRAME);
            }
            case BREW_FRAME -> {
                if (frames < 2) return false;
                // 草稿变化不能证明旧链图已替换。检查已布局节点里的水瓶组件与下界疣，并排除旧材料。
                // A new draft alone cannot prove redraw. Check the laid-out water and wart cells and reject stale inputs.
                var needs = graphNeeds();
                var water = PotionContents.createItemStack(Items.POTION, Potions.WATER);
                require(graph().items().stream().anyMatch(c -> c.root() && c.station == BREWING_STAND && c.recipes.contains(AWKWARD))
                                && needs.stream().anyMatch(s -> ItemStack.matches(s, water))
                                && needs.stream().anyMatch(s -> s.is(Items.NETHER_WART))
                                && needs.stream().noneMatch(s -> s.is(Items.AMETHYST_SHARD)),
                        "Switching recipes left a stale station or incomplete graph inputs: " + needs);
                shot(mc, "brewing");
                key(GLFW.GLFW_KEY_ESCAPE, 0);
                key(GLFW.GLFW_KEY_ESCAPE, 0);
                mc.player.closeContainer();
                close(mc);
                next(Phase.RESTORED);
            }
            case RESTORED -> {
                if (mc.level.getRecipeManager().byKey(cutter).isPresent() || mc.player.getInventory().countItem(Items.AMETHYST_SHARD) > 0)
                    return false;
                require(ROUTES.values().stream().noneMatch(id -> mc.level.getRecipeManager().byKey(id).isPresent())
                                && mc.player.getInventory().countItem(Items.POTION) == 1 && FurnaceProgressOverlay.current() == null,
                        "Fixture recipes survived reload, or browsing changed the inventory or started a job");
                Craftable.LOGGER.warn("STATION_TABS PASS routes={} native={} packRestored=true", ROUTES.keySet(), AWKWARD);
                return true;
            }
        }
        return false;
    }

    private PlanGraphWidget graph() throws ReflectiveOperationException {
        return (PlanGraphWidget) read(CraftingPlanOverlay.class, overlay, "graph");
    }

    private List<ItemStack> graphNeeds() throws ReflectiveOperationException {
        return graph().items().stream().flatMap(c -> c.needs.stream()).toList();
    }

    // 同一帧走真实滚轮与按键。此时不能有新的探测回复掩盖一次意外的重算。
    // Dispatch both gestures in one frame so an asynchronous preview cannot hide an unintended replan.
    private static void browse(CraftingPlanOverlay overlay) throws ReflectiveOperationException {
        var page = overlay.choicePage();
        var previous = read(CraftingPlanOverlay.class, overlay, "draft");
        var all = page.tabBounds(null);
        int index = page.pageIndex();
        int step = index + 1 < page.pageCount() ? 1 : -1;
        var viewport = page.viewport();
        scroll(viewport.left() + 8, viewport.top() + 8, -step);
        require(page.pageIndex() == index + step && page.tabBounds(CRAFTING_2X2) != null,
                "Recipe wheel moved station tabs or did not turn the page");
        scroll(all.left() + 8, all.top() + 8, -1);
        require(page.tabBounds(CRAFTING_2X2) == null && page.tabBounds(CRAFTING_3X3) != null,
                "Station wheel did not advance by one tab");
        for (int i = 0; i < ROUTES.size() && page.tabBounds(BREWING_STAND) == null; i++) press(page.stationNextBounds());
        require(page.tabBounds(BREWING_STAND) != null && all.equals(page.tabBounds(null))
                        && page.pageIndex() == index + step && page.category() == null && page.selected(ROUTES.get(STONECUTTER))
                        && previous != null && previous == read(CraftingPlanOverlay.class, overlay, "draft"),
                "Station scrolling changed the recipe, page, selection or preview");
    }

    private static void shot(Minecraft mc, String name) {
        Screenshot.grab(mc.gameDirectory, "inventory-smoke-station-tabs-" + name + ".png", mc.getMainRenderTarget(), ignored -> {});
    }

    // 直接从测试目录读取，避免复制到存档或打入正式模组。只有这个集成服的重载能发现它。
    // Read straight from tests, outside the save and production jar. Only this integrated server can discover it.
    private void load(Minecraft mc) {
        var directory = mc.gameDirectory.toPath().resolve("../../tests/datapacks").resolve(PACK).toAbsolutePath().normalize();
        var server = mc.getSingleplayerServer();
        var id = mc.player.getUUID();
        server.submit(() -> {
            var repo = server.getPackRepository();
            pack = Pack.readMetaAndCreate(new PackLocationInfo(PACK, Component.literal(PACK), PackSource.WORLD, Optional.empty()),
                    new PathPackResources.PathResourcesSupplier(directory), PackType.SERVER_DATA,
                    new PackSelectionConfig(false, Pack.Position.TOP, false));
            require(pack != null && !repo.isAvailable(PACK), "Cannot load unique station pack from " + directory);
            previous = List.copyOf(repo.getSelectedIds());
            repo.addPackFinder(consumer -> { if (pack != null) consumer.accept(pack); });
            repo.reload();
            var ids = new ArrayList<>(previous);
            ids.add(PACK);
            server.reloadResources(ids).join();
            var player = server.getPlayerList().getPlayer(id);
            require(player.getInventory().getItem(8).isEmpty(), "Reserved test slot occupied");
            player.getInventory().setItem(8, new ItemStack(Items.AMETHYST_SHARD));
            player.containerMenu.broadcastChanges();
        }).join();
    }

    void close(Minecraft mc) {
        if (savedScale < 0) return;
        mc.options.guiScale().set(savedScale);
        mc.resizeDisplay();
        savedScale = -1;
        var server = mc.getSingleplayerServer();
        var id = mc.player.getUUID();
        server.submit(() -> {
            if (previous == null) return;
            var repo = server.getPackRepository();
            pack = null;
            repo.reload();
            server.reloadResources(previous).join();
            require(!repo.isAvailable(PACK) && List.copyOf(repo.getSelectedIds()).equals(previous),
                    "Station fixture changed the original server pack selection");
            var player = server.getPlayerList().getPlayer(id);
            var stack = player.getInventory().getItem(8);
            require(ItemStack.matches(stack, new ItemStack(Items.AMETHYST_SHARD)),
                    "Shift+C or selection consumed the stonecutter input");
            player.getInventory().setItem(8, ItemStack.EMPTY);
            player.containerMenu.broadcastChanges();
        }).join();
    }
}
