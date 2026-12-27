package org.craftablemc.craftable.client;

import static org.craftablemc.craftable.api.CraftingResultCode.CREATED;
import static org.craftablemc.craftable.api.CraftingResultCode.MISSING_FUEL;
import static org.craftablemc.craftable.client.GraphStationScenario.count;
import static org.craftablemc.craftable.client.PlanningClientFixture.*;
import static org.craftablemc.craftable.client.RecipeChoiceChecks.ids;
import static org.craftablemc.craftable.client.RecipeChoiceChecks.point;
import static org.craftablemc.craftable.client.RecipeChoiceChecks.press;
import static org.lwjgl.glfw.GLFW.*;

import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import org.craftablemc.craftable.Craftable;
import org.craftablemc.craftable.client.recipebook.ClientBrowsePlanner;
import org.craftablemc.craftable.client.recipebook.RecipeBookProjection;
import org.craftablemc.craftable.execution.CraftingService;
import org.craftablemc.craftable.planner.CraftRequest;
import org.craftablemc.craftable.planner.PlanView;
import org.craftablemc.craftable.workstation.WorkstationCapability;

/** 同一扇背包内从无燃料走到手选并实扣，替代燃料始终留在旁边，防止回退到自动时测试仍绿。
 * Edit a live draft from a missing fuel to a real debit. Leave another fuel available to expose silent fallback. */
final class FuelChoiceScenario {
    private enum Phase { SETUP, OPEN, FLAME, NO_STOCK, SHORTAGE, STOCKED, HOVER, HOT, PICK_PLANKS, FILTERED,
        PLANKS, PLANK_MAX, REOPEN_FILTER, REMOVED, RESTORED, CANCEL_OTHER, AUTO, MANUAL, CONFIRM, DELIVERY }
    private static final BlockPos FURNACE = new BlockPos(3, -60, 1);
    private static final ResourceLocation SMELT = ResourceLocation.withDefaultNamespace("iron_ingot_from_smelting_raw_iron");

    private Phase phase = Phase.SETUP;
    private int frames;
    private long previousScope = -1;
    private PlanView shown;

    void rendered() { frames++; }
    String waitingFor() {
        return phase + " frames=" + frames + " scope=" + ClientBrowsePlanner.scopeVersion()
                + " previous=" + previousScope + " ready=" + ClientBrowsePlanner.ready()
                + " displayed=" + (shown == null ? "none" : shown.code() + " " + shown.consumed());
    }
    private void next(Phase value) { phase = value; frames = 0; }

