package org.craftablemc.craftable.client;

import java.lang.reflect.Field;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.client.gui.screens.recipebook.RecipeBookComponent;
import net.minecraft.client.gui.screens.recipebook.RecipeButton;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.inventory.RecipeBookType;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.neoforged.neoforge.client.event.ScreenEvent;
import net.neoforged.neoforge.common.ModConfigSpec;
import net.neoforged.neoforge.common.NeoForge;
import org.craftablemc.craftable.Craftable;
import org.craftablemc.craftable.api.CraftingResultCode;
import org.craftablemc.craftable.api.CraftingStatus;
import org.craftablemc.craftable.client.menu.AmbientInventoryScreen;
import org.craftablemc.craftable.client.mixin.RecipeBookComponentAccessor;
import org.craftablemc.craftable.client.mixin.RecipeBookPageAccessor;
import org.craftablemc.craftable.client.recipebook.*;
import org.craftablemc.craftable.config.CraftableClientConfig;
import org.craftablemc.craftable.execution.CraftingService;
import org.craftablemc.craftable.network.CraftingDetailPayloads;
import org.craftablemc.craftable.planner.CraftRequest;

/** 中文：规划入口中的输出变体反例；仅控制动画时钟，真实 C/Shift+C、根命中、选卡与确认仍走 UI/网络。
 * English: One planning-entry module. Only the animation clock is controlled; actual
 * C/Shift+C, root hit-testing, card selection and confirmation use UI/network. */
final class OutputVariantScenario {
    private static final ResourceLocation OAK = id("oak_boat"), BIRCH = id("birch_boat"), SPRUCE = id("spruce_boat");
    private enum Phase {
        CONFIGURE_VARIANT_RESOURCES,
        OPEN_INVENTORY,
        SEARCH_BOAT_VARIANTS,
        CHECK_SEPARATE_OUTPUTS,
        CHECK_EXACT_SEARCH,
        CHECK_SPLIT_BADGE,
        CHECK_FAVORITE,
        CHECK_MERGED_SEARCH,
        CHECK_GROUP_BIRCH,
        CHECK_GROUP_OAK,
        REMOVE_FAVORITE,
        CHECK_REMOVED_BADGE,
        CAPTURE_OTHER_VARIANT_COLOR,
        CLEAR_VARIANT_RESOURCES,
        CAPTURE_BLOCKED_COLOR,
        RESTORE_VARIANT_RESOURCES,
        CRAFT_DISPLAYED_BIRCH_VARIANT,
        VERIFY_BIRCH_AND_OPEN_DETAILS,
        OPEN_MATERIAL_CHOICES,
        APPLY_MATERIAL_CHOICE,
        CHECK_MATERIAL_PIN,
        CONFIRM_AUTO,
        OPEN_ROOT_CHOICES,
        CAPTURE_ROOT_CHOICES,
        APPLY_OAK_ROOT_VARIANT,
        PREVIEW_OAK,
        RAPID_SWITCH,
        REVIEW_AND_CONFIRM_OAK_VARIANT,
        VERIFY_OAK_COMMIT
    }
    private Phase phase = Phase.CONFIGURE_VARIANT_RESOURCES;
    private int age;
    private long detailsBefore;
    private CraftingService.Draft birchDraft;
    private volatile boolean configured;
    private Consumer<ScreenEvent.Render.Post> captureListener;
    private boolean captured;
    private AssertionError captureFailure;
    private int alternativePixel;
    private ModConfigSpec.BooleanValue mergeOption;
    private boolean originalMerge;
    private final Map<Item, Boolean> originalFavorites = new LinkedHashMap<>();

    boolean tick(Minecraft mc) throws Exception {
        try { return advance(mc); }
        catch (Exception | Error failure) {
            cancelCapture();
            throw failure;
        }
    }

