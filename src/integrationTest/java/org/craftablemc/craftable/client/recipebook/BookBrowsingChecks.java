package org.craftablemc.craftable.client.recipebook;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.gui.screens.recipebook.RecipeBookComponent;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.CreativeModeTabs;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.RecipeHolder;
import org.craftablemc.craftable.recipe.CraftingRecipes;
import org.craftablemc.craftable.recipe.VanillaBrewingRecipe;
import net.neoforged.neoforge.common.ModConfigSpec;
import org.craftablemc.craftable.Craftable;
import org.craftablemc.craftable.config.CraftableClientConfig;
import org.craftablemc.craftable.client.recipebook.CreativeRecipeIndex.Output;
import org.craftablemc.craftable.client.mixin.RecipeBookComponentAccessor;
import org.craftablemc.craftable.client.mixin.RecipeBookPageAccessor;

/** 从配方书的实际点击入口切换栏目，避免测试绕过浮层命中与翻页逻辑。
 * Click the book's own controls so category selection exercises hit testing and paging. */
public final class BookBrowsingChecks {
    private BookBrowsingChecks() {}

    public static void clickAll(RecipeBookComponent book) {
        select(book, RecipeBookTabs.ALL);
    }

    public static void clickFavorites(RecipeBookComponent book) {
        select(book, RecipeBookTabs.FAVORITES);
    }

    public static void verifyDirectory(RecipeBookComponent book) throws ReflectiveOperationException {
        var scope = RecipeBookProjection.scope(book);
        var actual = new LinkedHashSet<Output>();
        for (var collection : scope) {
            var output = Output.of(collection.getRecipes().getFirst().value().getResultItem(collection.registryAccess()));
            if (!actual.add(output) || collection.getRecipes().stream().anyMatch(r ->
                    !output.equals(Output.of(r.value().getResultItem(collection.registryAccess())))))
                throw new AssertionError("Duplicate or mixed product: " + output);
        }
        var expected = new LinkedHashSet<Output>();
        for (var stack : CreativeModeTabs.searchTab().getDisplayItems()) {
            var output = Output.of(stack);
            if (actual.contains(output)) expected.add(output);
        }
        int ranked = expected.size();
        expected.addAll(actual);
        if (ranked == 0 || !List.copyOf(expected).equals(List.copyOf(actual)))
            throw new AssertionError("All recipes did not follow the live creative search order");
        var routes = RecipeBookBrowser.of(book).routes();
        if (routes.size() != routes.stream().distinct().count()) throw new AssertionError("Duplicate route in catalog");
        Craftable.LOGGER.warn("BOOK_DIRECTORY outputs={} ranked={} routes={} categoryPages={}",
                actual.size(), ranked, routes.size(), RecipeBookBrowser.of(book).tabs().pageCount());
        verifyDemand(book, "all");
        verifyVisibility(book);
    }