    boolean tick(Minecraft mc) throws Exception {
        if (phase == Phase.SETUP) {
            mc.player.closeContainer();
            var owner = mc.player.getUUID();
            mc.getSingleplayerServer().submit(() -> {
                var player = mc.getSingleplayerServer().getPlayerList().getPlayer(owner);
                player.serverLevel().setBlockAndUpdate(FURNACE, Blocks.FURNACE.defaultBlockState());
                player.getInventory().clearContent();
                player.getInventory().setItem(0, new ItemStack(Items.RAW_IRON, 2));
                player.containerMenu.broadcastChanges();
            }).join();
            next(Phase.OPEN);
            return false;
        }
        var inventory = mc.player.getInventory();
        if (phase == Phase.OPEN) {
            if (inventory.countItem(Items.RAW_IRON) != 2 || mc.player.containerMenu != mc.player.inventoryMenu) return false;
            mc.setScreen(new InventoryScreen(mc.player));
            var book = RecipeBookProjection.component(mc.screen);
            if (!book.isVisible()) book.toggleVisibility();
            point(1, 1);
            CraftingPlanOverlay.open(mc.screen, SMELT, false);
            next(Phase.FLAME);
            return false;
        }
        if (phase == Phase.DELIVERY) {
            if (inventory.countItem(Items.IRON_INGOT) == 0) return false;
            require(inventory.countItem(Items.IRON_INGOT) == 1 && inventory.countItem(Items.RAW_IRON) == 1
                            && inventory.countItem(Items.COAL) == 0 && inventory.countItem(Items.OAK_PLANKS) == 1,
                    "Confirmation replaced pinned coal with the cheaper plank or charged twice");
            if (CraftingPlanOverlay.active()) key(GLFW_KEY_ESCAPE, 0);
            mc.getSingleplayerServer().submit(() -> mc.getSingleplayerServer().overworld()
                    .setBlockAndUpdate(FURNACE, Blocks.AIR.defaultBlockState())).join();
            Craftable.LOGGER.warn("FUEL_CHOICE PASS flame, shortcut, slot, stock filter, lease loss, shortage, resupply, cancel, auto, selected coal paid");
            return true;
        }

        require(CraftingPlanOverlay.active() && inventory.countItem(Items.RAW_IRON) == 2
                        && inventory.countItem(Items.IRON_INGOT) == 0 && FurnaceProgressOverlay.current() == null,
                "Selecting fuel closed details, started an order or spent ingredients at " + phase);
        var overlay = overlay();
        if (!ClientBrowsePlanner.ready() || ClientBrowsePlanner.scopeVersion() == previousScope
                || !field(overlay, "resourceScope").equals(ClientBrowsePlanner.scopeVersion()) || draft() == null) return false;
        var view = draft().view();
        if (shown != view) { shown = view; frames = 0; return false; }
        if (frames < 2) return false;
        var page = overlay.choicePage();
        var graph = (PlanGraphWidget) field(overlay, "graph");
        var create = (Button) field(overlay, "create");
        var request = (CraftRequest) field(overlay, "intent");
        require(SMELT.equals(request.recipe()) && !(page.visible && create.active), "Wrong recipe or armed submission at " + phase);
        switch (phase) {
            case FLAME -> {
                require(view.code() == MISSING_FUEL, "An empty furnace inventory should need fuel");
                var flame = graph.items().stream().filter(PlanGraphProjection.Cell::fuelPlaceholder).findFirst().orElseThrow();
                click(graph.x(flame) + 13, graph.y(flame) + 13);
                next(Phase.NO_STOCK);
            }
            case NO_STOCK -> {
                var picker = page.fuelPicker();
                require(picker != null && !picker.stockedOnly() && picker.nextBounds() != null,
                        "Flame failed to open an unfiltered, pageable fuel list");
                key(GLFW_KEY_PAGE_DOWN, 0);
                require(picker.bounds(Items.COAL) == null, "Page Down did not move past the first fuels");
                // 翻页后过滤到仅剩「自动」，必须能用键盘恢复完整列表，旧页号不能变成空白页。
                // Filter a later page down to Auto alone, then recover the full list from the keyboard.
                key(GLFW_KEY_TAB, 0);
                key(GLFW_KEY_SPACE, 0);
                require(picker.stockedOnly() && picker.bounds(null) != null && picker.bounds(Items.COAL) == null
                                && picker.nextBounds() == null && !page.currentOnly() && page.fuelPicker() == picker
                                && request.equals(field(overlay, "intent")),
                        "Empty stock filter lost Auto, changed the method, or affected the environment filter");
                key(GLFW_KEY_SPACE, 0);
                require(!picker.stockedOnly() && picker.nextBounds() != null && picker.bounds(Items.COAL) != null,
                        "Removing the fuel filter did not recover the first page");
                key(GLFW_KEY_PAGE_DOWN, 0);
                key(GLFW_KEY_PAGE_UP, 0);
                // 煤炭并不在库存里，也必须可以主动选它。 / Absent coal must remain selectable.
                press(picker.bounds(Items.COAL));
                next(Phase.SHORTAGE);
            }
            case SHORTAGE -> {
                checkShortage(request, view, Items.COAL);
                key(GLFW_KEY_ESCAPE, 0);
                require(!page.visible && CraftingPlanOverlay.active(), "Leaving the recipe list closed details");
                restock(mc, true);
                next(Phase.STOCKED);
            }
            case STOCKED -> {
                if (!maximumReady(overlay, 2)) return false;
                checkFuel(request, view, Items.COAL);
                var coal = graph.items().stream().filter(c -> c.icon().is(Items.COAL)).findFirst().orElseThrow();
                overlay.graphModifiers(() -> true, () -> false);
                try { RecipeChoiceChecks.scroll(graph.x(coal) + 13, graph.y(coal) + 13, 1); }
                finally { overlay.graphModifiers(net.minecraft.client.gui.screens.Screen::hasControlDown,
                        () -> mc.isWindowActive() && net.minecraft.client.gui.screens.Screen.hasAltDown()); }
                require(graph.scale() == 1.25, "Could not zoom the live fuel branch");
                point(graph.x(coal) + 16, graph.y(coal) + 16);
                next(Phase.HOVER);
            }
            case HOVER -> {
                var shortcut = graph.fuelShortcut();
                require(shortcut != null, "Hovering the coal branch did not expose its shortcut");
                point(shortcut.left() + shortcut.width() / 2.0, shortcut.top() + shortcut.height() / 2.0);
                next(Phase.HOT);
            }
            case HOT -> {
                require(graph.fuelShortcut() != null, "Shortcut disappeared on the way to its own hitbox");
                capture(mc, "shortcut");
                press(graph.fuelShortcut());
                next(Phase.PICK_PLANKS);
            }
            case PICK_PLANKS -> {
                var picker = page.fuelPicker();
                require(picker != null && picker.bounds(Items.COAL) != null && picker.bounds(Items.OAK_PLANKS) != null,
                        "Stocked fuels not on the first page after the shortcut");
                capture(mc, "picker");
                press(page.filterBounds());
                require(picker.stockedOnly() && !page.currentOnly() && picker.bounds(Items.STICK) == null
                                && picker.bounds(Items.OAK_PLANKS) != null && picker.bounds(Items.COAL) != null
                                && picker.nextBounds() == null && request.equals(field(overlay, "intent")),
                        "Stock filter replaced a live fuel choice or admitted an absent fuel");
                var filter = page.filterBounds();
                point(filter.left() + 5, filter.top() + 5);
                next(Phase.FILTERED);
            }
            case FILTERED -> {
                var picker = page.fuelPicker();
                capture(mc, "filtered");
                press(picker.bounds(Items.OAK_PLANKS));
                next(Phase.PLANKS);
            }
            case PLANKS -> {
                checkFuel(request, view, Items.OAK_PLANKS);
                require(page.visible && page.fuelPicker() == null, "Picking a fuel did not return to the recipe list");
                require(pattern(page).selectedFuel() == Items.OAK_PLANKS, "The selected fuel still rotates through examples");
                capture(mc, "planks");
                key(GLFW_KEY_ESCAPE, 0);
                next(Phase.PLANK_MAX);
            }
            case PLANK_MAX -> {
                // 燃料是唯一变化，沿用煤炭的 MAX 或混烧都将错误地允许两批。
                // Only the fuel changed. Reusing the coal MAX or burning both would wrongly allow two batches.
                if (!maximumReady(overlay, 1)) return false;
                checkFuel(request, view, Items.OAK_PLANKS);
                clickNode(Items.IRON_INGOT);
                next(Phase.REOPEN_FILTER);
            }
            case REOPEN_FILTER -> {
                press(fuelSlot(page, SMELT));
                var picker = page.fuelPicker();
                require(picker != null && picker.stockedOnly() && !page.currentOnly() && picker.nextBounds() == null,
                        "Reopening the fuel picker lost its independent filter");
                restock(mc, false);
                // 强制刷新后立即取旁白，不能等续租成功以后才检查「库存未知」。
                // Observe narration before renewal so stale quantities cannot pass as known stock.
                require(picker.narration().contains(CraftingPlanOverlay.text("fuel_pending"))
                                && picker.nextBounds() != null && picker.bounds(Items.STICK) != null,
                        "Invalid lease hid possible fuels or reported a stale amount");
                next(Phase.REMOVED);
            }
            case REMOVED -> {
                require(inventory.countItem(Items.COAL) == 1 && inventory.countItem(Items.OAK_PLANKS) == 0,
                        "Alternative coal must be present during the refusal");
                checkShortage(request, view, Items.OAK_PLANKS);
                require(pattern(page).selectedFuel() == Items.OAK_PLANKS, "Stock removal cleared the displayed fuel");
                checkFilteredPin(page, 0);
                capture(mc, "shortage");
                restock(mc, true);
                next(Phase.RESTORED);
            }
            case RESTORED -> {
                checkFuel(request, view, Items.OAK_PLANKS);
                checkFilteredPin(page, 1);
                key(GLFW_KEY_ESCAPE, 0);
                var ore = page.cards().stream().filter(c -> c.station() == WorkstationCapability.FURNACE
                        && c.pattern().input(0, 0, 0).is(Items.IRON_ORE)).findFirst().orElseThrow();
                press(fuelSlot(page, ore.candidate().recipe()));
                next(Phase.CANCEL_OTHER);
            }
            case CANCEL_OTHER -> {
                checkFuel(request, view, Items.OAK_PLANKS);
                require(page.fuelPicker() != null && !SMELT.equals(page.fuelPicker().recipe()),
                        "Clicking another recipe's fuel selected the row or opened the wrong picker");
                capture(mc, "other");
                press(page.filterBounds());
                require(!page.fuelPicker().stockedOnly() && page.fuelPicker().nextBounds() != null,
                        "Filtering a different recipe did not preserve independent browsing");
                key(GLFW_KEY_ESCAPE, 0);
                require(page.visible && page.fuelPicker() == null && request.equals(field(overlay, "intent")),
                        "Cancel promoted an unselected method or changed its input");
                press(fuelSlot(page, SMELT));
                require(page.fuelPicker() != null, "Selected route's fuel slot acted like a recipe click");
                key(GLFW_KEY_ESCAPE, 0);
                key(GLFW_KEY_F, 0);
                require(page.fuelPicker() != null && SMELT.equals(page.fuelPicker().recipe()),
                        "The keyboard shortcut lost its recipe focus");
                press(page.fuelPicker().bounds(null));
                next(Phase.AUTO);
            }
            case AUTO -> {
                require(request.fuel("0", SMELT) == null && pattern(page).selectedFuel() == null && view.code() == CREATED,
                        "Auto did not lift its own input constraint");
                press(fuelSlot(page, SMELT));
                press(page.fuelPicker().bounds(Items.COAL));
                next(Phase.MANUAL);
            }
            case MANUAL -> {
                checkFuel(request, view, Items.COAL);
                require(inventory.countItem(Items.COAL) == 1 && inventory.countItem(Items.OAK_PLANKS) == 1,
                        "Editing or browsing spent fuel before confirmation");
                key(GLFW_KEY_ESCAPE, 0);
                require(!page.visible && CraftingPlanOverlay.active(), "Esc did not return to the graph");
                next(Phase.CONFIRM);
            }
            case CONFIRM -> {
                // 退出做法列表会撤销候选探测，必须等真实选择重新拿到可审阅的草稿。
                // Closing the picker retires the candidate probe. The user's selection needs its own review draft.
                checkFuel(request, view, Items.COAL);
                if (!maximumReady(overlay, 2)) return false;
                require(create.active, "Confirmed route did not become actionable after closing the popup");
                press(create.getRectangle());
                next(Phase.DELIVERY);
            }
            default -> throw new AssertionError(phase);
        }
        return false;
    }

