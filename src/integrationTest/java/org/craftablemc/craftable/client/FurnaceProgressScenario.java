package org.craftablemc.craftable.client;

import static org.craftablemc.craftable.client.RecipeChoiceChecks.read;

import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.ChannelPromise;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.CraftingScreen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.client.gui.screens.recipebook.OverlayRecipeComponent;
import net.minecraft.client.gui.screens.recipebook.RecipeButton;
import net.minecraft.client.gui.screens.recipebook.RecipeBookPage;
import net.minecraft.client.gui.screens.recipebook.RecipeCollection;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket;
import net.minecraft.network.protocol.game.ClientboundUpdateRecipesPacket;
import net.minecraft.network.protocol.game.ServerboundPlaceRecipePacket;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.inventory.RecipeBookType;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CampfireBlock;
import net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.neoforged.neoforge.common.ModConfigSpec;
import net.neoforged.neoforge.client.event.ScreenEvent;
import net.neoforged.neoforge.common.NeoForge;
import org.craftablemc.craftable.Craftable;
import org.craftablemc.craftable.client.menu.AmbientInventoryScreen;
import org.craftablemc.craftable.client.mixin.RecipeBookComponentAccessor;
import org.craftablemc.craftable.client.mixin.RecipeBookPageAccessor;
import org.craftablemc.craftable.client.recipebook.ClientBrowsePlanner;
import org.craftablemc.craftable.client.recipebook.ClientBrowsePlanner.StationStatus;
import org.craftablemc.craftable.client.recipebook.ClientRecipeStatusStore;
import org.craftablemc.craftable.client.recipebook.RecipeBookBrowser;
import org.craftablemc.craftable.client.recipebook.RecipeBookProjection;
import org.craftablemc.craftable.client.recipebook.RecipeBookInputHandler;
import org.craftablemc.craftable.client.recipebook.RecipeButtonTargetResolver;
import org.craftablemc.craftable.api.CraftingResultCode;
import org.craftablemc.craftable.api.CraftingStatus;
import org.craftablemc.craftable.config.ConfigSettings;
import org.craftablemc.craftable.config.CraftableServerConfig;
import org.craftablemc.craftable.execution.CraftingService;
import org.craftablemc.craftable.network.CraftingDetailPayloads;
import org.craftablemc.craftable.network.CreateRecipeRequestPayload;
import org.craftablemc.craftable.network.FurnaceProgressPayload;
import org.craftablemc.craftable.planner.CraftRequest;
import org.craftablemc.craftable.planner.PlanView;
import org.craftablemc.craftable.workstation.WorkstationCapability;
import org.lwjgl.glfw.GLFW;

/** 真实网络入队和炉 tick/自动交付；三种菜单只观察同一服务端进度，不制造任务、进度或预算。
 * Real network submission, furnace ticks and automatic delivery; three menus observe one authoritative order without manufacturing work, progress or budgets. */
final class FurnaceProgressScenario {
    private enum Phase { SETUP, OPEN, BROWSE_ROOT, FILTER_ROOT, UNFILTERED_CLICK, LEFT_CLICK, ROOT_HOVER, ROOT_CHOICES,
        PROBE_CHOICES, FIRST_CHOICES, OFFSCREEN, NUGGET_HINT, EMPTY_SLOT, LAST_CHOICES, COVERED_ROOT, COVERED_SLOT,
        COMPACT_RECOVERY, COMPACT_CHOICES, FILTER_CHOICES, FURNACE_CHOICES,
        KEYBOARD_HINT, FUEL_HINT, COMPRESSED_CHOICES, MIXED_DIAGRAMS, BYPRODUCT_HINT, NO_FUEL, MISSING_HINT, OCCUPIED, AVAILABLE_AGAIN, ADD_STATIONS,
        REOPEN_CHOICES, REMOVE_STATIONS, BACK_TO_GRAPH, STONE_ROOT, STONE_CHOICES, STONE_TAB, STONE_REFRESH, STONE_SUPPLIED,
        STONE_WITHOUT_FUEL, STONE_EMPTY,
        RELOAD_ROOT, RELOAD_CHOICES, CHANGE_ORE, RELOADED,
        REQUEST, RUNNING, CLOSED, REOPEN, AMBIENT, WORKTABLE, DELIVERY, CAMPFIRE_OPEN, CAMPFIRE_BROWSE, CAMPFIRE_DELIVERY,
        BLOCK_FRAME, BLOCK_GHOST, DONE }
    private static final BlockPos TABLE = new BlockPos(2, -60, 0), CHEST = new BlockPos(1, -60, 1), FURNACE = new BlockPos(3, -60, 1);
    private static final BlockPos BLAST_FURNACE = FURNACE.east(), SMOKER = FURNACE.south(), CAMPFIRE = FURNACE.east().south();
    private static final ResourceLocation BLOCK = ResourceLocation.withDefaultNamespace("iron_ingot_from_iron_block");
    private static final ResourceLocation SMELT = ResourceLocation.withDefaultNamespace("iron_ingot_from_smelting_raw_iron");
    private static final ResourceLocation BLAST = ResourceLocation.withDefaultNamespace("iron_ingot_from_blasting_raw_iron");
    private static final ResourceLocation COOK_AT_CAMPFIRE = ResourceLocation.withDefaultNamespace("cooked_beef_from_campfire_cooking");
    private Phase phase = Phase.SETUP;
    private ClickPackets clickPackets;

    // 旁路记录发出的包，保留原版装填和模组制作请求的区别。
    // Observe actual outbound packets without changing placement, preview or execution.
    private static final class ClickPackets extends ChannelOutboundHandlerAdapter {
        volatile int executions, placements;
        volatile ResourceLocation placed;

        @Override public void write(ChannelHandlerContext ctx, Object packet, ChannelPromise promise) throws Exception {
            if (packet instanceof ServerboundPlaceRecipePacket place) {
                placed = place.getRecipe();
                placements++;
            } else if (packet instanceof ServerboundCustomPayloadPacket custom
                    && (custom.payload() instanceof CreateRecipeRequestPayload
                        || custom.payload() instanceof CraftingDetailPayloads.ConfirmRequest)) executions++;
            super.write(ctx, packet, promise);
        }
    }

    private void watchClick(Minecraft mc) {
        clickPackets = new ClickPackets();
        mc.getConnection().getConnection().channel().pipeline().addBefore("packet_handler", "iron_click", clickPackets);
    }

    private void stopWatching(Minecraft mc) {
        if (clickPackets == null) return;
        if (mc.getConnection() != null) mc.getConnection().getConnection().channel().pipeline().remove(clickPackets);
        clickPackets = null;
    }

    private int age, frames, closedElapsed, renderedWorkstations;
    private Screen renderedScreen;
    private boolean queueObserved, deliveryObserved;
    private int savedScale = -1;
    private long fuelScope, stoneScope;
    private PlanView stoneFrame;
    private ResourceLocation stoneRecipe, oreRecipe;
    private CraftRequest originalRequest;
    private List<ResourceLocation> ironRoutes;
    private int probeCount, anchorPage, draggedX;
    private ScreenRectangle anchorBounds, lastSlot, originalWindow;
    private Object recipeGeneration;
    private RecipeChoiceCard anchor;
    private ModConfigSpec.ConfigValue<Boolean> compression;
    private Boolean originalCompression;

    void rendered() {
        var screen = Minecraft.getInstance().screen;
        if (renderedScreen != screen) { renderedScreen = screen; frames = 0; }
        frames++;
        renderedWorkstations = CraftingPlanOverlay.active() ? ClientBrowsePlanner.availableWorkstations() : 0;
    }