    private boolean advance(Minecraft mc) throws Exception {
        if (captureFailure != null) throw captureFailure;
        if (++age > 600) throw new AssertionError("Variant timeout phase=" + phase);
        if (phase == Phase.CONFIGURE_VARIANT_RESOURCES) {
            mergeOption = CraftableClientConfig.SPEC.getValues().get(List.of("presentation", "mergeGroupedRecipes"));
            originalMerge = mergeOption.get();
            require(mergeOption.getDefault(), "The default must rotate grouped products");
            mergeOption.set(false);
            mc.setScreen(null);
            mc.getSingleplayerServer().execute(() -> {
                var p = mc.getSingleplayerServer().getPlayerList().getPlayer(mc.player.getUUID());
                p.closeContainer(); p.setGameMode(GameType.SURVIVAL);
                p.getInventory().clearContent();
                p.getInventory().setItem(0, new ItemStack(Items.OAK_PLANKS, 10));
                p.getInventory().setItem(1, new ItemStack(Items.BIRCH_PLANKS, 10));
                ((ChestBlockEntity) p.serverLevel().getBlockEntity(new BlockPos(1, -60, 1))).clearContent();
                p.serverLevel().setBlockAndUpdate(new BlockPos(2, -60, 0), Blocks.CRAFTING_TABLE.defaultBlockState());
                p.awardRecipes(p.serverLevel().getRecipeManager().getRecipes());
                p.containerMenu.broadcastChanges(); configured = true;
            });
            next(Phase.OPEN_INVENTORY); return false;
        }
        if (phase == Phase.OPEN_INVENTORY && configured && age > 30 && mc.gameMode.getPlayerMode() == GameType.SURVIVAL) {
            mc.setScreen(new InventoryScreen(mc.player)); next(Phase.SEARCH_BOAT_VARIANTS); return false;
        }
        if (phase == Phase.SEARCH_BOAT_VARIANTS && mc.screen instanceof AmbientInventoryScreen) {
            var book = RecipeBookProjection.component(mc.screen);
            if (!book.isVisible()) book.toggleVisibility();
            mc.player.getRecipeBook().setFiltering(RecipeBookType.CRAFTING, false);
            mc.getConnection().send(new net.minecraft.network.protocol.game.ServerboundRecipeBookChangeSettingsPacket(
                    RecipeBookType.CRAFTING, true, false));
            search(book, "boat");
            BookBrowsingChecks.clickAll(book);
            next(Phase.CHECK_SEPARATE_OUTPUTS); return false;
        }
        if (phase == Phase.CHECK_SEPARATE_OUTPUTS && age > 10) {
            var book = RecipeBookProjection.component(mc.screen);
            var boats = visibleButtons(book);
            if (!captured && captureListener == null) BookBrowsingChecks.verifyDemand(book, "boat-split");
            for (var id : List.of(OAK, BIRCH, SPRUCE)) {
                var matching = boats.stream().filter(b -> b.getCollection().getRecipes().stream()
                        .anyMatch(recipe -> recipe.id().equals(id))).toList();
                require(matching.size() == 1, "Expected one visible button for " + id);
                checkSingleFrame(matching.getFirst(), id);
            }
            if (!captureChoicePage("recipe-book-boat-separated")) return false;
            // 改变显示方式时仍留在刚才看的白桦木船上，切回后不丢成员。
            // Preserve the exact hovered product across split/group changes.
            hover(mc, boatButton(mc));
            mergeOption.set(true);
            book.recipesUpdated();
            require(boatButton(mc).getRecipe().id().equals(BIRCH), "Grouping silently changed the hovered boat");
            mergeOption.set(false);
            book.recipesUpdated();
            search(book, BIRCH.toString());
            next(Phase.CHECK_EXACT_SEARCH); return false;
        }
        if (phase == Phase.CHECK_EXACT_SEARCH && age > 5) {
            var book = RecipeBookProjection.component(mc.screen);
            var birch = onlyBirch(book);
            if ((float) read(birch, "animationTime") > 0) return false;
            for (var item : List.of(Items.BIRCH_BOAT, Items.OAK_BOAT)) {
                var output = new ItemStack(item);
                boolean saved = RecipeFavorites.contains(output);
                originalFavorites.put(item, saved);
                if (saved) require(RecipeFavorites.toggle(output), "Cannot prepare favorite fixture");
            }
            toggleFavorite(book, birch, true);
            captureBadge(mc, birch, BIRCH, true, "recipe-book-star-split");
            next(Phase.CHECK_SPLIT_BADGE); return false;
        }
        if (phase == Phase.CHECK_SPLIT_BADGE && captured) {
            captured = false;
            BookBrowsingChecks.clickFavorites(RecipeBookProjection.component(mc.screen));
            next(Phase.CHECK_FAVORITE); return false;
        }
        if (phase == Phase.CHECK_FAVORITE && age > 5) {
            var book = RecipeBookProjection.component(mc.screen);
            onlyBirch(book);
            if (!captured && captureListener == null) BookBrowsingChecks.verifyDemand(book, "birch-favorite");
            if (!captureChoicePage("recipe-book-birch-favorite")) return false;
            mergeOption.set(true);
            book.recipesUpdated();
            next(Phase.CHECK_MERGED_SEARCH); return false;
        }
        if (phase == Phase.CHECK_MERGED_SEARCH && age > 5) {
            // 先过滤再轮播。只匹配白桦木船时，即使开启合并也不能混进其他材质。
            // Group after filtering. A birch-only match must never rotate through other boat materials.
            var book = RecipeBookProjection.component(mc.screen);
            if (!ClientBrowsePlanner.ready() || ClientRecipeStatusStore.lifecycle(BIRCH) != ClientRecipeStatusStore.Lifecycle.KNOWN)
                return false;
            mc.player.getRecipeBook().setFiltering(RecipeBookType.CRAFTING, true);
            book.recipesUpdated();
            onlyBirch(book);
            mc.player.getRecipeBook().setFiltering(RecipeBookType.CRAFTING, false);
            book.recipesUpdated();
            BookBrowsingChecks.clickAll(book);
            search(book, "boat");
            next(Phase.CHECK_GROUP_BIRCH); return false;
        }
        if (phase == Phase.CHECK_GROUP_BIRCH || phase == Phase.CHECK_GROUP_OAK) {
            var button = boatButton(mc);
            if (!captured) {
                if (captureListener != null || (float) read(button, "animationTime") > 0) return false;
                boolean birch = phase == Phase.CHECK_GROUP_BIRCH;
                captureBadge(mc, button, birch ? BIRCH : OAK, birch,
                        birch ? "recipe-book-star-group-birch" : "recipe-book-star-group-oak");
                return false;
            }
            captured = false;
            if (phase == Phase.CHECK_GROUP_BIRCH) {
                next(Phase.CHECK_GROUP_OAK); return false;
            }
            var book = RecipeBookProjection.component(mc.screen);
            search(book, BIRCH.toString());
            BookBrowsingChecks.clickFavorites(book);
            // 同一帧的旧坐标不能取消刚顶上来、尚未画出的白桦木船。
            // The stale mouse position cannot remove the unseen birch boat in the same frame.
            toggleFavorite(book, onlyBirch(book), true);
            next(Phase.REMOVE_FAVORITE); return false;
        }
        if (phase == Phase.REMOVE_FAVORITE && age > 5) {
            var book = RecipeBookProjection.component(mc.screen);
            toggleFavorite(book, onlyBirch(book), false);
            require(visibleButtons(book).isEmpty(), "Unfavoriting left a matching button on the favorites tab");
            BookBrowsingChecks.clickAll(book);
            captureBadge(mc, onlyBirch(book), BIRCH, false, "recipe-book-star-removed");
            next(Phase.CHECK_REMOVED_BADGE); return false;
        }
        if (phase == Phase.CHECK_REMOVED_BADGE && captured) {
            captured = false;
            search(RecipeBookProjection.component(mc.screen), "boat");
            next(Phase.CAPTURE_OTHER_VARIANT_COLOR); return false;
        }
        if (phase == Phase.CAPTURE_OTHER_VARIANT_COLOR && age > 30 && variantsKnown()
                && ClientRecipeStatusStore.display(OAK, false) == CraftingStatus.CRAFTABLE
                && ClientRecipeStatusStore.display(BIRCH, false) == CraftingStatus.CRAFTABLE) {
            var button = boatButton(mc);
            if (captureListener == null && !captured)
                BookBrowsingChecks.verifyDemand(RecipeBookProjection.component(mc.screen), "boat-grouped");
            require(project(button, BIRCH).visual() == RecipeButtonVisualState.CRAFTABLE, "Craftable material lost its green state");
            show(button, SPRUCE);
            var spruce = project(button, SPRUCE);
            require(spruce.visual() == RecipeButtonVisualState.OTHER_VARIANT_CRAFTABLE
                    && spruce.badge() == RecipeButtonPresentation.Badge.BLOCKED,
                    "Blocked spruce did not distinguish another craftable output");
            require(spruce.recipe().id().equals(SPRUCE), "Color selected a different output");
            // 中文：仅收窄显示投影输入，防止借用列表外的集合成功；这不冒充真实筛选操作。
            // Narrow only the projection input to catch collection-wide successes leaking in; this is not a real filter interaction.
            var single = (RecipeBookEntry) RecipeBookProjection.scope(RecipeBookProjection.component(mc.screen)).stream()
                    .filter(entry -> entry.getRecipes().contains(spruce.recipe())).findFirst().orElseThrow();
            require(single.presentation(spruce.displayed()).visual() == RecipeButtonVisualState.BLOCKED,
                    "An output outside the rotation changed the current target's color");
            if (captureListener == null && !captured) {
                // 中文：只撤销同一作用域的本地授权，确认陈旧的其它材质绿态不能生成粉色；这不是自然网络故障。
                // English: Revoke local authority in the same scope so stale alternate green cannot create pink; this is not a natural network failure.
                try {
                    ClientRecipeStatusStore.authorizeLocal(false);
                    var refreshing = project(button, SPRUCE);
                    require(refreshing.visual() != RecipeButtonVisualState.OTHER_VARIANT_CRAFTABLE
                            && refreshing.badge() == RecipeButtonPresentation.Badge.CHECKING && refreshing.reason() == null,
                            "Expired alternate verdict still advertised another craftable material");
                } finally { ClientRecipeStatusStore.authorizeLocal(true); }
                capture(mc, button, RecipeButtonVisualState.OTHER_VARIANT_CRAFTABLE, "recipe-button-other-variant");
            }
            if (captured) {
                captured = false; configured = false;
                mc.getSingleplayerServer().execute(() -> { stock(mc, false); configured = true; });
                next(Phase.CLEAR_VARIANT_RESOURCES);
            }
            return false;
        }
        if (phase == Phase.CLEAR_VARIANT_RESOURCES && configured && age > 10 && variantsKnown()
                && mc.player.getInventory().countItem(Items.OAK_PLANKS) == 0
                && mc.player.getInventory().countItem(Items.BIRCH_PLANKS) == 0
                && ClientRecipeStatusStore.display(OAK, false) == CraftingStatus.BLOCKED
                && ClientRecipeStatusStore.display(BIRCH, false) == CraftingStatus.BLOCKED) {
            next(Phase.CAPTURE_BLOCKED_COLOR); return false;
        }
        if (phase == Phase.CAPTURE_BLOCKED_COLOR && variantsKnown()) {
            var button = boatButton(mc); show(button, SPRUCE);
            require(project(button, SPRUCE).visual() == RecipeButtonVisualState.BLOCKED,
                    "A button with no craftable output kept the other-variant state");
            if (captureListener == null && !captured)
                capture(mc, button, RecipeButtonVisualState.BLOCKED, "recipe-button-blocked");
            if (captured) {
                captured = false; configured = false;
                mc.getSingleplayerServer().execute(() -> { stock(mc, true); configured = true; });
                next(Phase.RESTORE_VARIANT_RESOURCES);
            }
            return false;
        }
        if (phase == Phase.RESTORE_VARIANT_RESOURCES && configured && age > 10 && variantsKnown()
                && mc.player.getInventory().countItem(Items.OAK_PLANKS) == 10
                && mc.player.getInventory().countItem(Items.BIRCH_PLANKS) == 10
                && ClientRecipeStatusStore.display(OAK, false) == CraftingStatus.CRAFTABLE
                && ClientRecipeStatusStore.display(BIRCH, false) == CraftingStatus.CRAFTABLE) {
            next(Phase.CRAFT_DISPLAYED_BIRCH_VARIANT); return false;
        }
        if (phase == Phase.CRAFT_DISPLAYED_BIRCH_VARIANT && age > 30 && ClientBrowsePlanner.ready()
                && ClientRecipeStatusStore.lifecycle(BIRCH) == ClientRecipeStatusStore.Lifecycle.KNOWN
                && ClientRecipeStatusStore.lifecycle(SPRUCE) == ClientRecipeStatusStore.Lifecycle.KNOWN) {
            var button = boatButton(mc);
            var spruce = project(button, SPRUCE);
            require(spruce.recipe().id().equals(SPRUCE) && spruce.badge() != RecipeButtonPresentation.Badge.CRAFTABLE,
                    "Unavailable output inherited oak's identity or green status");
            show(button, BIRCH);
            if (!drawn(button, BIRCH)) return false;
            hover(mc, button); key(0); next(Phase.VERIFY_BIRCH_AND_OPEN_DETAILS); return false;
        }
        if (phase == Phase.VERIFY_BIRCH_AND_OPEN_DETAILS && age > 25 && mc.player.getInventory().countItem(Items.BIRCH_BOAT) == 1) {
            require(mc.player.getInventory().countItem(Items.OAK_BOAT) == 0, "C produced wrong boat");
            require(mc.player.getInventory().countItem(Items.BIRCH_PLANKS) == 5
                    && mc.player.getInventory().countItem(Items.OAK_PLANKS) == 10, "C used wrong material/cost");
            var button = boatButton(mc); show(button, BIRCH);
            if (!drawn(button, BIRCH)) return false;
            hover(mc, button);
            detailsBefore = org.craftablemc.craftable.network.CraftablePayloadHandlers.detailRequests();
            key(org.lwjgl.glfw.GLFW.GLFW_MOD_SHIFT);
            require(CraftingPlanOverlay.active(), "Shift+C failed");
            require(intent().recipe().equals(BIRCH), "Detail opened wrong material"); next(Phase.OPEN_MATERIAL_CHOICES); return false;
        }
        if (phase == Phase.OPEN_MATERIAL_CHOICES && ready()) {
            birchDraft = draft();
            // 中文：先经真实 UI 给旧根设置依赖固定项，才能验证确实清除，而非检查原本空表。
            // Give the old root real UI-selected dependency pins, so clearing
            // them is verified rather than asserting an already empty map.
            PlanningClientFixture.clickNode(Items.BIRCH_PLANKS);
            next(Phase.APPLY_MATERIAL_CHOICE); return false;
        }
        if (phase == Phase.APPLY_MATERIAL_CHOICE && popupReady()) {
            var page = overlay().choicePage();
            require(RecipeChoiceChecks.ids(page).equals(List.of(id("birch_planks"))), "Wrong material card");
            if (!stockProbeReady(page)) return false;
            RecipeChoiceChecks.layout(overlay());
            if (!captureChoicePage("choices-single")) return false;
            RecipeChoiceChecks.choose(page, id("birch_planks"));
            next(Phase.CHECK_MATERIAL_PIN); return false;
        }
        if (phase == Phase.CHECK_MATERIAL_PIN && popupReady()) {
            require(intent().selections().containsValue(id("birch_planks")), "Intermediate selection was not pinned");
            if (!stockProbeReady(overlay().choicePage())) return false;
            RecipeChoiceChecks.press(overlay().choicePage().automaticBounds());
            require(intent().recipe().equals(BIRCH) && intent().selections().isEmpty(),
                    "Restoring a material changed the root or retained dependent pins");
            next(Phase.CONFIRM_AUTO); return false;
        }
        if (phase == Phase.CONFIRM_AUTO && popupReady()) {
            require(intent().selections().isEmpty(), "An old probe restored the cleared material pin");
            RecipeChoiceChecks.choose(overlay().choicePage(), id("birch_planks"));
            next(Phase.OPEN_ROOT_CHOICES); return false;
        }
        if (phase == Phase.OPEN_ROOT_CHOICES && popupReady()) {
            require(!intent().selections().isEmpty(), "Material UI failed to pin old dependencies");
            PlanningClientFixture.clickNode(Items.BIRCH_BOAT);
            next(Phase.CAPTURE_ROOT_CHOICES); return false;
        }
        if (phase == Phase.CAPTURE_ROOT_CHOICES && popupReady()) {
            var choices = draft().choices().candidates();
            require(choices.stream().anyMatch(c -> c.recipe().equals(BIRCH))
                    && choices.stream().anyMatch(c -> c.recipe().equals(OAK))
                    && choices.stream().anyMatch(c -> c.recipe().equals(SPRUCE)), "Root chooser lost output variants");
            var page = overlay().choicePage();
            require(RecipeChoiceChecks.ids(page).containsAll(List.of(BIRCH, OAK, SPRUCE)), "Variant cards collapsed different outputs");
            RecipeChoiceChecks.layout(overlay());
            if (!captureChoicePage("choices-variants")) return false;
            // 只替换一帧的标题输入，长译名不改变服务端配方或候选集合。
            // Stress the visible title with a long translation, leaving the real recipes and candidates intact.
            page.target(Component.literal("Birch Boat with an exceptionally long translated name ".repeat(3)), Set.of(BIRCH));
            next(Phase.APPLY_OAK_ROOT_VARIANT);
            return false;
        }
        if (phase == Phase.APPLY_OAK_ROOT_VARIANT && popupReady()) {
            var page = overlay().choicePage();
            if (!captureChoicePage("choices-long-name")) return false;
            require(!page.title().isBlank() && mc.font.width(page.title()) <= page.titleBounds().width(), "Long title overflowed");
            page.target(Items.BIRCH_BOAT.getDescription(), Set.of(BIRCH));
            RecipeChoiceChecks.choose(page, OAK);
            require(intent().recipe().equals(OAK) && intent().selections().isEmpty(), "Root change retained old subtree pins");
            require(read(overlay(), "maximum") == null && read(overlay(), "draft") == null, "Root change retained old quantity/authority");
            next(Phase.PREVIEW_OAK); return false;
        }
        if (phase == Phase.PREVIEW_OAK && popupReady()) {
            var page = overlay().choicePage();
            var spruce = page.cards().get(RecipeChoiceChecks.ids(page).indexOf(SPRUCE));
            if (page.result(spruce).chain() == null) return false;
            require(page.selected(OAK) && page.result(spruce).chain() != CraftingResultCode.CREATED
                            && draft().view().primary().stream().anyMatch(s -> s.is(Items.OAK_BOAT)),
                    "An unavailable variant probe changed the selected oak graph");
            if (!captureChoicePage("popup-boat-oak")) return false;
            // 同帧连续改两次，先让白桦木请求在途，再用橡木取代它。两次都没有确认权限。
            // Switch twice before the next frame. Supersede the in-flight birch preview with oak, without authorizing either.
            RecipeChoiceChecks.choose(page, BIRCH);
            require(intent().recipe().equals(BIRCH), "Floating chooser ignored a second selection");
            var oldRequest = intent();
            dispatchPreview();
            long stale = (long) read(overlay(), "inFlight");
            RecipeChoiceChecks.choose(page, OAK);
            require(intent().recipe().equals(OAK), "A pending preview swallowed the latest same-node choice");
            dispatchPreview();
            long latest = (long) read(overlay(), "inFlight");
            require(stale != latest, "Rapid choices reused their request identity");
            CraftingPlanOverlay.receiveLocal(new CraftingDetailPayloads.PreviewResponse(
                    mc.player.containerMenu.containerId, stale, birchDraft), oldRequest, null, ClientBrowsePlanner.scopeVersion());
            birchDraft = null;
            require(draft() == null && latest == (long) read(overlay(), "inFlight") && read(overlay(), "pending") != null,
                    "Late birch preview replaced or canceled the pending oak route");
            next(Phase.RAPID_SWITCH); return false;
        }
        if (phase == Phase.RAPID_SWITCH && popupReady()) {
            require(overlay().choicePage().selected(OAK) && intent().recipe().equals(OAK)
                            && draft().view().primary().stream().anyMatch(s -> s.is(Items.OAK_BOAT)),
                    "Live root graph does not match the latest selection");
            PlanningClientFixture.key(256, 0);
            require(CraftingPlanOverlay.active() && !overlay().choicePage().visible, "Esc did not return to the latest graph");
            next(Phase.REVIEW_AND_CONFIRM_OAK_VARIANT); return false;
        }
        if (phase == Phase.REVIEW_AND_CONFIRM_OAK_VARIANT && ready()) {
            require(org.craftablemc.craftable.network.CraftablePayloadHandlers.detailRequests() == detailsBefore,
                    "Root cards/candidate/MAX queried server instead of reusing local planner");
            require(draft().view().code() == CraftingResultCode.CREATED, "Oak variant not replanned");
            require(draft().view().primary().stream().anyMatch(s -> s.is(Items.OAK_BOAT)), "Graph still shows birch output");
            require(draft().view().consumed().stream().anyMatch(s -> s.is(Items.OAK_PLANKS) && s.getCount() == 5)
                    && draft().view().consumed().stream().noneMatch(s -> s.is(Items.BIRCH_PLANKS)), "Root switch retained old cost");
            require(((CraftingService.Maximum) read(overlay(), "maximum")).lowerBound() == 2, "Root switch retained birch MAX");
            require(mc.player.getInventory().countItem(Items.BIRCH_PLANKS) == 5
                            && mc.player.getInventory().countItem(Items.OAK_PLANKS) == 10
                            && mc.player.getInventory().countItem(Items.OAK_BOAT) == 0,
                    "Changing or dismissing a popup consumed materials before confirmation");
            clickButton("create"); next(Phase.VERIFY_OAK_COMMIT); return false;
        }
        if (phase == Phase.VERIFY_OAK_COMMIT && age > 25 && mc.player.getInventory().countItem(Items.OAK_BOAT) == 1) {
            require(mc.player.getInventory().countItem(Items.BIRCH_BOAT) == 1
                    && mc.player.getInventory().countItem(Items.BIRCH_PLANKS) == 5
                    && mc.player.getInventory().countItem(Items.OAK_PLANKS) == 5, "Root confirmation wrong output/cost");
            // 中文：背包烟测另证木棍/竹子仍属共享输出选择；本模块验证相反的不同输出情形。
            // Existing inventory smoke separately proves stick/bamboo animation
            // stays a shared-output choice. This module proves the opposite case.
            restoreBrowser();
            Craftable.LOGGER.warn("OUTPUT_VARIANTS PASS: separate boats, exact search, favorite/unfavorite, merged rotation, explicit red/pink rendered colors, displayed C, per-output status, Shift+C root cards, cost/MAX reset, exact confirmation");
            return true;
        }
        return false;
    }

