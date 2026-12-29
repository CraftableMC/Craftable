package org.craftablemc.craftable.client.recipebook;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.recipebook.RecipeBookPage;
import net.minecraft.client.gui.screens.recipebook.RecipeButton;
import net.minecraft.client.gui.screens.recipebook.RecipeCollection;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.stats.RecipeBook;
import net.minecraft.world.inventory.RecipeBookType;
import net.minecraft.world.item.crafting.RecipeHolder;
import org.craftablemc.craftable.Craftable;
import org.craftablemc.craftable.api.CraftingResultCode;
import org.craftablemc.craftable.api.CraftingStatus;
import org.craftablemc.craftable.client.recipebook.RecipeButtonPresentation.Badge;

/** 同一客户端 tick 内借用状态表，复制实际成品条目，保留屏上的轮播、菜单和个人设置。
 * Borrow the store for one client tick. Copy the live entries so the open book and preferences stay intact. */
public final class BookFilterChecks {
    private static final ResourceLocation STICK = ResourceLocation.withDefaultNamespace("stick");
    private static final ResourceLocation BAMBOO = ResourceLocation.withDefaultNamespace("stick_from_bamboo_item");
    private static final ResourceLocation OAK = ResourceLocation.withDefaultNamespace("oak_boat");
    private static final ResourceLocation BIRCH = ResourceLocation.withDefaultNamespace("birch_boat");
    private static final ResourceLocation BLOCK = ResourceLocation.withDefaultNamespace("iron_ingot_from_iron_block");
    private static final ResourceLocation SMELT = ResourceLocation.withDefaultNamespace("iron_ingot_from_smelting_raw_iron");
    private static final ResourceLocation BLAST = ResourceLocation.withDefaultNamespace("iron_ingot_from_blasting_raw_iron");

    private BookFilterChecks() {}

    public static void verify(Minecraft mc) throws Exception {
        var scope = RecipeBookProjection.scope(RecipeBookProjection.component(mc.screen));
        var stick = copy(scope, STICK);
        var oak = copy(scope, OAK);
        var birch = copy(scope, BIRCH);
        var values = new HashMap<Field, Object>();
        var tables = new ArrayList<Runnable>();
        for (var field : ClientRecipeStatusStore.class.getDeclaredFields()) {
            if (!Modifier.isStatic(field.getModifiers())) continue;
            field.setAccessible(true);
            var value = field.get(null);
            if (value instanceof Map<?, ?> map) tables.add(restore(map));
            else if (!Modifier.isFinal(field.getModifiers())) values.put(field, value);
        }
        try {
            rotation(mc, stick, oak, birch, copy(scope, BLOCK));
            ClientRecipeStatusStore.beginLocal();
            routes(oak, "first check");
            require(frame(oak, OAK).badge() == Badge.CHECKING
                    && frame(oak, OAK).visual() == RecipeButtonVisualState.UNKNOWN
                    && RecipeBookBrowser.visible(List.of(oak), true, false, List.of()).isEmpty(),
                    "First check showed a craftable product");
            ClientRecipeStatusStore.authorizeLocal(true);
            check(stick, oak, birch);
        } finally {
            tables.forEach(Runnable::run);
            for (var saved : values.entrySet()) saved.getKey().set(null, saved.getValue());
        }
    }

    // 原版按钮读取独立的筛选开关，不触碰当前玩家的设置或新配方高亮。
    // Give the vanilla button its own filter and highlight state.
    static RecipeBookPage isolatedPage(Minecraft mc) {
        var page = new RecipeBookPage() {
            private final RecipeBook isolated = new RecipeBook();
            @Override public RecipeBook getRecipeBook() { return isolated; }
        };
        page.init(mc, 0, 0);
        return page;
    }