    @SuppressWarnings("unchecked")
    boolean tick(Minecraft mc) throws ReflectiveOperationException {
        age++;
        var progress = FurnaceProgressOverlay.current();
        switch (phase) {
            case SETUP -> {
                mc.player.closeContainer();
                compression = (ModConfigSpec.ConfigValue<Boolean>) ConfigSettings.values(CraftableServerConfig.SPEC).stream()
                        .filter(value -> value.getPath().getLast().equals("timeCompression")).findFirst().orElseThrow();
                var id = mc.player.getUUID();
                mc.getSingleplayerServer().submit(() -> {
                    originalCompression = compression.getRaw();
                    compression.set(false);
                    var player = mc.getSingleplayerServer().getPlayerList().getPlayer(id);
                    var level = player.serverLevel();
                    level.setBlockAndUpdate(TABLE, Blocks.AIR.defaultBlockState());
                    level.setBlockAndUpdate(FURNACE, Blocks.FURNACE.defaultBlockState());
                    level.setBlockAndUpdate(FURNACE.above(), Blocks.AIR.defaultBlockState());
                    ((ChestBlockEntity) level.getBlockEntity(CHEST)).clearContent();
                    player.getInventory().clearContent();
                    player.getInventory().setItem(0, new ItemStack(Items.RAW_IRON));
                    player.getInventory().setItem(1, new ItemStack(Items.COAL));
                    player.containerMenu.broadcastChanges();
                }).join();
                next(Phase.OPEN);
            }
            case OPEN -> {
                if (age < 5 || mc.player.containerMenu != mc.player.inventoryMenu
                        || mc.player.getInventory().countItem(Items.RAW_IRON) != 1) return false;
                savedScale = mc.options.guiScale().get();
                mc.options.guiScale().set(3);
                mc.resizeDisplay();
                mc.setScreen(new InventoryScreen(mc.player));
                var book = RecipeBookProjection.component(mc.screen);
                if (!book.isVisible()) book.toggleVisibility();
                mc.player.getRecipeBook().setFiltering(RecipeBookType.CRAFTING, false);
                ((RecipeBookComponentAccessor) book).craftable$getSearchBox().setValue(Items.IRON_INGOT.getDescription().getString());
                book.recipesUpdated();
                next(Phase.BROWSE_ROOT);
            }
            case BROWSE_ROOT -> {
                if (frames < 2 || !ClientBrowsePlanner.ready()
                        || ClientRecipeStatusStore.reason(SMELT) != CraftingResultCode.CREATED) return false;
                require(mc.screen instanceof InventoryScreen && mc.player.containerMenu == mc.player.inventoryMenu,
                        "Furnace-only recipe book replaced the vanilla 2x2 menu");
                var button = routeButton(mc, SMELT);
                require(button != null, "Supported furnace root was absent with raw iron and fuel");
                if (!InventoryClientSmoke.bookFrameCurrent()) {
                    Craftable.LOGGER.info("FURNACE_BOOK before draw target={} verdict={} revision={}",
                            button.getRecipe().id(), ClientRecipeStatusStore.reason(SMELT), ClientRecipeStatusStore.presentationRevision());
                    return false;
                }
                Craftable.LOGGER.info("FURNACE_BOOK after draw target={} verdict={} revision={}",
                        button.getRecipe().id(), ClientRecipeStatusStore.reason(SMELT), ClientRecipeStatusStore.presentationRevision());
                require(RecipeButtonTargetResolver.status(button) == CraftingStatus.CRAFTABLE,
                        "Supported furnace root was blocked with raw iron and fuel");
                var book = RecipeBookProjection.component(mc.screen);
                var collection = button.getCollection();
                // 同一产物跨类型只占一个按钮，刷新后也保留路线和按钮位置。
                // A single output across recipe types keeps one button and all routes across refreshes.
                verifyOutputGroup(book, collection, Items.IRON_INGOT, RecipeType.CRAFTING, RecipeType.SMELTING, RecipeType.BLASTING);
                book.recipesUpdated();
                var refreshed = routeButton(mc, SMELT);
                require(refreshed != null && refreshed.getCollection() == collection,
                        "Merged result did not retain its identity on refresh");
                require(RecipeButtonTargetResolver.preferredRecipe(button).id().equals(SMELT),
                        "Furnace root input chose an unfunded same-output route");
                shot(mc, "recipe-root");
                // 使用原版筛选按钮的真实坐标，保留其同步、选择及布局语义。
                // Click the vanilla filter's real position, retaining its synchronization, selection and layout behavior.
                var search = ((RecipeBookComponentAccessor) book).craftable$getSearchBox();
                require(book.mouseClicked(search.getX() + 90, search.getY() + 2, 0), "Vanilla craftable filter click was not routed");
                require(mc.player.getRecipeBook().isFiltering(mc.player.inventoryMenu), "Vanilla craftable filter did not toggle");
                next(Phase.FILTER_ROOT);
            }
            case FILTER_ROOT -> {
                if (frames < 2) return false;
                var button = routeButton(mc, SMELT);
                require(button != null && button.getCollection().hasCraftable(), "Craftable-only filter removed the furnace root");
                require(button.isOnlyOption() && SMELT.equals(button.getRecipe().id()), "Filtered iron should show only raw iron smelting");
                shot(mc, "recipe-filtered");
                var book = RecipeBookProjection.component(mc.screen);
                var search = ((RecipeBookComponentAccessor) book).craftable$getSearchBox();
                require(book.mouseClicked(search.getX() + 90, search.getY() + 2, 0), "Could not restore all-recipes filter");
                require(!mc.player.getRecipeBook().isFiltering(mc.player.inventoryMenu), "All-recipes view did not restore");
                next(Phase.UNFILTERED_CLICK);
            }
            case UNFILTERED_CLICK -> {
                if (frames < 2) return false;
                var button = routeButton(mc, SMELT);
                require(button != null && button.getRecipe() != null, "Merged iron ingot button disappeared");
                // 锁定真实画出的铁块帧后直接点击，避免切回熔炼帧掩盖左键和快捷键的分歧。
                // Click the rendered block frame directly. Switching back to smelting would mask a mismatch with C.
                if (ClientRecipeStatusStore.reason(SMELT) != CraftingResultCode.CREATED) return false;
                var rotation = (RecipeBookBrowser.Rotation) button;
                var frame = rotation.craftable$frame();
                if (frame == null) return false;
                require(!button.isOnlyOption() && frame.recipe().id().equals(SMELT)
                        && frame.output().getCount() == 1, "Iron rotation switched the shortcut or its yield");
                if (!frame.displayed().id().equals(BLOCK)) {
                    rotation.craftable$show(BLOCK);
                    return false;
                }
                require(button.getRecipe().id().equals(BLOCK)
                                && button.getRecipe().value().getResultItem(mc.level.registryAccess()).getCount() == 9,
                        "Iron block frame did not return its nine-ingot route");
                shot(mc, "recipe-block");
                var book = RecipeBookProjection.component(mc.screen);
                var page = ((RecipeBookComponentAccessor) book).craftable$getRecipeBookPage();
                // 多路线按钮以前会打开小窗并截获下一次点击。先走真实右键，再检查炉类左键。
                // A multi-route button used to open a popup and intercept the next click. Exercise right click before the cooking left click.
                require(button.getCollection().getRecipes(false).size() > 1, "Popup suppression fixture lacks visible alternatives");
                var tooltipKeys = button.getTooltipText().stream().map(line -> line.getContents())
                        .filter(TranslatableContents.class::isInstance).map(TranslatableContents.class::cast)
                        .map(TranslatableContents::getKey).toList();
                require(tooltipKeys.contains("tooltip.craftable.recipe_details") && !tooltipKeys.contains("gui.recipebook.moreRecipes"),
                        "Merged button did not replace the vanilla popup hint with its details shortcut");
                require(book.mouseClicked(button.getX() + 5, button.getY() + 5, 1)
                        && book.mouseClicked(button.getX() + 5, button.getY() + 5, 1), "Could not toggle iron favorite twice");
                require(!vanillaPopup(page).isVisible() && !CraftingPlanOverlay.active(),
                        "Enhanced recipe book right click opened a route popup or details");
                require(frame == rotation.craftable$frame() && frame.displayed().id().equals(BLOCK)
                                && RecipeButtonTargetResolver.preferredRecipe(button) == frame.recipe(),
                        "The block frame changed before the direct click");
                watchClick(mc);
                require(book.mouseClicked(button.getX() + 5, button.getY() + 5, 0), "Furnace root left click was not routed");
                var clicked = page.getLastClickedRecipe();
                var rootRecipe = CraftingPlanOverlay.active()
                        ? ((CraftRequest) read(CraftingPlanOverlay.class, activeOverlay(), "intent")).recipe() : null;
                Craftable.LOGGER.warn("IRON_CLICK displayed={} preferred={} clicked={} root={}", frame.displayed().id(),
                        frame.recipe().id(), clicked == null ? null : clicked.id(), rootRecipe);
                require(clicked != null && clicked.id().equals(frame.recipe().id())
                                && SMELT.equals(rootRecipe),
                        "Iron block frame did not open the funded smelting route");
                require(CraftingPlanOverlay.active() && !vanillaPopup(page).isVisible(),
                        "Furnace left click did not open details without the native popup");
                next(Phase.LEFT_CLICK);
            }
            case LEFT_CLICK -> {
                var overlay = activeOverlay();
                if (age < 5 || read(CraftingPlanOverlay.class, overlay, "displayedView") == null) return false;
                require(mc.player.getInventory().countItem(Items.RAW_IRON) == 1 && mc.player.getInventory().countItem(Items.COAL) == 1
                                && mc.player.getInventory().countItem(Items.IRON_INGOT) == 0 && progress == null,
                        "Furnace root left click consumed inputs or started processing");
                for (int slot = 0; slot < 5; slot++) require(mc.player.inventoryMenu.getSlot(slot).getItem().isEmpty(),
                        "Furnace left click placed cooking ingredients into a crafting slot");
                require(clickPackets.placements == 0 && clickPackets.executions == 0
                                && InventoryClientSmoke.ghostRecipe(RecipeBookProjection.component(mc.screen)).getRecipe() == null,
                        "The smelting click requested placement, installed a ghost or sent a craft request");
                stopWatching(mc);
                require(renderedWorkstations == WorkstationCapability.FURNACE.bit(),
                        "Furnace-only graph rendered incorrect nearby station availability: " + renderedWorkstations);
                // 从真实根节点进入选配方。两条炉路线使用同一种原料，仍有不同配方 ID。
                // Open the actual root node. Both stations use the same ingredient, with distinct recipe IDs.
                originalRequest = (CraftRequest) read(CraftingPlanOverlay.class, overlay, "intent");
                var root = RecipeChoiceChecks.root(overlay);
                RecipeChoiceChecks.point(root.left() + 13, root.top() + 13);
                next(Phase.ROOT_HOVER);
            }
            case ROOT_HOVER -> {
                if (frames < 2) return false;
                var overlay = activeOverlay();
                shot(mc, "iron-node");
                RecipeChoiceChecks.press(RecipeChoiceChecks.root(overlay));
                next(Phase.ROOT_CHOICES);
            }
            case ROOT_CHOICES -> {
                var overlay = activeOverlay();
                require(read(CraftingPlanOverlay.class, overlay, "pane").toString().equals("CHOICES"), "Recipe node did not open the chooser");
                if ((boolean) read(CraftingPlanOverlay.class, overlay, "dirty")
                        || read(CraftingPlanOverlay.class, overlay, "pending") != null) return false;
                var draft = (CraftingService.Draft) read(CraftingPlanOverlay.class, overlay, "draft");
                if (draft == null) return false;
                var page = overlay.choicePage();
                if (frames < 2 || page.cards().isEmpty() || !ClientBrowsePlanner.ready()) return false;
                ironRoutes = RecipeChoiceChecks.ids(page);
                require(!page.currentOnly() && page.category() == null && ironRoutes.size() == draft.choices().candidates().size()
                                && ironRoutes.contains(SMELT) && ironRoutes.contains(BLAST)
                                && Math.abs(ironRoutes.indexOf(SMELT) - ironRoutes.indexOf(BLAST)) == 1,
                        "Iron must group both raw iron routes without merging IDs: " + ironRoutes);
                require(ClientBrowsePlanner.stationStatus(WorkstationCapability.BLAST_FURNACE) == StationStatus.ABSENT
                                && page.tabBounds(WorkstationCapability.CRAFTING_2X2) != null
                                && page.tabBounds(WorkstationCapability.CRAFTING_3X3) != null
                                && page.tabBounds(WorkstationCapability.SMOKER) == null,
                        "Iron tabs did not match the actual recipe methods");
                RecipeChoiceChecks.layout(overlay);
                RecipeChoiceChecks.emptyAndTruncated(page.cards().get(ironRoutes.indexOf(BLAST)).candidate());
                require(page.pageCount() > 1 && page.selected(SMELT) && page.cardBounds(ironRoutes.indexOf(SMELT)) != null
                                && page.cardBounds(ironRoutes.indexOf(BLAST)) != null,
                        "Chooser failed to reveal the current recipe and matching raw iron route");
                RecipeChoiceChecks.point(1, 1);
                int initial = page.pageIndex();
                RecipeChoiceChecks.press(initial == 0 ? page.nextBounds() : page.previousBounds());
                anchorPage = page.pageIndex();
                require(anchorPage != initial, "Could not turn the page before the next probe");
                int first = RecipeChoiceChecks.visible(page).getFirst();
                anchor = page.cards().get(first);
                anchorBounds = page.cardBounds(first);
                probeCount = ((java.util.Map<?, ?>) read(CraftingPlanOverlay.class, overlay, "candidateStates")).size();
                next(Phase.PROBE_CHOICES);
            }
            case PROBE_CHOICES -> {
                var overlay = activeOverlay();
                var page = overlay.choicePage();
                var states = (java.util.Map<?, ?>) read(CraftingPlanOverlay.class, overlay, "candidateStates");
                if (frames < 2 || states.size() <= probeCount) return false;
                // 先离开当前做法所在页，异步结论到达时不能强行翻回原页或改变相同坐标的点击目标。
                // Leave the selected recipe's page. A real probe must neither turn back nor replace the hit target.
                int index = ironRoutes.indexOf(anchor.candidate().recipe());
                require(RecipeChoiceChecks.ids(page).equals(ironRoutes) && page.cards().get(index) == anchor
                                && page.pageIndex() == anchorPage && anchorBounds.equals(page.cardBounds(index))
                                && overlay.getFocused() == page, "An asynchronous verdict moved the current page or focus");
                if (!states.keySet().containsAll(ironRoutes)) return false;
                RecipeChoiceChecks.verifyPaging(overlay);
                RecipeChoiceChecks.reveal(page, 0);
                lastSlot = page.cardBounds(2);
                RecipeChoiceChecks.reveal(page, ironRoutes.indexOf(SMELT));
                next(Phase.FIRST_CHOICES);
            }
            case FIRST_CHOICES -> {
                if (frames < 2) return false;
                var page = activeOverlay().choicePage();
                require(RecipeChoiceChecks.visible(page).size() == 3 && page.cardBounds(ironRoutes.indexOf(BLAST)) != null,
                        "The comparison page should show three full rows including both raw iron routes");
                shot(mc, "iron-comparison");
                originalWindow = page.getRectangle();
                RecipeChoiceChecks.checkEdges(activeOverlay());
                next(Phase.OFFSCREEN);
            }
            case OFFSCREEN -> {
                if (frames < 2) return false;
                var overlay = activeOverlay();
                shot(mc, "iron-offscreen");
                RecipeChoiceChecks.recoverWindow(overlay, originalWindow.left(), originalWindow.top());
                var page = overlay.choicePage();
                RecipeChoiceChecks.press(page.tabBounds(WorkstationCapability.CRAFTING_3X3));
                var diagram = page.diagramBounds(0);
                require(page.cards().getFirst().pattern().input(1, 1, 0).is(Items.IRON_NUGGET),
                        "Expected the 3x3 iron nugget recipe");
                RecipeChoiceChecks.point(diagram.left() + 27, diagram.top() + 28);
                next(Phase.NUGGET_HINT);
            }
            case NUGGET_HINT -> {
                if (frames < 2) return false;
                shot(mc, "iron-nuggets");
                var page = activeOverlay().choicePage();
                RecipeChoiceChecks.press(page.tabBounds(WorkstationCapability.CRAFTING_2X2));
                var pattern = page.cards().getFirst().pattern();
                var diagram = page.diagramBounds(0);
                require(pattern.input(0, 0, 0).is(Items.IRON_BLOCK) && pattern.input(1, 0, 0).isEmpty(),
                        "Expected a blank cell next to the iron block");
                RecipeChoiceChecks.point(diagram.left() + 36, diagram.top() + 19);
                next(Phase.EMPTY_SLOT);
            }
            case EMPTY_SLOT -> {
                if (frames < 2) return false;
                shot(mc, "iron-empty");
                RecipeChoiceChecks.point(1, 1);
                var page = activeOverlay().choicePage();
                RecipeChoiceChecks.press(page.tabBounds(null));
                RecipeChoiceChecks.reveal(page, ironRoutes.size() - 1);
                next(Phase.LAST_CHOICES);
            }
            case LAST_CHOICES -> {
                if (frames < 2) return false;
                var overlay = activeOverlay();
                var page = overlay.choicePage();
                require(page.pageIndex() == page.pageCount() - 1 && RecipeChoiceChecks.visible(page).size() < 3,
                        "Expected a short final page to test its empty area");
                shot(mc, "iron-last");
                RecipeChoiceChecks.press(lastSlot);
                require(read(CraftingPlanOverlay.class, overlay, "pane").toString().equals("CHOICES")
                                && originalRequest.equals(read(CraftingPlanOverlay.class, overlay, "intent")),
                        "A blank row still selected a recipe from the previous page");
                RecipeChoiceChecks.coverRoot(overlay);
                next(Phase.COVERED_ROOT);
            }
            case COVERED_ROOT -> {
                if (frames < 2) return false;
                var overlay = activeOverlay();
                var page = overlay.choicePage();
                require(!((AbstractWidget) read(CraftingPlanOverlay.class, overlay, "graph")).isHovered(),
                        "The recipe under the window retained hover");
                shot(mc, "iron-covered");
                RecipeChoiceChecks.moveWindow(page, 24 - page.getX());
                draggedX = page.getX();
                require(draggedX == 24, "Unable to drag the window back from the right edge");
                RecipeChoiceChecks.pointAtIron(mc);
                next(Phase.COVERED_SLOT);
            }
            case COVERED_SLOT -> {
                if (frames < 2) return false;
                RecipeChoiceChecks.checkInventoryIsolation(mc, GLFW.GLFW_MOUSE_BUTTON_RIGHT);
                var page = activeOverlay().choicePage();
                require(page.visible && progress == null, "Covered inventory input dismissed the popup or started work");
                RecipeChoiceChecks.point(1, 1);
                RecipeChoiceChecks.reveal(page, ironRoutes.indexOf(SMELT));
                // 缩放前故意让标题和右侧按钮离开屏幕，必须还能从剩余的角拖回来。
                // Put the title and controls off screen before scaling. A visible corner must still bring them back.
                RecipeChoiceChecks.dragOutside(activeOverlay(), 1, 1);
                mc.options.guiScale().set(4);
                mc.resizeDisplay();
                next(Phase.COMPACT_RECOVERY);
            }
            case COMPACT_RECOVERY -> {
                var overlay = activeOverlay();
                if (frames < 2 || overlay.width != mc.screen.width) return false;
                RecipeChoiceChecks.recoverWindow(overlay, draggedX, (overlay.height - overlay.choicePage().getHeight()) / 2);
                next(Phase.COMPACT_CHOICES);
            }
            case COMPACT_CHOICES -> {
                var overlay = activeOverlay();
                var page = overlay.choicePage();
                if (frames < 2 || !ClientBrowsePlanner.ready() || page.cards().isEmpty()) return false;
                require(mc.getWindow().getGuiScale() == 4 && RecipeChoiceChecks.ids(page).equals(ironRoutes),
                        "Compact scale lost the selected node or rearranged candidates");
                RecipeChoiceChecks.layout(overlay);
                require(page.cardBounds(ironRoutes.indexOf(SMELT)) != null && RecipeChoiceChecks.visible(page).size() == 2,
                        "Narrow mode lost the visible recipe or clipped a row");
                shot(mc, "iron-compact");
                RecipeChoiceChecks.verifyPaging(overlay);
                RecipeChoiceChecks.keyboardTabs(page);
                RecipeChoiceChecks.press(page.tabBounds(WorkstationCapability.BLAST_FURNACE));
                require(page.category() == WorkstationCapability.BLAST_FURNACE
                                && RecipeChoiceChecks.ids(page).contains(BLAST)
                                && page.cards().stream().allMatch(card -> card.station() == WorkstationCapability.BLAST_FURNACE),
                        "Absent blast furnace tab must remain browsable");
                PlanningClientFixture.key(GLFW.GLFW_KEY_END, 0);
                PlanningClientFixture.key(GLFW.GLFW_KEY_SPACE, 0);
                require(page.currentOnly() && page.category() == null && page.tabBounds(WorkstationCapability.BLAST_FURNACE) == null
                                && !RecipeChoiceChecks.ids(page).contains(BLAST) && RecipeChoiceChecks.ids(page).contains(SMELT),
                        "Filtering an absent selected station failed to return to All");
                mc.options.guiScale().set(3);
                mc.resizeDisplay();
                next(Phase.FILTER_CHOICES);
            }
            case FILTER_CHOICES -> {
                var overlay = activeOverlay();
                var page = overlay.choicePage();
                if (frames < 2 || !ClientBrowsePlanner.ready() || page.cards().isEmpty()) return false;
                require(page.currentOnly() && !RecipeChoiceChecks.ids(page).contains(BLAST)
                                && page.pageCount() == Math.ceilDiv(page.cards().size(), 3),
                        "Resize reset the environment filter or kept an obsolete page");
                RecipeChoiceChecks.layout(overlay);
                shot(mc, "iron-filtered");
                RecipeChoiceChecks.press(page.filterBounds());
                require(RecipeChoiceChecks.ids(page).equals(ironRoutes), "Removing the filter did not restore the original order");
                RecipeChoiceChecks.press(page.filterBounds());
                RecipeChoiceChecks.press(page.tabBounds(WorkstationCapability.FURNACE));
                require(page.category() == WorkstationCapability.FURNACE
                                && page.cards().stream().allMatch(card -> card.station() == WorkstationCapability.FURNACE)
                                && page.cards().stream().map(card -> card.pattern().input(0, 0, 0).getItem()).toList()
                                        .containsAll(List.of(Items.RAW_IRON, Items.IRON_ORE, Items.DEEPSLATE_IRON_ORE)),
                        "Furnace tab lost raw iron, iron ore or deepslate ore");
                RecipeChoiceChecks.layout(overlay);
                next(Phase.FURNACE_CHOICES);
            }
            case FURNACE_CHOICES -> {
                if (frames < 2 || !ClientBrowsePlanner.ready()) return false;
                var page = activeOverlay().choicePage();
                require(page.cards().size() == 3 && page.pageCount() == 1 && page.selected(SMELT),
                        "Furnace-only page lost a candidate or selection");
                checkSmeltingTime(page, false);
                shot(mc, "iron-furnace");
                PlanningClientFixture.key(GLFW.GLFW_KEY_END, 0);
                next(Phase.KEYBOARD_HINT);
            }
            case KEYBOARD_HINT -> {
                if (frames < 2) return false;
                var page = activeOverlay().choicePage();
                require(activeOverlay().getFocused() == page && page.category() == WorkstationCapability.FURNACE,
                        "Keyboard focus activated a tab or left the chooser");
                shot(mc, "iron-keyboard");
                // 只移动鼠标，不点击配方，应该从键盘提示换成燃料提示。
                // Pointer motion alone should replace the keyboard hint with the fuel tooltip.
                var diagram = page.diagramBounds(RecipeChoiceChecks.ids(page).indexOf(SMELT));
                RecipeChoiceChecks.point(diagram.left() + 27, diagram.top() + 46);
                next(Phase.FUEL_HINT);
            }
            case FUEL_HINT -> {
                if (frames < 3) return false;
                shot(mc, "iron-fuel");
                RecipeChoiceChecks.point(1, 1);
                mc.getSingleplayerServer().submit(() -> compression.set(true)).join();
                ClientBrowsePlanner.requestRefresh();
                checkSmeltingTime(activeOverlay().choicePage(), null);
                next(Phase.COMPRESSED_CHOICES);
            }
            case COMPRESSED_CHOICES -> {
                var overlay = activeOverlay();
                var page = overlay.choicePage();
                if (!Boolean.TRUE.equals(ClientBrowsePlanner.timeCompression()) || read(CraftingPlanOverlay.class, overlay, "draft") == null) {
                    frames = 0;
                    return false;
                }
                if (frames < 2) return false;
                checkSmeltingTime(page, true);
                shot(mc, "iron-accelerated");
                RecipeChoiceChecks.captureDiagrams(mc, "processing-diagrams");
                next(Phase.MIXED_DIAGRAMS);
            }
            case MIXED_DIAGRAMS -> {
                // 间隔一次轮播再取一帧，核对空桶和熔岩桶的图样。 / Capture both bucket variants one rotation apart.
                if (age < 30 || frames < 2) return false;
                RecipeChoiceChecks.captureDiagrams(mc, "processing-alternate");
                next(Phase.BYPRODUCT_HINT);
            }
            case BYPRODUCT_HINT -> {
                if (frames < 2) return false;
                RecipeChoiceChecks.captureByproduct(mc);
                var overlay = activeOverlay();
                var page = overlay.choicePage();
                mc.getSingleplayerServer().submit(() -> compression.set(false)).join();
                require(originalRequest.equals(read(CraftingPlanOverlay.class, overlay, "intent")) && progress == null
                                && mc.player.getInventory().countItem(Items.RAW_IRON) == 1
                                && mc.player.getInventory().countItem(Items.COAL) == 1
                                && mc.player.getInventory().countItem(Items.IRON_INGOT) == 0,
                        "Browsing or filtering pinned, consumed or submitted a recipe");
                fuelScope = ClientBrowsePlanner.scopeVersion();
                setInventoryItems(mc, 1, ItemStack.EMPTY);
                ClientBrowsePlanner.requestRefresh();
                require(ClientBrowsePlanner.stationStatus(WorkstationCapability.FURNACE) == StationStatus.UNKNOWN,
                        "A stale snapshot provided station authority");
                RecipeChoiceChecks.press(page.tabBounds(null));
                require(page.currentOnly() && RecipeChoiceChecks.ids(page).equals(ironRoutes),
                        "The filter treated an unknown environment as a confirmed absence");
                next(Phase.NO_FUEL);
            }
            case NO_FUEL -> {
                if (!ClientBrowsePlanner.ready() || ClientBrowsePlanner.scopeVersion() == fuelScope
                        || mc.player.getInventory().countItem(Items.COAL) != 0) return false;
                var overlay = activeOverlay();
                if (currentPlan(overlay, SMELT, CraftingResultCode.MISSING_FUEL) == null) return false;
                checkFurnaceVisible(overlay, StationStatus.AVAILABLE);
                checkSmeltingTime(overlay.choicePage(), false);
                var page = overlay.choicePage();
                int index = RecipeChoiceChecks.ids(page).indexOf(SMELT);
                if (!candidateReady(page, index, CraftingResultCode.MISSING_FUEL)) return false;
                RecipeChoiceChecks.reveal(page, index);
                var diagram = page.diagramBounds(index);
                RecipeChoiceChecks.point(diagram.left() + 103, diagram.top() + 28);
                next(Phase.MISSING_HINT);
            }
            case MISSING_HINT -> {
                if (frames < 2) return false;
                shot(mc, "iron-missing");
                RecipeChoiceChecks.point(1, 1);
                // 占用原版输入槽，附近仍有炉子。缺燃料和工位占用都不能被过滤成没有炉子。
                // Occupy the native input. Neither missing fuel nor occupation removes the station from the world.
                setFurnaceInput(mc, new ItemStack(Items.COBBLESTONE));
                ClientBrowsePlanner.requestRefresh();
                next(Phase.OCCUPIED);
            }
            case OCCUPIED -> {
                if (ClientBrowsePlanner.stationStatus(WorkstationCapability.FURNACE) != StationStatus.UNAVAILABLE) return false;
                var overlay = activeOverlay();
                if (read(CraftingPlanOverlay.class, overlay, "draft") == null) return false;
                checkFurnaceVisible(overlay, StationStatus.UNAVAILABLE);
                setFurnaceInput(mc, ItemStack.EMPTY);
                setInventoryItems(mc, 1, new ItemStack(Items.COAL));
                ClientBrowsePlanner.requestRefresh();
                next(Phase.AVAILABLE_AGAIN);
            }
            case AVAILABLE_AGAIN -> {
                if (ClientBrowsePlanner.stationStatus(WorkstationCapability.FURNACE) != StationStatus.AVAILABLE) return false;
                var overlay = activeOverlay();
                if (currentPlan(overlay, SMELT, CraftingResultCode.CREATED) == null) return false;
                checkFurnaceVisible(overlay, StationStatus.AVAILABLE);
                var escape = new ScreenEvent.KeyPressed.Pre(mc.screen, org.lwjgl.glfw.GLFW.GLFW_KEY_ESCAPE, 0, 0);
                NeoForge.EVENT_BUS.post(escape);
                require(escape.isCanceled() && CraftingPlanOverlay.active()
                                && read(CraftingPlanOverlay.class, overlay, "pane").toString().equals("GRAPH")
                                && originalRequest.equals(read(CraftingPlanOverlay.class, overlay, "intent")),
                        "Esc failed to return from chooser without changing the request");
                // 用同一详情页观察服务器工作站变化，校验旧快照失效后会等新快照再显示可用状态。
                // Observe server workstation changes in the same details view. An invalidated snapshot must not keep showing old availability.
                mc.getSingleplayerServer().submit(() -> {
                    var world = mc.getSingleplayerServer().overworld();
                    world.setBlockAndUpdate(BLAST_FURNACE, Blocks.BLAST_FURNACE.defaultBlockState());
                    world.setBlockAndUpdate(SMOKER, Blocks.SMOKER.defaultBlockState());
                    world.setBlockAndUpdate(CAMPFIRE, Blocks.SOUL_CAMPFIRE.defaultBlockState().setValue(CampfireBlock.LIT, true));
                }).join();
                ClientBrowsePlanner.requestRefresh();
                require(ClientBrowsePlanner.availableWorkstations() == 0, "Unknown workstations were displayed after invalidating the lease");
                next(Phase.ADD_STATIONS);
            }
            case ADD_STATIONS -> {
                require(CraftingPlanOverlay.active(), "New nearby stations closed the existing details view");
                if (frames == 0 || renderedWorkstations != WorkstationCapability.COOKING_MASK
                        || read(CraftingPlanOverlay.class, activeOverlay(), "draft") == null) return false;
                shot(mc, "nearby-workstations");
                RecipeChoiceChecks.press(RecipeChoiceChecks.root(activeOverlay()));
                next(Phase.REOPEN_CHOICES);
            }
            case REOPEN_CHOICES -> {
                var overlay = activeOverlay();
                if (read(CraftingPlanOverlay.class, overlay, "draft") == null || !ClientBrowsePlanner.ready()) return false;
                var page = overlay.choicePage();
                require(page.currentOnly() && page.category() == null && page.getX() == draggedX
                                && RecipeChoiceChecks.ids(page).contains(BLAST),
                        "Reopening lost the position, filter or newly available blast furnace");
                RecipeChoiceChecks.press(page.tabBounds(WorkstationCapability.BLAST_FURNACE));
                mc.getSingleplayerServer().submit(() -> {
                    var world = mc.getSingleplayerServer().overworld();
                    world.setBlockAndUpdate(BLAST_FURNACE, Blocks.AIR.defaultBlockState());
                    world.setBlockAndUpdate(SMOKER, Blocks.AIR.defaultBlockState());
                    world.setBlockAndUpdate(CAMPFIRE, world.getBlockState(CAMPFIRE).setValue(CampfireBlock.LIT, false));
                }).join();
                next(Phase.REMOVE_STATIONS);
            }
            case REMOVE_STATIONS -> {
                require(CraftingPlanOverlay.active(), "Removing nearby stations closed the existing details view");
                if (frames == 0 || renderedWorkstations != WorkstationCapability.FURNACE.bit()) return false;
                var overlay = activeOverlay();
                var page = overlay.choicePage();
                if (read(CraftingPlanOverlay.class, overlay, "draft") == null || !ClientBrowsePlanner.ready()) return false;
                require(page.category() == null && !RecipeChoiceChecks.ids(page).contains(BLAST)
                                && RecipeChoiceChecks.ids(page).contains(SMELT),
                        "Removed station remained selected and filtered out all remaining methods");
                PlanningClientFixture.click(page.getRight() + 10, page.viewport().top() + 8);
                require(read(CraftingPlanOverlay.class, overlay, "pane").toString().equals("GRAPH")
                                && originalRequest.equals(read(CraftingPlanOverlay.class, overlay, "intent")),
                        "Clicking empty canvas changed the iron recipe or closed the parent");
                RecipeChoiceChecks.pointAtIron(mc);
                next(Phase.BACK_TO_GRAPH);
            }
            case BACK_TO_GRAPH -> {
                if (frames < 2) return false;
                RecipeChoiceChecks.checkInventoryIsolation(mc, GLFW.GLFW_MOUSE_BUTTON_LEFT);
                RecipeChoiceChecks.point(1, 1);
                mc.getSingleplayerServer().submit(() -> mc.getSingleplayerServer().overworld()
                        .setBlockAndUpdate(CAMPFIRE, Blocks.AIR.defaultBlockState())).join();
                var escape = new ScreenEvent.KeyPressed.Pre(mc.screen, org.lwjgl.glfw.GLFW.GLFW_KEY_ESCAPE, 0, 0);
                NeoForge.EVENT_BUS.post(escape);
                require(escape.isCanceled() && !CraftingPlanOverlay.active(), "Furnace detail did not close back to its original parent");
                var book = RecipeBookProjection.component(mc.screen);
                if (!book.isVisible()) book.toggleVisibility();
                stoneRecipe = mc.level.getRecipeManager().getAllRecipesFor(RecipeType.SMELTING).stream()
                        .filter(r -> r.value().getResultItem(mc.level.registryAccess()).is(Items.STONE)
                                && r.value().getIngredients().getFirst().test(new ItemStack(Items.COBBLESTONE)))
                        .findFirst().orElseThrow().id();
                setInventoryItems(mc, 0, ItemStack.EMPTY);
                ClientBrowsePlanner.requestRefresh();
                CraftingPlanOverlay.open(mc.screen, stoneRecipe, false);
                next(Phase.STONE_ROOT);
            }
            case STONE_ROOT -> {
                var overlay = activeOverlay();
                if (mc.player.getInventory().countItem(Items.RAW_IRON) != 0 || !stoneMissing(overlay)
                        || !captureStone(mc, overlay, false, true, "coal")) return false;
                RecipeChoiceChecks.press(RecipeChoiceChecks.root(overlay));
                next(Phase.STONE_CHOICES);
            }
            case STONE_CHOICES -> {
                var overlay = activeOverlay();
                var page = overlay.choicePage();
                if (!stoneMissing(overlay)) return false;
                require(!page.currentOnly() && RecipeChoiceChecks.ids(page).equals(List.of(stoneRecipe)) && page.pageCount() == 1
                                && page.viewport().height() < page.cardBounds(0).height() * 2,
                        "Stone inherited the last session's filter or has unused rows");
                if (!candidateReady(page, 0, CraftingResultCode.MISSING_INGREDIENTS)) return false;
                Craftable.LOGGER.warn("FURNACE_DETAILS missing=1xCOBBLESTONE {}", waitingFor());
                RecipeChoiceChecks.layout(overlay);
                var tab = page.tabBounds(null);
                RecipeChoiceChecks.point(tab.left() + 12, tab.top() + 14);
                next(Phase.STONE_TAB);
            }
            case STONE_TAB -> {
                if (frames < 2) return false;
                shot(mc, "stone-tab");
                RecipeChoiceChecks.point(1, 1);
                PlanningClientFixture.key(GLFW.GLFW_KEY_ESCAPE, 0);
                require(!activeOverlay().choicePage().visible, "First Esc closed the graph or kept the popup open");
                next(Phase.STONE_REFRESH);
            }
            case STONE_REFRESH -> {
                var overlay = activeOverlay();
                if (!stoneMissing(overlay)) return false;
                var refresh = (AbstractWidget) read(CraftingPlanOverlay.class, overlay, "refresh");
                if (!refresh.active) return false;
                stoneScope = ClientBrowsePlanner.scopeVersion();
                setInventoryItems(mc, 2, new ItemStack(Items.COBBLESTONE));
                RecipeChoiceChecks.press(refresh.getRectangle());
                require(!ClientBrowsePlanner.ready() && read(CraftingPlanOverlay.class, overlay, "draft") == null,
                        "Manual refresh retained old authority or the old draft");
                next(Phase.STONE_SUPPLIED);
            }
            case STONE_SUPPLIED, STONE_WITHOUT_FUEL, STONE_EMPTY -> {
                boolean coal = phase == Phase.STONE_SUPPLIED;
                boolean cobble = phase != Phase.STONE_EMPTY;
                if (ClientBrowsePlanner.scopeVersion() == stoneScope
                        || mc.player.getInventory().countItem(Items.COBBLESTONE) != (cobble ? 1 : 0)
                        || mc.player.getInventory().countItem(Items.COAL) != (coal ? 1 : 0)) return false;
                var overlay = activeOverlay();
                if (!captureStone(mc, overlay, cobble, coal, coal ? "both" : cobble ? "cobblestone" : "empty")) return false;
                require(progress == null && mc.player.getInventory().countItem(Items.STONE) == 0,
                        "Previewing stone started work or delivered an item");
                if (cobble) {
                    if (coal) Craftable.LOGGER.warn("FURNACE_DETAILS supplied=1xCOBBLESTONE previousScope={} {}", stoneScope, waitingFor());
                    stoneScope = ClientBrowsePlanner.scopeVersion();
                    setInventoryItems(mc, coal ? 1 : 2, ItemStack.EMPTY);
                    ClientBrowsePlanner.requestRefresh();
                    next(coal ? Phase.STONE_WITHOUT_FUEL : Phase.STONE_EMPTY);
                    return false;
                }
                PlanningClientFixture.key(GLFW.GLFW_KEY_ESCAPE, 0);
                require(!CraftingPlanOverlay.active(), "Second Esc failed to close the graph");
                stoneScope = ClientBrowsePlanner.scopeVersion();
                setInventoryItems(mc, 0, new ItemStack(Items.RAW_IRON), new ItemStack(Items.COAL));
                ClientBrowsePlanner.requestRefresh();
                CraftingPlanOverlay.open(mc.screen, SMELT, false);
                next(Phase.RELOAD_ROOT);
            }
            case RELOAD_ROOT -> {
                // 先前的空库存仍可能收到在途续租。用同次写入的煤炭识别新资源快照，再严格检查熔炼结论。
                // An in-flight renewal can still describe empty slots. Identify the new snapshot by the co-written coal,
                // then assert the smelting verdict immediately, without polling for a successful result.
                var stock = ClientBrowsePlanner.fuelStock(WorkstationCapability.FURNACE);
                if (ClientBrowsePlanner.scopeVersion() == stoneScope || stock == null || stock.getOrDefault(Items.COAL, 0) != 1
                        || mc.player.getInventory().countItem(Items.RAW_IRON) != 1
                        || mc.player.getInventory().countItem(Items.COAL) != 1) return false;
                var overlay = activeOverlay();
                if (frames < 2 || currentPlan(overlay, SMELT, CraftingResultCode.CREATED) == null) return false;
                Craftable.LOGGER.warn("FURNACE_DETAILS restocked=iron+coal previousScope={} {}", stoneScope, waitingFor());
                RecipeChoiceChecks.press(RecipeChoiceChecks.root(overlay));
                next(Phase.RELOAD_CHOICES);
            }
            case RELOAD_CHOICES -> {
                var overlay = activeOverlay();
                if (frames < 2 || currentPlan(overlay, SMELT, CraftingResultCode.CREATED) == null) return false;
                var page = overlay.choicePage();
                var ore = page.cards().stream().filter(c -> c.station() == WorkstationCapability.FURNACE
                        && c.pattern().input(0, 0, 0).is(Items.IRON_ORE)).findFirst().orElseThrow();
                oreRecipe = ore.candidate().recipe();
                RecipeChoiceChecks.choose(page, oreRecipe);
                require(page.selected(oreRecipe) && read(CraftingPlanOverlay.class, overlay, "draft") == null,
                        "Changing ore did not retire the raw iron draft");
                next(Phase.CHANGE_ORE);
            }
            case CHANGE_ORE -> {
                var overlay = activeOverlay();
                var view = currentPlan(overlay, oreRecipe, CraftingResultCode.MISSING_INGREDIENTS);
                if (view == null) return false;
                require(overlay.choicePage().selected(oreRecipe) && view.missing().stream()
                                .anyMatch(m -> m.count() == 1 && m.alternatives().stream().anyMatch(s -> s.is(Items.IRON_ORE))),
                        "The old selection replaced the missing ore route");
                Craftable.LOGGER.warn("FURNACE_DETAILS reselection {}", waitingFor());
                // 同一批 ID 也要退役旧选择页。重发原版目录走真实接收路径，不修改服务端配方。
                // Even identical IDs require a new generation. Resend the vanilla catalog without editing server recipes.
                recipeGeneration = mc.level.getRecipeManager().getRecipes();
                var server = mc.getSingleplayerServer();
                var id = mc.player.getUUID();
                server.submit(() -> server.getPlayerList().getPlayer(id).connection.send(
                        new ClientboundUpdateRecipesPacket(server.getRecipeManager().getRecipes()))).join();
                next(Phase.RELOADED);
            }
            case RELOADED -> {
                if (recipeGeneration == mc.level.getRecipeManager().getRecipes()) return false;
                require(!CraftingPlanOverlay.active() && progress == null && mc.player.getInventory().countItem(Items.RAW_IRON) == 1
                                && mc.player.getInventory().countItem(Items.COAL) == 1 && mc.player.getInventory().countItem(Items.IRON_INGOT) == 0,
                        "A recipe reload retained or executed the old selection");
                recipeGeneration = null;
                RecipeBookProjection.component(mc.screen).recipesUpdated();
                next(Phase.REQUEST);
            }
            case REQUEST -> {
                if (frames < 2 || !(mc.screen instanceof InventoryScreen) || !ClientBrowsePlanner.ready()
                        || ClientRecipeStatusStore.reason(SMELT) != CraftingResultCode.CREATED) return false;
                if (!InventoryClientSmoke.bookFrameCurrent()) return false;
                var button = routeButton(mc, SMELT);
                require(button != null && RecipeButtonTargetResolver.preferredRecipe(button).id().equals(SMELT), "Furnace C target disappeared");
                pressCreate(mc, button);
                hideBook(mc);
                next(Phase.RUNNING);
            }
            case RUNNING -> {
                if (progress == null || progress.mode() != FurnaceProgressPayload.Mode.RUNNING) return false;
                // 收到真实入队状态便恢复原世界设置；已付款任务继续依照提交时的计时方式运行。
                // Restore the original world setting immediately after real queue acknowledgement; paid work keeps its submitted timing mode.
                if (!queueObserved) {
                    restoreCompression(mc);
                    require(progress.total() > 0 && progress.elapsed() < progress.total(), "Timed smelt was delivered immediately");
                    require(mc.player.getInventory().countItem(Items.IRON_INGOT) == 0, "Timed smelt delivered before completion");
                    var id = mc.player.getUUID();
                    require(mc.getSingleplayerServer().submit(() -> {
                        var player = mc.getSingleplayerServer().getPlayerList().getPlayer(id);
                        return player.getInventory().countItem(Items.RAW_IRON) == 0 && player.getInventory().countItem(Items.COAL) == 0
                                && ((AbstractFurnaceBlockEntity) player.serverLevel().getBlockEntity(FURNACE)).isEmpty();
                    }).join(), "Queued order did not escrow input/fuel or changed native furnace slots");
                    queueObserved = true;
                    frames = 0;
                    return false;
                }
                if (!rendered(mc)) return false;
                shot(mc, "two-by-two");
                closedElapsed = progress.elapsed();
                mc.player.closeContainer();
                next(Phase.CLOSED);
            }
            case CLOSED -> {
                require(mc.screen == null, "Closing timed processing retained a crafting screen");
                if (age < 30 || progress == null || progress.elapsed() <= closedElapsed) return false;
                require(progress.mode() == FurnaceProgressPayload.Mode.RUNNING && progress.elapsed() < progress.total(),
                        "Closing the UI stopped or prematurely completed the timed order");
                closedElapsed = progress.elapsed();
                mc.setScreen(new InventoryScreen(mc.player));
                hideBook(mc);
                next(Phase.REOPEN);
            }
            case REOPEN -> {
                if (!(mc.screen instanceof InventoryScreen) || !rendered(mc)) return false;
                require(progress != null && progress.elapsed() >= closedElapsed && progress.elapsed() < progress.total(),
                        "Reopened inventory lost or reset real furnace progress");
                shot(mc, "reopened");
                mc.player.closeContainer();
                mc.getSingleplayerServer().submit(() -> mc.getSingleplayerServer().overworld()
                        .setBlockAndUpdate(TABLE, Blocks.CRAFTING_TABLE.defaultBlockState())).join();
                next(Phase.AMBIENT);
            }
            case AMBIENT -> {
                if (mc.screen == null && age == 5) { mc.setScreen(new InventoryScreen(mc.player)); hideBook(mc); }
                if (!(mc.screen instanceof AmbientInventoryScreen) || !rendered(mc)) return false;
                require(progress != null && progress.elapsed() >= closedElapsed, "Temporary 3x3 lost the player's furnace status");
                shot(mc, "temporary-three-by-three");
                mc.player.closeContainer();
                next(Phase.WORKTABLE);
            }
            case WORKTABLE -> {
                if (age == 5) {
                    var id = mc.player.getUUID();
                    mc.getSingleplayerServer().execute(() -> {
                        var player = mc.getSingleplayerServer().getPlayerList().getPlayer(id);
                        player.openMenu(Blocks.CRAFTING_TABLE.defaultBlockState().getMenuProvider(player.serverLevel(), TABLE));
                    });
                }
                if (!(mc.screen instanceof CraftingScreen) || !rendered(mc)) return false;
                require(progress != null && progress.elapsed() >= closedElapsed, "Physical worktable lost the player's furnace status");
                shot(mc, "worktable");
                next(Phase.DELIVERY);
            }
            case DELIVERY -> {
                if (mc.player.getInventory().countItem(Items.IRON_INGOT) != 1 || progress != null) return false;
                require(mc.player.getInventory().countItem(Items.RAW_IRON) == 0 && mc.player.getInventory().countItem(Items.COAL) == 0,
                        "Deferred delivery duplicated or refunded paid ingredients");
                if (!deliveryObserved) { deliveryObserved = true; frames = 0; return false; }
                if (!rendered(mc)) return false;
                shot(mc, "delivered");
                mc.player.closeContainer();
                var id = mc.player.getUUID();
                mc.getSingleplayerServer().submit(() -> {
                    originalCompression = compression.getRaw();
                    compression.set(true);
                    var player = mc.getSingleplayerServer().getPlayerList().getPlayer(id);
                    var level = player.serverLevel();
                    level.setBlockAndUpdate(TABLE, Blocks.AIR.defaultBlockState());
                    level.setBlockAndUpdate(FURNACE, Blocks.AIR.defaultBlockState());
                    level.setBlockAndUpdate(CAMPFIRE, Blocks.CAMPFIRE.defaultBlockState().setValue(CampfireBlock.LIT, true));
                    player.getInventory().clearContent();
                    player.getInventory().setItem(0, new ItemStack(Items.BEEF));
                    player.containerMenu.broadcastChanges();
                }).join();
                next(Phase.CAMPFIRE_OPEN);
            }
            case CAMPFIRE_OPEN -> {
                if (mc.player.containerMenu != mc.player.inventoryMenu || mc.player.getInventory().countItem(Items.BEEF) != 1)
                    return false;
                mc.setScreen(new InventoryScreen(mc.player));
                var book = RecipeBookProjection.component(mc.screen);
                if (!book.isVisible()) book.toggleVisibility();
                mc.player.getRecipeBook().setFiltering(RecipeBookType.CRAFTING, false);
                ((RecipeBookComponentAccessor) book).craftable$getSearchBox().setValue(Items.COOKED_BEEF.getDescription().getString());
                book.recipesUpdated();
                next(Phase.CAMPFIRE_BROWSE);
            }
            case CAMPFIRE_BROWSE -> {
                if (frames < 2 || ClientBrowsePlanner.availableWorkstations() != WorkstationCapability.CAMPFIRE.bit()
                        || ClientRecipeStatusStore.reason(COOK_AT_CAMPFIRE) != CraftingResultCode.CREATED
                        || !InventoryClientSmoke.bookFrameCurrent()) return false;
                var button = routeButton(mc, COOK_AT_CAMPFIRE);
                require(button != null && RecipeButtonTargetResolver.status(button) == CraftingStatus.CRAFTABLE,
                        "Cooked beef was absent or blocked with only a lit campfire and raw beef");
                verifyOutputGroup(RecipeBookProjection.component(mc.screen), button.getCollection(), Items.COOKED_BEEF,
                        RecipeType.SMELTING, RecipeType.SMOKING, RecipeType.CAMPFIRE_COOKING);
                require(RecipeButtonTargetResolver.preferredRecipe(button).id().equals(COOK_AT_CAMPFIRE),
                        "Cooked beef button did not choose the lit campfire route");
                pressCreate(mc, button);
                next(Phase.CAMPFIRE_DELIVERY);
            }
            case CAMPFIRE_DELIVERY -> {
                require(progress == null, "Instant campfire request published timed processing status");
                if (mc.player.getInventory().countItem(Items.COOKED_BEEF) != 1) return false;
                require(mc.player.getInventory().countItem(Items.BEEF) == 0, "Campfire recipe did not consume the raw beef");
                // 铁块只在箱中，增强预览能做，原版 2×2 只能返回已解锁的铁块分解虚影。
                // Chest-only iron funds the enhanced preview, but vanilla placement must return a 2x2 ghost.
                var owner = mc.player.getUUID();
                mc.getSingleplayerServer().submit(() -> {
                    var player = mc.getSingleplayerServer().getPlayerList().getPlayer(owner);
                    var level = player.serverLevel();
                    ((ChestBlockEntity) level.getBlockEntity(CHEST)).setItem(0, new ItemStack(Items.IRON_BLOCK));
                    player.awardRecipes(List.of(level.getRecipeManager().byKey(BLOCK).orElseThrow()));
                }).join();
                var book = RecipeBookProjection.component(mc.screen);
                if (!book.isVisible()) book.toggleVisibility();
                ((RecipeBookComponentAccessor) book).craftable$getSearchBox().setValue(Items.IRON_INGOT.getDescription().getString());
                book.recipesUpdated();
                ClientBrowsePlanner.requestRefresh();
                next(Phase.BLOCK_FRAME);
            }
            case BLOCK_FRAME -> {
                if (frames < 2 || !ClientBrowsePlanner.ready() || !InventoryClientSmoke.bookFrameCurrent()
                        || ClientRecipeStatusStore.reason(BLOCK) != CraftingResultCode.CREATED) return false;
                var button = routeButton(mc, BLOCK);
                require(button != null && !button.isOnlyOption(), "Reverse click needs the unfiltered iron routes");
                var rotation = (RecipeBookBrowser.Rotation) button;
                var frame = rotation.craftable$frame();
                if (frame == null || !frame.displayed().id().equals(SMELT)) {
                    rotation.craftable$show(SMELT);
                    return false;
                }
                require(button.getRecipe() == frame.displayed() && frame.recipe().id().equals(BLOCK)
                                && frame.output().getCount() == 9 && mc.player.getRecipeBook().contains(frame.recipe())
                                && frame.recipe().value().canCraftInDimensions(2, 2),
                        "Smelting frame did not prefer the unlocked block recipe");
                var book = RecipeBookProjection.component(mc.screen);
                var page = ((RecipeBookComponentAccessor) book).craftable$getRecipeBookPage();
                watchClick(mc);
                require(book.mouseClicked(button.getX() + 5, button.getY() + 5, 0)
                                && page.getLastClickedRecipe() == frame.recipe() && !CraftingPlanOverlay.active(),
                        "The smelting frame did not route to vanilla placement");
                Craftable.LOGGER.warn("IRON_CLICK displayed={} preferred={} clicked={} root=none", frame.displayed().id(),
                        frame.recipe().id(), page.getLastClickedRecipe().id());
                next(Phase.BLOCK_GHOST);
            }
            case BLOCK_GHOST -> {
                var ghost = InventoryClientSmoke.ghostRecipe(RecipeBookProjection.component(mc.screen));
                if (ghost.getRecipe() == null || frames < 2) return false;
                require(BLOCK.equals(ghost.getRecipe().id()) && ghost.size() == 2 && !CraftingPlanOverlay.active()
                                && clickPackets.placements == 1 && BLOCK.equals(clickPackets.placed) && clickPackets.executions == 0
                                && progress == null && mc.player.getInventory().countItem(Items.IRON_INGOT) == 0,
                        "Expected one vanilla block ghost and no execution");
                stopWatching(mc);
                mc.getSingleplayerServer().submit(() -> {
                    var chest = (ChestBlockEntity) mc.getSingleplayerServer().overworld().getBlockEntity(CHEST);
                    require(chest.countItem(Items.IRON_BLOCK) == 1, "Ghost consumed the chest block");
                    chest.clearContent();
                }).join();
                shot(mc, "block-ghost");
                close();
                Craftable.LOGGER.warn("IRON_CLICK PASS smelting=details block=ghost executions=0");
                Craftable.LOGGER.warn("FURNACE_PROGRESS PASS realRequest=true realStatus=true closedProgress=true menus=2x2/temporary3x3/worktable delivery=1 raw=0 coal=0 status=NONE campfireRecipeGrouping=true campfireDelivery=1");
                next(Phase.DONE);
                return true;
            }
            case DONE -> { return true; }
        }
        return false;
    }