    private static void search(RecipeBookComponent book, String query) {
        var search = ((RecipeBookComponentAccessor) book).craftable$getSearchBox();
        search.setValue(query);
        search.setFocused(false);
        book.recipesUpdated();
    }
    private static List<RecipeButton> visibleButtons(RecipeBookComponent book) {
        var page = ((RecipeBookComponentAccessor) book).craftable$getRecipeBookPage();
        return ((RecipeBookPageAccessor) page).craftable$getButtons().stream().filter(b -> b.visible).toList();
    }
    private static void checkSingleFrame(RecipeButton button, ResourceLocation expected) throws Exception {
        var frames = rotatingRecipes(button);
        require(frames.size() == 1 && frames.getFirst().id().equals(expected)
                && RecipeButtonTargetResolver.preferredRecipe(button).id().equals(expected),
                "Output gained an unrelated animation frame or target: " + expected);
    }
    private static RecipeButton onlyBirch(RecipeBookComponent book) throws Exception {
        var buttons = visibleButtons(book);
        require(buttons.size() == 1, "Expected only birch boat, found " + buttons.size() + " buttons");
        var button = buttons.getFirst();
        checkSingleFrame(button, BIRCH);
        return button;
    }
    private static void toggleFavorite(RecipeBookComponent book, RecipeButton button, boolean expected) {
        require(book.mouseClicked(button.getX() + 12, button.getY() + 12, 1), "Favorite click leaked");
        require(RecipeFavorites.contains(new ItemStack(Items.BIRCH_BOAT)) == expected,
                "Right-click failed to toggle the displayed boat");
    }
    private void restoreBrowser() {
        if (mergeOption != null) {
            mergeOption.set(originalMerge);
            mergeOption = null;
        }
        originalFavorites.forEach((item, saved) -> {
            var stack = new ItemStack(item);
            if (RecipeFavorites.contains(stack) != saved)
                require(RecipeFavorites.toggle(stack), "Could not restore the original boat favorite");
        });
        originalFavorites.clear();
    }
    private static RecipeButton boatButton(Minecraft mc) {
        return visibleButtons(RecipeBookProjection.component(mc.screen)).stream()
                .filter(b -> b.getCollection().getRecipes().stream().anyMatch(r -> r.id().equals(BIRCH))).findFirst().orElseThrow();
    }
    private static boolean variantsKnown() {
        return ClientBrowsePlanner.ready() && java.util.stream.Stream.of(OAK, BIRCH, SPRUCE)
                .allMatch(id -> ClientRecipeStatusStore.lifecycle(id) == ClientRecipeStatusStore.Lifecycle.KNOWN);
    }
    private static void stock(Minecraft mc, boolean materials) {
        var player = mc.getSingleplayerServer().getPlayerList().getPlayer(mc.player.getUUID());
        player.getInventory().clearContent();
        if (materials) {
            player.getInventory().setItem(0, new ItemStack(Items.OAK_PLANKS, 10));
            player.getInventory().setItem(1, new ItemStack(Items.BIRCH_PLANKS, 10));
        }
        var chest = (ChestBlockEntity) player.serverLevel().getBlockEntity(new BlockPos(1, -60, 1));
        chest.clearContent(); chest.setChanged(); player.containerMenu.broadcastChanges();
    }
    @SuppressWarnings("unchecked") private static List<RecipeHolder<?>> rotatingRecipes(RecipeButton button) throws Exception {
        var method = RecipeButton.class.getDeclaredMethod("getOrderedRecipes"); method.setAccessible(true);
        return (List<RecipeHolder<?>>) method.invoke(button);
    }
    private static RecipeButtonPresentation project(RecipeButton button, ResourceLocation recipe) {
        var entry = (RecipeBookEntry) button.getCollection();
        for (var route : entry.getRecipes()) if (route.id().equals(recipe)) return entry.presentation(route);
        throw new AssertionError("Missing frame " + recipe);
    }
    private static boolean drawn(RecipeButton button, ResourceLocation recipe) {
        var shown = ((RecipeBookBrowser.Rotation) button).craftable$frame();
        return shown != null && shown.recipe().id().equals(recipe) && button.getRecipe() == shown.recipe();
    }
    private static void show(RecipeButton button, ResourceLocation recipe) throws Exception {
        var ordered = rotatingRecipes(button);
        int index = java.util.stream.IntStream.range(0, ordered.size()).filter(i -> ordered.get(i).id().equals(recipe)).findFirst().orElseThrow();
        set(button, "time", index * 30F);
    }
    /**
     * 中文：读取真实绘制后的空白角落，既能发现枚举选错，也能发现渲染仍依赖原版红底叠色；不在tick中截图上一帧。
     * English: Sample an empty corner after real drawing, catching wrong enum selection and vanilla red-base multiplication, not a previous tick's frame.
     */
    private void capture(Minecraft mc, RecipeButton button, RecipeButtonVisualState expected, String name) {
        capturePixel(mc, button, 2, button.getHeight() - 4, name, sample -> {
            var shown = ((RecipeBookBrowser.Rotation) button).craftable$frame();
            require(shown.visual() == expected && drawn(button, SPRUCE), "Captured a different output frame");
            BookTooltipChecks.verifyItem(button);
            require(BookTooltipChecks.spoken(button).contains(Component.translatable(
                            "tooltip.craftable.other_variant_craftable").getString())
                    == (expected == RecipeButtonVisualState.OTHER_VARIANT_CRAFTABLE), "Wrong variant narration");
            assertTint(sample, expected);
            if (expected == RecipeButtonVisualState.OTHER_VARIANT_CRAFTABLE) alternativePixel = sample;
            else require(sample != alternativePixel, "Rendered blocked/other-variant colors are identical");
            Craftable.LOGGER.warn("RECIPE_BUTTON_COLOR state={} rgba={} target={}", expected,
                    Integer.toUnsignedString(sample, 16), RecipeButtonTargetResolver.preferredRecipe(button).id());
        });
    }