    private static void rotation(Minecraft mc, RecipeBookEntry stick, RecipeBookEntry oak, RecipeBookEntry birch,
                                 RecipeBookEntry iron) throws Exception {
        ClientRecipeStatusStore.beginLocal();
        ClientRecipeStatusStore.authorizeLocal(true);
        var page = isolatedPage(mc);
        ordered(page, stick);
        put(STICK, false);
        put(BAMBOO, true);
        ordered(page, stick, BAMBOO);
        var plankFrame = frame(stick, STICK);
        require(plankFrame.recipe().id().equals(BAMBOO) && plankFrame.output().getCount() == 1,
                "The four-stick frame advertised four sticks for the bamboo shortcut");
        // 仅夹具把不同成品与多路线放在一组，不改真实目录。
        // Combine different materials and multiple routes in a fixture only.
        var mixed = new RecipeBookEntry(List.of(birch, stick, oak));
        var expected = new ArrayList<RecipeHolder<?>>();
        for (var route : birch.group.getRecipes())
            if (route.id().equals(OAK) || route.id().equals(BIRCH)) expected.add(route);
        expected.addAll(stick.getRecipes());
        require(mixed.getRecipes().equals(expected), "Group lost vanilla order or restored a filtered boat");
        put(OAK, true);
        put(BIRCH, false);
        ordered(page, mixed, BAMBOO, OAK);
        require(frame(mixed, STICK).recipe().id().equals(BAMBOO) && frame(mixed, BIRCH).recipe().id().equals(BIRCH),
                "A merged shortcut crossed product boundaries");
        put(BLOCK, true);
        // 跨站择优属于具体成品，不能借给同一轮播组中的其他材质或纯合成配方。
        // A processing merge is local to one product, even on a button shared with pure crafting routes.
        var shared = new RecipeBookEntry(List.of(birch, oak, stick, iron));
        require(shared.leftClick(frame(shared, SMELT)).id().equals(BLOCK)
                        && shared.leftClick(frame(shared, STICK)).id().equals(STICK)
                        && shared.leftClick(frame(shared, BIRCH)).id().equals(BIRCH),
                "A left click borrowed another product's placement policy or material");
        put(STICK, true);
        ordered(page, mixed, STICK, BAMBOO, OAK);
        ordered(page, iron, BLOCK);
        var furnaceFrame = frame(iron, SMELT);
        require(furnaceFrame.recipe().id().equals(BLOCK) && furnaceFrame.output().getCount() == 9,
                "The furnace frame lost the nine-ingot shortcut");
        put(SMELT, true);
        put(BLAST, true);
        ordered(page, iron, BLOCK, SMELT, BLAST);
        var preferred = frame(iron, SMELT).recipe();
        for (var route : iron.getRecipes()) {
            var shown = frame(iron, route.id());
            require(shown.recipe() == preferred && shown.output().getCount() == 9,
                    "Rotating among funded iron routes changed the shortcut cost or yield");
        }
        Craftable.LOGGER.warn("BOOK_ROTATION PASS sticks={} iron={} mixed={} filtered=0/1/many",
                stick.getRecipes().size(), iron.getRecipes().size(), mixed.getRecipes().size());
    }

    private static void ordered(RecipeBookPage page, RecipeBookEntry entry, ResourceLocation... ready) throws Exception {
        var button = new RecipeButton();
        button.init(entry, page);
        var method = RecipeButton.class.getDeclaredMethod("getOrderedRecipes");
        method.setAccessible(true);
        var ids = List.of(ready);
        var first = entry.getRecipes().stream().filter(r -> ids.contains(r.id())).toList();
        require(first.size() == ids.size(), "Missing expected route: " + ids);
        var all = new ArrayList<>(first);
        for (var route : entry.getRecipes()) if (!ids.contains(route.id())) all.add(route);
        for (boolean filter : new boolean[]{false, true, false}) {
            page.getRecipeBook().setFiltering(RecipeBookType.CRAFTING, filter);
            var expected = filter ? first : all;
            BookRotationChecks.verify(page, entry, expected);
            require(method.invoke(button).equals(expected) && method.invoke(button).equals(expected)
                            && button.isOnlyOption() == (expected.size() == 1),
                    "Wrong recipe frames for " + ids + " filter=" + filter);
        }
    }

