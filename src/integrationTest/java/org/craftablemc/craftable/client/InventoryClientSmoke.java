package org.craftablemc.craftable.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.inventory.CraftingScreen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.client.gui.screens.recipebook.GhostRecipe;
import net.minecraft.client.gui.screens.recipebook.RecipeButton;
import net.minecraft.client.gui.screens.recipebook.RecipeBookComponent;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.Difficulty;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.inventory.RecipeBookType;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.client.event.ScreenEvent;
import net.neoforged.neoforge.client.event.ToastAddEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.network.PacketDistributor;
import org.craftablemc.craftable.Craftable;
import org.craftablemc.craftable.api.CraftingResultCode;
import org.craftablemc.craftable.client.recipebook.ClientBrowsePlanner;
import org.craftablemc.craftable.api.CraftingStatus;
import org.craftablemc.craftable.client.menu.AmbientInventoryScreen;
import org.craftablemc.craftable.client.mixin.RecipeBookComponentAccessor;
import org.craftablemc.craftable.client.mixin.RecipeBookPageAccessor;
import org.craftablemc.craftable.client.recipebook.*;
import org.craftablemc.craftable.network.CreateRecipeRequestPayload;

/** 中文：显式启用的真实客户端/网络/渲染验收，不进入生产源集；覆盖临时菜单、输入归还及按钮连续性，不能用替代按钮掩盖失效。
 * English: Opt-in real client/network/render acceptance, excluded from production; checks temporary menus, input returns and button continuity without hiding invalidation behind replacement buttons. */
@EventBusSubscriber(modid = Craftable.MOD_ID, value = Dist.CLIENT)
public final class InventoryClientSmoke {
    private enum Step {
        CONFIGURE_WORLD,
        OPEN_INVENTORY,
        SEARCH_CHEST_STICKS,
        VERIFY_CHEST_PREVIEW,
        VERIFY_FIRST_CREATE,
        VERIFY_REPEAT_CRAFT_AND_FILTER,
        OPEN_NO_TABLE_INVENTORY,
        VERIFY_MISSING_WORKSTATION,
        VERIFY_NO_TABLE_DETAILS,
        CAPTURE_RECIPE_TABS,
        CAPTURE_BADGES,
        STRESS_RECIPE_BOOK,
        OPEN_WORKBENCH,
        SETUP_WORKBENCH_BOOK,
        OPEN_UNLEARNED_DETAILS,
        SELECT_WORKBENCH_GHOST,
        VERIFY_WORKBENCH_GHOST,
        VERIFY_WORKBENCH_PREVIEW,
        VERIFY_WORKBENCH_CREATE,
        SWITCH_TO_CREATIVE,
        VERIFY_CREATIVE_RETURN,
        VERIFY_CREATIVE_REQUEST_ISOLATION,
        REOPEN_SURVIVAL_INVENTORY,
        SWITCH_TO_SPECTATOR,
        VERIFY_SPECTATOR_RETURN,
        VERIFY_SPECTATOR_REQUEST_ISOLATION,
        REOPEN_ADVENTURE_INVENTORY,
        CAPTURE_ADVENTURE_INVENTORY,
        CAPTURE_INVENTORY_GHOST,
        MEASURE_WARM_PREVIEW,
        SETUP_WIDE_EFFECTS,
        VERIFY_WIDE_EFFECTS,
        VERIFY_COMPACT_EFFECTS,
        VERIFY_HUD_RETURN,
        VERIFY_MENU_MOVES,
        VERIFY_LATE_CONFIRMATION,
        VERIFY_FEEDBACK_TOAST,
        VERIFY_FURNACE_PROGRESS,
        VERIFY_MULTIPLE_ORDERS,
        VERIFY_ORDER_CAPACITY,
        VERIFY_FALLBACK_ORDERS,
        VERIFY_FUEL_CHOICE,
        VERIFY_PROCESSING_STATIONS,
        VERIFY_STATION_TABS,
        VERIFY_CHUNK_ORDERS,
        PASSED,
        FAILED
    }
    private static Step step = Step.CONFIGURE_WORLD;
    private static int age;
    private static boolean started;
    private static volatile boolean configured;
    private static volatile String firstCreateOutcome;
    private static long quietSequence;
    private static long previewStart;
    private static int prewarmedCatalogBuilds;
    private static long inventoryOpened;
    private static boolean firstLease, firstPreview;
    private static final RepeatCraftScenario repeatCraft = new RepeatCraftScenario();
    private static final MenuMoveScenario menuMoves = new MenuMoveScenario();
    private static final LateConfirmationScenario lateConfirmation = new LateConfirmationScenario();
    private static final FeedbackToastScenario feedbackToast = new FeedbackToastScenario();
    private static final FurnaceProgressScenario furnaceProgress = new FurnaceProgressScenario();
    private static final ParallelOrderScenario orders = new ParallelOrderScenario();
    private static final FallbackOrderScenario fallback = new FallbackOrderScenario();
    private static final OrderCapacityScenario capacity = new OrderCapacityScenario();
    private static final FuelChoiceScenario fuelChoice = new FuelChoiceScenario();
    private static final ProcessingStationScenario processingStations = new ProcessingStationScenario();
    private static final StationTabsScenario stationTabs = new StationTabsScenario();
    private static final ChunkOrderScenario chunkOrders = new ChunkOrderScenario();
    private static boolean wideEffectsRendered, compactEffectsRendered;
    private static int savedScale = -1;
    private static boolean savedPauseOnLostFocus;
    private static final java.util.List<Long> previewSamples = new java.util.ArrayList<>();
    private static final BlockPos TABLE = new BlockPos(2, -60, 0);
    private static final BlockPos CHEST = new BlockPos(1, -60, 1);
    private static final ResourceLocation STICK = ResourceLocation.withDefaultNamespace("stick");
    private static final ResourceLocation DIAMOND_SWORD = ResourceLocation.withDefaultNamespace("diamond_sword");