    // 星标从按钮内 (1,1) 起，取其中心 (3,3)。截图读回的颜色按 ABGR 排列。
    // The 7px star starts at (1,1) inside the button. Read its center as native ABGR.
    private void captureBadge(Minecraft mc, RecipeButton button, ResourceLocation frame, boolean expected, String name)
            throws Exception {
        RecipeChoiceChecks.point(1, 1);
        show(button, frame);
        capturePixel(mc, button, 4, 4, name, sample -> {
            require(button.visible && button.getRecipe().id().equals(frame)
                            && RecipeButtonTargetResolver.preferredRecipe(button).id().equals(frame),
                    "Favorite capture switched products: " + name);
            require((float) read(button, "animationTime") <= 0, "Favorite capture caught a bouncing button: " + name);
            BookTooltipChecks.verifyItem(button);
            require(BookTooltipChecks.spoken(button).contains(Component.translatable(expected
                    ? "screen.craftable.book.unfavorite" : "screen.craftable.book.favorite").getString()),
                    "Favorite narration did not follow the displayed product");
            require((sample == 0xFF32CFFF) == expected, "Favorite star mismatch " + name
                    + " expected=" + expected + " pixel=" + Integer.toUnsignedString(sample, 16));
            Craftable.LOGGER.warn("RECIPE_BUTTON_STAR target={} favorite={} abgr={}", frame, expected,
                    Integer.toUnsignedString(sample, 16));
        });
    }