    private static RecipeButtonPresentation frame(RecipeBookEntry entry, ResourceLocation id) {
        var route = entry.getRecipes().stream().filter(r -> r.id().equals(id)).findFirst().orElseThrow();
        var presentation = entry.presentation(route);
        require(presentation.displayed() == route, "Displayed route changed: " + id);
        return presentation;
    }

    private static void check(RecipeBookEntry stick, RecipeBookEntry oak, RecipeBookEntry birch) {
        var scope = List.<RecipeCollection>of(stick, oak, birch);
        require(RecipeBookBrowser.visible(scope, true, true, List.of()).isEmpty(), "Empty table showed a product");
        routes(oak, "empty");
        require(frame(oak, OAK).badge() == (ClientBrowsePlanner.queued(OAK) ? Badge.CHECKING : Badge.UNKNOWN),
                "No evidence turned into a verdict");
        put(OAK, true);
        ClientRecipeStatusStore.beginRefresh();
        ClientRecipeStatusStore.authorizeLocal(true);
        ClientRecipeStatusStore.completeLocal(OAK, CraftingStatus.BLOCKED, CraftingResultCode.MISSING_INGREDIENTS, null, false);
        routes(oak, "failed after refresh");
        require(frame(oak, OAK).badge() == Badge.BLOCKED
                && RecipeBookBrowser.visible(scope, true, true, List.of()).isEmpty(), "Stale success survived failure");
        put(STICK, true);
        ClientRecipeStatusStore.beginRefresh();
        ClientRecipeStatusStore.authorizeLocal(true);
        put(STICK, false);
        put(BAMBOO, false);
        routes(stick, "budget");
        require(limited(frame(stick, STICK)), "Completed budget still shown as checking");
        put(STICK, true);
        put(OAK, true);
        put(BIRCH, true);
        routes(stick, "one-success", STICK);
        require(frame(stick, BAMBOO).badge() == Badge.CRAFTABLE && frame(stick, BAMBOO).output().getCount() == 4,
                "A limited alternative hid the preferred plank route");
        var previous = RecipeBookBrowser.visible(scope, true, true, List.of());
        require(previous.size() == 2 && previous.getFirst() == stick, "Different products or routes merged incorrectly");
        var boats = (RecipeBookEntry) previous.getLast();
        require(boats.members.equals(List.of(oak, birch)), "Expected one two-frame boat group");

        ClientRecipeStatusStore.beginRefresh();
        ClientRecipeStatusStore.authorizeLocal(true);
        routes(oak, "refresh", OAK);
        BookRotationChecks.verify(isolatedPage(Minecraft.getInstance()), oak, oak.getRecipes());
        require(frame(oak, OAK).badge() == Badge.CHECKING && frame(oak, OAK).visual() == RecipeButtonVisualState.CRAFTABLE
                && RecipeBookBrowser.visible(scope, true, true, previous).equals(previous), "Refreshing lost the old green group");
        put(BIRCH, true);
        put(BAMBOO, true);
        // 走实际容量计费。新鲜的白桦木船和竹子路线仍有效，旧橡木船和木板路线已无法重查。
        // Fill through the real accounting path. Only birch and bamboo have fresh evidence.
        for (int i = 0; i < 16_384 && ClientRecipeStatusStore.canRecord(STICK); i++)
            put(ResourceLocation.fromNamespaceAndPath("test", Integer.toString(i, 36)), true);
        require(!ClientRecipeStatusStore.canRecord(STICK) && !ClientRecipeStatusStore.canRecord(OAK)
                && ClientRecipeStatusStore.hasDisplay(OAK), "Missing retained green at capacity");
        var cold = RecipeBookBrowser.visible(scope, true, true, previous);
        boolean before = oak.hasCraftable();
        frame(oak, OAK);
        boolean rotated = oak.hasCraftable();
        var afterRotation = RecipeBookBrowser.visible(scope, true, true, previous);
        var filtered = oak.getRecipes(true);
        var warm = RecipeBookBrowser.visible(scope, true, true, previous);
        Craftable.LOGGER.warn("BOOK_FILTER_LIMIT old={} badge={} hasCraftable={}/{}/{} filtered={} display={} isCraftable={} members={}/{}/{}",
                ClientRecipeStatusStore.display(OAK, false), frame(oak, OAK).badge(), before, rotated, oak.hasCraftable(),
                filtered.size(), oak.getDisplayRecipes(true).size(), oak.isCraftable(oak.getRecipes().getFirst()),
                members(cold), members(afterRotation), members(warm));
        var expected = List.of(stick, birch);
        require(!before && !rotated && limited(frame(oak, OAK)) && cold.equals(expected)
                && afterRotation.equals(expected) && warm.equals(expected)
                && RecipeBookBrowser.visible(scope, true, false, List.of()).equals(expected),
                "Table limit retained the old boat in filtered results or changed membership after drawing");
        routes(oak, "full");
        routes(boats, "previous group", BIRCH);
        routes(stick, "fresh alternative", BAMBOO);
        require(frame(stick, STICK).recipe().id().equals(BAMBOO) && frame(stick, STICK).badge() == Badge.CRAFTABLE
                && limited(frame(boats, OAK)) && frame(boats, BIRCH).badge() == Badge.CRAFTABLE,
                "Wrong frame or route after the table filled");
        Craftable.LOGGER.warn("BOOK_FILTER PASS empty, retained tint, budget, capacity, grouped boats and stick routes");
    }