    @SubscribeEvent
    public static void tick(ClientTickEvent.Post event) {
        if (!ClientTestRun.enabledFor("inventory") || step == Step.PASSED || step == Step.FAILED) return;
        var mc = Minecraft.getInstance();
        try {
            if (!started) {
                if (!(mc.screen instanceof TitleScreen)) return;
                started = true;
                // 中文：后台窗口不能暂停集成服却继续客户端断言计时，否则超时不代表产品停滞。
                // A background test window must not pause the integrated
                // server while the client keeps counting assertion ticks.
                savedPauseOnLostFocus = mc.options.pauseOnLostFocus;
                mc.options.pauseOnLostFocus = false;
                ClientTestRun.start();
                Craftable.LOGGER.warn("INVENTORY_SMOKE creating isolated test world");
                mc.createWorldOpenFlows().createFreshLevel("craftable-inventory-smoke-" + System.currentTimeMillis(),
                        new LevelSettings("Craftable inventory smoke", GameType.SURVIVAL, false, Difficulty.PEACEFUL,
                                true, new GameRules(), WorldDataConfiguration.DEFAULT),
                        new WorldOptions(42, false, false),
                        access -> access.registryOrThrow(Registries.WORLD_PRESET).getHolderOrThrow(WorldPresets.FLAT)
                                .value().createWorldDimensions(), mc.screen);
                return;
            }
            if (mc.player == null || mc.level == null || mc.getSingleplayerServer() == null) return;
            if (++age > 600) throw new AssertionError("Timeout at step " + step
                    + (step == Step.VERIFY_FURNACE_PROGRESS ? " " + furnaceProgress.waitingFor()
                    : step == Step.VERIFY_MULTIPLE_ORDERS ? " " + orders.waitingFor()
                    : step == Step.VERIFY_FALLBACK_ORDERS ? " " + fallback.waitingFor()
                    : step == Step.VERIFY_ORDER_CAPACITY ? " " + capacity.waitingFor()
                    : step == Step.VERIFY_CHUNK_ORDERS ? " " + chunkOrders.waitingFor()
                    : step == Step.VERIFY_FUEL_CHOICE ? " " + fuelChoice.waitingFor() : ""));
            if (step == Step.CONFIGURE_WORLD) {
                var uuid = mc.player.getUUID();
                mc.getSingleplayerServer().execute(() -> {
                    var player = mc.getSingleplayerServer().getPlayerList().getPlayer(uuid);
                    var level = player.serverLevel();
                    player.teleportTo(0.5, -60, 0.5);
                    level.setBlockAndUpdate(TABLE, Blocks.CRAFTING_TABLE.defaultBlockState());
                    level.setBlockAndUpdate(CHEST, Blocks.CHEST.defaultBlockState());
                    level.setBlockAndUpdate(CHEST.above(), Blocks.AIR.defaultBlockState());
                    ((ChestBlockEntity) level.getBlockEntity(CHEST)).setItem(0, new ItemStack(Items.OAK_PLANKS, 16));
                    player.getInventory().clearContent();
                    player.addEffect(new net.minecraft.world.effect.MobEffectInstance(net.minecraft.world.effect.MobEffects.NIGHT_VISION, 24000));
                    player.addEffect(new net.minecraft.world.effect.MobEffectInstance(net.minecraft.world.effect.MobEffects.MOVEMENT_SPEED, 24000));
                    configured = true;
                });
                advance(Step.OPEN_INVENTORY);
            } else if (step == Step.OPEN_INVENTORY && configured && mc.screen == null) {
                // 首次可操作就打开背包，不等目录，也不等固定 tick。此时不能已有动态授权或搜索。
                // Open at first control without a tick delay or readiness wait. No grant or search should precede this.
                CatalogLifecycleProbe.sample("inventory");
                require(ClientBrowsePlanner.catalogReady() && ClientBrowsePlanner.catalogBuilds() == 1
                                && !ClientBrowsePlanner.ready() && ClientBrowsePlanner.searches() == 0,
                        "Static recipe catalog was not ready in the world before opening inventory, or already granted browse access");
                prewarmedCatalogBuilds = ClientBrowsePlanner.catalogBuilds();
                inventoryOpened = System.nanoTime();
                mc.player.getRecipeBook().setOpen(RecipeBookType.CRAFTING, true);
                mc.player.getRecipeBook().setFiltering(RecipeBookType.CRAFTING, false);
                // 中文：使用真实原版配方书开关；仅改客户端标志会被首个解锁包的服务端设置覆盖，折叠页面并合法停止需求。
                // Match a real vanilla book toggle. A client-only flag is
                // overwritten by the first recipe-unlock packet's server
                // settings, folding the book and intentionally stopping demand.
                mc.getConnection().send(new net.minecraft.network.protocol.game.ServerboundRecipeBookChangeSettingsPacket(
                        RecipeBookType.CRAFTING, true, false));
                mc.setScreen(new InventoryScreen(mc.player));
                advance(Step.SEARCH_CHEST_STICKS);
            } else if (step == Step.SEARCH_CHEST_STICKS && mc.screen instanceof AmbientInventoryScreen screen) {
                var book = screen.getRecipeBookComponent();
                if (!book.isVisible()) book.toggleVisibility();
                ((RecipeBookComponentAccessor) book).craftable$getSearchBox().setValue(Items.STICK.getDescription().getString());
                book.recipesUpdated();
                // 在首次资源回包前检查真实按钮。未计算不能借用缺料回退值。
                // Observe the first real button before its resource reply. Missing evidence is not a shortage.
                var first = button(STICK);
                var state = ClientRecipeStatusStore.lifecycle(STICK);
                var lines = BookTooltipChecks.verifyItem(first);
                Craftable.LOGGER.warn("BOOK_FIRST_OPEN lifecycle={} display={} text={}", state,
                        ClientRecipeStatusStore.hasDisplay(STICK), lines.stream().map(line -> line.getString()).toList());
                if (state == ClientRecipeStatusStore.Lifecycle.PENDING && !ClientRecipeStatusStore.hasDisplay(STICK)) {
                    var spoken = BookTooltipChecks.spoken(first);
                    require(spoken.contains(Component.translatable("tooltip.craftable.pending").getString())
                            && !spoken.contains(Component.translatable("reason.craftable.missing_ingredients").getString()),
                            "First pending button reported a material shortage");
                }
                advance(Step.VERIFY_CHEST_PREVIEW);
            } else if (step == Step.VERIFY_CHEST_PREVIEW) {
                var bamboo = ResourceLocation.withDefaultNamespace("stick_from_bamboo_item");
                if (!firstLease && ClientBrowsePlanner.ready()) {
                    firstLease = true;
                    Craftable.LOGGER.info("FIRST_INVENTORY authorizedMs={}", (System.nanoTime() - inventoryOpened) / 1e6);
                }
                boolean oakKnown = ClientRecipeStatusStore.lifecycle(STICK) == ClientRecipeStatusStore.Lifecycle.KNOWN;
                boolean bambooKnown = ClientRecipeStatusStore.lifecycle(bamboo) == ClientRecipeStatusStore.Lifecycle.KNOWN;
                if (!firstPreview && oakKnown) {
                    firstPreview = true;
                    Craftable.LOGGER.info("FIRST_INVENTORY previewMs={} reason={}", (System.nanoTime() - inventoryOpened) / 1e6,
                            ClientRecipeStatusStore.reason(STICK));
                }
                // 两条路线分别等到首个结论。超限本身也是结论，不能等后续刷新把它盖掉。
                // Check the first verdict on each route. A limited verdict must not be hidden by a later refresh.
                if (oakKnown) require(ClientRecipeStatusStore.reason(STICK) == CraftingResultCode.CREATED,
                        "Chest plank preview: " + ClientRecipeStatusStore.reason(STICK));
                if (bambooKnown) require(ClientRecipeStatusStore.reason(bamboo) == CraftingResultCode.MISSING_INGREDIENTS,
                        "Absent bamboo preview: " + ClientRecipeStatusStore.reason(bamboo));
                if (age <= 80 && (!oakKnown || !bambooKnown)) return;
                var button = button(STICK);
                if (age <= 80 && !bookFrameCurrent()) return;
                Craftable.LOGGER.warn("INVENTORY_CLIENT stick status={} reason={} lifecycle={} generation={} searches={} slices={} builds={} bamboo={}/{}",
                        RecipeButtonTargetResolver.status(button), ClientRecipeStatusStore.reason(STICK),
                        ClientRecipeStatusStore.lifecycle(STICK), ClientRecipeStatusStore.revision(),
                        ClientBrowsePlanner.searches(), ClientBrowsePlanner.slices(), ClientBrowsePlanner.catalogBuilds(),
                        ClientRecipeStatusStore.lifecycle(bamboo), ClientRecipeStatusStore.reason(bamboo));
                require(RecipeButtonTargetResolver.status(button) == CraftingStatus.CRAFTABLE, "Chest-only stick not craftable");
                require(oakKnown && bambooKnown, "Both stick routes must have a verdict on the same snapshot");
                require(button.getCollection().hasCraftable(), "Vanilla collection not craftable");
                require(RecipeButtonTargetResolver.preferredRecipe(button).id().equals(STICK), "Wrong recipe variant selected");
                require(ClientBrowsePlanner.catalogBuilds() == prewarmedCatalogBuilds,
                        "The first browse lease rebuilt the prewarmed recipe catalog");
                Screenshot.grab(mc.gameDirectory, "inventory-smoke-craftable.png", mc.getMainRenderTarget(), ignored -> {});
                ProcessingStationScenario.pressCreate(mc, button);
                advance(Step.VERIFY_FIRST_CREATE);
            } else if (step == Step.VERIFY_FIRST_CREATE && age > 40) {
                if (firstCreateOutcome == null) {
                    firstCreateOutcome = "pending";
                    mc.getSingleplayerServer().execute(() -> {
                        try {
                            var statesField = org.craftablemc.craftable.execution.CraftingSessions.class.getDeclaredField("STATES");
                            statesField.setAccessible(true);
                            var state = ((java.util.Map<?, ?>) statesField.get(null)).get(serverPlayer().getUUID());
                            var lastField = state.getClass().getDeclaredField("last");
                            lastField.setAccessible(true);
                            firstCreateOutcome = String.valueOf(lastField.get(state));
                        } catch (ReflectiveOperationException failure) {
                            firstCreateOutcome = failure.toString();
                        }
                    });
                    return;
                }
                if (firstCreateOutcome.equals("pending")) return;
                require(mc.player.getInventory().countItem(Items.STICK) == 4,
                        "C did not create 4 sticks: " + firstCreateOutcome);
                Craftable.LOGGER.warn("INVENTORY_RECOVERY status={} reason={} lifecycle={} searches={} builds={}",
                        ClientRecipeStatusStore.get(STICK, false), ClientRecipeStatusStore.reason(STICK),
                        ClientRecipeStatusStore.lifecycle(STICK), org.craftablemc.craftable.client.recipebook.ClientBrowsePlanner.searches(),
                        org.craftablemc.craftable.client.recipebook.ClientBrowsePlanner.catalogBuilds());
                require(((AmbientInventoryScreen) mc.screen).getRecipeBookComponent().isVisible(), "Fixture unexpectedly folded recipe book");
                require(ClientRecipeStatusStore.get(STICK, false) == CraftingStatus.CRAFTABLE, "Repeat craft did not recover state");
                mc.player.getRecipeBook().setFiltering(RecipeBookType.CRAFTING, true);
                ((AmbientInventoryScreen) mc.screen).getRecipeBookComponent().recipesUpdated();
                advance(Step.VERIFY_REPEAT_CRAFT_AND_FILTER);
            } else if (step == Step.VERIFY_REPEAT_CRAFT_AND_FILTER && age > 40) {
                if (!repeatCraft.tick(mc)) return;
                require(button(STICK).getCollection().hasCraftable(), "Craftable filter removed chest recipe");
                mc.getSingleplayerServer().execute(() -> mc.getSingleplayerServer().overworld().setBlockAndUpdate(TABLE, Blocks.AIR.defaultBlockState()));
                advance(Step.OPEN_NO_TABLE_INVENTORY);
            } else if (step == Step.OPEN_NO_TABLE_INVENTORY && mc.player.containerMenu == mc.player.inventoryMenu && age > 20) {
                mc.player.getRecipeBook().setFiltering(RecipeBookType.CRAFTING, false);
                mc.player.getRecipeBook().setOpen(RecipeBookType.CRAFTING, true);
                mc.setScreen(new InventoryScreen(mc.player));
                ((RecipeBookComponentAccessor) ((InventoryScreen) mc.screen).getRecipeBookComponent())
                        .craftable$getSearchBox().setValue(Items.DIAMOND_PICKAXE.getDescription().getString());
                ((InventoryScreen) mc.screen).getRecipeBookComponent().recipesUpdated();
                advance(Step.VERIFY_MISSING_WORKSTATION);
            } else if (step == Step.VERIFY_MISSING_WORKSTATION && age == 70) {
                var button = button(ResourceLocation.withDefaultNamespace("diamond_pickaxe"));
                RecipeChoiceChecks.point(button.getX() + 5, button.getY() + 5);
            } else if (step == Step.VERIFY_MISSING_WORKSTATION && age > 80) {
                require(mc.screen instanceof InventoryScreen, "No-table menu was not vanilla 2x2");
                var button = button(ResourceLocation.withDefaultNamespace("diamond_pickaxe"));
                require(RecipeButtonTargetResolver.status(button) == CraftingStatus.BLOCKED, "Pickaxe not blocked without table");
                require(ClientRecipeStatusStore.reason(RecipeButtonTargetResolver.preferredRecipe(button).id())
                        == org.craftablemc.craftable.api.CraftingResultCode.MISSING_WORKSTATION, "Missing workstation reason lost");
                String concise = Component.translatable("tooltip.craftable.blocked_reason",
                        Component.translatable("status.craftable.blocked"),
                        Component.translatable("reason.craftable.missing_workstation")).getString();
                BookTooltipChecks.verifyItem(button);
                var spoken = BookTooltipChecks.spoken(button);
                require(spoken.contains(concise) && spoken.indexOf(concise) == spoken.lastIndexOf(concise),
                        "Missing or repeated workstation reason in narration");
                Screenshot.grab(mc.gameDirectory, "inventory-smoke-item-tooltip.png", mc.getMainRenderTarget(), ignored -> {});
                RecipeChoiceChecks.point(1, 1);
                // 实际 2x2 菜单的 3x3 配方左键打开详情，避免错位的虚影。
                // Left-click a 3x3 recipe through the actual 2x2 menu to check that it opens details.
                require(mc.screen.mouseClicked(button.getX() + 5, button.getY() + 5, 0) && CraftingPlanOverlay.active(),
                        "A 3x3 recipe clicked in 2x2 did not open details");
                advance(Step.VERIFY_NO_TABLE_DETAILS);
            } else if (step == Step.VERIFY_NO_TABLE_DETAILS && age > 5) {
                require(CraftingPlanOverlay.active() && mc.player.containerMenu == mc.player.inventoryMenu,
                        "3x3 detail did not stay on its original 2x2 menu");
                require(ghostRecipe(RecipeBookProjection.component(mc.screen)).getRecipe() == null,
                        "3x3 detail installed a ghost in the 2x2 grid");
                require(mc.player.inventoryMenu.slots.subList(0, 5).stream().allMatch(slot -> slot.getItem().isEmpty()),
                        "Read-only detail changed the 2x2 grid");
                Screenshot.grab(mc.gameDirectory, "inventory-smoke-no-table.png", mc.getMainRenderTarget(), ignored -> {});
                closeDetails(mc);
                BookTabsChecks.verify();
                var book = RecipeBookProjection.component(mc.screen);
                if (!book.isVisible()) book.toggleVisibility();
                ((RecipeBookComponentAccessor) book).craftable$getSearchBox().setValue("");
                book.recipesUpdated();
                BookBrowsingChecks.clickAll(book);
                advance(Step.CAPTURE_RECIPE_TABS);
            } else if (step == Step.CAPTURE_RECIPE_TABS && age > 8) {
                var book = RecipeBookProjection.component(mc.screen);
                switch (age) {
                    case 9 -> {
                        BookBrowsingChecks.verifyDirectory(book);
                        Screenshot.grab(mc.gameDirectory, "inventory-smoke-book-tabs.png", mc.getMainRenderTarget(), ignored -> {});
                        BookBrowsingChecks.addOverflow(book);
                    }
                    case 15 -> {
                        Screenshot.grab(mc.gameDirectory, "inventory-smoke-book-many.png", mc.getMainRenderTarget(), ignored -> {});
                        var next = BookBrowsingChecks.nextArrow(book);
                        RecipeChoiceChecks.point(next.left() + next.width() / 2, next.top() + next.height() / 2);
                    }
                    case 21 -> {
                        Screenshot.grab(mc.gameDirectory, "inventory-smoke-book-hover.png", mc.getMainRenderTarget(), ignored -> {});
                        BookBrowsingChecks.turn(book, 1);
                        RecipeChoiceChecks.point(1, 1);
                    }
                    case 27 -> {
                        Screenshot.grab(mc.gameDirectory, "inventory-smoke-book-last.png", mc.getMainRenderTarget(), ignored -> {});
                        BookBrowsingChecks.turn(book, -1);
                        BookBrowsingChecks.restoreDirectory(book);
                        advance(Step.CAPTURE_BADGES);
                    }
                }
            } else if (step == Step.CAPTURE_BADGES) {
                if (BookBadgeChecks.capture(mc)) {
                    BookFilterChecks.verify(mc);
                    advance(Step.STRESS_RECIPE_BOOK);
                }
            } else if (step == Step.STRESS_RECIPE_BOOK) {
                stressRecipeBook(mc);
                if (age > 200) {
                    BookBrowsingChecks.clickAll(RecipeBookProjection.component(mc.screen));
                    advance(Step.OPEN_WORKBENCH);
                }
            } else if (step == Step.OPEN_WORKBENCH) {
                mc.player.closeContainer();
                mc.getSingleplayerServer().execute(() -> {
                    var player = serverPlayer();
                    var level = player.serverLevel();
                    level.setBlockAndUpdate(TABLE, Blocks.CRAFTING_TABLE.defaultBlockState());
                    player.openMenu(Blocks.CRAFTING_TABLE.defaultBlockState().getMenuProvider(level, TABLE));
                });
                advance(Step.SETUP_WORKBENCH_BOOK);
            } else if (step == Step.SETUP_WORKBENCH_BOOK && mc.screen instanceof CraftingScreen screen) {
                var book = screen.getRecipeBookComponent();
                var sword = mc.level.getRecipeManager().byKey(DIAMOND_SWORD).orElseThrow();
                require(!mc.player.getRecipeBook().contains(sword), "Locked-recipe fallback fixture started with a learned sword");
                var button = searchSword(book);
                require(screen.mouseClicked(button.getX() + 5, button.getY() + 5, 0) && !CraftingPlanOverlay.active()
                        && ghostRecipe(book).getRecipe() == null, "Click reached a replacement before its first frame");
                advance(Step.OPEN_UNLEARNED_DETAILS);
            } else if (step == Step.OPEN_UNLEARNED_DETAILS && age > 5 && mc.screen instanceof CraftingScreen screen) {
                var book = screen.getRecipeBookComponent();
                var button = button(DIAMOND_SWORD);
                require(screen.mouseClicked(button.getX() + 5, button.getY() + 5, 0) && CraftingPlanOverlay.active(),
                        "An unlearned fitting recipe did not open details");
                require(ghostRecipe(book).getRecipe() == null, "An unlearned recipe placed a native ghost");
                closeDetails(mc);
                mc.getSingleplayerServer().execute(() -> {
                    var player = serverPlayer();
                    player.awardRecipes(java.util.List.of(player.serverLevel().getRecipeManager().byKey(DIAMOND_SWORD).orElseThrow()));
                });
                advance(Step.SELECT_WORKBENCH_GHOST);
            } else if (step == Step.SELECT_WORKBENCH_GHOST && mc.screen instanceof CraftingScreen screen) {
                var sword = mc.level.getRecipeManager().byKey(DIAMOND_SWORD).orElseThrow();
                if (!mc.player.getRecipeBook().contains(sword)) return;
                // 同一配方解锁后，真正的原版放置请求应返回合成格虚影。
                // Once learned, the same recipe should get a ghost through the actual vanilla placement request.
                var button = searchSword(screen.getRecipeBookComponent());
                if (((RecipeBookBrowser.Rotation) button).craftable$frame() == null) return;
                require(screen.mouseClicked(button.getX() + 5, button.getY() + 5, 0) && !CraftingPlanOverlay.active(),
                        "A learned fitting recipe left the native ghost path");
                advance(Step.VERIFY_WORKBENCH_GHOST);
            } else if (step == Step.VERIFY_WORKBENCH_GHOST && mc.screen instanceof CraftingScreen screen) {
                var ghost = ghostRecipe(screen.getRecipeBookComponent());
                if (ghost.getRecipe() == null) return;
                require(ghost.getRecipe().id().equals(DIAMOND_SWORD) && ghost.size() > 1,
                        "The workbench did not get the selected sword ghost pattern");
                searchSticks(screen.getRecipeBookComponent());
                advance(Step.VERIFY_WORKBENCH_PREVIEW);
            } else if (step == Step.VERIFY_WORKBENCH_PREVIEW && age > 60) {
                require(button(STICK).getCollection().hasCraftable(), "Physical workbench did not receive enhanced chest state");
                Screenshot.grab(mc.gameDirectory, "inventory-smoke-workbench.png", mc.getMainRenderTarget(), ignored -> {});
                PacketDistributor.sendToServer(new CreateRecipeRequestPayload(STICK, ClientRequestSequence.next(), -1, true, org.craftablemc.craftable.planner.CraftRequest.PartialPolicy.EXPLICIT_SAFE));
                advance(Step.VERIFY_WORKBENCH_CREATE);
            } else if (step == Step.VERIFY_WORKBENCH_CREATE && age > 30) {
                require(mc.player.getInventory().countItem(Items.STICK) == 24, "Physical workbench C failed");
                mc.player.closeContainer();
                mc.setScreen(new InventoryScreen(mc.player));
                advance(Step.SWITCH_TO_CREATIVE);
            } else if (step == Step.SWITCH_TO_CREATIVE && mc.screen instanceof AmbientInventoryScreen) {
                mc.getSingleplayerServer().execute(() -> {
                    var player = serverPlayer();
                    player.containerMenu.getSlot(1).set(new ItemStack(Items.DIAMOND, 3));
                    player.containerMenu.setCarried(new ItemStack(Items.EMERALD, 2));
                    player.containerMenu.broadcastChanges();
                    player.setGameMode(GameType.CREATIVE);
                });
                advance(Step.VERIFY_CREATIVE_RETURN);
            } else if (step == Step.VERIFY_CREATIVE_RETURN && age > 40) {
                require(mc.screen instanceof net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen, "Creative catalog not restored");
                // 中文：原版创造目录客户端拥有 ItemPickerMenu，不能误判为临时 3x3 菜单。
                // Vanilla's creative catalog owns an ItemPickerMenu on the
                // client; it must not be confused with the temporary 3x3 menu.
                require(!(mc.player.containerMenu instanceof org.craftablemc.craftable.menu.AmbientInventoryMenu),
                        "Creative retained temporary menu");
                require(mc.player.getInventory().countItem(Items.DIAMOND) == 3, "Mode switch lost grid");
                require(mc.player.getInventory().countItem(Items.EMERALD) == 2, "Mode switch lost cursor");
                quietSequence = ClientRequestSequence.next();
                advance(Step.VERIFY_CREATIVE_REQUEST_ISOLATION);
            } else if (step == Step.VERIFY_CREATIVE_REQUEST_ISOLATION) {
                require(!RecipeBookProjection.active(), "Creative projection active");
                var key = new net.neoforged.neoforge.client.event.ScreenEvent.KeyPressed.Pre(mc.screen,
                        org.lwjgl.glfw.GLFW.GLFW_KEY_C, 0, 0);
                RecipeBookInputHandler.onKeyPressed(key);
                require(!key.isCanceled(), "Craftable consumed C in creative");
                if (age % 10 == 0) {
                    mc.player.closeContainer();
                    mc.setScreen(new InventoryScreen(mc.player)); // 中文：沿用 E 键相同的原版入口。 English: Same vanilla entry used by E.
                    require(mc.screen instanceof net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen, "Creative E flicker/reopen failure");
                }
                if (age > 80) {
                    require(ClientRequestSequence.next() == quietSequence + 1, "Creative generated Craftable requests");
                    Screenshot.grab(mc.gameDirectory, "inventory-smoke-creative.png", mc.getMainRenderTarget(), ignored -> {});
                    mc.getSingleplayerServer().execute(() -> serverPlayer().setGameMode(GameType.SURVIVAL));
                    advance(Step.REOPEN_SURVIVAL_INVENTORY);
                }
            } else if (step == Step.REOPEN_SURVIVAL_INVENTORY && age > 40) {
                require(mc.screen == null && mc.player.containerMenu == mc.player.inventoryMenu, "Survival return auto-opened crafting");
                mc.setScreen(new InventoryScreen(mc.player));
                advance(Step.SWITCH_TO_SPECTATOR);
            } else if (step == Step.SWITCH_TO_SPECTATOR && mc.screen instanceof AmbientInventoryScreen) {
                mc.getSingleplayerServer().execute(() -> serverPlayer().setGameMode(GameType.SPECTATOR));
                advance(Step.VERIFY_SPECTATOR_RETURN);
            } else if (step == Step.VERIFY_SPECTATOR_RETURN && age > 40) {
                require(mc.screen == null && mc.player.containerMenu == mc.player.inventoryMenu, "Spectator retained custom screen/menu");
                require(!RecipeBookProjection.active(), "Spectator projection active");
                quietSequence = ClientRequestSequence.next();
                advance(Step.VERIFY_SPECTATOR_REQUEST_ISOLATION);
            } else if (step == Step.VERIFY_SPECTATOR_REQUEST_ISOLATION && age > 40) {
                require(ClientRequestSequence.next() == quietSequence + 1, "Spectator generated Craftable requests");
                mc.getSingleplayerServer().execute(() -> serverPlayer().setGameMode(GameType.ADVENTURE));
                advance(Step.REOPEN_ADVENTURE_INVENTORY);
            } else if (step == Step.REOPEN_ADVENTURE_INVENTORY && age > 40) {
                require(mc.screen == null, "Adventure return auto-opened inventory");
                mc.setScreen(new InventoryScreen(mc.player));
                advance(Step.CAPTURE_ADVENTURE_INVENTORY);
            } else if (step == Step.CAPTURE_ADVENTURE_INVENTORY && mc.screen instanceof AmbientInventoryScreen && age > 30) {
                Screenshot.grab(mc.gameDirectory, "inventory-smoke-inventory.png", mc.getMainRenderTarget(), ignored -> {});
                showSwordGhost(((AmbientInventoryScreen) mc.screen).getRecipeBookComponent());
                advance(Step.CAPTURE_INVENTORY_GHOST);
            } else if (step == Step.CAPTURE_INVENTORY_GHOST && age > 20) {
                // 中文：在真实渲染帧后截图，不在刚设幽灵配方的 tick 截图；用工作台图比较紧凑输出布局。
                // Capture after rendered frames, not in the tick that sets up
                // the ghost. Compare compact output against the workbench shot.
                Screenshot.grab(mc.gameDirectory, "inventory-smoke-inventory-ghost.png", mc.getMainRenderTarget(), ignored -> {});
                searchSticks(((AmbientInventoryScreen) mc.screen).getRecipeBookComponent());
                advance(Step.MEASURE_WARM_PREVIEW);
            } else if (step == Step.MEASURE_WARM_PREVIEW) {
                if (previewStart == 0) {
                    RecipeBookStatusHandler.afterCreate(STICK);
                    previewStart = System.nanoTime();
                } else if (ClientRecipeStatusStore.lifecycle(STICK) == ClientRecipeStatusStore.Lifecycle.KNOWN
                        && ClientRecipeStatusStore.reason(STICK) != org.craftablemc.craftable.api.CraftingResultCode.SEARCH_BUDGET_EXCEEDED) {
                    previewSamples.add(System.nanoTime() - previewStart);
                    previewStart = 0;
                    if (previewSamples.size() < 40) return;
                    previewSamples.sort(Long::compare);
                    Craftable.LOGGER.warn("INVENTORY_PREVIEW warm_stick samples=40 p50={}ms p95={}ms max={}ms (invalidate through real network to known client state)",
                            previewSamples.get(19)/1e6, previewSamples.get(37)/1e6, previewSamples.get(39)/1e6);
                    require(previewSamples.get(37) <= 500_000_000L, "Warm visible target exceeded P95 500 ms");
                    advance(Step.SETUP_WIDE_EFFECTS);
                }
            } else if (step == Step.SETUP_WIDE_EFFECTS) {
                savedScale = mc.options.guiScale().get();
                mc.getWindow().setWindowed(1280, 960);
                mc.options.guiScale().set(2); mc.resizeDisplay();
                wideEffectsRendered = false;
                advance(Step.VERIFY_WIDE_EFFECTS);
            } else if (step == Step.VERIFY_WIDE_EFFECTS && age > 30) {
                require(((AmbientInventoryScreen) mc.screen).canSeeEffects() && wideEffectsRendered,
                        "Vanilla wide effect renderer/HUD suppression not reached");
                Screenshot.grab(mc.gameDirectory, "inventory-smoke-effects-wide.png", mc.getMainRenderTarget(), ignored -> {});
                mc.options.guiScale().set(3); mc.resizeDisplay();
                compactEffectsRendered = false;
                advance(Step.VERIFY_COMPACT_EFFECTS);
            } else if (step == Step.VERIFY_COMPACT_EFFECTS && age > 30) {
                require(((AmbientInventoryScreen) mc.screen).canSeeEffects() && compactEffectsRendered,
                        "Vanilla compact effect renderer/HUD suppression not reached");
                Screenshot.grab(mc.gameDirectory, "inventory-smoke-effects-compact.png", mc.getMainRenderTarget(), ignored -> {});
                mc.player.closeContainer();
                advance(Step.VERIFY_HUD_RETURN);
            } else if (step == Step.VERIFY_HUD_RETURN && age > 20) {
                require(mc.screen == null && mc.player.getActiveEffects().size() == 2, "Closing inventory changed active effects");
                Screenshot.grab(mc.gameDirectory, "inventory-smoke-effects-hud.png", mc.getMainRenderTarget(), ignored -> {});
                mc.options.guiScale().set(savedScale);
                advance(Step.VERIFY_MENU_MOVES);
            } else if (step == Step.VERIFY_MENU_MOVES) {
                if (!menuMoves.tick(mc)) return;
                advance(Step.VERIFY_LATE_CONFIRMATION);
            } else if (step == Step.VERIFY_LATE_CONFIRMATION) {
                if (!lateConfirmation.tick(mc)) return;
                advance(Step.VERIFY_FEEDBACK_TOAST);
            } else if (step == Step.VERIFY_FEEDBACK_TOAST) {
                if (!feedbackToast.tick(mc)) return;
                advance(Step.VERIFY_FURNACE_PROGRESS);
            } else if (step == Step.VERIFY_FURNACE_PROGRESS) {
                if (!furnaceProgress.tick(mc)) return;
                advance(Step.VERIFY_MULTIPLE_ORDERS);
            } else if (step == Step.VERIFY_MULTIPLE_ORDERS) {
                if (!orders.tick(mc)) return;
                advance(Step.VERIFY_ORDER_CAPACITY);
            } else if (step == Step.VERIFY_ORDER_CAPACITY) {
                if (!capacity.tick(mc)) return;
                advance(Step.VERIFY_FALLBACK_ORDERS);
            } else if (step == Step.VERIFY_FALLBACK_ORDERS) {
                if (!fallback.tick(mc)) return;
                advance(Step.VERIFY_FUEL_CHOICE);
            } else if (step == Step.VERIFY_FUEL_CHOICE) {
                if (!fuelChoice.tick(mc)) return;
                advance(Step.VERIFY_PROCESSING_STATIONS);
            } else if (step == Step.VERIFY_PROCESSING_STATIONS) {
                if (!processingStations.tick(mc)) return;
                advance(Step.VERIFY_STATION_TABS);
            } else if (step == Step.VERIFY_STATION_TABS) {
                if (!stationTabs.tick(mc)) return;
                advance(Step.VERIFY_CHUNK_ORDERS);
            } else if (step == Step.VERIFY_CHUNK_ORDERS) {
                if (!chunkOrders.tick(mc)) return;
                Craftable.LOGGER.warn("INVENTORY_SMOKE PASS: inventory layout and sword ghost, chest preview/filter/create, 200 ticks tab/index stress, physical workbench ghost, repeated creative E without requests, mode-switch returns, spectator isolation, explicit survival/adventure reopen, native wide/compact effects and HUD return, failure toast reuse, furnace progress/delivery, and native workstation browsing and brewing");
                ClientTestRun.pass();
                step = Step.PASSED;
                mc.options.pauseOnLostFocus = savedPauseOnLostFocus;
                mc.stop();
            }
        } catch (Throwable failure) {
            try { repeatCraft.close(); } catch (Throwable cleanup) { failure.addSuppressed(cleanup); }
            try { lateConfirmation.close(); } catch (Throwable cleanup) { failure.addSuppressed(cleanup); }
            try { furnaceProgress.close(); } catch (Throwable cleanup) { failure.addSuppressed(cleanup); }
            try { orders.close(mc); } catch (Throwable cleanup) { failure.addSuppressed(cleanup); }
            try { fallback.close(mc); } catch (Throwable cleanup) { failure.addSuppressed(cleanup); }
            try { capacity.close(mc); } catch (Throwable cleanup) { failure.addSuppressed(cleanup); }
            try { chunkOrders.close(mc); } catch (Throwable cleanup) { failure.addSuppressed(cleanup); }
            try { processingStations.close(mc); } catch (Throwable cleanup) { failure.addSuppressed(cleanup); }
            try { stationTabs.close(mc); } catch (Throwable cleanup) { failure.addSuppressed(cleanup); }
            if (savedScale >= 0) mc.options.guiScale().set(savedScale);
            if (started) mc.options.pauseOnLostFocus = savedPauseOnLostFocus;
            ClientTestRun.fail();
            Craftable.LOGGER.error("INVENTORY_SMOKE FAIL step " + step, failure);
            step = Step.FAILED;
            mc.stop();
        }
    }
    @SubscribeEvent public static void effects(net.neoforged.neoforge.client.event.ScreenEvent.RenderInventoryMobEffects event) {
        if (!ClientTestRun.enabledFor("inventory") || !(event.getScreen() instanceof AmbientInventoryScreen)) return;
        // 中文：观察真实原版渲染器，不另造测试专用效果布局。
        // Observe the real vanilla renderer; don't implement a test-only effect layout.
        if (event.isCompact()) compactEffectsRendered = true;
        else wideEffectsRendered = true;
    }
    @SubscribeEvent public static void toastAdded(ToastAddEvent event) {
        if (step == Step.VERIFY_FEEDBACK_TOAST) feedbackToast.added(event.getToast());
    }
    private static long renderedBookRevision = -1;
    // 求解在 tick 内发布结论。数量、颜色和按键目标要等同一帧画出来再一起核对。
    // A verdict can arrive between frames. Check yield, color and input against the same actual draw.
    static boolean bookFrameCurrent() {
        return renderedBookRevision == ClientRecipeStatusStore.presentationRevision();
    }