    @FunctionalInterface
    private interface PixelCheck { void verify(int sample) throws Exception; }

    private void capturePixel(Minecraft mc, RecipeButton button, int dx, int dy, String name, PixelCheck check) {
        var screen = mc.screen;
        captureListener = event -> {
            cancelCapture();
            try {
                require(event.getScreen() == screen, "Recipe-button capture lost its screen");
                event.getGuiGraphics().flush();
                try (var pixels = Screenshot.takeScreenshot(mc.getMainRenderTarget())) {
                    double scaleX = (double) pixels.getWidth() / mc.getWindow().getGuiScaledWidth();
                    double scaleY = (double) pixels.getHeight() / mc.getWindow().getGuiScaledHeight();
                    int sample = pixels.getPixelRGBA((int) ((button.getX() + dx + 0.5) * scaleX),
                            (int) ((button.getY() + dy + 0.5) * scaleY));
                    check.verify(sample);
                    var directory = mc.gameDirectory.toPath().resolve("screenshots");
                    java.nio.file.Files.createDirectories(directory);
                    pixels.writeToFile(directory.resolve(name + ".png"));
                    captured = true;
                }
            } catch (Exception | AssertionError failure) {
                captureFailure = new AssertionError("Recipe-button rendered pixel capture failed: " + name, failure);
            }
        };
        NeoForge.EVENT_BUS.addListener(captureListener);
    }
    private boolean captureChoicePage(String name) throws ReflectiveOperationException {
        if (captured) { captured = false; return true; }
        if (captureListener == null) {
            RecipeChoiceChecks.point(1, 1);
            captureListener = event -> {
                cancelCapture();
                event.getGuiGraphics().flush();
                PlanningClientFixture.shot(name);
                captured = true;
            };
            NeoForge.EVENT_BUS.addListener(net.neoforged.bus.api.EventPriority.LOWEST, captureListener);
        }
        return false;
    }