    private void restoreCompression(Minecraft mc) {
        if (originalCompression == null) return;
        var value = originalCompression;
        mc.getSingleplayerServer().submit(() -> compression.set(value)).join();
        originalCompression = null;
    }

    private static void setInventoryItems(Minecraft mc, int slot, ItemStack... stacks) {
        var id = mc.player.getUUID();
        mc.getSingleplayerServer().submit(() -> {
            var player = mc.getSingleplayerServer().getPlayerList().getPlayer(id);
            for (int i = 0; i < stacks.length; i++) player.getInventory().setItem(slot + i, stacks[i]);
            player.containerMenu.broadcastChanges();
        }).join();
    }

    private static void setFurnaceInput(Minecraft mc, ItemStack input) {
        mc.getSingleplayerServer().submit(() -> {
            var furnace = (AbstractFurnaceBlockEntity) mc.getSingleplayerServer().overworld().getBlockEntity(FURNACE);
            furnace.setItem(0, input);
            furnace.setChanged();
        }).join();
    }

    private void checkFurnaceVisible(CraftingPlanOverlay overlay, StationStatus expected) throws ReflectiveOperationException {
        var page = overlay.choicePage();
        require(ClientBrowsePlanner.stationStatus(WorkstationCapability.FURNACE) == expected
                        && page.currentOnly() && RecipeChoiceChecks.ids(page).contains(SMELT)
                        && originalRequest.equals(read(CraftingPlanOverlay.class, overlay, "intent")),
                "Available or occupied furnace hidden on refresh: " + expected);
    }