    private static void verifyVisibility(RecipeBookComponent book) {
        var access = (RecipeBookComponentAccessor) book;
        var vanilla = Minecraft.getInstance().player.getRecipeBook();
        var sword = ResourceLocation.withDefaultNamespace("diamond_sword");
        var search = access.craftable$getSearchBox();
        ModConfigSpec.BooleanValue unlocked = CraftableClientConfig.SPEC.getValues().get(List.of("presentation", "unlockedOnly"));
        ModConfigSpec.BooleanValue enhanced = CraftableClientConfig.SPEC.getValues().get(List.of("presentation", "recipeBookEnhancements"));
        boolean original = unlocked.get(), originalEnhanced = enhanced.get();
        String query = search.getValue();
        try {
            search.setValue("#minecraft:planks");
            book.recipesUpdated();
            var planks = RecipeBookProjection.scope(book);
            if (planks.size() < 2 || planks.stream().anyMatch(c -> !c.getRecipes().getFirst().value()
                    .getResultItem(c.registryAccess()).is(net.minecraft.tags.ItemTags.PLANKS)))
                throw new AssertionError("Tag search included unrelated products or lost wood variants");
            search.setValue(sword.toString());
            book.recipesUpdated();
            if (vanilla.contains(sword) || !RecipeBookBrowser.of(book).routes().contains(sword))
                throw new AssertionError("Displaying an unlearned sword changed progression or hid the result");
            var value = Minecraft.getInstance().level.getRecipeManager().byKey(sword).orElseThrow().value();
            var brewing = VanillaBrewingRecipe.recipes().getFirst();
            if (!RecipeBookProjection.visible(brewing)
                    || RecipeBookProjection.visible(new RecipeHolder<>(brewing.id(), value))
                    || RecipeBookProjection.visible(new RecipeHolder<>(CraftingRecipes.DRY_SPONGE_WITH_WATER, value)))
                throw new AssertionError("A different result could shadow a built-in processing route");
            var old = ((RecipeBookPageAccessor) access.craftable$getRecipeBookPage()).craftable$getButtons().getFirst();
            unlocked.set(true);
            if (!old.visible || !book.mouseClicked(old.getX() + 8, old.getY() + 8, 0)
                    || org.craftablemc.craftable.client.CraftingPlanOverlay.active()
                    || !RecipeBookProjection.scope(book).isEmpty())
                throw new AssertionError("A stale sword click escaped after the visible catalog changed");
            enhanced.set(false);
            book.recipesUpdated();
            if (((RecipeBookPageAccessor) access.craftable$getRecipeBookPage()).craftable$getButtons().stream()
                    .anyMatch(b -> b.visible && b.getCollection() instanceof RecipeBookEntry))
                throw new AssertionError("Vanilla browsing retained an enhanced entry");
        } finally {
            enhanced.set(originalEnhanced);
            unlocked.set(original);
            search.setValue(query);
            book.recipesUpdated();
        }
        if (vanilla.contains(sword) || !RecipeBookBrowser.of(book).routes().contains(sword))
            throw new AssertionError("Restoring the enhanced book changed unlocks or lost the sword");
        Craftable.LOGGER.warn("BOOK_VISIBILITY PASS tag search, unlearned sword, vanilla and enhanced restore");
    }

    // 核对实际交给调度器的 ID，区别按钮数、可见路线数和全范围筛选请求。
    // Compare the actual scheduler input, distinguishing buttons, visible routes and full filter demand.
    public static void verifyDemand(RecipeBookComponent book, String sample) throws ReflectiveOperationException {
        var page = (RecipeBookPageAccessor) ((RecipeBookComponentAccessor) book).craftable$getRecipeBookPage();
        var visible = page.craftable$getButtons().stream().filter(b -> b.visible).toList();
        var expected = new LinkedHashSet<ResourceLocation>();
        for (var button : visible) for (var route : button.getCollection().getRecipes()) expected.add(route.id());
        var front = demand("foreground");
        if (front.size() != expected.size() || !expected.containsAll(front) || !demand("hidden").equals(front)
                || front.stream().distinct().count() != front.size()) throw new AssertionError("Unexpected requests for " + sample);
        Craftable.LOGGER.warn("BOOK_DEMAND sample={} buttons={} uniqueRoutes={} first={}",
                sample, visible.size(), front.size(), front.stream().limit(4).toList());
    }

    private static List<?> demand(String field) throws ReflectiveOperationException {
        var target = ClientBrowsePlanner.class.getDeclaredField(field);
        target.setAccessible(true);
        return (List<?>) target.get(null);
    }