    private static void checkFilteredPin(RecipeChoicePage page, int planks) {
        var picker = page.fuelPicker();
        require(picker != null && picker.stockedOnly() && picker.nextBounds() == null && picker.bounds(null) != null
                        && picker.bounds(Items.OAK_PLANKS) != null && picker.bounds(Items.COAL) != null
                        && picker.bounds(Items.STICK) == null
                        && picker.narration().contains(CraftingPlanOverlay.text("fuel_stock", planks))
                        && picker.narration().contains(CraftingPlanOverlay.text("fuel_current")),
                "Refresh lost the selected plank, focus or actual stock count: " + planks);
    }

    private static boolean maximumReady(CraftingPlanOverlay overlay, int expected) throws Exception {
        var maximum = (CraftingService.Maximum) field(overlay, "maximum");
        if (maximum == null || maximum.pending()) return false;
        require(maximum.proven() && maximum.lowerBound() == expected, "Expected pinned MAX " + expected + ", got " + maximum);
        return true;
    }

    private static RecipeCardPattern pattern(RecipeChoicePage page) {
        return page.cards().stream().filter(card -> card.candidate().recipe().equals(SMELT)).findFirst().orElseThrow().pattern();
    }

    private static ScreenRectangle fuelSlot(RecipeChoicePage page, ResourceLocation recipe) {
        int index = ids(page).indexOf(recipe);
        require(index >= 0, "Missing recipe " + recipe);
        RecipeChoiceChecks.reveal(page, index);
        return page.fuelBounds(index);
    }