    // 续租可以改变等待方式，配方本身的加工时长不应随授权闪烁。
    // Lease renewal may change the wait policy, but it must never erase the recipe's base duration.
    private static void checkSmeltingTime(RecipeChoicePage page, Boolean compressed) {
        int index = RecipeChoiceChecks.ids(page).indexOf(SMELT);
        RecipeCardScenario.checkIronCost(compressed);
        require(index >= 0 && page.cards().get(index).pattern().cost().duration().equals("10s"),
                "Losing or renewing the lease changed the base smelting time, compression=" + compressed);
    }

    void close() {
        var mc = Minecraft.getInstance();
        stopWatching(mc);
        restoreCompression(mc);
        if (savedScale >= 0) {
            mc.options.guiScale().set(savedScale);
            mc.resizeDisplay();
            savedScale = -1;
        }
    }
    // 旧图可能还在屏幕上，候选也有独立的进度。只等同代草稿，一旦返回终态就检查，超限不能当作缺料或重试。
    // A stale graph can remain visible while probes advance separately. Wait only for a current draft, never retry a terminal limit.
    private PlanView currentPlan(CraftingPlanOverlay overlay, ResourceLocation recipe, CraftingResultCode expected)
            throws ReflectiveOperationException {
        if (!ClientBrowsePlanner.ready()
                || !read(CraftingPlanOverlay.class, overlay, "resourceScope").equals(ClientBrowsePlanner.scopeVersion())) return null;
        var draft = (CraftingService.Draft) read(CraftingPlanOverlay.class, overlay, "draft");
        if (draft == null) return null;
        var intent = (CraftRequest) read(CraftingPlanOverlay.class, overlay, "intent");
        if (!recipe.equals(intent.recipe()) || draft.view().code() != expected
                || draft.view() != read(CraftingPlanOverlay.class, overlay, "displayedView"))
            throw new AssertionError("Expected " + recipe + " " + expected + " " + waitingFor());
        return draft.view();
    }