    private static void assertTint(int pixel, RecipeButtonVisualState expected) {
        int red = pixel & 255, green = pixel >>> 8 & 255, blue = pixel >>> 16 & 255;
        require(red > 40, "Recipe-button color sample missed its background");
        require(Math.abs((double) green / red - expected.green() / expected.red()) < 0.07
                        && Math.abs((double) blue / red - expected.blue() / expected.red()) < 0.07,
                "Rendered background did not use explicit " + expected + " tint: " + red + "," + green + "," + blue);
    }
    private void cancelCapture() {
        if (captureListener != null) {
            NeoForge.EVENT_BUS.unregister(captureListener);
            captureListener = null;
        }
    }
    void abort() { cancelCapture(); restoreBrowser(); }
    private static void hover(Minecraft mc, RecipeButton button) throws Exception {
        var page = ((RecipeBookComponentAccessor) RecipeBookProjection.component(mc.screen)).craftable$getRecipeBookPage();
        set(page, "hoveredButton", button);
    }
    private static void key(int modifiers) {
        var screen = Minecraft.getInstance().screen;
        var event = new ScreenEvent.KeyPressed.Pre(screen, 67, 0, modifiers); NeoForge.EVENT_BUS.post(event);
        require(event.isCanceled(), "C leaked through UI");
        NeoForge.EVENT_BUS.post(new ScreenEvent.KeyReleased.Pre(screen, 67, 0, modifiers));
    }
    // 白桦木板有现货。重新投影后仍须说明跳过了这一步，不能把整条船的可制作性染到木板上。
    // The boat uses stocked planks. Rebuilding the list must not turn a skipped plank operation green.
    private static boolean stockProbeReady(RecipeChoicePage page) {
        var card = page.cards().getFirst();
        var verdict = page.result(card);
        if (verdict.chain() == null) return false;
        var skipped = CraftingPlanOverlay.text("chain_skips_recipe");
        require(verdict.chain() == CraftingResultCode.CREATED
                        && card.outputState(verdict, RecipeChoiceCard.environment(card.station())) == RecipeButtonVisualState.UNKNOWN
                        && card.tooltip(verdict).contains(skipped),
                "An available boat was misrepresented as a tested plank recipe");
        return true;
    }
    private static boolean popupReady() throws Exception {
        var self = overlay();
        require(self.choicePage().visible && ((PlanGraphWidget) read(self, "graph")).visible
                        && !((Button) read(self, "create")).active, "Popup did not keep the graph visible and read-only");
        if (draft() == null || (boolean) read(self, "dirty")) return false;
        require(read(read(self, "graph"), "view") == draft().view() && draft().token().equals(CraftingDetailPayloads.NO_TOKEN),
                "The chooser displayed an unrelated route or acquired a confirmation token");
        return true;
    }
    private static void dispatchPreview() throws Exception {
        // 只提前消抖时钟，保留真实请求序号、目标与调度器预算。
        // Advance only the debounce clock. Real preview sequences, intent and scheduler budgets remain in force.
        set(overlay(), "changedAt", System.nanoTime() - 1_000_000_000L);
        overlay().tick();
        require("PREVIEW".equals(String.valueOf(read(overlay(), "pending"))), "Changed root did not request a local preview");
    }
    private static void clickButton(String name) throws Exception {
        var button = (Button) read(overlay(), name);
        require(button.visible && button.active, "Inactive variant action " + name);
        click(button.getX() + 5, button.getY() + 5);
    }
    private static void click(double x, double y) {
        var screen = Minecraft.getInstance().screen;
        var event = new ScreenEvent.MouseButtonPressed.Pre(screen, x, y, 0); NeoForge.EVENT_BUS.post(event);
        require(event.isCanceled(), "Overlay click leaked");
        NeoForge.EVENT_BUS.post(new ScreenEvent.MouseButtonReleased.Pre(screen, x, y, 0));
    }
    private static boolean ready() throws Exception {
        return overlay() != null && draft() != null && !(boolean) read(overlay(), "dirty")
                && read(overlay(), "pending") == null && read(overlay(), "maximum") != null
                && !((CraftingService.Maximum) read(overlay(), "maximum")).pending();
    }
    private static CraftingPlanOverlay overlay() throws Exception { return (CraftingPlanOverlay) read(null, "current"); }
    private static CraftingService.Draft draft() throws Exception { return (CraftingService.Draft) read(overlay(), "draft"); }
    private static CraftRequest intent() throws Exception { return (CraftRequest) read(overlay(), "intent"); }
    private static Field field(Object target, String name) throws Exception {
        var type = target == null ? CraftingPlanOverlay.class : target.getClass();
        while (type != null) {
            try { var f = type.getDeclaredField(name); f.setAccessible(true); return f; }
            catch (NoSuchFieldException missing) { type = type.getSuperclass(); }
        }
        throw new NoSuchFieldException(name);
    }
    private static Object read(Object target, String name) throws Exception { return field(target, name).get(target); }
    private static void set(Object target, String name, Object value) throws Exception { field(target, name).set(target, value); }
    private static ResourceLocation id(String path) { return ResourceLocation.withDefaultNamespace(path); }
    private void next(Phase next) {
        phase = next;
        age = 0;
        Craftable.LOGGER.warn("OUTPUT_VARIANTS phase {}", phase);
    }
    private static void require(boolean condition, String message) { if (!condition) throw new AssertionError(message); }
}