    private static void checkFuel(CraftRequest intent, PlanView view, Item fuel) {
        require(BuiltInRegistries.ITEM.getKey(fuel).equals(intent.fuel("0", SMELT)) && view.code() == CREATED
                        && view.consumed().size() == 2 && count(view.consumed(), Items.RAW_IRON) == 1 && count(view.consumed(), fuel) == 1,
                "Expected only raw iron and selected " + fuel + ", got " + intent + " " + view.code() + " " + view.consumed());
    }

    private static void checkShortage(CraftRequest intent, PlanView view, Item fuel) throws Exception {
        var root = view.nodes().stream().filter(n -> n.path().equals("0")).findFirst().orElseThrow();
        require(BuiltInRegistries.ITEM.getKey(fuel).equals(intent.fuel("0", SMELT)) && view.code() == MISSING_FUEL
                        && view.consumed().isEmpty() && view.operations().isEmpty() && root.fuel() != null
                        && ItemStack.matches(root.fuel().shortage(), new ItemStack(fuel)),
                "Unavailable fuel was replaced or lost its shortfall: " + intent + " " + view);
        var missing = CraftingPlanOverlay.text("missing", 1, new ItemStack(fuel).getHoverName()).getString();
        var graph = (PlanGraphWidget) field(overlay(), "graph");
        var placeholders = graph.items().stream().filter(PlanGraphProjection.Cell::fuelPlaceholder).toList();
        require(placeholders.size() == 1 && placeholders.getFirst().explanation
                        && ItemStack.matches(placeholders.getFirst().icon(), new ItemStack(fuel)),
                "The graph lost the missing fuel or showed it as supplied: " + fuel);
        require(((java.util.List<?>) field(overlay(), "rows")).stream().map(Component.class::cast)
                        .filter(line -> missing.equals(line.getString())).count() == 1,
                "The displayed bill did not identify a single missing " + fuel);
    }

    private void restock(Minecraft mc, boolean planks) {
        previousScope = ClientBrowsePlanner.scopeVersion();
        boolean addCoal = phase == Phase.SHORTAGE;
        var owner = mc.player.getUUID();
        mc.getSingleplayerServer().submit(() -> {
            var player = mc.getSingleplayerServer().getPlayerList().getPlayer(owner);
            if (addCoal) player.getInventory().setItem(1, new ItemStack(Items.COAL));
            else require(player.getInventory().countItem(Items.COAL) == 1, "Selection spent the spare coal");
            player.getInventory().setItem(2, planks ? new ItemStack(Items.OAK_PLANKS) : ItemStack.EMPTY);
            player.containerMenu.broadcastChanges();
        }).join();
        ClientBrowsePlanner.requestRefresh();
    }

    private static void capture(Minecraft mc, String name) {
        Screenshot.grab(mc.gameDirectory, "inventory-smoke-fuel-" + name + ".png", mc.getMainRenderTarget(), ignored -> {});
    }
}