    private boolean candidateReady(RecipeChoicePage page, int index, CraftingResultCode expected) {
        var code = page.result(page.cards().get(index)).chain();
        if (code == null) return false;
        if (code != expected) throw new AssertionError("Expected candidate " + expected + " " + waitingFor());
        return true;
    }

    private static List<String> rows(CraftingPlanOverlay overlay) throws ReflectiveOperationException {
        return ((List<?>) read(CraftingPlanOverlay.class, overlay, "rows")).stream()
                .map(Component.class::cast).map(Component::getString).toList();
    }

    private static String stoneShortfall() {
        return CraftingPlanOverlay.text("missing", 1, Items.COBBLESTONE.getDescription()).getString();
    }

    // 等待新草稿实际绘制，避免把刷新时保留的旧图误存为新库存的证据。
    // Capture only rendered drafts. A graph kept during refresh can still depict the previous stock.
    private boolean captureStone(Minecraft mc, CraftingPlanOverlay overlay, boolean cobble, boolean coal, String name)
            throws ReflectiveOperationException {
        var view = currentPlan(overlay, stoneRecipe, !cobble ? CraftingResultCode.MISSING_INGREDIENTS
                : coal ? CraftingResultCode.CREATED : CraftingResultCode.MISSING_FUEL);
        if (view == null) return false;
        if (stoneFrame != view) {
            stoneFrame = view;
            frames = 0;
            return false;
        }
        if (frames < 2) return false;
        GraphFlowScenario.checkStone((PlanGraphWidget) read(CraftingPlanOverlay.class, overlay, "graph"), view, cobble, coal);
        require(rows(overlay).stream().filter(stoneShortfall()::equals).count() == (cobble ? 0 : 1),
                "The stone shortage did not follow the actual stock: " + waitingFor());
        shot(mc, "a03-" + name);
        stoneFrame = null;
        return true;
    }