    @SubscribeEvent public static void frameRendered(RenderFrameEvent.Post event) {
        if (ClientTestRun.enabledFor("inventory") && !Minecraft.getInstance().options.hideGui)
            renderedBookRevision = ClientRecipeStatusStore.presentationRevision();
        if (step == Step.VERIFY_FEEDBACK_TOAST && !Minecraft.getInstance().options.hideGui) feedbackToast.rendered();
        if (step == Step.VERIFY_FURNACE_PROGRESS && !Minecraft.getInstance().options.hideGui) furnaceProgress.rendered();
        if (step == Step.VERIFY_MULTIPLE_ORDERS && !Minecraft.getInstance().options.hideGui) orders.rendered();
        if (step == Step.VERIFY_ORDER_CAPACITY && !Minecraft.getInstance().options.hideGui) capacity.rendered();
        if (step == Step.VERIFY_FUEL_CHOICE && !Minecraft.getInstance().options.hideGui) fuelChoice.rendered();
        if (step == Step.VERIFY_STATION_TABS && !Minecraft.getInstance().options.hideGui) stationTabs.rendered();
    }
    private static void advance(Step next) {
        step = next;
        age = 0;
        Craftable.LOGGER.warn("INVENTORY_SMOKE step {}", step);
    }
    private static void showSwordGhost(RecipeBookComponent book) {
        var mc = Minecraft.getInstance();
        // 中文：夹具仅用于渲染，不放置合成配方或修改库存。
        // Rendering-only fixture; no crafting placement or inventory mutation.
        book.setupGhostRecipe(mc.level.getRecipeManager()
                .byKey(DIAMOND_SWORD).orElseThrow(), mc.player.containerMenu.slots);
    }
    private static RecipeButton searchSword(RecipeBookComponent book) {
        if (!book.isVisible()) book.toggleVisibility();
        Minecraft.getInstance().player.getRecipeBook().setFiltering(RecipeBookType.CRAFTING, false);
        ((RecipeBookComponentAccessor) book).craftable$getSearchBox().setValue(Items.DIAMOND_SWORD.getDescription().getString());
        book.recipesUpdated();
        var button = button(DIAMOND_SWORD);
        require(button.getRecipe() != null && button.getRecipe().id().equals(DIAMOND_SWORD), "Diamond sword recipe was not visible");
        return button;
    }
    static GhostRecipe ghostRecipe(RecipeBookComponent book) throws ReflectiveOperationException {
        var field = RecipeBookComponent.class.getDeclaredField("ghostRecipe");
        field.setAccessible(true);
        return (GhostRecipe) field.get(book);
    }
    private static void closeDetails(Minecraft mc) {
        var escape = new ScreenEvent.KeyPressed.Pre(mc.screen, org.lwjgl.glfw.GLFW.GLFW_KEY_ESCAPE, 0, 0);
        NeoForge.EVENT_BUS.post(escape);
        require(escape.isCanceled() && !CraftingPlanOverlay.active(), "Details did not close back to the original menu");
    }
    private static net.minecraft.server.level.ServerPlayer serverPlayer() {
        var mc = Minecraft.getInstance();
        return mc.getSingleplayerServer().getPlayerList().getPlayer(mc.player.getUUID());
    }
    private static void searchSticks(RecipeBookComponent book) {
        if (!book.isVisible()) book.toggleVisibility();
        Minecraft.getInstance().player.getRecipeBook().setFiltering(RecipeBookType.CRAFTING, false);
        ((RecipeBookComponentAccessor) book).craftable$getSearchBox().setValue(Items.STICK.getDescription().getString());
        book.recipesUpdated();
    }
    private static void require(boolean condition, String description) { if (!condition) throw new AssertionError(description); }
    private static void stressRecipeBook(Minecraft mc) throws ReflectiveOperationException {
        var book = RecipeBookProjection.component(mc.screen);
        var accessor = (RecipeBookComponentAccessor) book;
        accessor.craftable$getSearchBox().setValue(age % 5 == 0 ? Items.STICK.getDescription().getString() : "");
        mc.player.getRecipeBook().setFiltering(RecipeBookType.CRAFTING, age % 3 == 0);
        book.recipesUpdated();
        BookBrowsingChecks.stressTab(book, age);
        // 中文：反射限于开发夹具，用集合重绑后残留的前动画帧索引重现历史越界反例。
        // Reflection is confined to this development-only harness. Deliberately
        // reproduce a previous animation frame's index after a collection rebind.
        var indexField = RecipeButton.class.getDeclaredField("currentIndex");
        indexField.setAccessible(true);
        for (var button : ((RecipeBookPageAccessor) accessor.craftable$getRecipeBookPage()).craftable$getButtons()) {
            if (!button.visible) continue;
            indexField.setInt(button, 9);
            RecipeButtonTargetResolver.status(button);
            button.getRecipe();
            RecipeButtonTargetResolver.preferredRecipe(button);
            button.getRecipe();
            indexField.setInt(button, 3);
            button.getTooltipText();
        }
    }
    static RecipeButton button(ResourceLocation id) {
        var book = RecipeBookProjection.component(Minecraft.getInstance().screen);
        require(book != null, "No recipe book");
        var page = ((RecipeBookComponentAccessor) book).craftable$getRecipeBookPage();
        return ((RecipeBookPageAccessor) page).craftable$getButtons().stream().filter(b -> b.visible
                && b.getCollection().getRecipes().stream().anyMatch(recipe -> recipe.id().equals(id))).findFirst()
                .orElseThrow(() -> new AssertionError("No visible recipe button for " + id));
    }
}