    // 只扩充这一页的标签列表。结果与请求仍取自真实目录，便于在有搜索条件的第二页翻分类。
    // Extend only the tab strip. Keep the real search results and demand on recipe page two.
    public static void addOverflow(RecipeBookComponent book) {
        var tabs = RecipeBookBrowser.of(book).tabs();
        var live = RecipeBookProjection.catalog().tabs();
        var expanded = new ArrayList<>(live);
        var icons = List.of(Items.MINECART, Items.GOLDEN_APPLE, Items.CHEST, Items.BOOK);
        while (expanded.size() < 13) {
            var icon = new ItemStack(icons.get((expanded.size() - live.size()) % icons.size()));
            expanded.add(new RecipeBookTabs.Tab(ResourceLocation.fromNamespaceAndPath("test", "extra_" + expanded.size()),
                    icon.getHoverName(), icon));
        }
        tabs.update(expanded);
        select(book, live.getFirst().id());
        var access = (RecipeBookComponentAccessor) book;
        var search = access.craftable$getSearchBox();
        search.setValue("minecraft:");
        book.recipesUpdated();
        if (!book.mouseClicked(search.getX() - 25 + 99, search.getY() - 13 + 145, 0)
                || ((RecipeBookPageAccessor) access.craftable$getRecipeBookPage()).craftable$getPage() != 1)
            throw new AssertionError("Could not reach the second page of actual recipes");
        Craftable.LOGGER.warn("BOOK_OVERFLOW live={} extended={} pages={}", live.size(), expanded.size(), tabs.pageCount());
    }

    public static ScreenRectangle nextArrow(RecipeBookComponent book) {
        return RecipeBookBrowser.of(book).tabs().arrowBounds(1);
    }

    public static void restoreDirectory(RecipeBookComponent book) {
        RecipeBookBrowser.of(book).tabs().update(RecipeBookProjection.catalog().tabs());
        ((RecipeBookComponentAccessor) book).craftable$getSearchBox().setValue("");
        clickAll(book);
    }

    public static void turn(RecipeBookComponent book, int direction) throws ReflectiveOperationException {
        var tabs = RecipeBookBrowser.of(book).tabs();
        var before = tabs.selected();
        int page = tabs.pageIndex();
        var access = (RecipeBookComponentAccessor) book;
        var results = (RecipeBookPageAccessor) access.craftable$getRecipeBookPage();
        int recipePage = results.craftable$getPage();
        var query = access.craftable$getSearchBox().getValue();
        var scope = RecipeBookProjection.scope(book);
        var front = List.copyOf(demand("foreground"));
        var hidden = List.copyOf(demand("hidden"));
        click(book, tabs.arrowBounds(direction));
        if (tabs.pageIndex() != page + direction || !tabs.selected().equals(before))
            throw new AssertionError("Browsing categories changed the selected tab or missed its arrow");
        if (results.craftable$getPage() != recipePage || !RecipeBookProjection.scope(book).equals(scope)
                || !query.equals(access.craftable$getSearchBox().getValue())
                || !front.equals(demand("foreground")) || !hidden.equals(demand("hidden")))
            throw new AssertionError("Paging through categories disturbed the recipe page, search or requests");
    }

    public static void stressTab(RecipeBookComponent book, int age) throws ReflectiveOperationException {
        var tabs = RecipeBookBrowser.of(book).tabs();
        if (tabs.pageCount() > 1 && age % 7 == 0) turn(book, tabs.pageIndex() == tabs.pageCount() - 1 ? -1 : 1);
        var visible = tabs.visibleTabs();
        select(book, visible.get(age % visible.size()).id());
    }

    private static void select(RecipeBookComponent book, ResourceLocation id) {
        var tabs = RecipeBookBrowser.of(book).tabs();
        click(book, tabs.bounds(id));
        if (!tabs.selected().equals(id)) throw new AssertionError("Tab click missed " + id);
    }

    private static void click(RecipeBookComponent book, ScreenRectangle bounds) {
        if (bounds == null || !book.mouseClicked(bounds.left() + bounds.width() / 2, bounds.top() + bounds.height() / 2, 0))
            throw new AssertionError("Recipe book did not handle category click at " + bounds);
    }
}