    private boolean stoneMissing(CraftingPlanOverlay overlay) throws ReflectiveOperationException {
        var view = currentPlan(overlay, stoneRecipe, CraftingResultCode.MISSING_INGREDIENTS);
        if (view == null) return false;
        var deficits = view.missing();
        if (deficits.size() != 1 || deficits.getFirst().count() != 1
                || deficits.getFirst().alternatives().stream().noneMatch(stack -> stack.is(Items.COBBLESTONE))
                || rows(overlay).stream().filter(stoneShortfall()::equals).count() != 1)
            throw new AssertionError("Stone should count the missing cobblestone once: " + waitingFor());
        return true;
    }

    // 本场景只查询单次未指定中间路线的结果。按配方 ID 读取生效策略下的条目，未计算不能套用缺料默认值。
    // All requests here are single, unpinned roots. Use the effective book policy and avoid its missing-item fallback before completion.
    private static String bookVerdict(ResourceLocation recipe) {
        return ClientRecipeStatusStore.computed(recipe) ? ClientRecipeStatusStore.reason(recipe).name() : "waiting";
    }

    String waitingFor() {
        var detail = phase + " age=" + age + " frames=" + frames + " ready=" + ClientBrowsePlanner.ready()
                + " scope=" + ClientBrowsePlanner.scopeVersion() + " smelt=" + bookVerdict(SMELT)
                + " stations=" + renderedWorkstations + " progress=" + FurnaceProgressOverlay.current();
        try {
            var grant = (CraftingDetailPayloads.BrowseLease) read(ClientBrowsePlanner.class, null, "grant");
            detail += " lease=" + (grant == null ? "none" : grant.revision() + "/" + grant.resources() + " expires=" + grant.expires());
            if (!CraftingPlanOverlay.active()) return detail + " overlay=closed";
            var overlay = activeOverlay();
            var intent = (CraftRequest) read(CraftingPlanOverlay.class, overlay, "intent");
            var view = (PlanView) read(CraftingPlanOverlay.class, overlay, "displayedView");
            var draft = (CraftingService.Draft) read(CraftingPlanOverlay.class, overlay, "draft");
            return detail + " recipe=" + intent.recipe() + " scopeAtPreview=" + read(CraftingPlanOverlay.class, overlay, "resourceScope")
                    + " pending=" + read(CraftingPlanOverlay.class, overlay, "pending")
                    + " sequence=" + read(CraftingPlanOverlay.class, overlay, "inFlight")
                    + " generation=" + read(CraftingPlanOverlay.class, overlay, "generation")
                    + " book=" + bookVerdict(intent.recipe())
                    + " draft=" + (draft == null ? "waiting" : draft.view().code())
                    + " graph=" + (view == null ? "none" : view.code() + " missing=" + view.missing())
                    + " candidates=" + read(CraftingPlanOverlay.class, overlay, "candidateStates") + " rows=" + rows(overlay);
        } catch (ReflectiveOperationException failure) {
            return detail + " diagnosticUnavailable=" + failure;
        }
    }