    private static void routes(RecipeBookEntry entry, String note, ResourceLocation... expected) {
        boolean available = expected.length != 0;
        require(entry.hasCraftable() == available, note + " before rotation");
        entry.presentation(entry.getRecipes().getFirst());
        require(entry.hasCraftable() == available, note + " after rotation");
        var filtered = entry.getRecipes(true);
        require(filtered.stream().map(RecipeHolder::id).toList().equals(List.of(expected))
                && entry.getDisplayRecipes(true).equals(filtered) && entry.hasCraftable() == available,
                note + " cached list mismatch");
        for (var route : entry.getRecipes())
            require(entry.isCraftable(route) == filtered.contains(route)
                    && entry.getDisplayRecipes(false).contains(route) != entry.isCraftable(route), note + " " + route.id());
    }

    private static boolean limited(RecipeButtonPresentation frame) {
        return frame.badge() == Badge.UNKNOWN && frame.visual() == RecipeButtonVisualState.UNKNOWN
                && frame.reason() == CraftingResultCode.SEARCH_BUDGET_EXCEEDED;
    }

    private static List<ResourceLocation> members(List<RecipeCollection> entries) {
        return entries.stream().flatMap(c -> c.getRecipes().stream()).map(RecipeHolder::id).toList();
    }

    private static void put(ResourceLocation id, boolean success) {
        ClientRecipeStatusStore.completeLocal(id, success ? CraftingStatus.CRAFTABLE : CraftingStatus.BLOCKED,
                success ? CraftingResultCode.CREATED : CraftingResultCode.SEARCH_BUDGET_EXCEEDED, null, false);
    }

    private static RecipeBookEntry copy(List<RecipeCollection> scope, ResourceLocation id) {
        var entry = (RecipeBookEntry) scope.stream().filter(c -> c.getRecipes().stream().anyMatch(r -> r.id().equals(id)))
                .findFirst().orElseThrow(() -> new AssertionError("Missing " + id));
        return new RecipeBookEntry(entry.group, entry.getRecipes());
    }

    private static <K, V> Runnable restore(Map<K, V> source) {
        var saved = new HashMap<>(source);
        return () -> { source.clear(); source.putAll(saved); };
    }

    private static void require(boolean condition, String message) { if (!condition) throw new AssertionError(message); }
}