    private void next(Phase next) { phase = next; age = frames = 0; renderedScreen = null; }
    private boolean rendered(Minecraft mc) {
        var book = RecipeBookProjection.component(mc.screen);
        if (book != null && book.isVisible()) { book.toggleVisibility(); frames = 0; return false; }
        return renderedScreen == mc.screen && frames >= 2;
    }
    private static void hideBook(Minecraft mc) {
        var book = RecipeBookProjection.component(mc.screen);
        if (book != null && book.isVisible()) book.toggleVisibility();
    }
    private static RecipeButton routeButton(Minecraft mc, ResourceLocation id) {
        var book = RecipeBookProjection.component(mc.screen);
        var page = ((RecipeBookComponentAccessor) book).craftable$getRecipeBookPage();
        return ((RecipeBookPageAccessor) page).craftable$getButtons().stream().filter(button -> button.visible
                && button.getCollection().getRecipes().stream().anyMatch(recipe -> recipe.id().equals(id))).findFirst().orElse(null);
    }

    private static OverlayRecipeComponent vanillaPopup(RecipeBookPage page) throws ReflectiveOperationException {
        return (OverlayRecipeComponent) read(RecipeBookPage.class, page, "overlay");
    }

    private static CraftingPlanOverlay activeOverlay() throws ReflectiveOperationException {
        require(CraftingPlanOverlay.active(), "Recipe details closed unexpectedly");
        return (CraftingPlanOverlay) read(CraftingPlanOverlay.class, null, "current");
    }

    private static void verifyOutputGroup(net.minecraft.client.gui.screens.recipebook.RecipeBookComponent book,
            RecipeCollection collection, Item output, RecipeType<?>... expectedRoutes) {
        var matches = RecipeBookProjection.scope(book).stream().filter(group -> group.getRecipes().stream().anyMatch(
                recipe -> recipe.value().getResultItem(group.registryAccess()).is(output))).toList();
        require(matches.equals(java.util.List.of(collection)), "Duplicate buttons for " + output);
        var routeTypes = collection.getRecipes().stream().map(recipe -> recipe.value().getType()).toList();
        require(routeTypes.containsAll(java.util.List.of(expectedRoutes)), "Merged button lost routes for " + output + ": " + routeTypes);
    }

    private static void pressCreate(Minecraft mc, RecipeButton button) throws ReflectiveOperationException {
        var book = RecipeBookProjection.component(mc.screen);
        var access = (RecipeBookComponentAccessor) book;
        access.craftable$getSearchBox().setFocused(false);
        var page = access.craftable$getRecipeBookPage();
        var hovered = page.getClass().getDeclaredField("hoveredButton");
        hovered.setAccessible(true);
        hovered.set(page, button);
        // 借用原版已绘制按钮的悬停观察点，真正的 C 处理器仍决定配方和请求参数。
        // Borrow the rendered button's hover observation; the actual C handler decides recipe and request fields.
        var key = CraftableKeyMappings.CREATE_ONE.getKey();
        var press = new ScreenEvent.KeyPressed.Pre(mc.screen, key.getValue(), 0, 0);
        RecipeBookInputHandler.onKeyPressed(press);
        RecipeBookInputHandler.onKeyReleased(new ScreenEvent.KeyReleased.Pre(mc.screen, key.getValue(), 0, 0));
        require(press.isCanceled(), "C did not route the selected cooking recipe through recipe-book input");
    }
    private static void shot(Minecraft mc, String name) {
        Screenshot.grab(mc.gameDirectory, "inventory-smoke-furnace-" + name + ".png", mc.getMainRenderTarget(), ignored -> {});
    }
    private static void require(boolean condition, String message) { if (!condition) throw new AssertionError(message); }
}
